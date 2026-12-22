# Graphite Ice — отчёт по редизайну Android

Реализован единый визуальный слой Graphite Ice в существующем Jetpack Compose клиенте. Сетевой движок, VPN/TURN/VK-протоколы, авторизация, хранилища, роли и versionCode/versionName не менялись.

Изменения сосредоточены в общих токенах и компонентах: добавлен `GraphiteIce.kt`, тёмная палитра приведена к утверждённым токенам, карточки получили единые радиусы и контуры, primary-кнопки используют холодный градиент, вложенные страницы получили высокий top bar, а Signal Dock переключает узел за 240 ms. Существующий Dark Matter/One World рендерер сохранён.

Реальная проверка на Samsung SM-S928B (`RFCX716P5JY`) после установки текущего APK:

Внешняя Graphite Ice QA-проверка архива спецификации также прошла: `verify.py` подтвердил 14 PNG/SVG пар, 20 иконок и 9 contrast checks (`OK`).

- главный экран — статус, визуализация, кнопка подключения и Signal Dock;
- «Подключения» — заголовок, карточка профиля, инструменты и проверка всех;
- «Настройки» — группы, иконки, разделители и длинный список;
- функциональные источники и WorkSpace не изменились.

Скриншоты после редизайна: [home](graphite-ice/screens/after-home.png), [connections](graphite-ice/screens/after-connections.png), [settings](graphite-ice/screens/after-settings.png).

Проверки:

- `./gradlew :app:testDebugUnitTest` — PASS.
- `./gradlew :app:assembleRelease` — PASS.
- APK установлен через `adb install -r` на Samsung без удаления данных.
- `tools/verify_android_release.sh` — выполнить после финальной сборки; production keystore отсутствует, используется локальная development-подпись.
- Матрица покрытия: [GRAPHITE_ICE_COVERAGE.csv](GRAPHITE_ICE_COVERAGE.csv).

Оставшиеся ограничения: редкие административные окна, WebView/CAPTCHA, системные разрешения и уведомления не имеют отдельного визуального device smoke в этой итерации; они отмечены `BLOCKED` в матрице. Архив макетов использован как спецификация, а Preview.html не встраивался в APK.

Финальный артефакт: `app/build/outputs/apk/release/app-arm64-v8a-release.apk`, SHA-256 `f68e6663ccb4925beec6c463ca540f11922de5dbbf792f4f746b7384d8b2ff93`.
