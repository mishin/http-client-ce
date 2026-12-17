package com.example.httpclient

data class WebSocketOutboundFrame(
    val index: Int,
    val payloadTemplate: String,
    val delayBeforeSendMs: Long
)

object WebSocketScriptParser {

    private val SEPARATOR_LINE_REGEX = Regex(
        """^===\s*(?:wait\s+)?(?:(\d+(?:\.\d+)?)\s*(ms|s|sec|seconds)?)?\s*$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Разбирает тело WS-запроса на упорядоченную серию исходящих фреймов, разделённых строками `===`.
     *
     * Примеры разделителей:
     * - `===` -> задержка defaultDelayMs
     * - `=== wait 500ms` или `=== 500ms` -> 500 мс
     * - `=== wait 2s` или `=== 1.5s` -> 2000 / 1500 мс
     * - `=== wait 0` -> 0 мс
     */
    fun parseFrames(rawBody: String?, defaultDelayMs: Long = 200L): List<WebSocketOutboundFrame> {
        if (rawBody.isNullOrBlank()) return emptyList()

        val normalizedLines = rawBody.replace("\r\n", "\n").lines()
        val frames = mutableListOf<WebSocketOutboundFrame>()
        val currentChunkLines = mutableListOf<String>()
        var nextDelayMs = 0L

        fun flushCurrentChunk() {
            val payload = currentChunkLines.joinToString("\n").trim()
            currentChunkLines.clear()
            if (payload.isNotEmpty()) {
                frames.add(
                    WebSocketOutboundFrame(
                        index = frames.size + 1,
                        payloadTemplate = payload,
                        delayBeforeSendMs = if (frames.isEmpty()) 0L else nextDelayMs
                    )
                )
            }
        }

        for (line in normalizedLines) {
            val trimmed = line.trim()
            val sepMatch = if (trimmed.startsWith("===")) SEPARATOR_LINE_REGEX.matchEntire(trimmed) else null

            if (sepMatch != null) {
                flushCurrentChunk()
                nextDelayMs = parseDelayFromMatch(sepMatch, defaultDelayMs)
            } else {
                currentChunkLines.add(line)
            }
        }

        flushCurrentChunk()
        return frames
    }

    private fun parseDelayFromMatch(match: MatchResult, defaultDelayMs: Long): Long {
        val numberStr = match.groupValues[1]
        if (numberStr.isEmpty()) {
            return defaultDelayMs.coerceAtLeast(0L)
        }
        val numericVal = numberStr.toDoubleOrNull() ?: return defaultDelayMs.coerceAtLeast(0L)
        val unit = match.groupValues[2].lowercase()

        val millis = when (unit) {
            "s", "sec", "seconds" -> (numericVal * 1000.0).toLong()
            else -> numericVal.toLong()
        }
        return millis.coerceAtLeast(0L)
    }
}
