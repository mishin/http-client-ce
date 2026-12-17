package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser

object HttpCodeFormatter {

    private val prettyGson = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .serializeNulls()
        .create()

    private val UNQUOTED_PLACEHOLDER_REGEX = Regex("""(?<!")(\{\{\s*[^{}]+?\s*}})(?!")""")
    private val SCRIPT_START_REGEX = Regex("""^[<>]\s*\{%""")

    /**
     * Форматирует содержимое .http / .rest файла:
     * - выравнивает @var = value
     * - нормализует строки запросов (METHOD URL) и заголовки (Header-Name: value)
     * - выполняет pretty-print для JSON-тел запросов (включая тела с плейсхолдерами {{var}})
     * - сохраняет разделители ###, комментарии и блоки скриптов < {% ... %} / > {% ... %}
     */
    fun formatHttpDocument(rawText: String, indentSpaces: Int = 2): String {
        val unified = rawText.replace("\r\n", "\n")
        if (unified.isBlank()) return unified

        val lines = unified.lines()
        val outputLines = ArrayList<String>(lines.size)

        var i = 0
        while (i < lines.size) {
            val rawLine = lines[i]
            val trimmed = rawLine.trim()

            // 1. Разделитель запросов ###
            if (trimmed.startsWith("###")) {
                if (outputLines.isNotEmpty() && outputLines.last().isNotBlank()) {
                    outputLines.add("")
                }
                val titlePart = trimmed.removePrefix("###").trim()
                outputLines.add(if (titlePart.isEmpty()) "###" else "### $titlePart")
                i++
                continue
            }

            // 2. Комментарии # и //
            if (trimmed.startsWith("#") || trimmed.startsWith("//")) {
                outputLines.add(trimmed)
                i++
                continue
            }

            // 3. Переменные уровня файла @var = value
            if (trimmed.startsWith("@")) {
                outputLines.add(formatVariableDeclarationLine(trimmed))
                i++
                continue
            }

            // 4. Блок pre-request / post-response скрипта (< {% ... %} или > {% ... %})
            if (SCRIPT_START_REGEX.containsMatchIn(trimmed)) {
                val (scriptBlockLines, nextIdx) = consumeScriptBlock(lines, i)
                outputLines.addAll(scriptBlockLines)
                i = nextIdx
                continue
            }

            // 5. Начало HTTP / GraphQL / WebSocket / gRPC запроса
            if (HttpParser.isRequestStartLine(trimmed)) {
                val (formattedRequestLines, nextIdx) = formatSingleRequestBlock(lines, i, indentSpaces)
                outputLines.addAll(formattedRequestLines)
                i = nextIdx
                continue
            }

            // 6. Пустые строки (схлопываем подряд идущие пустые строки до одной)
            if (trimmed.isEmpty()) {
                if (outputLines.isNotEmpty() && outputLines.last().isNotEmpty()) {
                    outputLines.add("")
                }
                i++
                continue
            }

            outputLines.add(rawLine.trimEnd())
            i++
        }

        while (outputLines.isNotEmpty() && outputLines.last().isEmpty()) {
            outputLines.removeAt(outputLines.lastIndex)
        }

        return if (outputLines.isEmpty()) "" else outputLines.joinToString("\n") + "\n"
    }

    private fun formatSingleRequestBlock(
        lines: List<String>,
        startLineIdx: Int,
        indentSpaces: Int
    ): Pair<List<String>, Int> {
        val result = mutableListOf<String>()

        // Строка метода и URL: "  post   {{host}}/api/orders  " -> "POST {{host}}/api/orders"
        val startTrimmed = lines[startLineIdx].trim()
        val parts = startTrimmed.split(Regex("\\s+"), limit = 2)
        val method = parts[0].uppercase()
        val url = parts.getOrElse(1) { "" }.trim()
        result.add(if (url.isEmpty()) method else "$method $url")

        var idx = startLineIdx + 1
        var isJsonContentType = false

        // Заголовки до первой пустой строки, разделителя ###, скрипта или нового запроса
        while (idx < lines.size) {
            val trimmed = lines[idx].trim()
            if (trimmed.isEmpty() ||
                trimmed.startsWith("###") ||
                SCRIPT_START_REGEX.containsMatchIn(trimmed) ||
                HttpParser.isRequestStartLine(trimmed)
            ) {
                break
            }

            if (trimmed.startsWith("#") || trimmed.startsWith("//")) {
                result.add(trimmed)
                idx++
                continue
            }

            val colonIdx = trimmed.indexOf(':')
            if (colonIdx > 0) {
                val headerName = trimmed.substring(0, colonIdx).trim()
                val headerValue = trimmed.substring(colonIdx + 1).trim()
                if (headerName.equals("Content-Type", ignoreCase = true) &&
                    headerValue.contains("json", ignoreCase = true)
                ) {
                    isJsonContentType = true
                }
                result.add("$headerName: $headerValue")
            } else {
                result.add(trimmed)
            }
            idx++
        }

        // Если после заголовков нет тела — возвращаем блок
        if (idx >= lines.size || lines[idx].trim().isNotEmpty()) {
            return result to idx
        }

        // Пропускаем пустые строки между заголовками и телом
        while (idx < lines.size && lines[idx].trim().isEmpty()) {
            idx++
        }

        // Собираем строки тела запроса до следующего ###, скрипта или нового запроса
        val bodyLines = mutableListOf<String>()
        while (idx < lines.size) {
            val trimmed = lines[idx].trim()
            if (trimmed.startsWith("###") ||
                SCRIPT_START_REGEX.containsMatchIn(trimmed) ||
                HttpParser.isRequestStartLine(trimmed)
            ) {
                break
            }
            bodyLines.add(lines[idx])
            idx++
        }

        while (bodyLines.isNotEmpty() && bodyLines.last().isBlank()) {
            bodyLines.removeAt(bodyLines.lastIndex)
        }

        if (bodyLines.isNotEmpty()) {
            result.add("")
            val rawBody = bodyLines.joinToString("\n")
            val formattedBody = formatBodyPayload(rawBody, method, isJsonContentType, indentSpaces)
            result.addAll(formattedBody.lines())
        }

        return result to idx
    }

