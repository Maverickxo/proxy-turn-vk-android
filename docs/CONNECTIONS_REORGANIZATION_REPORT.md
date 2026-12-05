# Shadow Link Android — Connections reorganization report

## Result

The Connections tab now uses one hierarchy rooted in the profile list. Existing
stores, import/export formats, VK handlers, tunnel launch code, permission model,
and the VPS wizard remain the domain handlers. No new global tab or intermediate
profile-settings screen was added.

Baseline audit and the pre-change route map are recorded in
`docs/CONNECTIONS_AUDIT_BASELINE.md`.

## Changed files

| File | Reason |
|---|---|
| `ui/ShadowLinkShell.kt` | Grouped root list, independent selected/active markers, inline one/all diagnostics, reordered profile card, and the canonical Access source route. |
| `ui/ConnectionsInformationArchitecture.kt` | Pure display hierarchy keyed by stable profile/group/subscription IDs; no profile copying or storage. |
| `ui/profiles/SubscriptionsSheet.kt` | Shared add-subscription form, last-sync/status in the list, open-profiles action, stable selected ID, disappearance handling, and correct system Back behavior. |
| `ui/profiles/ProfilesTab.kt` | Add/import/subscription cancellation now returns to the invoking Connections root instead of exposing the legacy manager behind the modal. Existing parsers/editors are retained. |
| `profiles/ProfilesStore.kt` | Minimal identity correction for A02: a new subscription receives its own stable group ID even when another subscription has the same display name, and refresh reuses it. The DataStore schema, server contract, import/export formats, and normal unique-name behavior are unchanged; the name-collision behavior is intentionally corrected. |
| `tunnel/TunnelManager.kt` | Publishes the already-existing active profile ID as a read-only StateFlow so UI can distinguish active from selected. Start/stop/network behavior is unchanged. |
| `ConnectionsInformationArchitectureTest.kt` | Covers 1-profile simplification, same-name subscription separation, stable filtering, and independent active/selected state. |
| `docs/CONNECTIONS_AUDIT_BASELINE.md` | Required pre-change audit and baseline. |
| `docs/CONNECTIONS_REORGANIZATION_REPORT.md` | Coverage and acceptance evidence. |

## Actual navigation tree

```text
Connections root
├── profile sections (stable group/subscription IDs)
│   ├── local / ungrouped
│   ├── local groups
│   └── subscription groups
├── per-profile Check
├── Check all
├── Profile card (stable profile ID)
│   ├── Connect / switch using existing start handler
│   ├── Select for next start (does not leave card or start VPN)
│   ├── Check availability
│   ├── Access source
│   │   ├── Personal VK (existing screen/handlers)
│   │   ├── Server VK (existing screen/handlers)
│   │   ├── Profile links → existing technical editor when allowed
│   │   └── Global list status
│   ├── Name and group
│   ├── Technical parameters (advanced mode)
│   ├── Share (existing QR/link/file sheet)
│   ├── existing owner VPS routes, when authorized
│   └── Additional actions → copy / delete confirmation
├── Add (existing parser and preview pipeline)
│   ├── text / clipboard / QR / file
│   ├── shared Add subscription form
│   ├── existing VPS wizard
│   └── existing manual editor (advanced mode)
├── Subscriptions
│   ├── shared Add subscription form
│   ├── stable subscription card
│   │   ├── Open received profiles → filtered root
│   │   ├── Refresh
│   │   └── Delete confirmation
│   └── existing refresh-on-launch setting
└── Detailed diagnostic results (retained until all legacy detail is redundant)
```

Local Compose state is still used instead of introducing a new global NavHost.
Profile and subscription destinations are addressed by IDs, never list indexes.

## Coverage of the 18 supplied states

