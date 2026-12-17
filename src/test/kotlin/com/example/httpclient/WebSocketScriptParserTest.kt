package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WebSocketScriptParserTest {

    @Test
    fun `should split multi-frame WebSocket body by === and parse ms and second delays`() {
        val rawWsBody = """
            {"action": "auth", "token": "{{token}}"}
            ===
            {"action": "subscribe", "topic": "orders"}
            === wait 750ms
            {"action": "ping", "ts": "{{$timestamp}}"}
            === wait 1.5s
            {"action": "unsubscribe", "topic": "orders"}
            === 0ms
            {"action": "bye"}
            ===
        """.trimIndent()

        val frames = WebSocketScriptParser.parseFrames(rawWsBody, defaultDelayMs = 250L)

        assertEquals(5, frames.size)

        // Первый фрейм отправляется сразу после подключения (delay = 0)
        assertEquals(1, frames[0].index)
        assertEquals(0L, frames[0].delayBeforeSendMs)
        assertEquals("""{"action": "auth", "token": "{{token}}"}""", frames[0].payloadTemplate)

        // Разделитель === без аргументов использует defaultDelayMs (250 мс)
        assertEquals(2, frames[1].index)
        assertEquals(250L, frames[1].delayBeforeSendMs)
        assertEquals("""{"action": "subscribe", "topic": "orders"}""", frames[1].payloadTemplate)

        // === wait 750ms
        assertEquals(3, frames[2].index)
        assertEquals(750L, frames[2].delayBeforeSendMs)

        // === wait 1.5s -> 1500 мс
        assertEquals(4, frames[3].index)
        assertEquals(1500L, frames[3].delayBeforeSendMs)

        // === 0ms -> 0 мс
        assertEquals(5, frames[4].index)
        assertEquals(0L, frames[4].delayBeforeSendMs)
        assertEquals("""{"action": "bye"}""", frames[4].payloadTemplate)
    }

    @Test
    fun `should preserve multiline JSON payloads inside individual frames`() {
        val multilineFrames = """
            {
              "type": "create",
              "nested": {
                "line": "value === not a separator because not at line start"
              }
            }
            === 300ms
            {
              "type": "commit"
            }
        """.trimIndent()

        val frames = WebSocketScriptParser.parseFrames(multilineFrames, defaultDelayMs = 100L)
        assertEquals(2, frames.size)
        assertTrue(frames[0].payloadTemplate.contains("value === not a separator"))
        assertEquals(300L, frames[1].delayBeforeSendMs)
    }
}
