package com.example.httpclient

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import java.net.http.WebSocket
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

interface WebSocketSessionListener {
    fun onSessionUpdated(session: ActiveWebSocketSession)
}

class ActiveWebSocketSession(
    val id: String,
    val url: String,
    val request: ParsedHttpRequest,
    val webSocket: WebSocket,
    val variables: Map<String, String>,
    private val initialHeaderBlock: String,
    private val transcriptLines: CopyOnWriteArrayList<String>,
    private val onStateChanged: (ActiveWebSocketSession) -> Unit
) {
    @Volatile
    var isOpen: Boolean = true
        private set

    @Volatile
    var sentFramesCount: Int = 0
        private set


    val isConnected: Boolean
        get() = isOpen

    fun sendTextFrame(text: String) {
        sendInteractiveFrame(text)
    }

    fun sendPing() {
        if (!isOpen) return
        runCatching {
            webSocket.sendPing(java.nio.ByteBuffer.wrap("ping".toByteArray())).get(5, TimeUnit.SECONDS)
            appendLine("[${HttpWebSocketSessionManager.nowTimestamp()}] >>> [PING]")
        }
    }

    fun closeSession() {
        closeByClient()
    }

    fun incrementSentCount() {
        sentFramesCount++
    }

    fun appendLine(line: String) {
        transcriptLines.add(line)
        onStateChanged(this)
    }

    /**
     * Отправляет дополнительный текстовый фрейм в открытый WebSocket с подстановкой {{var}} и {{$uuid}}.
     */
    fun sendInteractiveFrame(rawPayloadTemplate: String): Result<String> {
        if (!isOpen) {
            return Result.failure(IllegalStateException("WebSocket session is already closed."))
        }
        return runCatching {
            val resolvedPayload = HttpVariableResolver.resolveText(rawPayloadTemplate, variables)
            webSocket.sendText(resolvedPayload, true).get(10, TimeUnit.SECONDS)
            sentFramesCount++
            appendLine("[${HttpWebSocketSessionManager.nowTimestamp()}] >>> [Interactive #$sentFramesCount] $resolvedPayload")
            resolvedPayload
        }
    }

    /**
     * Корректно закрывает активное WebSocket-соединение со стороны клиента.
     */
    fun closeByClient(reason: String = "Closed by user from HTTP Response tool window") {
        if (!isOpen) return
        isOpen = false
        runCatching {
            webSocket.sendClose(WebSocket.NORMAL_CLOSURE, reason).get(3, TimeUnit.SECONDS)
        }
        appendLine("[${HttpWebSocketSessionManager.nowTimestamp()}] CLOSED BY CLIENT ($reason)")
    }

    fun markClosedExternally(statusCode: Int, reason: String) {
        if (!isOpen) return
        isOpen = false
        appendLine("[${HttpWebSocketSessionManager.nowTimestamp()}] CLOSED ($statusCode ${reason.ifEmpty { "Normal Closure" }})")
    }

    fun markError(errorMessage: String?) {
        isOpen = false
        appendLine("[${HttpWebSocketSessionManager.nowTimestamp()}] ERROR: ${errorMessage ?: "Unknown WebSocket error"}")
    }

    fun renderFullTranscript(): String {
        return buildString {
            appendLine(initialHeaderBlock.trimEnd())
            appendLine("X-WebSocket-Status: ${if (isOpen) "OPEN (Interactive)" else "CLOSED"}")
            appendLine("X-WebSocket-Frames-Sent: $sentFramesCount")
            appendLine()
            transcriptLines.forEach { appendLine(it) }
        }.trimEnd()
    }
}

object HttpWebSocketSessionManager {

    private val SESSION_HOLDER_KEY =
        Key.create<SessionHolder>("http.client.ce.active.websocket.session")

    private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
        .withZone(ZoneId.systemDefault())

    private class SessionHolder {
        @Volatile
        var activeSession: ActiveWebSocketSession? = null
        val listeners = CopyOnWriteArrayList<WebSocketSessionListener>()
    }

    private fun getHolder(project: Project): SessionHolder {
        var holder = project.getUserData(SESSION_HOLDER_KEY)
        if (holder == null) {
            holder = SessionHolder()
            project.putUserData(SESSION_HOLDER_KEY, holder)
        }
        return holder
    }


    private val sessionsById = java.util.concurrent.ConcurrentHashMap<String, ActiveWebSocketSession>()

    fun getSession(sessionId: String?): ActiveWebSocketSession? =
        if (sessionId == null) null else sessionsById[sessionId]

    fun getActiveSession(project: Project): ActiveWebSocketSession? =
        getHolder(project).activeSession

    fun registerSession(project: Project, session: ActiveWebSocketSession) {
        val holder = getHolder(project)
        // Если предыдущая интерактивная сессия ещё открыта — закрываем её перед запуском новой
        holder.activeSession?.takeIf { it.isOpen && it.id != session.id }?.closeByClient("Replaced by new WebSocket session")
        sessionsById[session.id] = session
        holder.activeSession = session
        notifyListeners(project, session)
    }

    fun addListener(project: Project, listener: WebSocketSessionListener) {
        getHolder(project).listeners.add(listener)
    }

    fun removeListener(project: Project, listener: WebSocketSessionListener) {
        getHolder(project).listeners.remove(listener)
    }

    fun notifyListeners(project: Project, session: ActiveWebSocketSession) {
        if (project.isDisposed) return
        val listeners = getHolder(project).listeners
        ApplicationManager.getApplication().invokeLater {
            if (!project.isDisposed) {
                for (listener in listeners) {
                    listener.onSessionUpdated(session)
                }
            }
        }
    }

    internal fun nowTimestamp(): String = TIME_FMT.format(Instant.now())
}
