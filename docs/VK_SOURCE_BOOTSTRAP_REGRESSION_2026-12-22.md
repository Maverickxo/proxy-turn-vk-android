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
- SHA-256: `f5db3673119681ddf20055756c748b9459ca1e2ca47fc8e4a918e99aa200b71d`.

Ограничение: нет отдельного живого admin-профиля с назначенным VK Server и намеренно отключенным VPS, поэтому device-side server-bootstrap через реальный отказ endpoint не запускался; его fallback и source-aware gate покрыты кодом и unit-тестами.

Дополнительно исправлен фоновый managed sync: административный ответ `server`/`catalog` обновляет assignment и серверные данные, но не заменяет явный локальный Personal VK или WorkSpace выбор. Это покрыто тестами `GuestProfileClientTest`.
