package ch.matchmates.sdk

import ch.matchmates.mock.MockMatchMatesServer
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroupCodeTest {
    @Test
    fun normalisation() {
        assertEquals("MATCH234", MatchMatesClient.normalize(" match-234 "))
        assertTrue(MatchMatesClient.isValid("match 234"))
        assertFalse(MatchMatesClient.isValid("DEMO2026"), "0 and O are not in the alphabet")
        assertFalse(MatchMatesClient.isValid("ABC"))
        assertFalse(MatchMatesClient.isValid("MÄTCH234"), "only ASCII letters")
    }

    @Test
    fun groupIdIsTheSameAsOnIos() {
        // SHA-256 of "MATCH234", first 16 bytes; also the id the iOS SDK computes.
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest("MATCH234".toByteArray())
            .take(16).joinToString("") { "%02x".format(it) }
        assertEquals(expected, Group.idForCode("match-234"))
        assertEquals(32, saved(DEMO_CODE).id.length)
        assertFalse(saved(DEMO_CODE).toString().contains(DEMO_CODE), "toString never prints the code")
    }

    @Test
    fun identityIsStoredPerGroupWithoutTheCode() {
        val store = InMemoryPlayerIdentityStore()
        store.setKnownPlayerId("kp-ari", Group.idForCode("match-234"))
        assertEquals("kp-ari", store.knownPlayerId(saved("MATCH234").id))
        assertTrue(store.entries.keys.none { it.contains("MATCH234") })
    }
}

