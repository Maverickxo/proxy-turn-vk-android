# VK source-aware pre-connect regression — 2026-12-22

Исправлен сценарий, при котором проверка старого или недоступного managed endpoint блокировала подключение при явном выборе Personal VK.

Изменения:

- `Personal VK` и `VK WorkSpace` не вызывают `ManagedVkPolicyResolver.refresh` и `ProfileSyncCoordinator.beforeConnect` как обязательный pre-connect этап. Они проверяют только собственные VK-хеши или валидную WorkSpace-ссылку.
- `VK Server` и `VK Catalog` сохраняют managed health/config checks, но ранее назначенный валидный VK payload теперь считается bootstrap. При временно недоступном VPS подключение может поднять VK-транспорт и продолжить server stage после bootstrap.
- `ConnectionProfileValidation` больше не требует endpoint для уже сохранённого валидного Server VK payload.
- `TunnelService` передаёт server config только при валидном managed endpoint; при отсутствии endpoint хеши всё равно используются как VK bootstrap.

Regression-тесты:

- Personal VK с недоступным `old-vps.invalid` проходит pre-connect validation и имеет usable VK bootstrap.
- Server VK с назначенными хешами проходит validation без обязательного server health probe и разрешает bootstrap fallback.
- Profile sync fallback разрешён только для Server/Catalog с usable payload.
- Personal/WorkSpace не считаются managed server sources; Server/Catalog считаются.

Проверки:

- `./gradlew :app:testDebugUnitTest` — PASS.
- `./gradlew :app:assembleRelease` — PASS.
- `adb install -r app/build/outputs/apk/release/app-arm64-v8a-release.apk` — PASS.
- `tools/verify_android_release.sh` — PASS на Samsung `RFCX716P5JY`.
- APK: `1.6.4-shadowlink.46`, versionCode `100`.
- SHA-256: `8211d80596047213595f7b4f0b82853cc6f7ca1d784a36eebd36d809401a0df3`.

На финальном APK Samsung smoke подтвердил это в UI: при назначенном Personal VK экран VK сервера показывает ограничение администратора, а кнопка операции server pool отключена.

Read-only broker smoke against the same VPS and Samsung device payload returned `config: ok,
vkSource=personal, roomPoolLimit=4` and `status: ok, 4 hashes`. This confirms the production
policy state is Personal VK; no `create`/`replace` mutation was sent to production.

The final APK also connected on Samsung with the explicit Personal VK choice and displayed
`VPN подключён / Личный VK`; the session was disconnected cleanly and WorkSpace was restored
afterwards.

Ограничение: нет отдельного живого admin-профиля с назначенным VK Server и намеренно отключенным VPS, поэтому device-side server-bootstrap через реальный отказ endpoint не запускался; его fallback и source-aware gate покрыты кодом и unit-тестами.

Дополнительно закрыта UI-политика server source: экран VK сервера больше не отправляет create/replace/turn операции, если сервер не назначен администратором. Это покрыто `ServerVkUiPolicyTest`; назначенный server остаётся доступен даже при временном выборе Personal VK или WorkSpace.

Дополнительно исправлен фоновый managed sync: административный ответ `server`/`catalog` обновляет assignment и серверные данные, но не заменяет явный локальный Personal VK или WorkSpace выбор. Это покрыто тестами `GuestProfileClientTest`.
