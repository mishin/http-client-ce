# HTTP Client CE — Полнофункциональный API-клиент для IntelliJ IDEA Community Edition

Плагин добавляет в **IntelliJ IDEA Community Edition (2024.3 – 2025.1+)** полноценную поддержку `.http` и `.rest` файлов без необходимости покупать Ultimate-лицензию.

## Основные возможности

* **Протоколы**: HTTP/1.1, HTTP/2, **GraphQL** (с Introspection и автодополнением полей), **gRPC** (с Server Reflection API `v1`/`v1alpha` и генерацией JSON-шаблонов сообщений), **WebSocket** (серийная отправка фреймов через `===` с задержками `=== wait 500ms` + интерактивная панель `Send Frame` в окне ответа).
* **Окружения, переменные и Cookie Jar**:
  * Поддержка `http-client.env.json`, `http-client.private.env.json`, `.env`, `.env.local`, переменных файла `@var = ...` и динамических макросов (`{{$uuid}}`, `{{$timestamp}}`, `{{$isoTimestamp}}`, `{{$randomInt}}`, `{{$auth.token(...)}}`).
  * Навигация по `Ctrl+Click` / `Ctrl+B` от `{{var}}` к месту объявления переменной.
  * Автоматический **Cookie Jar** (RFC 6265: сохранение `Set-Cookie` и подстановка `Cookie` с учётом `Domain`, `Path`, `Expires`, `Secure`).
* **JavaScript-скрипты (`< {% ... %}` и `> {% ... %}`)**:
  * Встроенный движок Mozilla Rhino с объектами `client`, `request`, `response` и модулем **`crypto`** (`sha256`, `sha512`, `md5`, `hmacSha256` с выводом `.toHex()` и `.toBase64()`).
  * Автодополнение полей последнего JSON-ответа (`response.body.<field>`) внутри скриптов.
* **Инструменты редактора и безопасность**:
  * Кнопки запуска на полях редактора и Code Vision линзы `▶ Run` / `👁 Preview` над каждым запросом.
  * Автоформатирование кода (`Ctrl+Alt+L`), структура файла (`Alt+7`) и сворачивание блоков (`Code Folding`).
  * Инспекции безопасности: обнаружение открытых секретов (Bearer-токенов, API-ключей, паролей) с QuickFix переносом в `http-client.private.env.json` и подсветка неизвестных переменных `{{unknownVar}}`.
* **Импорт, экспорт и кодогенерация**:
  * **Импорт**: вставка команд `cURL`, импорт **Postman Collection v2.1** (`.postman_collection.json`), импорт сетевых логов браузера **HAR** (`.har`) с фильтрацией статики (CSS/JS/картинок).
  * **Экспорт и документация**: генерация интерактивного портала **Swagger UI** (`Try it out`), портала **Redoc**, **Postman Collection v2.1**, **Markdown/HTML Diff-отчётов** сравнения двух ответов.
  * **Генерация кода и тестов**: генерация **Kotlin Data Classes** / **TypeScript Interfaces** из JSON-ответа, автотестов **Playwright (`*.spec.ts`)** и **JUnit 5 + REST Assured (Kotlin / Java)**.

---

## Как скомпилировать и собрать ZIP-дистрибутив

### Требования
* **JDK 21** (проверьте командой `java -version`).
* Доступ в интернет при первой сборке для загрузки зависимостей Gradle и SDK IntelliJ IDEA Community.

### Сборка через Gradle Wrapper (Linux / macOS / Windows)

1. Откройте терминал в корневой папке проекта `http-client-ce`.
2. Запустите прогон всех модульных тестов и сборку дистрибутива:

```bash
# На Linux / macOS:
chmod +x gradlew
./gradlew clean test buildPlugin

# На Windows (PowerShell / CMD):
gradlew.bat clean test buildPlugin
