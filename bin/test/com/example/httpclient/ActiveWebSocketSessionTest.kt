package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList

class ActiveWebSocketSessionTest {

    private class StubWebSocket : WebSocket {
        val sentTexts = mutableListOf<String>()
        var closedWithCode: Int? = null
        var closedWithReason: String? = null

        override fun sendText(data: CharSequence, last: Boolean): CompletableFuture<WebSocket> {
            sentTexts.add(data.toString())
            return CompletableFuture.completedFuture(this)
        }

        override fun sendBinary(data: ByteBuffer, last: Boolean): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)

        override fun sendPing(message: ByteBuffer): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)

        override fun sendPong(message: ByteBuffer): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)

        override fun sendClose(statusCode: Int, reason: String): CompletableFuture<WebSocket> {
            closedWithCode = statusCode
            closedWithReason = reason
            return CompletableFuture.completedFuture(this)
        }

        override fun request(n: Long) = Unit
        override fun getSubprotocol(): String = ""
        override fun isOutputClosed(): Boolean = closedWithCode != null
        override fun isInputClosed(): Boolean = closedWithCode != null
        override fun abort() {
            closedWithCode = 1006
        }
    }

    @Test
    fun `should send interactive frames with variable interpolation, update transcript and close cleanly`() {
        val stubWs = StubWebSocket()
        val stateNotifications = mutableListOf<Boolean>()

        val session = ActiveWebSocketSession(
            id = "ws-test-1",
            url = "wss://api.example.com/ws",
            request = ParsedHttpRequest(method = "WS", url = "wss://api.example.com/ws", headers = emptyMap(), body = null),
            webSocket = stubWs,
            variables = mapOf("channel" to "orders-live"),
            initialHeaderBlock = "HTTP/1.1 101 Switching Protocols",
            transcriptLines = CopyOnWriteArrayList(listOf("[12:00:00.000] CONNECTED to wss://api.example.com/ws")),
            onStateChanged = { s -> stateNotifications.add(s.isOpen) }
        )

        assertTrue(session.isOpen)

        val result = session.sendInteractiveFrame("""{"subscribe": "{{channel}}"}""")
        assertTrue(result.isSuccess)
        assertEquals("""{"subscribe": "orders-live"}""", result.getOrNull())
        assertEquals(listOf("""{"subscribe": "orders-live"}"""), stubWs.sentTexts)
        assertEquals(1, session.sentFramesCount)

        val transcriptAfterSend = session.renderFullTranscript()
        assertTrue(transcriptAfterSend.contains("X-WebSocket-Status: OPEN (Interactive)"))
        assertTrue(transcriptAfterSend.contains(">>> [Interactive #1] {\"subscribe\": \"orders-live\"}"))

        // Закрываем сессию со стороны клиента
        session.closeByClient("User clicked Disconnect")
        assertFalse(session.isOpen)
        assertEquals(WebSocket.NORMAL_CLOSURE, stubWs.closedWithCode)
        assertEquals("User clicked Disconnect", stubWs.closedWithReason)

        // Повторная отправка после закрытия возвращает ошибку
        val afterCloseResult = session.sendInteractiveFrame("""{"ping": 1}""")
        assertTrue(afterCloseResult.isFailure)
        assertTrue(session.renderFullTranscript().contains("X-WebSocket-Status: CLOSED"))
    }
}