| # | New route | Handler / verification | Status |
|---|---|---|---|
| 01 | Connections root | `buildConnectionsSections`; emulator 0/1/multiple profiles | PASS |
| 02 | Root → profile ID | Existing apply/start/share/store handlers; open/back emulator scenario | PASS |
| 03 | Profile → Access source → Personal VK | Existing `ShadowPersonalVkScreen` and VK handlers unchanged | PASS |
| 04 | Profile → Access source → Server VK | Existing `ShadowServerVkScreen` and broker handlers unchanged | PASS |
| 05 | Profile → Share | Existing `ExportProfileSheet` unchanged | PASS |
| 06 | Profile → Name and group | Existing `ShadowLinkIdentityEditor` / `saveProfile` | PASS |
| 07 | Profile → Additional actions | Existing `duplicateProfile`; delete guard now uses active ID | PASS |
| 08 | Root → Add | Existing add sheet opens directly; cancel returns to root | PASS |
| 09 | Add → shared import preview | Emulator text import preview/save/cancel; parser unchanged | PASS |
| 10 | Root → Subscriptions | Stable subscription list, sync time/status, refresh setting | PASS |
| 11 | Root/card checks + retained details | Existing `ProfileDiagnostics.run`; one/all actions and results moved | PASS |
| 12 | Add → Create own VPN | Existing `DeployScreen` stages and handlers unchanged | PASS |
| 13 | Add → Manual setup | Existing advanced editor/defaults/validation unchanged | PASS |
| 14 | Profile → Technical parameters | Existing fields/validation/save handler retained | PASS |
| 15 | Profile → Additional actions → Delete | Existing confirmation and local-delete semantics retained | PASS |
| 16 | Add or Subscriptions → same `AddSubscriptionDialog` | Two entry/return contexts verified on emulator | PASS |
| 17 | Subscriptions → subscription ID | Existing data/update/delete plus Open profiles | PASS |
| 18 | Subscription → Delete | Existing `DeleteSubscriptionDialog` and store handler retained | PASS |

### Additional states found in code

| State | Route | Handler / verification | Status |
|---|---|---|---|
| Empty / one / many profiles | Connections root | Store flows + `buildConnectionsSections`; all three rendered on emulator | PASS |
| Same-name subscription sources | Root sections keyed by subscription UUID | Stable group ownership; unit test + local-HTTP emulator scenario | PASS |
| Selected, active, and connecting independently | Root/card | `SettingsStore.currentProfileId`, read-only `TunnelManager.activeProfileId`, existing running/connecting flows; unit state test | PASS (real active A/B NOT RUN under A04) |
| Diagnostic requested/running/success/error | Root/card/details | Existing `ProfileDiagnostics.states` and `run`; UI branch/code review, real VK matrix NOT RUN under A06/A07 | PASS (route coverage) |
| Server-VK diagnostic | Profile → Access source → Server VK | Existing dedicated server-hash checker; generic diagnostics retain their explicit unsupported error | PASS (route coverage) |
| Subscription loading/error/last sync | Subscriptions list/card | Existing `ProfilesStore` result/error fields; list now exposes status and retry | PASS |
| Subscription/profile removed while open | Subscription/profile ID route | `LaunchedEffect` clears destinations missing from current store flow | PASS |
| Import error/cancellation | Add → shared preview | Existing parser/toast; emulator cancellation returned without persistence | PASS |
| Guest/owner/advanced visibility | Profile card / technical / VPS actions | `ManagedVpsAccess`, `ConnectionRole`, existing advanced-mode flow; static branch audit | PASS |
| VPS access/review/installing/VK/ready and errors | Add → Create own VPN | Existing `DeployScreen` untouched; route/code coverage only, live VPS NOT RUN under A23 | PASS (route coverage) |
| Dialogs, Back, and restoration | Profile/subscription/add/import nested states | Stable IDs, `BackHandler`, `rememberSaveable`; Back + rotation emulator scenarios | PASS (process death NOT RUN under A25) |

## Acceptance checklist A01–A28

`NOT RUN` is used where the specification forbids presenting mocks as real
VK/VPS/network acceptance.

