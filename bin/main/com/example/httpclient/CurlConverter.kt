package com.example.httpclient

import java.nio.charset.StandardCharsets
import java.util.Base64

object CurlConverter {

    /**
     * Конвертирует распарсенный HTTP-запрос в команду curl
     */
    fun toCurl(request: ParsedHttpRequest): String {
        val parts = mutableListOf<String>()
        parts.add("curl -X ${request.method} ${shellQuote(request.url)}")

        for ((key, value) in request.headers) {
            parts.add("  -H ${shellQuote("$key: $value")}")
        }

        if (!request.body.isNullOrEmpty()) {
            parts.add("  --data-raw ${shellQuote(request.body)}")
        }

        return parts.joinToString(" \\\n")
    }

    /**
     * Проверяет, похожа ли строка из буфера обмена на команду curl
     */
    fun isCurlCommand(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val trimmed = text.trimStart()
        return trimmed.startsWith("curl ") || trimmed.startsWith("curl\t") || trimmed.startsWith("curl\n")
    }

    /**
     * Парсит команду curl и преобразует её в блок формата .http
     */
    fun fromCurlToHttp(rawCurl: String): String? {
        val tokens = tokenizeShell(rawCurl)
        if (tokens.isEmpty()) return null

        var startIndex = 0
        if (tokens[0] == "curl") {
            startIndex = 1
        } else {
            return null
        }

        var explicitMethod: String? = null
        var isHead = false
        var isGetWithData = false
        var url: String? = null
        val headers = linkedMapOf<String, String>()
        val dataParts = mutableListOf<String>()

        var i = startIndex
        while (i < tokens.size) {
            val token = tokens[i]
            when {
                token == "-X" || token == "--request" -> {
                    explicitMethod = tokens.getOrNull(i + 1)?.uppercase()
                    i += 2
                }
                token.startsWith("-X") && token.length > 2 -> {
                    explicitMethod = token.substring(2).uppercase()
                    i++
                }
                token.startsWith("--request=") -> {
                    explicitMethod = token.substringAfter("=").uppercase()
                    i++
                }
                token == "-H" || token == "--header" -> {
                    tokens.getOrNull(i + 1)?.let { parseHeader(it, headers) }
                    i += 2
                }
                token.startsWith("--header=") -> {
                    parseHeader(token.substringAfter("="), headers)
                    i++
                }
                token == "-d" || token == "--data" || token == "--data-raw" ||
                    token == "--data-binary" || token == "--data-ascii" -> {
                    tokens.getOrNull(i + 1)?.let { dataParts.add(it) }
                    i += 2
                }
                token.startsWith("--data=") || token.startsWith("--data-raw=") ||
                    token.startsWith("--data-binary=") -> {
                    dataParts.add(token.substringAfter("="))
                    i++
                }
                token == "-u" || token == "--user" -> {
                    tokens.getOrNull(i + 1)?.let { creds ->
                        val encoded = Base64.getEncoder()
                            .encodeToString(creds.toByteArray(StandardCharsets.UTF_8))
                        headers["Authorization"] = "Basic $encoded"
                    }
                    i += 2
                }
                token == "-A" || token == "--user-agent" -> {
                    tokens.getOrNull(i + 1)?.let { headers["User-Agent"] = it }
                    i += 2
                }
                token == "-e" || token == "--referer" -> {
                    tokens.getOrNull(i + 1)?.let { headers["Referer"] = it }
                    i += 2
                }
                token == "-b" || token == "--cookie" -> {
                    tokens.getOrNull(i + 1)?.let { headers["Cookie"] = it }
                    i += 2
                }
                token == "-I" || token == "--head" -> {
                    isHead = true
                    i++
                }
                token == "-G" || token == "--get" -> {
                    isGetWithData = true
                    i++
                }
                token == "--url" -> {
                    url = tokens.getOrNull(i + 1)
                    i += 2
                }
                token.startsWith("--url=") -> {
                    url = token.substringAfter("=")
                    i++
                }
                // Флаги с аргументами, которые можно безопасно пропустить при импорте
                token in setOf(
                    "-o", "--output", "-m", "--max-time", "--connect-timeout",
                    "--proxy", "-x", "--resolve", "--cacert", "--cert", "--key"
                ) -> {
                    i += 2
                }
                token.startsWith("-") -> {
                    // Булевы флаги (-s, -S, -L, -k, -v, --compressed, --location и т.д.)
                    i++
                }
                else -> {
                    if (url == null) {
                        url = token
                    }
                    i++
                }
            }
        }

        val resolvedUrl = url ?: return null
        val joinedData = dataParts.joinToString("&")

        val finalUrl = if (isGetWithData && joinedData.isNotEmpty()) {
            val separator = if (resolvedUrl.contains("?")) "&" else "?"
            "$resolvedUrl$separator$joinedData"
        } else {
            resolvedUrl
        }

        val finalMethod = when {
            explicitMethod != null -> explicitMethod
            isHead -> "HEAD"
            isGetWithData -> "GET"
            joinedData.isNotEmpty() -> "POST"
            else -> "GET"
        }

        return buildString {
            appendLine("### Imported from cURL")
            appendLine("$finalMethod $finalUrl")
            headers.forEach { (k, v) ->
                appendLine("$k: $v")
            }
            if (!isGetWithData && joinedData.isNotEmpty()) {
                appendLine()
                appendLine(formatBodyIfJson(joinedData))
            }
        }.trimEnd()
    }