class ClientTest {
    @Test
    fun connectStoresCodeAndSendsHeaders() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server)
        val group = client.connect("match-234")
        assertEquals("Padel Donnerstag", group.name)
        assertTrue(group.canRecord)
        assertEquals(listOf(group), client.savedGroups)
        assertEquals("MATCH234", client.activeGroup?.code)
        val entry = server.requestLog.first()
        assertEquals("RacketSports/1.4.0 (42)", entry.userAgent)
        assertTrue(entry.sentGroupCode)
        assertFalse(entry.path.contains("MATCH234"))
    }

    @Test
    fun metaIsSentWithoutGroupCode() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server, code = DEMO_CODE)
        client.meta()
        assertFalse(server.requestLog.first().sentGroupCode)
    }

    @Test
    fun wrongCodeIsGroupNotFound() = runTest {
        val client = makeClient(MockMatchMatesServer())
        assertError(MatchMatesError.GroupNotFound("Gruppe nicht gefunden.")) { client.connect("WRQNG234") }
        assertTrue(client.savedGroups.isEmpty())
    }

    @Test
    fun groupNotFoundRemovesOnlyThatGroup() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server)
        val first = client.connect(DEMO_CODE)
        val second = client.connect(SECOND_CODE)
        client.setMe(Player("p", "Ari", "kp-ari"), second)
        server.deleteGroup(SECOND_CODE)
        assertError(MatchMatesError.GroupNotFound("Gruppe nicht gefunden.")) { client.activeSpieltage() }
        assertEquals(listOf(first), client.savedGroups)
        assertEquals(first, client.activeGroup)
        assertNull(client.knownPlayerId(second))
    }

    @Test
    fun multipleGroups() = runTest {
        val client = makeClient(MockMatchMatesServer())
        val first = client.connect(DEMO_CODE)
        val second = client.connect(SECOND_CODE, activate = false)
        assertEquals(listOf("Padel Donnerstag", "Padel Liga Bern"), client.savedGroups.map { it.name })
        assertEquals(first, client.activeGroup)

        // Each group sees only its own Spieltage.
        assertEquals(2, client.activeSpieltage().size)
        assertEquals(listOf("Padel Arena Bern"), client.activeSpieltage(second).map { it.location })
        assertError(MatchMatesError.NotFound("Spieltag nicht gefunden.")) { client.spieltag(ACTIVE_ID, second) }

        client.activate(second)
        assertEquals(second, client.activeGroup)
        assertEquals(1, client.activeSpieltage().size)

        // Adding a saved group again does not duplicate it.
        client.connect("smash-567")
        assertEquals(2, client.savedGroups.size)

        client.remove(second)
        assertEquals(listOf(first), client.savedGroups)
        assertEquals(first, client.activeGroup)
        assertError(MatchMatesError.UnknownGroup) { client.activate(second) }

        client.removeAllGroups()
        assertNull(client.activeGroup)
        assertError(MatchMatesError.MissingGroupCode) { client.activeSpieltage() }
    }

    @Test
    fun wipeAllData() = runTest {
        val server = MockMatchMatesServer()
        val identities = InMemoryPlayerIdentityStore()
        val client = makeClient(server, identityStore = identities)
        val first = client.connect(DEMO_CODE)
        val second = client.connect(SECOND_CODE)
        client.setMe(Player("p", "Ari", "kp-ari"), first)
        // A "who am I" left behind by a group that is no longer saved.
        identities.setKnownPlayerId("kp-old", Group.idForCode("ABCD2345"))

        val file = kotlin.io.path.createTempFile("queue", ".json").toFile()
        val queue = UploadQueue(file)
        val match = client.spieltag(ACTIVE_ID, first).rounds[0].matches[0]
        queue.enqueue(ResultSubmission(match, listOf(SetScore(6, 4))), second)
        assertTrue(file.exists())

        client.wipeAllData(queue)

        assertTrue(client.savedGroups.isEmpty())
        assertNull(client.activeGroup)
        assertTrue(queue.items.value.isEmpty())
        assertFalse(file.exists())
        assertTrue(identities.entries.isEmpty())
        assertError(MatchMatesError.MissingGroupCode) { client.activeSpieltage() }
    }

    @Test
    fun whoAmIIsPerGroup() = runTest {
        val client = makeClient(MockMatchMatesServer())
        val first = client.connect(DEMO_CODE)
        val second = client.connect(SECOND_CODE)
        client.setMe(Player("p", "Ari", "kp-ari"), first)
        assertEquals("kp-ari", client.knownPlayerId(first))
        assertNull(client.knownPlayerId(second))
    }

    @Test
    fun invalidCodeShape() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server)
        assertError(MatchMatesError.InvalidGroupCode) { client.connect("123") }
        assertTrue(server.requestLog.isEmpty(), "nothing is sent")
    }

    @Test
    fun compatibility() = runTest {
        val server = MockMatchMatesServer()
        server.minAppVersion = "2.0"
        val client = makeClient(server, version = "1.9.9", code = DEMO_CODE)
        val result = client.checkCompatibility()
        assertEquals(Compatibility.UpdateRequired("2.0", result.meta), result)
        assertTrue(result.meta.supportsResults && result.meta.supportsDetails)
        assertError(MatchMatesError.UpgradeRequired("2.0", "Bitte aktualisiere die App.")) { client.group() }
    }

    @Test
    fun activeSpieltageAndSchedule() = runTest {
        val client = makeClient(MockMatchMatesServer(), code = DEMO_CODE)
        val list = client.activeSpieltage()
        assertEquals(2, list.size)
        assertTrue(list.all { it.status == SpieltagStatus.Active })
        val detail = client.spieltag(ACTIVE_ID)
        assertEquals(4, detail.rounds.size)
        val match = detail.rounds[0].matches[0]
        assertEquals(listOf("Ari", "Raphi", "Lena", "Marco"), match.players.map { it.name })
        assertTrue(match.round == 1 && match.base.isEmpty() && match.editable)
        assertEquals(listOf("Eva"), detail.rounds[0].sittingOut.map { it.name })
        assertEquals("Raphi", detail.playerByKnownId("kp-raphi")?.name)
    }

    @Test
    fun tournamentPhases() = runTest {
        val client = makeClient(MockMatchMatesServer(), code = DEMO_CODE)
        val detail = client.spieltag(MockMatchMatesServer.TOURNAMENT_SPIELTAG_ID)
        assertTrue(detail.spieltag.isTournament)
        assertEquals(listOf(1, 1, 2), detail.rounds.map { it.phase })
        assertEquals(RoundScoring.Points, detail.rounds[0].scoring)
    }

    @Test
    fun uploadIsIdempotentAndConflictsAreReported() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server, code = DEMO_CODE)
        val match = client.spieltag(ACTIVE_ID).rounds[0].matches[0]

        val submission = ResultSubmission(match, listOf(SetScore(6, 4), SetScore(0, 0)))
        val stored = client.upload(submission)
        assertFalse(stored.replayed)
        assertEquals(listOf(SetScore(6, 4)), stored.match.sets, "0:0 sets are dropped")
        assertEquals("6:4", stored.match.base)
        assertTrue(stored.match.isCompleted)
        assertEquals(listOf("Ari", "Raphi"), stored.match.team1.map { it.name })
        assertTrue(client.upload(submission).replayed)

        // A second recording against the old base conflicts.
        val stale = ResultSubmission(match, listOf(SetScore(3, 6)))
        val conflict = assertIs<MatchMatesError.Conflict>(errorOf { client.upload(stale) })
        val current = assertNotNull(conflict.current)
        assertEquals("6:4", current.base)
        assertEquals(listOf("Lena", "Marco"), current.team2.map { it.name })
        client.upload(stale.rebasedOn(current))
    }

    @Test
    fun lineupChangeAndLocked() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server, code = DEMO_CODE)
        val match = client.spieltag(ACTIVE_ID).rounds[1].matches[0]
        server.simulateLineupChange(match.id)
        val changed = assertIs<MatchMatesError.LineupChanged>(errorOf { client.upload(ResultSubmission(match, listOf(SetScore(6, 0)))) })
        assertEquals("Unknown player", changed.current?.team2?.last()?.name)

        server.setStatus(SpieltagStatus.Completed, ACTIVE_ID)
        val other = client.spieltag(ACTIVE_ID).rounds[2].matches[0]
        assertFalse(other.editable)
        assertError(MatchMatesError.Locked(LockReason.SpieltagCompleted, "Das Resultat ist gesperrt.")) {
            client.upload(ResultSubmission(other, listOf(SetScore(6, 0))))
        }
        // Details are still accepted.
        val recorder = MatchRecorder(other).pointWon(Team.One)
        val receipt = client.upload(recorder.makeDetailsSubmission())
        assertTrue(receipt.evaluated && !receipt.replayed)
        assertEquals(true, client.spieltag(ACTIVE_ID).match(other.id)?.hasDetails)
        assertTrue(server.storedDetailsJson(other.id)!!.contains("\"format_version\": 1"))
    }

    @Test
    fun preliminaryRoundClosed() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server, code = DEMO_CODE)
        val id = MockMatchMatesServer.TOURNAMENT_SPIELTAG_ID
        server.closePreliminaryRound(id)
        val match = client.spieltag(id).rounds[0].matches[0]
        assertError(MatchMatesError.Locked(LockReason.PrelimClosed, "Das Resultat ist gesperrt.")) {
            client.upload(ResultSubmission(match, listOf(SetScore(4, 4))))
        }
    }

    @Test
    fun protocolWithForeignPlayersIsRejected() = runTest {
        val client = makeClient(MockMatchMatesServer(), code = DEMO_CODE)
        val detail = client.spieltag(ACTIVE_ID)
        val recorder = MatchRecorder(detail.rounds[0].matches[0]).pointWon(Team.Two)
        val submission = recorder.makeDetailsSubmission().copy(matchId = detail.rounds[0].matches[1].id)
        assertError(MatchMatesError.ValidationFailed("protocol.players", "Spieler gehören nicht zur Partie.")) {
            client.upload(submission)
        }
    }

    @Test
    fun rateLimitCarriesRetryAfter() = runTest {
        val server = MockMatchMatesServer()
        server.rateLimitNext()
        val client = makeClient(server, code = DEMO_CODE)
        assertError(MatchMatesError.RateLimited(5)) { client.group() }
    }

    @Test
    fun offlineIsARetryableNetworkError() = runTest {
        val server = MockMatchMatesServer()
        server.isOffline = true
        val client = makeClient(server, code = DEMO_CODE)
        val error = errorOf { client.group() }
        assertIs<MatchMatesError.Network>(error)
        assertTrue(error.isRetryable)
    }

    @Test
    fun refusesUntrustedHost() = runTest {
        val server = MockMatchMatesServer()
        server.latencyMillis = 0
        val client = MatchMatesClient(
            configuration = MatchMatesConfiguration(serverUrl = "https://evil.example/api/v1", appVersion = "1.0", appBuild = "1"),
            groupStore = InMemoryGroupStore(listOf(saved(DEMO_CODE))),
            identityStore = InMemoryPlayerIdentityStore(),
            httpClient = server.httpClient,
        )
        assertError(MatchMatesError.UntrustedHost("evil.example")) { client.group() }
        assertTrue(server.requestLog.isEmpty(), "the request never left the client")
    }

    @Test
    fun localValidation() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server, code = DEMO_CODE)
        val match = client.spieltag(ACTIVE_ID).rounds[0].matches[0]
        assertError(MatchMatesError.ValidationFailed("sets", "A result has 1 to 3 sets with at least one game.")) {
            client.upload(ResultSubmission(match, listOf(SetScore(0, 0))))
        }
        assertError(MatchMatesError.ValidationFailed("sets", "Games must be between 0 and 15.")) {
            client.upload(ResultSubmission(match, listOf(SetScore(16, 0))))
        }
    }
}

