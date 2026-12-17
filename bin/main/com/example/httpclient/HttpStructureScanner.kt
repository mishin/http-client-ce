package com.example.httpclient

enum class HttpStructureNodeKind {
    VARIABLE,
    HTTP_GET_LIKE,
    HTTP_MUTATION,
    HTTP_DELETE,
    GRAPHQL,
    GRPC,
    WEBSOCKET
}

data class HttpStructureItemDescriptor(
    val kind: HttpStructureNodeKind,
    val title: String,
    val subtitle: String?,
    val lineNumber: Int,
    val startOffset: Int,
    val methodTag: String
)

object HttpStructureScanner {

    /**
     * Извлекает упорядоченный список элементов структуры .http / .rest файла:
     * - переменные уровня файла (@var = value)
     * - все запросы (GET, POST, PUT, PATCH, DELETE, GRAPHQL, GRPC, WS) с заголовками из ###
     */
    fun scanFileStructure(documentText: String): List<HttpStructureItemDescriptor> {
        if (documentText.isBlank()) return emptyList()

        val lines = documentText.lines()
        val lineStartOffsets = IntArray(lines.size)
        var runningOffset = 0
        for (i in lines.indices) {
            lineStartOffsets[i] = runningOffset
            runningOffset += lines[i].length + 1
        }

        val items = mutableListOf<HttpStructureItemDescriptor>()
        var pendingSectionTitle: String? = null
        var inScriptBlock = false

        for (i in lines.indices) {
            val rawLine = lines[i]
            val trimmed = rawLine.trim()

            // Отслеживаем многострочные скрипты < {% ... %} и > {% ... %}
            if (trimmed.startsWith("< {%") || trimmed.startsWith("> {%")) {
                inScriptBlock = !trimmed.contains("%}")
                continue
            }
            if (inScriptBlock) {
                if (trimmed.contains("%}")) inScriptBlock = false
                continue
            }

            // Разделитель секции ### Название запроса
            if (trimmed.startsWith("###")) {
                pendingSectionTitle = trimmed.removePrefix("###").trim().takeIf { it.isNotEmpty() }
                continue
            }

            // Комментарии
            if (trimmed.startsWith("#") || trimmed.startsWith("//")) {
                continue
            }

            // Объявления переменных @var = value
            if (trimmed.startsWith("@") && trimmed.contains('=')) {
                val eqIdx = trimmed.indexOf('=')
                val varName = trimmed.substring(0, eqIdx).trim()
                val varVal = trimmed.substring(eqIdx + 1).trim()
                val leading = rawLine.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                items.add(
                    HttpStructureItemDescriptor(
                        kind = HttpStructureNodeKind.VARIABLE,
                        title = varName,
                        subtitle = varVal.take(48),
                        lineNumber = i,
                        startOffset = lineStartOffsets[i] + leading,
                        methodTag = "VAR"
                    )
                )
                continue
            }

            // Строка запуска запроса
            if (HttpParser.isRequestStartLine(trimmed)) {
                val parts = trimmed.split(Regex("\\s+"), limit = 2)
                val method = parts[0].uppercase()
                val rawUrl = parts.getOrElse(1) { "" }.trim()
                val leading = rawLine.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)

                val kind = classifyMethod(method)
                val displayTitle = pendingSectionTitle ?: "$method ${compactUrl(rawUrl)}"
                val subtitle = if (pendingSectionTitle != null) "$method ${compactUrl(rawUrl)}" else null

                items.add(
                    HttpStructureItemDescriptor(
                        kind = kind,
                        title = displayTitle,
                        subtitle = subtitle,
                        lineNumber = i,
                        startOffset = lineStartOffsets[i] + leading,
                        methodTag = method
                    )
                )
                pendingSectionTitle = null
            }
        }

        return items
    }

    internal fun classifyMethod(methodUpper: String): HttpStructureNodeKind = when (methodUpper) {
        "GRAPHQL" -> HttpStructureNodeKind.GRAPHQL
        "GRPC" -> HttpStructureNodeKind.GRPC
        "WS", "WEBSOCKET" -> HttpStructureNodeKind.WEBSOCKET
        "DELETE" -> HttpStructureNodeKind.HTTP_DELETE
        "POST", "PUT", "PATCH" -> HttpStructureNodeKind.HTTP_MUTATION
        else -> HttpStructureNodeKind.HTTP_GET_LIKE
    }

    private fun compactUrl(rawUrl: String): String {
        val withoutQuery = rawUrl.substringBefore('?')
        return if (withoutQuery.length > 64) withoutQuery.take(61) + "..." else withoutQuery
    }
}
