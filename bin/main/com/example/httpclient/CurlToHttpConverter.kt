package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64

object CurlToHttpConverter {

    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    /**
     * Проверяет, содержит ли текст из буфера обмена одну или несколько команд curl.
     */
    fun looksLikeCurlCommand(rawText: String?): Boolean {
        if (rawText.isNullOrBlank()) return false
        val firstMeaningfulLine = rawText.lines()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?: return false

        return firstMeaningfulLine.startsWith("curl ", ignoreCase = true) ||
            firstMeaningfulLine.equals("curl", ignoreCase = true) ||
            firstMeaningfulLine.startsWith("curl.exe ", ignoreCase = true)
    }

    /**
     * Конвертирует одну или несколько команд curl (разделённых пустой строкой или новой командой curl)
     * в готовый блок(и) формата .http.
     */
    fun convertToHttpFormat(rawCurlInput: String): String {
        val commands = splitMultipleCurlCommands(rawCurlInput)
        if (commands.isEmpty()) {
            throw IllegalArgumentException("Clipboard does not contain a valid 'curl' command.")
        }

        return commands.mapIndexed { idx, cmd ->
            val parsed = parseSingleCurlCommand(cmd)
            renderParsedRequestAsHttp(parsed, defaultIndex = idx + 1)
        }.joinToString("\n\n").trimEnd() + "\n"
    }

