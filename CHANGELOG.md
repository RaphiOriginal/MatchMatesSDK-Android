# Changelog

All notable changes to this project are documented here. The project follows
[semantic versioning](https://semver.org); while the API contract is still marked draft it stays
at 0.x, so a minor version may contain breaking changes.

## 0.1.0 – 2026-12-08

First release, feature-equal with the iOS SDK 0.1.0.

- `MatchMatesClient` for API v1: compatibility check, groups, running Spieltage, Spieltag
  details, result and point protocol uploads, with all contract error codes mapped to
  `MatchMatesError`.
- Several groups per device in an AES-GCM encrypted file whose key is kept in the Android
  Keystore; `remove`, `removeAllGroups` and `wipeAllData`.
- Group code sent only to `matchmates.ch`, redirects not followed.
- "Who am I" per group, stored locally.
- `MatchRecorder`: padel scoring (golden point, star point, advantage, tie-break, super
  tie-break) and point protocol format 1.
- `UploadQueue`: persisted, idempotent uploads per group, conflict / lineup / locked outcomes,
  optional auto-flush on network.
- `matchmates-mock`: in-process mock server with the contract's edge cases.
- Tests against the shared contract fixtures.
