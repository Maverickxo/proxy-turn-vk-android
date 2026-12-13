# Shadow Link Android · foreground VPN notification

## Аудит до правок

Foreground-уведомление собиралось в `TunnelService.createNotification()`. Сервис обновляет один и тот же ID `1` через `startForeground()`; канал `wdtt_tunnel_v5`, запуск/остановка сервиса, разрешение уведомлений и политика экрана блокировки сохранены.

До правки сервис передавал `RemoteViews` из `notification_vpn_card.xml` одновременно в `setCustomContentView()` и `setCustomBigContentView()`, а затем применял `DecoratedCustomViewStyle`. XML имел собственный drawable-фон с `stroke`, фиксированные внутренние отступы и несколько вертикальных строк. Именно эта кастомная карточка, а не Android-стандартный шаблон, была причиной вертикальной обрезки имени на Samsung SystemUI.

## Реализация

- Удалён live-путь `RemoteViews` из builder: используется стандартный `NotificationCompat.Builder`.
- `setContentTitle()` получает заголовок состояния, `setContentText()` — очищенное имя активного профиля.
- Раскрытый текст формируется через `NotificationCompat.BigTextStyle`: имя профиля и локализованная строка RX/TX только при наличии байтов текущей сессии.
- Для подключённого и восстанавливаемого состояния используется системный chronometer (`setWhen`, `setShowWhen(true)`, `setUsesChronometer(true)`). В остальных состояниях время, старые счётчики и лишние действия не передаются.
- Начало сеанса сохраняется при транспортном/VPN-восстановлении. При доступном uptime движка он используется для восстановления wall-clock метки.
- Действия foreground-уведомления получили токен сессии. Повторный клик остаётся идемпотентным, а запоздалый `PendingIntent` старой сессии не может остановить новый туннель.

## Изменённые файлы

- `app/src/main/java/com/wdtt/client/tunnel/TunnelService.kt`
- `app/src/main/java/com/wdtt/client/tunnel/TunnelManager.kt`
- `app/src/main/java/com/wdtt/client/MainActivity.kt`
- `app/src/main/java/com/wdtt/client/VpnNotificationContent.kt`
- `app/src/main/res/values/strings.xml`
- `app/src/test/java/com/wdtt/client/VpnNotificationContentTest.kt`

Старые XML/drawable-файлы кастомной карточки оставлены в исходниках для обратной совместимости настроек, но `TunnelService` больше не ссылается на них; в release они удаляются shrink-resources как неиспользуемые.

## Проверки

- `./gradlew test` — успешно, 101 unit-тест.
- `./gradlew assembleRelease` — успешно.
- `git diff --check` — без ошибок.
- Release APK: `app/build/outputs/apk/release/app-universal-release.apk`.
- SHA-256 universal APK: `7c5d5689053be1eeee70863cf9cfcfbd484f2270e81d4d2c457368e7687b7872`.

Физическая проверка Samsung/Android 12+ и второй оболочки в этом запуске не выполнена: `adb devices` не обнаружил подключённых устройств или эмуляторов. Поэтому скриншоты закрытого/открытого уведомления, шрифт увеличенного размера, светлая тема и переходы на реальном Samsung нужно пройти на устройстве после установки APK.
