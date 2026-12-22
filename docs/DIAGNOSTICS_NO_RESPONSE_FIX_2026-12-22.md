# Исправление «Проверка завершилась без ответа»

## Причина

Карточка подключений проверяла `finishedAtMs != null`, хотя поле имеет тип `Long` и никогда не бывает `null`. Из-за этого пустое/прерванное состояние показывало вводящее в заблуждение сообщение. Дополнительно native-процесс мог завершиться до строки `DIAG|verdict`, а Android терял exit-код и последний вывод процесса.

## Изменения

- Условие UI заменено на проверку `finishedAtMs > 0`.
- `ProfileDiagnostics` сохраняет exit-код и последнюю диагностическую строку native-процесса.
- Добавлены verdict-коды `native_no_output` и `native_timeout` с понятным текстом и facts.
- Для `VK WorkSpace` проверяется только canonical call link. Native hash/TURN/server health probe для WorkSpace не запускается.

## Проверки

- `./gradlew :app:testDebugUnitTest` — PASS.
- `./gradlew :app:assembleRelease` — PASS.
- Samsung `RFCX716P5JY` (`SM-S928B`) после установки APK: `Ссылка VK WorkSpace валидна` отображается за 2 секунды.
- `./tools/verify_android_release.sh` — PASS; APK `1.6.4-shadowlink.47` / `versionCode=101`, SHA-256 `adbb27772522fc282a3a8c5c84eec324410e5d7849681d00c307a698fe6d7d7b`.
