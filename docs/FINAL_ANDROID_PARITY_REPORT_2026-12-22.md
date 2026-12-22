# Android qWDTT parity audit — 2026-12-22

Baseline: current Android branch `codex/vk-session-renewal-668`, Android `1.6.4-shadowlink.46` (versionCode 100), iOS reference `8778f45`.

## Implemented and verified

- Explicit `vkSource` is carried through profiles, payloads, invitations, guest enrollment, exports, and the UI. Legacy, server-source, and WorkSpace payload fixtures pass.
- Personal VK, VK server, and VK WorkSpace are separate stores. Personal VK and WorkSpace are always user-selectable; VK Server is selectable only when assigned by the administrator. WorkSpace does not consume room hashes.
- Server VK bootstrap requires four rooms, merges partial catalog replies up to ten, persists the pool, replaces failed rooms, keeps legacy brokers capped at four, and preserves a verified pool when broker capability downgrades. Kotlin and Go tests cover these paths.
- TURN exhaustion/refetch, path-change refill, cache reload, and stale override recovery are covered by targeted core tests.
- WorkSpace call creation from the Android UI was run on Samsung. The app returned a new canonical `https://calls.myteam.mail.ru/join/<code>` link, saved it, and connected using the new link. Guest join and hangup were also verified in the live API flow.
- VPS updater code pins the 0.1.24 receipt, stages 0.1.25, verifies SHA-256, journals `prepared/replaced/complete/rolled_back`, preserves state, and has rollback/error-code tests. Embedded bundle/source/binary checksums pass. Live `arrakisnl.duckdns.org` evidence shows the 0.1.24 → 0.1.25 update completed with `user_state_retained=true`; 14 users, 16 devices and 16 bindings remained present and `wdtt.service` is active.
- `adb install -r` over the existing Samsung installation preserved `firstInstallTime` and the saved profile. The verifier now pulls the installed `base.apk` and compares its SHA-256 with the built artifact.
- Force-stopping the app during an active WorkSpace tunnel removed the foreground VPN notification; relaunch returned to `Не подключено` without a stale VPN session.
- Samsung LTE-only smoke used validated `rmnet_data0`; the VPN reported LTE as its underlying network, ICMP to `1.1.1.1` and `calls.myteam.mail.ru` had 0% packet loss, Wi-Fi restoration kept the tunnel alive, and disconnect was clean.


- Server source UI operations are policy-gated: create/replace/turn requests are blocked for unassigned server sources while Personal VK and WorkSpace remain available; `ServerVkUiPolicyTest` covers assigned and local override cases.
- Source-aware pre-connect regression is covered: Personal VK and WorkSpace do not require managed endpoint health; Server/Catalog can use a valid assigned VK payload as bootstrap when the managed endpoint is temporarily unavailable. See `docs/VK_SOURCE_BOOTSTRAP_REGRESSION_2026-12-22.md`.

## Checks

- `./gradlew :app:testDebugUnitTest` — PASS (139 tests).
- `go test ./...` in `shadow_core` — PASS.
- `go test ./...` in `go_client` — PASS.
- `go test ./...` in root module — PASS (Linux-only RAW TUN path has an explicit non-Linux stub for host-side tests).
- `./gradlew :app:assembleRelease` — PASS.
- `tools/verify_android_release.sh` — PASS, including installed APK checksum.
- APK v2 signature verification — PASS.
- Samsung package/version: `net.shadowlink.client`, `1.6.4-shadowlink.46`, build 100 — PASS.

## Final artifact

- APK: [app-arm64-v8a-release.apk](../app/build/outputs/apk/release/app-arm64-v8a-release.apk)
- SHA-256: `bf55edd8492e4c0dcd07699563d5cd02099bf0b2ce025373494dd088e170f034`
- `apksigner verify --verbose`: v2 `true`; signer `Android Debug`, certificate SHA-256 `6c86d08ad68205fd10f1412ad5bf0f2a93879fd6fe12ebe4244560ff1677db41`.
- Device: Samsung SM-S928B, serial `RFCX716P5JY`.

## Objective limits

- The APK is signed with the local development certificate because no approved production keystore is present. Production-signing acceptance cannot be claimed.
- The live VPS update is confirmed from `/var/lib/qwdtt-provision/{release,update-journal,upgrade-result}.json` and a read-only before/after SQLite comparison. A second clean 0.1.24 fixture was not created because the production VPS was already updated and must not be rolled back just to repeat the migration.
- The Samsung profile was switched WorkSpace → Personal VK → WorkSpace. A read-only broker smoke for the same device returned `config vkSource=personal` and `status` with four retained hashes, confirming why live VK Server selection is unavailable on this profile. The server-assigned branch remains covered by policy/unit tests and UI gating; no production `create`/`replace` mutation was sent.

These are evidence limits, not hidden failures in the implemented code paths.

## UI density regression

The app-wide pass reduced the shared typography scale, menu row text, card spacing and action heights. Samsung smoke covered Home, Connections, Settings and profile detail after an in-place APK update; the resulting screenshots show compact headings, menu rows and buttons while retaining usable touch surfaces. The artifact SHA below is for this density pass.
