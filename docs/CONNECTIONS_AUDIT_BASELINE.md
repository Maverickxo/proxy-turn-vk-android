# Connections information architecture audit (baseline)

Baseline: `master` at `198f8ad` (`Release Shadow Link Android client 1.6.4-shadowlink.31`).

Commands run before implementation:

```text
./gradlew testDebugUnitTest assembleDebug
BUILD SUCCESSFUL in 52s
```

## Runtime model and handlers

| Concern | Source of truth / handler | Baseline behavior |
|---|---|---|
| Profiles and local groups | `ProfilesStore.profiles`, `ProfilesStore.groups` | DataStore records addressed by stable UUIDs; `groupId` links a profile to a local group. |
| Subscriptions | `ProfilesStore.subscriptions` | A subscription owns a `groupId`; refresh replaces profiles in that group and preserves the previous personal/server VK state where possible. |
| Selected profile | `SettingsStore.currentProfileId` / `ProfilesStore.applyProfile` | Selection writes the profile settings for the next start. It does not start or stop the tunnel. |
| Active profile | private `TunnelManager.activeProfileId` | Captured when a start begins and retained independently from later selection changes. Baseline UI did not expose it, so it could label a newly selected profile as active while another profile was still running. |
| VPN session | `TunnelManager.running`, `isConnecting`, `isReconnecting`, `lastFatalError` | Started through `TunnelControl.startFromSavedSettings`; the profile card has no independent stop algorithm. |
| Profile availability | `ProfileDiagnostics.run` | Launches `libclient.so -diag`, performs the configured VK TURN acquisition and handshake, parses diagnostic events, times out after 60 seconds, and does not select or start the profile. Server-VK profiles route users to the server-VK hash check. |
| Access source | `ConnectionProfile.vkHashSource`, `effectiveVkHashes`, `ManagedVkPolicyResolver` | `PERSONAL`, `SERVER`, `PROVIDED`, or legacy `UNSPECIFIED`; authorization mode is independent. Personal hashes and device-bound server hashes are stored separately. |
| Permissions | `ManagedVpsAccess` / `ConnectionRole` | Only saved managed-server IDs grant owner UI. Guests cannot share. Advanced mode does not grant owner rights. |
| Import | `ProfilesTab.prepareImport`, `parseMultipleConfigs`, preview sheets | Clipboard/text, QR, file, deep link, JSON/Base64 and legacy schemes converge on the same parser and preview. |
| Duplicate/delete | `ProfilesStore.duplicateProfile`, `deleteProfile` | Copy becomes independent and loses subscription/server-broker ownership. Deleting the selected profile clears selection. Active selected deletion is blocked in UI while VPN is running. |
| Subscription add/update/delete | `ProfilesStore.addSubscription`, `refreshSubscription`, `deleteSubscription` | Add and refresh use `SubscriptionImport`; refresh failure keeps profiles and stores an error. Delete removes the subscription group and its profiles. |
| VPS wizard | `DeployScreen` | Stages `ACCESS`, `REVIEW`, `INSTALLING`, `VK`, `READY`; VPS check and install are separate explicit actions. |

## Baseline route map and target route

The app uses local Compose state instead of a `NavHost` for this tab.

| Baseline route/state | Actions and visibility | Domain handler | Target route |
|---|---|---|---|
| `ShadowLinkConnections` root | Open profile, Add, Subscriptions, latency comparison | stable profile ID / local booleans | Root list grouped by actual group/subscription IDs, with per-profile and check-all diagnostics |
| `inspectingProfileId` | Select/start, Personal VK, Server VK, share, metadata, technical (advanced), copy, delete | existing stores and tunnel handlers | Profile card reordered by meaning; single Access source entry; diagnostics on card |
| `configureVk` | login/create/check/replace personal links | existing VK WebView/generator/check helpers | Profile → Access source → Personal VK |
| `configureServerVk` | endpoint, create/replace/check device hashes | existing `ServerVKClient` handlers | Profile → Access source → Server VK |
| `shareProfile` | QR/link/file export | `ExportProfileSheet` | Profile → Share (unchanged component) |
| `editIdentity` | local name and group | `ProfilesStore.saveProfile` | Profile → Name and group |
| `editTechnical` | advanced fields | `ProfilesStore.saveProfile` | Profile → Technical parameters (same validation/fields) |
| `showLatency` | one/all real diagnostics and results | `ProfileDiagnostics.run` | Actions/results embedded in root and card; detail route retained for parity |
| `connectionsManager + requestCreateProfile` | import, subscription, VPS, manual editor | existing `ProfilesTab` handlers | Add (no visible intermediate manager) |
| import preview states | confirm/cancel single or multiple import | existing parser/store handlers | Add → shared preview (unchanged) |
| `showSubscriptions` | inline add, list, selected subscription, refresh/delete | `ProfilesStore` subscription handlers | Subscriptions list; shared add form; card with Open profiles |
| `showNewVpsWizard` | all real setup stages | `DeployScreen` | Add → Create own VPN (unchanged) |

## Baseline gaps that require care

- The selected profile and active profile are independent in the engine, but only the selected ID was observable by the Connections UI.
- Subscription identity is a stable subscription UUID, but profiles currently carry only `groupId`. The UI can group by subscription/group IDs; two independently added subscriptions with the same name can still collide in the existing repository because import resolves a group by name. Fixing that would change repository/storage semantics and is outside this IA-only change.
- The old comparison screen disables diagnostics while VPN is running. The reorganized UI preserves that rule even though the diagnostic process is separate.
- Server-VK availability uses its dedicated existing check and is not reported as a successful generic profile diagnostic.
- Existing strings are mostly inline Compose text. New route labels follow the same established project convention; no theme or design-system changes are planned.
