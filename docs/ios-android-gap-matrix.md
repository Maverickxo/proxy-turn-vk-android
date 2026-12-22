# iOS ↔ Android qWDTT gap matrix

Baseline: Android current release (`1.6.4-shadowlink.45`, versionCode 99), iOS `8778f45`.
Evidence is based on source inspection plus the Samsung smoke runs recorded in the current task.

Latest Samsung smoke (device `RFCX716P5JY`, package `net.shadowlink.client`, build 98):
the source screen displayed all three sources; selecting Personal VK, VK server and
VK WorkSpace updated the persisted "Для следующего запуска" value. WorkSpace then
connected and the home screen showed `VPN подключён / VK WorkSpace`; stopping it
returned the home screen to `Не подключено`.

| Area | iOS evidence | Android evidence | Status / gap | Required proof |
|---|---|---|---|---|
| Explicit `vkSource` in profile | `VKProfileCache`, `GuestAccess`, `ServerProfile` and invitation models carry source | `ProfilesStore`, `ConnectionProfile`, `DeviceEnrollment`, `GuestProfileClient`, exports carry `vkSource` | Implemented in current tree; compatibility tests still incomplete | Android/iOS payload fixtures and round-trip tests |
| Personal / server / WorkSpace switching | `WorkspaceSource.swift`, `ServerVK.swift`, `GuestAccess.swift` | `ShadowLinkShell`, `ProfilesStore`, `ManagedVkPolicyResolver` | Implemented and smoke-tested on Samsung; account/cookie isolation needs fixture coverage | Switch matrix with persisted profiles and cookie state |
| WorkSpace call creation and guest join | `WorkspaceSource.swift`, `pkg/proxy/creds_workspace*.go` | `WorkspaceCall.kt`, `shadow_core/pkg/proxy/creds_workspace*.go` | Guest join implemented and real Samsung connection verified; link canonicalization and rejection are unit-tested | Creation API test still needs a live API response capture |
| Server pool first fetch / up to 10 / replacement | iOS `ServerVK.swift`, `ProfileSync.swift`, `VKProfileCache.swift` | `ServerVkClient.kt`, `ServerVKSettings`, `ManagedVkPolicyResolver`, `VKRoomArchive` | Parsing, persistence, ten-room limit and single-slot replacement are unit-tested; no completed live 4→10→replace evidence on Samsung | Live server test with deterministic 4/10/blocked-room fixtures |
| TURN address exhaustion / refetch | iOS `TunnelManager`, core relay health | Android `TunnelManager`, `shadow_core` relay health | Targeted core fault-injection tests pass for exhausted override re-resolution, VK placeholder minting, path-change refill and cache reload; no Android device run proving a production refetch | Device fault injection or captured production journal |
| Guest/invitation payload | iOS `GuestAccess`, `ServerProfile` | `DeviceEnrollment`, `GuestProfileClient`, `SubscriptionImport`, `ExportProfileSheet` | `vkSource`, assigned hashes and WorkSpace link are carried; imports, enrollment, managed sync and exports now reject or omit non-canonical WorkSpace links and mixed hashes, with legacy/current fixture tests | Golden payload tests for all invitation fields and export round-trip |
| VPS server update 0.1.24→0.1.25 | iOS `ShadowUpdateService` is app-update manifest, provisioning scripts accept 0.1.24 | Android has APK updater and deploy/provision runner, but no explicit VPS update/rollback state machine or 0.1.24→0.1.25 compatibility test | **Gap** | Implement versioned server update protocol, rollback, error codes, persistence test |
| APK update / data preservation | iOS `ShadowUpdateService`, cache and validated manifest | Android `AppUpdate.kt` installs APK through `FileProvider`; no release-signing/device data preservation test in this audit | Partial | Install-over-existing-app test, signed APK verification, persisted profile hash |
| Stale VPN cleanup | iOS `PacketTunnelProvider`, `TransientPathLoss` | Android `TunnelService`, `RawTunVpnService`, `TunnelManager` | Cleanup paths exist; no forced-kill/restart and stale-state device test | Kill/restart and reconnect smoke test |
| Wi‑Fi/LTE handover / sleep-wake | iOS `TransientPathLoss`, `TunnelBackend` | Android network callbacks and tunnel reconnect code exist | Samsung smoke toggled Wi‑Fi off for 16s and back on while WorkSpace VPN was active; UI stayed `VPN подключён / VK WorkSpace` throughout and then stopped cleanly. A 10s screen-off/on cycle retained Android's active VPN notification; app UI was lock-screen gated afterward | Longer sleep/wake traffic run and packet-level cellular verification remain |
| Contract/wire compatibility | iOS invitation/profile and server payloads | Android parsers/exporters and server handlers | No checked-in golden fixtures comparing both directions | Add compatibility fixture tests |
| Release artifact | iOS signing workflow has release verification artifacts | Android `assembleRelease`/R8 succeeds and the minified APK was installed and smoke-tested on Samsung; `apksigner` reports a local Android Debug certificate because no release keystore is configured | **Release-signing gate remains open** | Approved production keystore plus final signature verification |
