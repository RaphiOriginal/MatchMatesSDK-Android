package ch.matchmates.sdk

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import ch.matchmates.mock.MockMatchMatesServer
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The stores on a real device: Android Keystore, `noBackupFilesDir`, `SharedPreferences`. */
@RunWith(AndroidJUnit4::class)
class DeviceStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "ch.matchmates.sdk.groups.test"
    private val file get() = File(context.noBackupFilesDir, "$name.bin")

    private fun group(code: String, name: String) = Group(code, name, Sport.Padel, ResultFormat.SetsGames)

    @Before
    @After
    fun clean() {
        KeystoreGroupStore(context, name).deleteAll()
        SharedPreferencesPlayerIdentityStore(context, "$name.identity").removeAll()
    }

    @Test
    fun groupsSurviveANewInstanceAndAreEncrypted() {
        val store = KeystoreGroupStore(context, name)
        store.save(group("MATCH234", "Padel Donnerstag"))
        store.save(group("SMASH567", "Padel Liga Bern"))
        store.setActiveGroupId(Group.idForCode("SMASH567"))
        store.save(group("MATCH234", "Renamed")) // update keeps the order

        val reopened = KeystoreGroupStore(context, name)
        assertEquals(listOf("Renamed", "Padel Liga Bern"), reopened.groups().map { it.name })
        assertEquals(Group.idForCode("SMASH567"), reopened.activeGroupId())

        val raw = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(raw.contains("MATCH234") || raw.contains("Padel"), "the file is encrypted")
        assertTrue(file.path.startsWith(context.noBackupFilesDir.path), "never backed up")
    }

    @Test
    fun deleteAllRemovesFileAndKey() {
        val store = KeystoreGroupStore(context, name)
        store.save(group("MATCH234", "Padel Donnerstag"))
        store.deleteAll()
        assertFalse(file.exists())
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse(keyStore.containsAlias("$name.key"))
        assertTrue(store.groups().isEmpty())
    }

    @Test
    fun unreadableFileCountsAsEmptyAndIsReplaced() {
        val store = KeystoreGroupStore(context, name)
        store.save(group("MATCH234", "Padel Donnerstag"))
        // As after a restore on another device: the key is gone.
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("$name.key")
        assertTrue(store.groups().isEmpty())
        store.save(group("SMASH567", "Padel Liga Bern"))
        assertEquals(listOf("Padel Liga Bern"), store.groups().map { it.name })
    }

    @Test
    fun clientWithDeviceStores() = runTest {
        val server = MockMatchMatesServer().apply { latencyMillis = 0 }
        val identities = SharedPreferencesPlayerIdentityStore(context, "$name.identity")
        val client = MatchMatesClient(
            // A library's test APK has no version name, so fromContext would report 0.0.0 (→ 426).
            MatchMatesConfiguration.fromContext(context).copy(appVersion = "1.4.0"),
            KeystoreGroupStore(context, name),
            identities,
            server.httpClient,
        )
        val group = client.connect("match-234")
        client.setMe(Player("p", "Ari", "kp-ari"), group)
        assertEquals("kp-ari", client.knownPlayerId(group))
        val prefs = context.getSharedPreferences("$name.identity", Context.MODE_PRIVATE).all
        assertTrue(prefs.keys.none { it.contains("MATCH234") })

        val queueFile = File(context.cacheDir, "queue-test.json")
        val queue = UploadQueue(queueFile)
        val match = client.spieltag(MockMatchMatesServer.ACTIVE_SPIELTAG_ID).rounds[0].matches[0]
        queue.enqueue(ResultSubmission(match, listOf(SetScore(6, 4))), group)

        client.wipeAllData(queue)
        assertTrue(client.savedGroups.isEmpty())
        assertNull(client.knownPlayerId(group))
        assertFalse(queueFile.exists())
    }
}
