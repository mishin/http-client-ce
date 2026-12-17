package com.example.httpclient

import com.intellij.openapi.util.TextRange

data class HttpFoldingRegion(
    val textRange: TextRange,
    val placeholderText: String,
    val collapsedByDefault: Boolean = false
)

object HttpFoldingScanner {

    private val SCRIPT_OPEN_REGEX = Regex("""^([<>])\s*\{%""")

    /**
     * Сканирует текст .http / .rest файла и вычисляет все непересекающиеся корректные
     * диапазоны сворачивания (секции ###, скрипты < {% ... %} / > {% ... %}, блоки заголовков и тела запросов).
     */
    fun scanFoldingRegions(documentText: String): List<HttpFoldingRegion> {
        if (documentText.isBlank()) return emptyList()

        val lines = documentText.lines()
        val lineStartOffsets = IntArray(lines.size)
        val lineEndOffsets = IntArray(lines.size)
        var offset = 0
        for (i in lines.indices) {
            lineStartOffsets[i] = offset
            lineEndOffsets[i] = offset + lines[i].length
            offset += lines[i].length + 1
        }

        val regions = mutableListOf<HttpFoldingRegion>()

        // 1. Сворачивание многострочных скриптов < {% ... %} и > {% ... %}
        var i = 0
        while (i < lines.size) {
            val trimmed = lines[i].trim()
            val openMatch = SCRIPT_OPEN_REGEX.find(trimmed)
            if (openMatch != null && !trimmed.contains("%}")) {
                val direction = openMatch.groupValues[1] // "<" или ">"
                val startLine = i
                var endLine = i + 1
                while (endLine < lines.size && !lines[endLine].contains("%}")) {
                    endLine++
                }
                if (endLine < lines.size && endLine > startLine) {
                    val braceIdxInLine = lines[startLine].indexOf("{%")
                    val foldStart = if (braceIdxInLine >= 0) {
                        lineStartOffsets[startLine] + braceIdxInLine
                    } else {
                        lineEndOffsets[startLine]
                    }
                    val foldEnd = lineEndOffsets[endLine]
                    if (foldEnd - foldStart >= 4) {
                        regions.add(
                            HttpFoldingRegion(
                                textRange = TextRange(foldStart, foldEnd),
                                placeholderText = "{% ... %}",
                                collapsedByDefault = false
                            )
                        )
                    }
                    i = endLine + 1
                    continue
                }
            }
            i++
        }

        // 2. Сворачивание секций ### ... целиком
        val sectionStartLines = lines.indices.filter { lines[it].trim().startsWith("###") }
        for (sIdx in sectionStartLines.indices) {
            val secStartLine = sectionStartLines[sIdx]
            val nextBoundaryLine = if (sIdx + 1 < sectionStartLines.size) {
                sectionStartLines[sIdx + 1] - 1
            } else {
                lines.lastIndex
            }

            var secLastNonEmptyLine = nextBoundaryLine
            while (secLastNonEmptyLine > secStartLine && lines[secLastNonEmptyLine].isBlank()) {
                secLastNonEmptyLine--
            }

            if (secLastNonEmptyLine - secStartLine >= 2) {
                val firstRequestLine = (secStartLine + 1..secLastNonEmptyLine)
                    .firstOrNull { HttpParser.isRequestStartLine(lines[it].trim()) }
                val summarySuffix = if (firstRequestLine != null) {
                    val reqParts = lines[firstRequestLine].trim().split(Regex("\\s+"), limit = 2)
                    val m = reqParts[0].uppercase()
                    val u = reqParts.getOrElse(1) { "" }.substringBefore('?').take(40)
                    " [$m $u]"
                } else {
                    " ..."
                }

                val foldStart = lineEndOffsets[secStartLine]
                val foldEnd = lineEndOffsets[secLastNonEmptyLine]
                if (foldEnd > foldStart) {
                    regions.add(
                        HttpFoldingRegion(
                            textRange = TextRange(foldStart, foldEnd),
                            placeholderText = summarySuffix,
                            collapsedByDefault = false
                        )
                    )
                }
            }
        }

        // 3. Сворачивание длинных списков заголовков (от 4 заголовков) и многострочных тел запросов
        val requestStartLines = HttpParser.findAllRequestStartLines(documentText)
        for (reqStartLine in requestStartLines) {
            val methodUpper = lines[reqStartLine].trim().split(Regex("\\s+"), limit = 2)[0].uppercase()
            var cursor = reqStartLine + 1

            // Заголовки
            val headerLines = mutableListOf<Int>()
            while (cursor < lines.size) {
                val trimmed = lines[cursor].trim()
                if (trimmed.isEmpty() ||
                    trimmed.startsWith("###") ||
                    SCRIPT_OPEN_REGEX.containsMatchIn(trimmed) ||
                    HttpParser.isRequestStartLine(trimmed)
                ) {
                    break
                }
                if (!trimmed.startsWith("#") && !trimmed.startsWith("//") && trimmed.contains(':')) {
                    headerLines.add(cursor)
                }
                cursor++
            }

            if (headerLines.size >= 4) {
                val firstHeaderLine = headerLines.first()
                val lastHeaderLine = headerLines.last()
                val foldStart = lineEndOffsets[firstHeaderLine]
                val foldEnd = lineEndOffsets[lastHeaderLine]
                if (foldEnd > foldStart) {
                    regions.add(
                        HttpFoldingRegion(
                            textRange = TextRange(foldStart, foldEnd),
                            placeholderText = " ... (${headerLines.size} headers)",
                            collapsedByDefault = false
                        )
                    )
                }
            }

            // Пропускаем пустую строку-разделитель между заголовками и телом
            if (cursor >= lines.size || lines[cursor].trim().isNotEmpty()) continue
            while (cursor < lines.size && lines[cursor].trim().isEmpty()) {
                cursor++
            }

            // Тело запроса
            val bodyStartLine = cursor
            while (cursor < lines.size) {
                val trimmed = lines[cursor].trim()
                if (trimmed.startsWith("###") ||
                    SCRIPT_OPEN_REGEX.containsMatchIn(trimmed) ||
                    HttpParser.isRequestStartLine(trimmed)
                ) {
                    break
                }
                cursor++
            }

            var bodyEndLine = cursor - 1
            while (bodyEndLine > bodyStartLine && lines[bodyEndLine].isBlank()) {
                bodyEndLine--
            }

            if (bodyEndLine > bodyStartLine) {
                val firstBodyTrimmed = lines[bodyStartLine].trim()
                val bodyLineCount = bodyEndLine - bodyStartLine + 1
                val placeholder = buildBodyPlaceholder(methodUpper, firstBodyTrimmed, lines, bodyStartLine, bodyEndLine, bodyLineCount)

                val foldStart = lineEndOffsets[bodyStartLine]
                val foldEnd = lineEndOffsets[bodyEndLine]
                if (foldEnd > foldStart) {
                    regions.add(
                        HttpFoldingRegion(
                            textRange = TextRange(foldStart, foldEnd),
                            placeholderText = placeholder,
                            collapsedByDefault = false
                        )
                    )
                }
            }
        }

        return regions.sortedBy { it.textRange.startOffset }
    }

    private fun buildBodyPlaceholder(
        methodUpper: String,
        firstBodyTrimmed: String,
        lines: List<String>,
        bodyStartLine: Int,
        bodyEndLine: Int,
        bodyLineCount: Int
    ): String {
        if (methodUpper == "WS" || methodUpper == "WEBSOCKET") {
            val separators = (bodyStartLine..bodyEndLine).count { lines[it].trim().startsWith("===") }
            if (separators > 0) {
                return " ... (${separators + 1} WebSocket frames)"
            }
        }

        return when {
            firstBodyTrimmed == "{" -> " ... }"
            firstBodyTrimmed.startsWith("{") -> " ... }"
            firstBodyTrimmed == "[" -> " ... ]"
            firstBodyTrimmed.startsWith("[") -> " ... ]"
            methodUpper == "GRAPHQL" || firstBodyTrimmed.startsWith("query") || firstBodyTrimmed.startsWith("mutation") ->
                " ... } ($bodyLineCount lines)"
            else -> " ... ($bodyLineCount lines)"
        }
    }
}
