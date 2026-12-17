package com.example.httpclient

import java.net.URI

object MermaidSequenceDiagramGenerator {

    private data class ParticipantInfo(
        val alias: String,
        val displayLabel: String
    )

    /**
     * Генерирует Mermaid sequenceDiagram из списка выполненных запросов.
     *
     * @param entries Список записей в хронологическом порядке выполнения
     * @param title Заголовок диаграммы
     * @param environmentName Активное окружение (опционально)
     * @param wrapInMarkdownFence Оборачивать ли результат в блок ```mermaid ... ```
     */
    fun generateSequenceDiagram(
        entries: List<HttpHistoryEntry>,
        title: String? = null,
        environmentName: String? = null,
        wrapInMarkdownFence: Boolean = false
    ): String {
        val requestEntries = entries.filterNot { it.request.method.equals("SUMMARY", ignoreCase = true) }

        val participants = linkedMapOf<String, ParticipantInfo>()
        for (entry in requestEntries) {
            val targetHost = extractTargetHost(entry.request)
            val alias = toMermaidAlias(targetHost)
            participants.putIfAbsent(alias, ParticipantInfo(alias = alias, displayLabel = targetHost))
        }

        val diagramBody = buildString {
            if (!title.isNullOrBlank()) {
                appendLine("---")
                appendLine("title: ${sanitizeMermaidText(title)}")
                appendLine("---")
            }
            appendLine("sequenceDiagram")
            appendLine("    autonumber")

            val clientLabel = if (!environmentName.isNullOrBlank()) {
                "HTTP Client CE (${sanitizeMermaidText(environmentName)})"
            } else {
                "HTTP Client CE"
            }
            appendLine("    actor Client as $clientLabel")

            for (p in participants.values) {
                appendLine("    participant ${p.alias} as ${sanitizeMermaidText(p.displayLabel)}")
            }

            if (requestEntries.isEmpty()) {
                appendLine("    Note over Client: No requests recorded in execution history")
                return@buildString
            }

            appendLine()

            for (entry in requestEntries) {
                val targetHost = extractTargetHost(entry.request)
                val targetAlias = toMermaidAlias(targetHost)

                val stepTitle = entry.request.name?.trim()?.takeIf { it.isNotEmpty() }
                if (stepTitle != null) {
                    appendLine("    Note over Client,$targetAlias: ${sanitizeMermaidText(stepTitle)}")
                }

                val requestLabel = buildRequestArrowLabel(entry.request)
                appendLine("    Client->>$targetAlias: ${sanitizeMermaidText(requestLabel)}")

                val code = entry.statusCode
                val isSuccess = code != null && (code in 200..299 || code == 101)
                val responseLabel = buildResponseArrowLabel(entry)

                if (isSuccess) {
                    appendLine("    $targetAlias-->>Client: ${sanitizeMermaidText(responseLabel)}")
                } else {
                    appendLine("    $targetAlias--xClient: ${sanitizeMermaidText(responseLabel)}")
                }
            }
        }.trimEnd()

        return if (wrapInMarkdownFence) {
            "```mermaid\n$diagramBody\n```\n"
        } else {
            "$diagramBody\n"
        }
    }

    internal fun extractTargetHost(request: ParsedHttpRequest): String {
        val rawUrl = request.url.trim()
        val methodUpper = request.method.uppercase()

        if (methodUpper == "GRPC" || rawUrl.startsWith("grpc://", ignoreCase = true) || rawUrl.startsWith("grpcs://", ignoreCase = true)) {
            val withoutScheme = rawUrl.substringAfter("://", rawUrl)
            val authority = withoutScheme.substringBefore('/').trim()
            return authority.ifEmpty { "grpc-server" }
        }

        return try {
            val withScheme = if (rawUrl.contains("://")) rawUrl else "http://$rawUrl"
            val uri = URI.create(withScheme)
            val host = uri.host ?: return rawUrl.substringBefore('/').ifEmpty { "target-service" }
            if (uri.port != -1) "$host:${uri.port}" else host
        } catch (_: Exception) {
            rawUrl.substringAfter("://", rawUrl)
                .substringBefore('/')
                .substringBefore('?')
                .ifEmpty { "target-service" }
        }
    }

    internal fun buildRequestArrowLabel(request: ParsedHttpRequest): String {
        val methodUpper = request.method.uppercase()
        val rawUrl = request.url.trim()

        if (methodUpper == "GRPC" || rawUrl.startsWith("grpc://", ignoreCase = true) || rawUrl.startsWith("grpcs://", ignoreCase = true)) {
            val withoutScheme = rawUrl.substringAfter("://", rawUrl)
            val rpcPath = withoutScheme.substringAfter('/', "").trimStart('/')
            val shortServiceAndMethod = rpcPath.substringAfterLast('.')
            return "GRPC ${shortServiceAndMethod.ifEmpty { rpcPath }}"
        }

        val pathAndQuery = extractPathWithQuery(rawUrl)
        val contentType = request.headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value?.lowercase().orEmpty()

        if (methodUpper == "GRAPHQL" || contentType.contains("graphql")) {
            val opName = extractGraphQlOperationName(request.body)
            return if (opName != null) {
                "GRAPHQL $opName ($pathAndQuery)"
            } else {
                "GRAPHQL $pathAndQuery"
            }
        }

        return "$methodUpper $pathAndQuery"
    }

    private fun buildResponseArrowLabel(entry: HttpHistoryEntry): String {
        val code = entry.statusCode
        val duration = "${entry.elapsedMs} ms"
        val methodUpper = entry.request.method.uppercase()

        if (code == null) {
            return "Connection / Execution Error ($duration)"
        }
        if (methodUpper == "GRPC") {
            return if (code in 200..299) "gRPC OK ($duration)" else "gRPC FAILED ($duration)"
        }
        val reason = when (code) {
            101 -> "101 Switching Protocols"
            200 -> "200 OK"
            201 -> "201 Created"
            204 -> "204 No Content"
            400 -> "400 Bad Request"
            401 -> "401 Unauthorized"
            403 -> "403 Forbidden"
            404 -> "404 Not Found"
            422 -> "422 Unprocessable Entity"
            500 -> "500 Internal Server Error"
            502 -> "502 Bad Gateway"
            503 -> "503 Service Unavailable"
            else -> "$code"
        }
        return "$reason ($duration)"
    }

    private fun extractGraphQlOperationName(body: String?): String? {
        if (body.isNullOrBlank()) return null
        val match = Regex("""\b(query|mutation|subscription)\s+([A-Za-z_][A-Za-z0-9_]*)""").find(body)
        return match?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
    }

    private fun extractPathWithQuery(rawUrl: String): String {
        val withoutScheme = rawUrl.substringAfter("://", rawUrl)
        val slashIdx = withoutScheme.indexOf('/')
        return if (slashIdx == -1) "/" else withoutScheme.substring(slashIdx)
    }

    internal fun toMermaidAlias(host: String): String {
        val cleaned = host.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifEmpty { "service" }
        return if (cleaned.first().isDigit()) "svc_$cleaned" else cleaned
    }

    internal fun sanitizeMermaidText(raw: String): String {
        return raw
            .replace("\r", " ")
            .replace("\n", " ")
            .replace(";", ",")
            .replace("#", "")
            .trim()
    }
}