class UploadQueueTest {
    @Test
    fun offlineThenFlush() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server, code = DEMO_CODE)
        val match = client.spieltag(ACTIVE_ID).rounds[0].matches[1]
        var recorder = MatchRecorder(match)
        repeat(4) { recorder = recorder.pointWon(Team.One) }

        val group = client.activeGroup!!
        val queue = UploadQueue(null)
        queue.enqueue(recorder.makeResultSubmission(), group)
        queue.enqueue(recorder.makeDetailsSubmission(), group)

        server.isOffline = true
        assertTrue(queue.flush(client).isEmpty())
        assertEquals(2, queue.items.value.size)
        assertEquals(1, queue.items.value[0].attempts)

        server.isOffline = false
        assertEquals(2, queue.flush(client).size)
        assertTrue(queue.items.value.isEmpty())
        assertEquals(listOf(SetScore(1, 0)), client.spieltag(ACTIVE_ID).match(match.id)?.sets)
    }

    @Test
    fun persistsAcrossInstances() = runTest {
        val file = kotlin.io.path.createTempFile("queue", ".json").toFile().also { it.delete() }
        try {
            val match = Match(
                id = "m", court = 1,
                team1 = listOf(Player("a", "A"), Player("b", "B")),
                team2 = listOf(Player("c", "C"), Player("d", "D")),
            )
            UploadQueue(file).enqueue(ResultSubmission(match, listOf(SetScore(1, 0))), saved(DEMO_CODE))
            val restored = UploadQueue(file).items.value
            assertEquals(1, restored.size)
            assertEquals(saved(DEMO_CODE).id, restored.first().groupId)
            assertFalse(file.readText().contains(DEMO_CODE), "the queue file holds the hashed id, never the code")
        } finally {
            file.delete()
        }
    }

    @Test
    fun newerProtocolReplacesQueuedOne() = runTest {
        val match = Match(id = "m", court = 1, team1 = listOf(Player("a", "A"), Player("b", "B")), team2 = listOf(Player("c", "C"), Player("d", "D")))
        val queue = UploadQueue(null)
        val recorder = MatchRecorder(match)
        queue.enqueue(recorder.makeDetailsSubmission(), saved(DEMO_CODE))
        val newer = recorder.pointWon(Team.One).makeDetailsSubmission()
        queue.enqueue(newer, saved(DEMO_CODE))
        assertEquals(listOf(newer.uploadId), queue.items.value.map { it.id })
    }

    @Test
    fun conflictIsReportedAndDropped() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server, code = DEMO_CODE)
        val match = client.spieltag(ACTIVE_ID).rounds[0].matches[0]
        server.simulateWebResult(match.id)
        val queue = UploadQueue(null)
        queue.enqueue(ResultSubmission(match, listOf(SetScore(6, 1))), client.activeGroup!!)
        val conflict = assertIs<UploadOutcome.Conflict>(queue.flush(client).single())
        assertEquals(client.activeGroup?.id, conflict.groupId)
        assertEquals(listOf(SetScore(6, 2)), conflict.current?.sets)
        assertEquals("6:2", conflict.current?.base)
        assertTrue(queue.items.value.isEmpty())
    }

    @Test
    fun uploadsGoToTheirOwnGroup() = runTest {
        val server = MockMatchMatesServer()
        val client = makeClient(server)
        val bern = client.connect(SECOND_CODE)
        val spieltag = client.activeSpieltage().first()
        val match = client.spieltag(spieltag.id).rounds[0].matches[0]
        val queue = UploadQueue(null)
        queue.enqueue(ResultSubmission(match, listOf(SetScore(6, 4))), bern)

        // The user switches to the other group before the network returns.
        client.connect(DEMO_CODE)
        assertIs<UploadOutcome.ResultUploaded>(queue.flush(client).single())
        assertEquals("6:4", client.spieltag(spieltag.id, bern).match(match.id)?.base)
    }

    @Test
    fun uploadsOfARemovedGroupFail() = runTest {
        val client = makeClient(MockMatchMatesServer())
        val group = client.connect(DEMO_CODE)
        val match = client.spieltag(ACTIVE_ID).rounds[0].matches[0]
        val queue = UploadQueue(null)
        queue.enqueue(ResultSubmission(match, listOf(SetScore(6, 4))), group)
        client.remove(group)
        val failed = assertIs<UploadOutcome.Failed>(queue.flush(client).single())
        assertEquals(MatchMatesError.UnknownGroup, failed.error)
        assertTrue(queue.items.value.isEmpty())
    }
}

