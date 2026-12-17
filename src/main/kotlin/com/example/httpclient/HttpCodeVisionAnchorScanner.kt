package com.example.httpclient

import com.intellij.openapi.util.TextRange

data class HttpRequestVisionAnchor(
    val lineNumber: Int,
    val lineRange: TextRange,
    val method: String,
    val url: String
)

object HttpCodeVisionAnchorScanner {

    /**
     * Находит все строки старта запросов (GET, POST, GRAPHQL, GRPC, WS и др.) в тексте .http файла
     * и возвращает их номера строк и диапазоны смещений в документе.
     */
    fun scanRequestAnchors(documentText: String): List<HttpRequestVisionAnchor> {
        if (documentText.isBlank()) return emptyList()

        val startLines = HttpParser.findAllRequestStartLines(documentText)
        if (startLines.isEmpty()) return emptyList()

        val lines = documentText.lines()
        val lineStartOffsets = IntArray(lines.size)
        var runningOffset = 0
        for (i in lines.indices) {
            lineStartOffsets[i] = runningOffset
            runningOffset += lines[i].length + 1
        }

        val anchors = ArrayList<HttpRequestVisionAnchor>(startLines.size)
        for (lineIdx in startLines) {
            if (lineIdx !in lines.indices) continue
            val rawLine = lines[lineIdx]
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            val leadingSpaces = rawLine.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            val startOffset = lineStartOffsets[lineIdx] + leadingSpaces
            val endOffset = (lineStartOffsets[lineIdx] + rawLine.trimEnd().length).coerceAtLeast(startOffset)

            val parts = trimmed.split(Regex("\\s+"), limit = 2)
            val method = parts[0].uppercase()
            val url = parts.getOrElse(1) { "" }.trim()

            anchors.add(
                HttpRequestVisionAnchor(
                    lineNumber = lineIdx,
                    lineRange = TextRange(startOffset, endOffset),
                    method = method,
                    url = url
                )
            )
        }
        return anchors
    }
}