    private fun formatBodyPayload(
        rawBody: String,
        methodUpper: String,
        isJsonContentType: Boolean,
        indentSpaces: Int
    ): String {
        // Для WebSocket-сессий с разделителем === форматируем каждый JSON-фрейм отдельно
        if (methodUpper == "WS" || methodUpper == "WEBSOCKET") {
            return rawBody.lines().joinToString("\n") { line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("===")) {
                    trimmed
                } else if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                    prettyPrintJsonWithPlaceholders(trimmed, indentSpaces) ?: line.trimEnd()
                } else {
                    line.trimEnd()
                }
            }
        }

        val trimmedBody = rawBody.trim()
        if (trimmedBody.startsWith("< ")) {
            // Ссылка на внешний файл: "<   ./payload.json" -> "< ./payload.json"
            return "< ${trimmedBody.removePrefix("<").trim()}"
        }

        if (isJsonContentType || trimmedBody.startsWith("{") || trimmedBody.startsWith("[")) {
            val formattedJson = prettyPrintJsonWithPlaceholders(trimmedBody, indentSpaces)
            if (formattedJson != null) {
                return formattedJson
            }
        }

        return rawBody.lines().joinToString("\n") { it.trimEnd() }
    }

    /**
     * Форматирует JSON с поддержкой некавычечных плейсхолдеров вида {"count": {{limit}}, "id": "{{uuid}}"}.
     * Подменяет некавычечные {{...}} на временные строковые токены перед парсингом Gson и восстанавливает их после.
     */
    internal fun prettyPrintJsonWithPlaceholders(rawJson: String, indentSpaces: Int = 2): String? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null

        val placeholdersMap = linkedMapOf<String, String>()
        val sanitizedForGson = UNQUOTED_PLACEHOLDER_REGEX.replace(trimmed) { match ->
            val token = "\"__HTTP_CE_PLACEHOLDER_${placeholdersMap.size}__\""
            placeholdersMap[token] = match.groupValues[1].trim()
            token
        }

        return try {
            val parsed = JsonParser.parseString(sanitizedForGson)
            var formatted = prettyGson.toJson(parsed)

            if (indentSpaces != 2 && indentSpaces > 0) {
                val customIndent = " ".repeat(indentSpaces)
                formatted = formatted.lines().joinToString("\n") { line ->
                    val leadingSpaces = line.takeWhile { it == ' ' }.length
                    if (leadingSpaces > 0) {
                        customIndent.repeat(leadingSpaces / 2) + line.substring(leadingSpaces)
                    } else {
                        line
                    }
                }
            }

            for ((token, originalPlaceholder) in placeholdersMap) {
                formatted = formatted.replace(token, originalPlaceholder)
            }
            formatted
        } catch (_: Exception) {
            null
        }
    }

    private fun formatVariableDeclarationLine(trimmedLine: String): String {
        val eqIdx = trimmedLine.indexOf('=')
        if (eqIdx <= 1) return trimmedLine
        val name = trimmedLine.substring(0, eqIdx).trim()
        val value = trimmedLine.substring(eqIdx + 1).trim()
        return "$name = $value"
    }

    private fun consumeScriptBlock(lines: List<String>, startIdx: Int): Pair<List<String>, Int> {
        val collected = mutableListOf<String>()
        var idx = startIdx
        while (idx < lines.size) {
            val line = lines[idx].trimEnd()
            collected.add(line)
            if (line.contains("%}")) {
                idx++
                break
            }
            idx++
        }
        return collected to idx
    }
}
