package com.example.httpclient

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

data class ResponseRedirectDirective(
    val path: String,
    val forceOverwrite: Boolean
)

data class BodyFileDirective(
    val path: String,
    val substituteVariables: Boolean
)

data class ParsedHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String?,
    val name: String? = null,
    val preScript: String? = null,
    val postScript: String? = null,
    val responseRedirect: ResponseRedirectDirective? = null,
    val bodyFileDirective: BodyFileDirective? = null,
    val resolvedVariables: Map<String, String> = emptyMap(),
    val startLine: Int = 0
)

object HttpParser {
    val HTTP_METHODS = setOf(
        "GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS", "TRACE", "CONNECT",
        "GRAPHQL", "GRPC", "WS", "WEBSOCKET"
    )
    private val REQUEST_LINE_REGEX = Regex(
        "^(${HTTP_METHODS.joinToString("|")})\\s+(\\S+)(?:\\s+HTTP/[\\d.]+)?$",
        RegexOption.IGNORE_CASE
    )
    private val VAR_DEF_REGEX = Regex("^@([a-zA-Z0-9_.-]+)\\s*=\\s*(.+)$")
    private val DYNAMIC_VAR_REGEX = Regex("\\{\\{\\$([a-zA-Z0-9_]+)(?:\\s+([^}]+))?}}")

    fun isRequestStartLine(line: String): Boolean {
        return REQUEST_LINE_REGEX.matches(line.trim())
    }

    fun findAllRequestStartLines(fullText: String): List<Int> {
        val lines = fullText.lines()
        val result = mutableListOf<Int>()
        var inScript = false
        for (i in lines.indices) {
            val trimmed = lines[i].trim()
            if (trimmed.startsWith("< {%") || trimmed.startsWith("> {%")) {
                inScript = !trimmed.contains("%}")
                continue
            }
            if (inScript) {
                if (trimmed.contains("%}")) inScript = false
                continue
            }
            if (isRequestStartLine(trimmed)) {
                result.add(i)
            }
        }
        return result
    }

    fun extractFileVariables(fullText: String): Map<String, String> {
        val variables = linkedMapOf<String, String>()
        for (line in fullText.lines()) {
            val match = VAR_DEF_REGEX.matchEntire(line.trim())
            if (match != null) {
                variables[match.groupValues[1]] = match.groupValues[2].trim()
            }
        }
        return variables
    }