    private fun parseHeader(rawHeader: String, target: MutableMap<String, String>) {
        val colonIdx = rawHeader.indexOf(':')
        if (colonIdx > 0) {
            val key = rawHeader.substring(0, colonIdx).trim()
            val value = rawHeader.substring(colonIdx + 1).trim()
            target[key] = value
        }
    }

    private fun shellQuote(value: String): String {
        return "'" + value.replace("'", "'\\''") + "'"
    }

    /**
     * Токенизатор POSIX/Bash/Windows-командной строки с поддержкой:
     * - переносов строк через '\'
     * - одинарных кавычек '...'
     * - двойных кавычек "..." с экранированием
     * - ANSI-C строк $'...'
     */
    private fun tokenizeShell(input: String): List<String> {
        val cleaned = input
            .replace(Regex("\\\\\\r?\\n"), " ")
            .replace(Regex("\\^\\r?\\n"), " ") // Поддержка переносов из Windows cmd.exe

        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inSingleQuote = false
        var inDoubleQuote = false
        var hasToken = false
        var i = 0

        while (i < cleaned.length) {
            val ch = cleaned[i]

            if (inSingleQuote) {
                if (ch == '\'') {
                    inSingleQuote = false
                } else {
                    current.append(ch)
                }
                i++
                continue
            }

            if (inDoubleQuote) {
                if (ch == '\\' && i + 1 < cleaned.length) {
                    val next = cleaned[i + 1]
                    if (next == '"' || next == '\\' || next == '$' || next == '`') {
                        current.append(next)
                        i += 2
                        continue
                    }
                }
                if (ch == '"') {
                    inDoubleQuote = false
                } else {
                    current.append(ch)
                }
                i++
                continue
            }

            when {
                ch.isWhitespace() -> {
                    if (hasToken) {
                        tokens.add(current.toString())
                        current.clear()
                        hasToken = false
                    }
                    i++
                }
                ch == '$' && i + 1 < cleaned.length && cleaned[i + 1] == '\'' -> {
                    inSingleQuote = true
                    hasToken = true
                    i += 2
                }
                ch == '\'' -> {
                    inSingleQuote = true
                    hasToken = true
                    i++
                }
                ch == '"' -> {
                    inDoubleQuote = true
                    hasToken = true
                    i++
                }
                ch == '\\' && i + 1 < cleaned.length -> {
                    current.append(cleaned[i + 1])
                    hasToken = true
                    i += 2
                }
                else -> {
                    current.append(ch)
                    hasToken = true
                    i++
                }
            }
        }

        if (hasToken) {
            tokens.add(current.toString())
        }
        return tokens
    }

    private fun formatBodyIfJson(body: String): String {
        val trimmed = body.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return body
        return buildString {
            var indent = 0
            var inQuotes = false
            var escape = false
            for (ch in trimmed) {
                if (escape) {
                    append(ch)
                    escape = false
                    continue
                }
                if (ch == '\\' && inQuotes) {
                    append(ch)
                    escape = true
                    continue
                }
                if (ch == '"') {
                    inQuotes = !inQuotes
                    append(ch)
                    continue
                }
                if (!inQuotes) {
                    when (ch) {
                        '{', '[' -> {
                            append(ch).append('\n')
                            indent += 2
                            append(" ".repeat(indent))
                        }
                        '}', ']' -> {
                            append('\n')
                            indent = (indent - 2).coerceAtLeast(0)
                            append(" ".repeat(indent)).append(ch)
                        }
                        ',' -> {
                            append(ch).append('\n')
                            append(" ".repeat(indent))
                        }
                        ':' -> append(": ")
                        else -> if (!ch.isWhitespace()) append(ch)
                    }
                } else {
                    append(ch)
                }
            }
        }
    }
}