    /**
     * Разбирает одиночную команду curl в структурированный ParsedHttpRequest.
     */
    fun parseSingleCurlCommand(rawCurlCommand: String): ParsedHttpRequest {
        val tokens = tokenizeShellCommand(rawCurlCommand)
        if (tokens.isEmpty()) {
            throw IllegalArgumentException("Empty curl command.")
        }

        val firstToken = tokens.first().lowercase()
        val startIndex = if (firstToken == "curl" || firstToken == "curl.exe") 1 else 0

        var explicitMethod: String? = null
        var url: String? = null
        val headers = linkedMapOf<String, String>()
        val dataParts = mutableListOf<String>()
        val urlEncodedParts = mutableListOf<String>()
        val multipartFields = mutableListOf<Pair<String, String>>()
        var forceGetWithData = false
        var isHeadRequest = false

        var i = startIndex
        while (i < tokens.size) {
            val token = tokens[i]

            when {
                token == "-X" || token == "--request" -> {
                    explicitMethod = tokens.getOrNull(++i)?.uppercase()
                }
                token.startsWith("--request=") -> {
                    explicitMethod = token.substringAfter('=').uppercase()
                }
                token.startsWith("-X") && token.length > 2 -> {
                    explicitMethod = token.substring(2).uppercase()
                }

                token == "-H" || token == "--header" -> {
                    tokens.getOrNull(++i)?.let { addParsedHeader(headers, it) }
                }
                token.startsWith("--header=") -> {
                    addParsedHeader(headers, token.substringAfter('='))
                }

                token == "-d" || token == "--data" || token == "--data-raw" ||
                    token == "--data-binary" || token == "--data-ascii" -> {
                    tokens.getOrNull(++i)?.let { dataParts.add(it) }
                }
                token.startsWith("--data=") || token.startsWith("--data-raw=") ||
                    token.startsWith("--data-binary=") -> {
                    dataParts.add(token.substringAfter('='))
                }
                token.startsWith("-d") && token.length > 2 -> {
                    dataParts.add(token.substring(2))
                }

                token == "--data-urlencode" -> {
                    tokens.getOrNull(++i)?.let { urlEncodedParts.add(encodeDataUrlParam(it)) }
                }
                token.startsWith("--data-urlencode=") -> {
                    urlEncodedParts.add(encodeDataUrlParam(token.substringAfter('=')))
                }

                token == "-F" || token == "--form" || token == "--form-string" -> {
                    tokens.getOrNull(++i)?.let { formExpr ->
                        val eqIdx = formExpr.indexOf('=')
                        if (eqIdx > 0) {
                            multipartFields.add(formExpr.substring(0, eqIdx) to formExpr.substring(eqIdx + 1))
                        }
                    }
                }

                token == "-G" || token == "--get" -> {
                    forceGetWithData = true
                }

                token == "-I" || token == "--head" -> {
                    isHeadRequest = true
                }

                token == "-u" || token == "--user" -> {
                    tokens.getOrNull(++i)?.let { creds ->
                        val encoded = Base64.getEncoder().encodeToString(creds.toByteArray(StandardCharsets.UTF_8))
                        headers["Authorization"] = "Basic $encoded"
                    }
                }
                token.startsWith("--user=") -> {
                    val creds = token.substringAfter('=')
                    val encoded = Base64.getEncoder().encodeToString(creds.toByteArray(StandardCharsets.UTF_8))
                    headers["Authorization"] = "Basic $encoded"
                }

                token == "-b" || token == "--cookie" -> {
                    tokens.getOrNull(++i)?.let { cookieVal ->
                        val existing = headers["Cookie"]
                        headers["Cookie"] = if (existing.isNullOrBlank()) cookieVal else "$existing; $cookieVal"
                    }
                }

                token == "-A" || token == "--user-agent" -> {
                    tokens.getOrNull(++i)?.let { headers["User-Agent"] = it }
                }

                token == "-e" || token == "--referer" -> {
                    tokens.getOrNull(++i)?.let { headers["Referer"] = it }
                }

                token == "--url" -> {
                    url = tokens.getOrNull(++i)
                }
                token.startsWith("--url=") -> {
                    url = token.substringAfter('=')
                }

                // Булевы флаги без значения (игнорируем при определении URL)
                token in BOOLEAN_CURL_FLAGS -> Unit

                // Другие флаги со значением (например, --connect-timeout 10, -m 30, --proxy ...)
                token in VALUE_CURL_FLAGS -> {
                    i++
                }
                token.startsWith("--") && token.contains('=') -> Unit

                // Позиционный аргумент — URL
                !token.startsWith("-") -> {
                    if (url == null) {
                        url = token
                    }
                }
            }
            i++
        }

        var resolvedUrl = url?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("Could not find target URL in curl command.")

        if (!resolvedUrl.contains("://") && !resolvedUrl.startsWith("{{")) {
            resolvedUrl = "https://$resolvedUrl"
        }

        val allRawData = buildList {
            addAll(dataParts)
            addAll(urlEncodedParts)
        }

        var bodyText: String? = null
        if (multipartFields.isNotEmpty()) {
            val boundary = "----HttpClientCeBoundary"
            if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                headers["Content-Type"] = "multipart/form-data; boundary=$boundary"
            }
            bodyText = buildMultipartBody(boundary, multipartFields)
        } else if (allRawData.isNotEmpty()) {
            val joinedData = allRawData.joinToString("&")
            if (forceGetWithData) {
                val separator = if (resolvedUrl.contains('?')) "&" else "?"
                resolvedUrl = "$resolvedUrl$separator$joinedData"
            } else {
                bodyText = prettyPrintJsonIfApplicable(joinedData)
                if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                    val trimmed = bodyText.trimStart()
                    headers["Content-Type"] = if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                        "application/json"
                    } else {
                        "application/x-www-form-urlencoded"
                    }
                }
            }
        }

        val finalMethod = when {
            explicitMethod != null -> explicitMethod
            isHeadRequest -> "HEAD"
            !forceGetWithData && (allRawData.isNotEmpty() || multipartFields.isNotEmpty()) -> "POST"
            else -> "GET"
        }

        val pathSummary = resolvedUrl.substringAfter("://", resolvedUrl)
            .substringAfter('/', "/")
            .substringBefore('?')
            .let { if (it.startsWith("/")) it else "/$it" }

        return ParsedHttpRequest(
            name = "$finalMethod $pathSummary",
            method = finalMethod,
            url = resolvedUrl,
            headers = headers,
            body = bodyText
        )
    }

    internal fun renderParsedRequestAsHttp(req: ParsedHttpRequest, defaultIndex: Int = 1): String {
        val title = req.name?.takeIf { it.isNotBlank() } ?: "Imported cURL Request #$defaultIndex"
        return buildString {
            appendLine("### $title")
            appendLine("${req.method.uppercase()} ${req.url}")
            for ((k, v) in req.headers) {
                appendLine("$k: $v")
            }
            if (!req.body.isNullOrBlank()) {
                appendLine()
                appendLine(req.body)
            }
        }.trimEnd()
    }

    /**
     * Токенизатор командной строки POSIX/Bash/Windows с поддержкой:
     * - переносов строк '\' + '\n'
     * - одиночных кавычек '...'
     * - двойных кавычек "..." с экранированием
     * - ANSI-C строк $'...' (используются Chrome DevTools при Copy as cURL)
     */
    internal fun tokenizeShellCommand(rawCommand: String): List<String> {
        val normalized = rawCommand
            .replace("\r\n", "\n")
            .replace(Regex("""\\\s*\n\s*"""), " ")
            .trim()

        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inSingleQuote = false
        var inDoubleQuote = false
        var inAnsiSingleQuote = false
        var tokenStarted = false

        var i = 0
        while (i < normalized.length) {
            val ch = normalized[i]

            when {
                inSingleQuote -> {
                    if (ch == '\'') {
                        inSingleQuote = false
                    } else {
                        current.append(ch)
                    }
                }

                inAnsiSingleQuote -> {
                    if (ch == '\\' && i + 1 < normalized.length) {
                        when (val next = normalized[++i]) {
                            'n' -> current.append('\n')
                            'r' -> current.append('\r')
                            't' -> current.append('\t')
                            '\\' -> current.append('\\')
                            '\'' -> current.append('\'')
                            '"' -> current.append('"')
                            else -> current.append(next)
                        }
                    } else if (ch == '\'') {
                        inAnsiSingleQuote = false
                    } else {
                        current.append(ch)
                    }
                }

                inDoubleQuote -> {
                    if (ch == '\\' && i + 1 < normalized.length) {
                        val next = normalized[i + 1]
                        if (next == '"' || next == '\\' || next == '$' || next == '`') {
                            current.append(next)
                            i++
                        } else {
                            current.append(ch)
                        }
                    } else if (ch == '"') {
                        inDoubleQuote = false
                    } else {
                        current.append(ch)
                    }
                }

                else -> {
                    when {
                        ch.isWhitespace() -> {
                            if (tokenStarted) {
                                tokens.add(current.toString())
                                current.setLength(0)
                                tokenStarted = false
                            }
                        }
                        ch == '$' && i + 1 < normalized.length && normalized[i + 1] == '\'' -> {
                            inAnsiSingleQuote = true
                            tokenStarted = true
                            i++
                        }
                        ch == '\'' -> {
                            inSingleQuote = true
                            tokenStarted = true
                        }
                        ch == '"' -> {
                            inDoubleQuote = true
                            tokenStarted = true
                        }
                        ch == '\\' && i + 1 < normalized.length -> {
                            current.append(normalized[++i])
                            tokenStarted = true
                        }
                        else -> {
                            current.append(ch)
                            tokenStarted = true
                        }
                    }
                }
            }
            i++
        }

        if (tokenStarted) {
            tokens.add(current.toString())
        }
        return tokens
    }

    private fun splitMultipleCurlCommands(rawInput: String): List<String> {
        val commands = mutableListOf<String>()
        val currentBlock = StringBuilder()

        for (rawLine in rawInput.replace("\r\n", "\n").lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

            val startsNewCurl = (trimmed.startsWith("curl ", ignoreCase = true) ||
                trimmed.startsWith("curl.exe ", ignoreCase = true)) &&
                !currentBlock.toString().trimEnd().endsWith("\\")

            if (startsNewCurl && currentBlock.isNotEmpty()) {
                commands.add(currentBlock.toString().trim())
                currentBlock.setLength(0)
            }
            currentBlock.appendLine(rawLine)
        }

        if (currentBlock.isNotBlank()) {
            commands.add(currentBlock.toString().trim())
        }
        return commands
    }

    private fun addParsedHeader(headers: MutableMap<String, String>, headerLine: String) {
        val colonIdx = headerLine.indexOf(':')
        if (colonIdx <= 0) return
        val name = headerLine.substring(0, colonIdx).trim()
        val value = headerLine.substring(colonIdx + 1).trim()
        if (name.isNotEmpty()) {
            headers[name] = value
        }
    }

    private fun encodeDataUrlParam(rawParam: String): String {
        val eqIdx = rawParam.indexOf('=')
        if (eqIdx < 0) {
            return URLEncoder.encode(rawParam, StandardCharsets.UTF_8)
        }
        val key = rawParam.substring(0, eqIdx)
        val value = rawParam.substring(eqIdx + 1)
        val encodedVal = URLEncoder.encode(value, StandardCharsets.UTF_8)
        return if (key.isEmpty()) encodedVal else "$key=$encodedVal"
    }

    private fun buildMultipartBody(boundary: String, fields: List<Pair<String, String>>): String {
        return buildString {
            for ((name, rawVal) in fields) {
                appendLine("--$boundary")
                if (rawVal.startsWith("@")) {
                    val filePath = rawVal.removePrefix("@").substringBefore(';')
                    val fileName = filePath.substringAfterLast('/').substringAfterLast('\\')
                    appendLine("Content-Disposition: form-data; name=\"$name\"; filename=\"$fileName\"")
                    appendLine("Content-Type: application/octet-stream")
                    appendLine()
                    appendLine("< $filePath")
                } else {
                    appendLine("Content-Disposition: form-data; name=\"$name\"")
                    appendLine()
                    appendLine(rawVal)
                }
            }
            append("--$boundary--")
        }
    }

    private fun prettyPrintJsonIfApplicable(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return rawBody
        return try {
            val parsed = JsonParser.parseString(trimmed)
            prettyGson.toJson(parsed)
        } catch (_: Exception) {
            rawBody
        }
    }

    private val BOOLEAN_CURL_FLAGS = setOf(
        "-k", "--insecure",
        "-L", "--location",
        "-s", "--silent",
        "-S", "--show-error",
        "-v", "--verbose",
        "-i", "--include",
        "-f", "--fail",
        "--compressed",
        "--http1.1", "--http2", "--http2-prior-knowledge",
        "-N", "--no-buffer",
        "-g", "--globoff"
    )

    private val VALUE_CURL_FLAGS = setOf(
        "-m", "--max-time",
        "--connect-timeout",
        "-x", "--proxy",
        "-U", "--proxy-user",
        "-o", "--output",
        "-c", "--cookie-jar",
        "--cacert", "--cert", "--key",
        "--resolve", "--retry", "--retry-delay"
    )
}
