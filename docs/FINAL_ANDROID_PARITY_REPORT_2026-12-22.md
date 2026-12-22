# Android qWDTT parity audit — 2026-12-22

Baseline: current Android branch `codex/vk-session-renewal-668`, Android `1.6.4-shadowlink.46` (versionCode 100), iOS reference `8778f45`.

## Implemented and verified

- Explicit `vkSource` is carried through profiles, payloads, invitations, guest enrollment, exports, and the UI. Legacy, server-source, and WorkSpace payload fixtures pass.
- Personal VK, VK server, and VK WorkSpace are separate stores. WorkSpace does not consume room hashes; managed policy correctly prevents a profile assigned to WorkSpace from silently selecting VK server.
- Server VK bootstrap requires four rooms, merges partial catalog replies up to ten, persists the pool, replaces failed rooms, keeps legacy brokers capped at four, and preserves a verified pool when broker capability downgrades. Kotlin and Go tests cover these paths.
- TURN exhaustion/refetch, path-change refill, cache reload, and stale override recovery are covered by targeted core tests.
- WorkSpace call creation from the Android UI was run on Samsung. The app returned a new canonical `https://calls.myteam.mail.ru/join/<code>` link, saved it, and connected using the new link. Guest join and hangup were also verified in the live API flow.
- VPS updater code pins the 0.1.24 receipt, stages 0.1.25, verifies SHA-256, journals `prepared/replaced/complete/rolled_back`, preserves state, and has rollback/error-code tests. Embedded bundle/source/binary checksums pass.
- `adb install -r` over the existing Samsung installation preserved `firstInstallTime` and the saved profile. The verifier now pulls the installed `base.apk` and compares its SHA-256 with the built artifact.
- Force-stopping the app during an active WorkSpace tunnel removed the foreground VPN notification; relaunch returned to `Не подключено` without a stale VPN session.
- Samsung LTE-only smoke used validated `rmnet_data0`; the VPN reported LTE as its underlying network, ICMP to `1.1.1.1` and `calls.myteam.mail.ru` had 0% packet loss, Wi-Fi restoration kept the tunnel alive, and disconnect was clean.

## Checks

- `./gradlew :app:testDebugUnitTest` — PASS.
- `go test ./...` in `shadow_core` — PASS.
- `go test ./...` in `go_client` — PASS.
- `./gradlew :app:assembleRelease` — PASS.
- `tools/verify_android_release.sh` — PASS, including installed APK checksum.
- APK v2 signature verification — PASS.
- Samsung package/version: `net.shadowlink.client`, `1.6.4-shadowlink.46`, build 100 — PASS.

## Final artifact

- APK: [app-arm64-v8a-release.apk](../app/build/outputs/apk/release/app-arm64-v8a-release.apk)
- SHA-256: `864d57c66b67729b5673c08bfb1bbae2da760411e9b37a3eac8db87e366781dc`
- Device: Samsung SM-S928B, serial `RFCX716P5JY`.

## Objective limits

- The APK is signed with the local development certificate because no approved production keystore is present. Production-signing acceptance cannot be claimed.
- No live 0.1.24 VPS credentials/host were available in the workspace, so the updater was verified by its embedded-contract and rollback tests, not against a production VPS.
- A Samsung profile assigned by administrator policy cannot freely switch to all three sources. The UI correctly displays all sources and the effective WorkSpace assignment; an unmanaged profile with permission to switch all sources was not available for live testing.

These are evidence limits, not hidden failures in the implemented code paths.