| ID | Status | Evidence / limitation |
|---|---|---|
| A01 | PASS | Emulator opened root with 0, 1, and multiple profiles; unit test covers single-section simplification. |
| A02 | PASS | Unit test uses two same-name subscriptions with distinct IDs; emulator added same-name subscriptions from two URLs and showed separate one-profile sections. |
| A03 | PASS | Emulator open/back left VPN disconnected and selection unchanged. |
| A04 | NOT RUN | Pure state test proves A-active/B-selected rendering and the UI uses the existing selection handler, but a real active-tunnel A/B scenario was not invoked. |
| A05 | NOT RUN | UI branches and existing handlers preserved; a real successful/error tunnel matrix needs valid test access and was not faked. |
| A06 | NOT RUN | One/all invoke the real `-diag` handler and do not call selection/start; real TURN results require valid test VK data. |
| A07 | NOT RUN | Existing 60-second timeout/CAPTCHA/error parsing is retained; no deliberate real CAPTCHA/rate-limit run. |
| A08 | PASS | `ManagedVpsAccess` remains the authority; Access source reports assigned next source and existing screens retain policy restrictions. |
| A09 | NOT RUN | Separate fields/count logic for 0/1/4 is preserved and 1-link state was inspected; no real 4-link generation run. |
| A10 | NOT RUN | Original personal/server create/check handlers are unchanged; real VK/server operations were not run. |
| A11 | PASS | `effectiveVkHashes` remains the source rule; Access source presents global/profile/personal/server provenance without another store. |
| A12 | NOT RUN | Text import and common preview were exercised; QR and Android file picker were not physically completed in this run. |
| A13 | PASS | Existing parser tests pass; supported schemes/parser/export code was not changed. |
| A14 | PASS | Emulator cancelled preview and returned to unchanged zero-profile root; invalid parser tests pass. |
| A15 | PASS | Both entry points render `AddSubscriptionDialog`; Back returns to the correct caller; rapid duplicate guard retained/added. |
| A16 | NOT RUN | Successful local HTTP add was exercised and error-preserving repository code is unchanged; remote refresh success/error matrix not run. |
| A17 | NOT RUN | Confirmation and group-scoped delete handler retained; destructive confirmation was not executed against a live selected/active subscription profile. |
| A18 | NOT RUN | Existing QR/show/copy/share/file component and warning unchanged; external chooser/file completion not run. |
| A19 | PASS | Existing metadata handler retained; duplicate semantics are covered by repository code review and existing behavior (independent ID, ownership removed). |
| A20 | NOT RUN | Guard now checks actual active ID and dangling routes are cleared; real active-tunnel delete matrix not run. |
| A21 | PASS | Advanced visibility and `ManagedVpsAccess` permission source unchanged; no admin capability is inferred from advanced mode. |
| A22 | PASS | Original manual and technical fields/defaults/validation/save handlers remain; debug/release compilation validates both routes. |
| A23 | NOT RUN | All `DeployScreen` stages and password/key/cancel/error handlers are untouched; no installation/check was run on a live VPS. |
| A24 | PASS | Emulator verified profile/source Back, subscription-card system Back, both subscription-form origins, and import cancellation. |
| A25 | NOT RUN | Rotation retained the profile route and route IDs/form draft use `rememberSaveable`; full OS process-death restoration was not injected. |
| A26 | PASS | Home and Settings smoke-opened; diff has no MainActivity, home, settings, Dock, or VPS-screen changes. |
| A27 | PASS | New UI shows counts/status only; no passwords, URLs in root lists, hashes, cookies, or tokens were added to logs. Existing full subscription URL remains only in its warned detail card. |
| A28 | PASS | Final unit tests, debug/release APK builds, and `lintDebug` completed successfully. |

## Commands and results

Baseline:

```text
./gradlew testDebugUnitTest assembleDebug
BUILD SUCCESSFUL in 52s
```

Final:

```text
./gradlew testDebugUnitTest assembleDebug assembleRelease lintDebug
BUILD SUCCESSFUL in 1m 25s
```

The final unit run contains 54 tests with 0 failures and 0 errors, including 4
new pure hierarchy/state tests.

Emulator scenarios used `adb` UI dumps and taps on Android 35, including:

- 0/1/multiple root states;
- same-name subscriptions with distinct stable groups;
- profile open/select/back without tunnel start;
- Access source and nested Back;
- subscription list/card/add form/open-profiles;
- Add → subscription cancellation back to root;
- import preview cancel/save;
- portrait/landscape route retention;
- Home/Settings/Dock smoke navigation.

No connected Android instrumentation sources exist in `app/src/androidTest`, so
`connectedDebugAndroidTest` has no project UI suite to execute.

## Preserved behavior and explicit exceptions

- Main screen, Settings, Signal Dock, VPS tab/wizard UI, tunnel protocols,
  server API, VK authorization, import/export formats, network timeouts, and
  retry policy were not changed.
- `TunnelManager` only exposes its existing active profile value as a read-only
  flow. This is the minimal cross-layer read needed to avoid false active labels;
  no start/stop transition changed.
- Subscription group allocation now uses a unique stable group ID per new
  subscription. This is the one implementation exception outside presentation
  code: it repairs identity for A02 without changing DataStore keys, API,
  formats, or the intended rule that a subscription owns its profiles. Refresh
  now targets that stable group instead of resolving ownership by display name.
  Legacy subscriptions already sharing one group cannot be losslessly separated
  without migration metadata and are not rewritten silently.
- The project has no UI localization catalogue beyond Android shortcut labels;
  existing Compose screens use inline Russian strings. New labels follow that
  established convention rather than introducing a partial localization layer.
- Generic diagnostics still cannot obtain device-bound Server VK credentials.
  Individual Server VK checks route to the existing dedicated screen. The
  retained detailed check-all route preserves the baseline explicit error for
  that case rather than claiming success.
- Real VK, CAPTCHA, active-tunnel, external share/file, and VPS installation
  acceptance was not fabricated; corresponding rows remain `NOT RUN`.