class ToleranceTest {
    @Test
    fun unknownFieldsAndEnumValues() = runTest {
        val group = fixtureClient(
            FixedResponse("""{"code":"ABCD2345","name":"Tennis Club","sport":"tennis","result_format":"points","new_field":{"x":1}}"""),
        ).group()
        assertEquals(Sport("tennis"), group.sport)
        assertEquals(ResultFormat("points"), group.resultFormat)
        assertFalse(group.canRecord)
    }

    @Test
    fun futureSpieltagFields() = runTest {
        val list = fixtureClient(
            FixedResponse(
                """
                {"spieltage":[{"id":"00000002-0000-4000-8000-000000000001","date":"2026-12-03","start_time":null,
                "location":null,"status":"live","sport":"padel","result_format":"sets_games","num_courts":3,
                "round_count":5,"is_tournament":false,"counts_for_elo":true,"weather":"sunny"}],"cursor":"x"}
                """.trimIndent(),
            ),
        ).activeSpieltage()
        assertEquals(SpieltagStatus("live"), list.first().status)
        assertNull(list.first().location)
    }

    @Test
    fun unknownErrorCodeFallsBackToStatus() = runTest {
        val error = errorOf {
            fixtureClient(FixedResponse("""{"error":"x","code":"brand_new"}""", status = 409)).group()
        }
        assertEquals(MatchMatesError.Conflict(null, "x"), error)
        assertTrue(errorForStatus(503).isRetryable)
        assertEquals(MatchMatesError.PayloadTooLarge, errorForStatus(413))
    }

    @Test
    fun semanticVersions() {
        assertTrue(SemanticVersion("1.4") < SemanticVersion("1.4.1"))
        assertTrue(SemanticVersion("1.9") < SemanticVersion("1.10"))
        assertEquals(SemanticVersion("2.0.0"), SemanticVersion("2"))
        assertEquals(SemanticVersion("2.0.0").hashCode(), SemanticVersion("2").hashCode())
    }
}
