# MatchMatesSDK for Android

Kotlin library for integrating [MatchMates](https://matchmates.ch) into Android and Wear OS apps
(Racket Sports × MatchMates, API v1). Load a match from a running Spieltag, count it, and upload
the result and the point-by-point protocol. It is the Android counterpart of the
[iOS SDK](https://github.com/RaphiOriginal/MatchMatesSDK) and follows the same contract, fixtures
and rules.

## Modules

| Module | Purpose |
| --- | --- |
| `matchmates-sdk` | Client, models, `MatchRecorder` (padel scoring + protocol v1), `UploadQueue`, encrypted group store |
| `matchmates-mock` | In-process mock server implementing the v1 contract and its edge cases (409, 423, 426, 429, offline) |
| `matchmates-api` | Low-level client generated from the contract; used internally by `matchmates-sdk` |
| `demo` | Compose demo app (not published) |

`matchmates-api` is generated from the official contract [`openapi/openapi.yaml`](openapi/openapi.yaml)
(downloaded from <https://matchmates.ch/docs/api/v1/openapi.yaml>; the contract is still marked
draft until its review is done) with [openapi-generator](https://openapi-generator.tech)
(`kotlin`, OkHttp, kotlinx.serialization). Generated code is committed.

API v1 is live at `https://matchmates.ch/api/v1` since 20.11.2026; `MatchMatesConfiguration`
uses it by default.

Requirements: minSdk 26, Java 17 bytecode, Kotlin coroutines. Dependencies: OkHttp 4,
kotlinx.serialization, kotlinx.coroutines.

## Installation

Via [JitPack](https://jitpack.io):

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

// app/build.gradle.kts
dependencies {
    implementation("com.github.RaphiOriginal.MatchMatesSDK-Android:matchmates-sdk:0.2.0")
    debugImplementation("com.github.RaphiOriginal.MatchMatesSDK-Android:matchmates-mock:0.2.0") // optional
}
```

Releases follow semantic versioning. While the API contract is still marked draft the SDK stays
at 0.x, so a minor version may contain breaking changes; see [CHANGELOG.md](CHANGELOG.md).

## Usage

All network calls are `suspend` functions and run on `Dispatchers.IO`. Failures throw
`MatchMatesException`; its `error` is a `MatchMatesError`.

```kotlin
val client = MatchMatesClient.create(context) // User-Agent: RacketSports/<versionName> (<versionCode>)

val compatibility = client.checkCompatibility()           // GET /meta, min_client.racketsports
if (compatibility is Compatibility.UpdateRequired) { /* show update hint, do not write */ }

val group = client.connect("match-234")                   // normalised, validated, stored encrypted, made active
val spieltage = client.activeSpieltage()                  // running Spieltage, newest first
val detail = client.spieltag(spieltage[0].id)             // players, rounds → matches (player ids resolved)
val match = detail.rounds[0].matches[0]                   // check match.editable before offering recording
client.setMe(match.team1[0], group)                       // "who am I" (known_player_id), local only

var recorder = MatchRecorder(match, Scoring(deuce = DeuceRule.GoldenPoint, bestOf = 3, finalSet = FinalSet.SuperTiebreak))
recorder = recorder.pointWon(Team.One)                    // immutable: returns a new recorder; undo() likewise
// … resultSets contains finished games only; makeProtocol() includes every point.

val queue = UploadQueue(UploadQueue.defaultFile(context)) // persisted, retried, idempotent via upload_id
queue.enqueue(recorder.makeResultSubmission(), group)     // uploads go to this group, whatever is active later
queue.enqueue(recorder.makeDetailsSubmission(), group)
for (outcome in queue.flush(client)) {
    when (outcome) {
        is UploadOutcome.Conflict ->                      // 409 conflict → let the user choose
            outcome.current?.let { queue.enqueue(outcome.submission.rebasedOn(it), outcome.groupId) } // "keep mine"
        is UploadOutcome.LineupChanged -> {}              // 409 lineup_changed → point to the web
        is UploadOutcome.Locked -> {}                     // 423 spieltag_completed / prelim_closed; details still uploaded
        else -> {}
    }
}

// Optional: flush whenever a network becomes available.
queue.startAutoFlush(context, client, lifecycleScope) { outcomes -> /* show them */ }
```

Keep one `MatchMatesClient` and one `UploadQueue` per process (for example in your `Application`
or a DI singleton). `queue.items` is a `StateFlow` for the UI.

### Several groups

A device can be part of several MatchMates groups. All of them are saved; one is active and used
whenever a call does not name a group.

```kotlin
val bern = client.connect("SMASH567", activate = false)  // add without switching
client.savedGroups                                      // List<Group>, in the order they were added
client.activeGroup                                      // Group?
client.activate(bern)                                   // switch
val list = client.activeSpieltage(bern)                 // or pass a group explicitly
client.remove(bern)                                     // also forgets "who am I"; the next group becomes active
client.wipeAllData(queue)                               // logout / reset: every group, its key, "who am I" and queued upload
```

A 404 `group_not_found` removes only the group whose code was rejected. Queued uploads keep the
group they were recorded in; uploads of a removed group fail with `MatchMatesError.UnknownGroup`.

### Request log

Every request writes one line to Logcat with tag `MatchMates`:

```
GET /spieltage?status=active → 200 (84 ms)
PUT /matches/<id>/result → 409 conflict (182 ms, upload_id <uuid>, 364 B)
PUT /matches/<id>/result → 200 (95 ms, upload_id <uuid>, 364 B, replayed)
PUT /matches/<id>/details → 200 (140 ms, upload_id <uuid>, 18034 B, not evaluated)
GET /group → 429 rate_limited (40 ms, retry after 5 s)
PUT /matches/<id>/details → failed: offline (UnknownHostException) (3 ms, upload_id <uuid>, 18034 B)
```

Successful requests are logged with `Log.i`, failures with `Log.w`. A line holds only the method,
the path with Spieltag and match ids, the status, the error `code`, the duration, the `upload_id`
and the body size: never the group code, a body or a player name. Read them with
`adb logcat -s MatchMates`. For uploads it also says whether the server answered `replayed` or `not evaluated`, and for a
429 how long to wait (`retry after`).

```kotlin
val configuration = MatchMatesConfiguration.fromContext(context).copy(
    logsRequests = false,                                // turn Logcat off
    requestLogHandler = { entry ->                       // or keep entries yourself
        if (entry.isFailure) diagnostics += entry.toString()
    },
)
```

If you pass your own `OkHttpClient` with an `HttpLoggingInterceptor` (`addInterceptor`), it runs
before the SDK adds `X-Group-Code`, so it never logs the code. A *network* interceptor
(`addNetworkInterceptor`) would see it: call `redactHeader("X-Group-Code")` on it.

### Testing against the mock server

```kotlin
val mock = MockMatchMatesServer()                       // codes MockMatchMatesServer.DEMO_GROUP_CODES
val client = MatchMatesClient(
    configuration = MatchMatesConfiguration(appVersion = "1.4.0"),
    groupStore = InMemoryGroupStore(),
    identityStore = InMemoryPlayerIdentityStore(),
    httpClient = mock.httpClient,
)
mock.isOffline = true                                   // or rateLimitNext, minAppVersion, simulateWebResult, …
```

## Contract rules implemented

- Base URL `https://matchmates.ch/api/v1`. Group code only in `X-Group-Code`, never in the path; refused for hosts other than `matchmates.ch` (`MatchMatesError.UntrustedHost`). Redirects are not followed, so the code is never forwarded.
- Group codes are normalised (letters and digits only, uppercased) and checked against the alphabet `23456789ABCDEFGHJKMNPQRSTUVWXYZ`. On 404 `group_not_found` that saved group is removed.
- Errors are decided by the machine-readable `code` (`group_not_found`, `not_found`, `conflict`, `lineup_changed`, `payload_too_large`, `invalid_request`, `locked`, `client_outdated`, `rate_limited`); unknown codes fall back to the HTTP status. `Retry-After` is honoured.
- Unknown JSON fields are ignored; enum-like values (`status`, `sport`, `result_format`, `scoring`, `deuce`, `reason`, …) are open value classes that keep unknown raw values.
- Matches reference players by id; the SDK resolves them via the Spieltag's `players` (and keeps the loaded players for 409 responses).
- `upload_id` per upload (`replayed` is a success); `base` + `team1`/`team2` for conflict and lineup detection; 0:0 sets are dropped.
- Details: `format_version` next to `protocol`; format 1 with `started_at`, `scoring` (`deuce`, `tiebreak_at` or `null`, `best_of`, `final_set`: `full` / `super_tiebreak`), `players`, `points` (max. 2000). Max 256 KB. `evaluated: false` is a success.
- Only finished games are sent as result (4:3 at 30:15 → 4:3).
- "Who am I" and the upload queue refer to groups by `Group.id`, a SHA-256 hash of the code (the same id as on iOS). `Group.toString()` never prints the code.

## Privacy and Google Play

The SDK has no analytics, no advertising ID, no tracking and no third-party services. It talks
only to `matchmates.ch` over HTTPS and needs no user account.

### Data the SDK handles

| Data | Where | Why |
| --- | --- | --- |
| Group codes, group name and sport, active group | `noBackupFilesDir/ch.matchmates.sdk.groups.bin`, encrypted with AES-256-GCM; the key lives in the Android Keystore and never leaves it | Access to the group |
| "Who am I" (`known_player_id`) per group | `SharedPreferences` `ch.matchmates.sdk.identity`, keyed by a hash of the code | Highlight the user's matches; never sent |
| Unsent results and point protocols, incl. player names | `noBackupFilesDir/matchmates/upload-queue.json` | Retry uploads after offline play |
| Group code | `X-Group-Code` header to `matchmates.ch` only | Authorisation |
| Match results (sets) and the MatchMates player ids of the four players | Sent to and stored by `matchmates.ch` | Record the result for the group |
| Point protocol (start time, time and winner of every point, server) | Sent to and stored by `matchmates.ch` | Statistics for the group |
| App name, version and build | `User-Agent` and `source_version` | Compatibility check (`min_client`) |
| IP address | Seen by `matchmates.ch` with every request | Inherent to HTTP; rate limiting |
| Request log: method, path with ids, status, duration, `upload_id` | Logcat on the device | Diagnosing uploads; never sent |

MatchMates uses this data only for the statistics of the group and does not pass it on; an
anonymised evaluation across all groups is allowed.

Group codes and the queue are in `noBackupFilesDir`, so they are excluded from Auto Backup and
device-to-device transfer. The encrypted file would be useless on another device anyway, because
its key cannot leave the Keystore. If your app uses `android:fullBackupContent` or
`android:dataExtractionRules`, also exclude the `ch.matchmates.sdk.identity` shared preferences
if "who am I" should not be restored.

### Deleting data

- **On the device:** `client.remove(group)` deletes one group with its code and "who am I";
  `client.wipeAllData(queue)` deletes everything the SDK stored, including the Keystore key.
  Offer at least one of them in your app's settings. Uninstalling the app deletes it all too.
- **On matchmates.ch:** a player can have the point protocols (detail data) of their matches
  deleted, for example after leaving the group, by sending an email to MatchMates at
  [hallo@valuetalks.ch](mailto:hallo@valuetalks.ch). MatchMates then deletes it by hand. Results
  and ELO ratings stay; only the detail data is deleted.

### Permissions and R8

The SDK's manifest merges two normal (install-time) permissions into your app:
`android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` (for
`UploadQueue.startAutoFlush`). No runtime permission is needed.

Consumer ProGuard/R8 rules ship with the library (kotlinx.serialization serializers of the SDK
and the generated client). Nothing has to be added to your own rules.

### Play Console: Data safety

Declare at least what the SDK sends, plus whatever your app collects itself:

- **Data collected:** yes. **Data shared:** no (MatchMates processes it on your app's behalf for
  the feature the user asked for).
- **App activity › Other user-generated content** (results, point protocols): collected,
  required for the feature, purpose *App functionality*.
- **Personal info › User IDs** (MatchMates player ids): collected, purpose *App functionality*.
- **Encrypted in transit:** yes (HTTPS only).
- **Users can request that data be deleted:** yes — on the device in the app, and the point
  protocols by email to hallo@valuetalks.ch (see *Deleting data*).

### Privacy policy

Your Play listing needs a privacy policy URL. Cover at least:

- Which data is sent to MatchMates (results, point protocols, player ids, app version, IP address),
  for what purpose (recording matches for the group), and who operates `matchmates.ch`. Link to
  MatchMates' own privacy policy.
- That the group code is stored encrypted on the device only and sent only to `matchmates.ch`.
- That "who am I" stays on the device.
- That data is sent only after the user enters a group code, and that no health, fitness or
  location data is sent.
- How users delete data: remove a group or wipe all data in the app (on the device), and request
  deletion of the point protocols by email to hallo@valuetalks.ch. Mention that results and ELO
  ratings are kept.
- That the SDK does no tracking or analytics.

### App review

The app does nothing without a group code, so give Google Play one under *App access* (Play
Console › App content). Use a dedicated test group on `matchmates.ch` with a running Spieltag:
anyone with the code can see the group, and results the reviewer enters are stored there. The
group code is not a login: there are no accounts, so the account deletion requirement does not
apply. Make sure the version you submit is at least `min_client.racketsports` from `GET /meta`.

## Building

```bash
./gradlew :matchmates-sdk:testDebugUnitTest      # unit, mock and fixture tests (JVM)
./gradlew :matchmates-sdk:connectedDebugAndroidTest # Keystore store tests on a device or emulator
./gradlew :demo:installDebug
```

Needs JDK 17 or newer and the Android SDK (set `sdk.dir` in `local.properties`).

## Regenerating the client

```bash
scripts/generate.sh
```

## Contract fixtures

Besides the mock server, the tests run against the shared contract fixtures in
`matchmates-sdk/src/test/resources/fixtures`: the responses must decode, the requests the SDK
builds must equal `result-request.json` and `details-request.json`, and every error fixture must
map to the right `MatchMatesError`. MatchMates and the iOS SDK test against the same files, so a
field change turns a test red on every side. After the contract changes, refresh them:

```bash
scripts/fetch-fixtures.sh
```

## Demo app

`./gradlew :demo:installDebug` installs it on a phone, tablet or Wear OS emulator. It starts
against the mock server (demo codes `MATCH234` and `SMASH567`, two groups to switch between). To
use the live API, pick `matchmates.ch` under *Developer › Backend* and connect with the code of
the MatchMates test group. The Developer tab triggers another stored result (409 `conflict`),
lineup changes, completed Spieltage and closed preliminary rounds (423), minimum version (426),
rate limits (429), offline mode, and shows the request log and stored protocols.