    fun parseAtLine(
        fullText: String,
        targetLine: Int,
        envVariables: Map<String, String> = emptyMap()
    ): ParsedHttpRequest? {
        val lines = fullText.lines()
        if (targetLine !in lines.indices) return null

        val variables = envVariables.toMutableMap()
        variables.putAll(extractFileVariables(fullText))

        var startLine = targetLine
        while (startLine > 0 && !lines[startLine - 1].trim().startsWith("###")) {
            startLine--
        }

        var endLine = targetLine
        while (endLine < lines.lastIndex && !lines[endLine + 1].trim().startsWith("###")) {
            endLine++
        }

        val sectionLines = lines.subList(startLine, endLine + 1)
        val reqName = sectionLines.firstOrNull { it.trim().startsWith("###") }
            ?.trim()?.removePrefix("###")?.trim()?.takeIf { it.isNotEmpty() }

        // Извлекаем pre-script < {% ... %} до стартовой строки запроса
        val preScriptLines = mutableListOf<String>()
        var inPreScript = false
        for (rawLine in sectionLines) {
            val trimmed = rawLine.trim()
            if (isRequestStartLine(trimmed)) break
            if (!inPreScript && trimmed.startsWith("< {%")) {
                inPreScript = true
                val afterOpen = trimmed.removePrefix("< {%")
                if (afterOpen.endsWith("%}")) {
                    preScriptLines.add(afterOpen.removeSuffix("%}").trim())
                    inPreScript = false
                } else if (afterOpen.isNotBlank()) {
                    preScriptLines.add(afterOpen)
                }
                continue
            }
            if (inPreScript) {
                if (trimmed.endsWith("%}")) {
                    val beforeClose = rawLine.substringBeforeLast("%}")
                    if (beforeClose.isNotBlank()) preScriptLines.add(beforeClose)
                    inPreScript = false
                } else {
                    preScriptLines.add(rawLine)
                }
            }
        }

        val blockLines = sectionLines.dropWhile { !isRequestStartLine(it.trim()) }
        if (blockLines.isEmpty()) return null

        val requestMatch = REQUEST_LINE_REGEX.matchEntire(blockLines.first().trim()) ?: return null
        val method = requestMatch.groupValues[1].uppercase()
        val url = substituteVariables(requestMatch.groupValues[2], variables)

        val headers = linkedMapOf<String, String>()
        val bodyLines = mutableListOf<String>()
        val scriptLines = mutableListOf<String>()
        var responseRedirect: ResponseRedirectDirective? = null
        var bodyFileDirective: BodyFileDirective? = null
        var readingBody = false
        var readingScript = false

        for (i in 1 until blockLines.size) {
            val rawLine = blockLines[i]
            val trimmed = rawLine.trim()

            if (!readingScript && trimmed.startsWith("> {%")) {
                readingScript = true
                val afterOpen = trimmed.removePrefix("> {%")
                if (afterOpen.endsWith("%}")) {
                    scriptLines.add(afterOpen.removeSuffix("%}").trim())
                    readingScript = false
                } else if (afterOpen.isNotBlank()) {
                    scriptLines.add(afterOpen)
                }
                continue
            }

            if (readingScript) {
                if (trimmed.endsWith("%}")) {
                    val beforeClose = rawLine.substringBeforeLast("%}")
                    if (beforeClose.isNotBlank()) scriptLines.add(beforeClose)
                    readingScript = false
                } else {
                    scriptLines.add(rawLine)
                }
                continue
            }

            if (trimmed.startsWith(">>!") || trimmed.startsWith(">>")) {
                val forceOverwrite = trimmed.startsWith(">>!")
                val rawPath = if (forceOverwrite) trimmed.removePrefix(">>!").trim() else trimmed.removePrefix(">>").trim()
                if (rawPath.isNotEmpty()) {
                    responseRedirect = ResponseRedirectDirective(substituteVariables(rawPath, variables), forceOverwrite)
                }
                continue
            }

            if (!readingBody) {
                if (trimmed.isEmpty()) {
                    readingBody = true
                    continue
                }
                if (trimmed.startsWith("#") || trimmed.startsWith("//")) continue

                val colonIdx = rawLine.indexOf(':')
                if (colonIdx > 0) {
                    val key = rawLine.substring(0, colonIdx).trim()
                    val substitutedValue = substituteVariables(rawLine.substring(colonIdx + 1).trim(), variables)
                    headers[key] = normalizeHeaderValue(key, substitutedValue)
                }
            } else {
                if (bodyLines.isEmpty() && bodyFileDirective == null &&
                    (trimmed.startsWith("<@ ") || trimmed.startsWith("< "))
                ) {
                    val isRaw = trimmed.startsWith("<@ ")
                    val rawPath = if (isRaw) trimmed.removePrefix("<@").trim() else trimmed.removePrefix("<").trim()
                    if (rawPath.isNotEmpty()) {
                        bodyFileDirective = BodyFileDirective(
                            path = substituteVariables(rawPath, variables),
                            substituteVariables = !isRaw
                        )
                        continue
                    }
                }
                bodyLines.add(substituteVariables(rawLine, variables))
            }
        }

        val body = bodyLines.joinToString("\n").trimEnd().ifEmpty { null }
        val preScript = preScriptLines.joinToString("\n").trim().ifEmpty { null }
        val postScript = scriptLines.joinToString("\n").trim().ifEmpty { null }
        val reqStartLine = startLine + sectionLines.indexOfFirst { isRequestStartLine(it.trim()) }.coerceAtLeast(0)

        return ParsedHttpRequest(
            method = method,
            url = url,
            headers = headers,
            body = body,
            name = reqName,
            preScript = preScript,
            postScript = postScript,
            responseRedirect = responseRedirect,
            bodyFileDirective = bodyFileDirective,
            resolvedVariables = variables,
            startLine = reqStartLine
        )
    }

    fun substituteVariables(input: String, variables: Map<String, String>): String {
        var result = input
        repeat(3) {
            for ((k, v) in variables) {
                result = result.replace("{{$k}}", v)
            }
        }
        result = DYNAMIC_VAR_REGEX.replace(result) { match ->
            val name = match.groupValues[1]
            val args = match.groupValues[2].trim()
            resolveDynamicVariable(name, args) ?: match.value
        }
        return result
    }

    private fun resolveDynamicVariable(name: String, args: String): String? {
        return when (name) {
            "uuid", "guid" -> UUID.randomUUID().toString()
            "timestamp" -> Instant.now().epochSecond.toString()
            "isoTimestamp" -> DateTimeFormatter.ISO_INSTANT.format(Instant.now())
            "randomInt" -> resolveRandomInt(args)
            else -> null
        }
    }

    private fun resolveRandomInt(args: String): String {
        val random = ThreadLocalRandom.current()
        if (args.isEmpty()) return random.nextInt(0, 1001).toString()
        val parts = args.split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
        return when {
            parts.size >= 2 && parts[0] <= parts[1] -> random.nextInt(parts[0], parts[1] + 1).toString()
            parts.size == 1 && parts[0] > 0 -> random.nextInt(0, parts[0] + 1).toString()
            else -> random.nextInt(0, 1001).toString()
        }
    }

    private fun normalizeHeaderValue(key: String, value: String): String {
        if (!key.equals("Authorization", ignoreCase = true)) return value
        if (!value.startsWith("Basic ", ignoreCase = true)) return value
        val credentialsPart = value.substring(6).trim()
        if (credentialsPart.isEmpty()) return value
        val whitespaceIdx = credentialsPart.indexOfFirst { it == ' ' || it == '\t' }
        val plainPair: String? = when {
            whitespaceIdx > 0 -> "${credentialsPart.substring(0, whitespaceIdx)}:${credentialsPart.substring(whitespaceIdx + 1).trimStart(' ', '\t')}"
            credentialsPart.contains(':') -> credentialsPart
            else -> null
        }
        if (plainPair == null) return value
        val encoded = Base64.getEncoder().encodeToString(plainPair.toByteArray(StandardCharsets.UTF_8))
        return "Basic $encoded"
    }
}
