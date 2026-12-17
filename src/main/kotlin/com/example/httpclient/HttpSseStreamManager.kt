package com.example.httpclient

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.stream.Stream

class ActiveSseStream(
    val streamId: String,
    val request: ParsedHttpRequest,
    private val project: Project,
    private val historyEntry: HttpHistoryEntry
) {
    private val stopped = AtomicBoolean(false)
    private val logBuffer = StringBuilder()
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    @Volatile
    private var activeLineStream: Stream<String>? = null

    var eventsCount: Int = 0
        private set

    var totalBytesReceived: Long = 0L
        private set

    val isRunning: Boolean
        get() = !stopped.get()

    fun attachLineStream(stream: Stream<String>) {
        this.activeLineStream = stream
    }

    @Synchronized
    fun setHeaderSection(headerBlock: String) {
        logBuffer.setLength(0)
        logBuffer.append(headerBlock)
        historyEntry.formattedOutput = logBuffer.toString()
        refreshUi()
    }

    @Synchronized
    fun appendEvent(eventName: String?, eventId: String?, dataLines: List<String>) {
        if (stopped.get()) return
        eventsCount++
        val payload = dataLines.joinToString("\n")
        totalBytesReceived += payload.toByteArray(StandardCharsets.UTF_8).size.toLong()
        historyEntry.responseSizeBytes = totalBytesReceived

        val ts = LocalTime.now().format(timeFmt)
        val metaParts = buildList {
            if (!eventName.isNullOrBlank() && eventName != "message") add("event=$eventName")
            if (!eventId.isNullOrBlank()) add("id=$eventId")
        }
        val metaSuffix = if (metaParts.isNotEmpty()) " (${metaParts.joinToString(", ")})" else ""

        logBuffer.appendLine("[$ts] #$eventsCount$metaSuffix:")
        logBuffer.appendLine(payload)
        logBuffer.appendLine()

        historyEntry.formattedOutput = logBuffer.toString()
        historyEntry.rawBody = buildString {
            if (!historyEntry.rawBody.isNullOrEmpty()) {
                append(historyEntry.rawBody)
                append('\n')
            }
            append(payload)
        }
        refreshUi()
    }

    @Synchronized
    fun appendStatusLine(message: String) {
        val ts = LocalTime.now().format(timeFmt)
        logBuffer.appendLine("[$ts] $message")
        historyEntry.formattedOutput = logBuffer.toString()
        refreshUi()
    }

    fun stop(reason: String = "Stream closed by user") {
        if (stopped.compareAndSet(false, true)) {
            appendStatusLine("// [SSE STOPPED] $reason (events: $eventsCount, total: ${HttpSizeFormatter.formatBytes(totalBytesReceived)})")
            try {
                activeLineStream?.close()
            } catch (_: Exception) {
            } finally {
                HttpSseStreamManager.unregister(streamId)
            }
        }
    }

    fun markCompleted() {
        if (stopped.compareAndSet(false, true)) {
            appendStatusLine("// [SSE COMPLETED] Server closed stream (events: $eventsCount, total: ${HttpSizeFormatter.formatBytes(totalBytesReceived)})")
            HttpSseStreamManager.unregister(streamId)
        }
    }

    private fun refreshUi() {
        ApplicationManager.getApplication().invokeLater {
            HttpResponseToolWindowFactory.refreshSelectedEntryIfMatches(project, historyEntry)
        }
    }
}

object HttpSseStreamManager {

    private val streams = ConcurrentHashMap<String, ActiveSseStream>()

    fun getStream(streamId: String?): ActiveSseStream? {
        if (streamId == null) return null
        return streams[streamId]
    }

    fun unregister(streamId: String) {
        streams.remove(streamId)
    }

    fun stopAll() {
        streams.values.toList().forEach { it.stop("All streams stopped") }
        streams.clear()
    }

    fun hasSseAcceptHeader(request: ParsedHttpRequest): Boolean {
        return request.headers.entries.any { (k, v) ->
            k.equals("Accept", ignoreCase = true) && v.contains("text/event-stream", ignoreCase = true)
        }
    }

    fun executeSseStream(
        project: Project,
        client: HttpClient,
        httpRequest: HttpRequest,
        parsedRequest: ParsedHttpRequest,
        startTimeMs: Long,
        indicator: ProgressIndicator?
    ) {
        val streamId = UUID.randomUUID().toString()
        val entry = HttpHistoryEntry(
            request = parsedRequest,
            statusCode = null,
            elapsedMs = 0L,
            formattedOutput = "// Connecting to SSE stream ${parsedRequest.url}...\n",
            sseStreamId = streamId
        )

        val session = ActiveSseStream(streamId, parsedRequest, project, entry)
        streams[streamId] = session
        HttpResponseToolWindowFactory.addHistoryEntry(project, entry)

        try {
            val response = client.send(httpRequest, HttpResponse.BodyHandlers.ofLines())
            val handshakeMs = System.currentTimeMillis() - startTimeMs
            entry.statusCode = response.statusCode()
            entry.elapsedMs = handshakeMs

            val headerBlock = buildString {
                appendLine("// ${parsedRequest.method} ${parsedRequest.url}")
                appendLine("// HTTP/1.1 ${response.statusCode()} (handshake: ${handshakeMs} ms) [SSE STREAM]")
                response.headers().map().forEach { (k, values) ->
                    appendLine("$k: ${values.joinToString(", ")}")
                }
                appendLine()
            }
            session.setHeaderSection(headerBlock)

            if (response.statusCode() !in 200..299) {
                val errorLines = response.body().use { it.toList() }
                if (errorLines.isNotEmpty()) {
                    session.appendStatusLine(errorLines.joinToString("\n"))
                }
                session.markCompleted()
                return
            }

            // Построчный разбор стандарта W3C Server-Sent Events
            response.body().use { lineStream ->
                session.attachLineStream(lineStream)

                var currentEvent: String? = null
                var currentId: String? = null
                val dataBuffer = mutableListOf<String>()

                val iterator = lineStream.iterator()
                while (iterator.hasNext() && session.isRunning) {
                    if (indicator?.isCanceled == true) {
                        session.stop("Cancelled from IDE progress bar")
                        return
                    }

                    val line = iterator.next()

                    // Пустая строка завершает текущее SSE-событие
                    if (line.isEmpty()) {
                        if (dataBuffer.isNotEmpty() || currentEvent != null || currentId != null) {
                            session.appendEvent(currentEvent, currentId, dataBuffer.toList())
                            currentEvent = null
                            currentId = null
                            dataBuffer.clear()
                        }
                        continue
                    }

                    // Строки комментариев SSE начинаются с ':' (например, ': keep-alive')
                    if (line.startsWith(":")) {
                        continue
                    }

                    val colonIdx = line.indexOf(':')
                    val field = if (colonIdx == -1) line else line.substring(0, colonIdx)
                    val rawValue = if (colonIdx == -1) "" else {
                        val afterColon = line.substring(colonIdx + 1)
                        if (afterColon.startsWith(" ")) afterColon.substring(1) else afterColon
                    }

                    when (field) {
                        "event" -> currentEvent = rawValue
                        "data" -> dataBuffer.add(rawValue)
                        "id" -> if (!rawValue.contains('\u0000')) currentId = rawValue
                        "retry" -> Unit
                    }
                }

                // Сбрасываем остаток буфера, если поток закрылся без завершающей пустой строки
                if (dataBuffer.isNotEmpty() && session.isRunning) {
                    session.appendEvent(currentEvent, currentId, dataBuffer.toList())
                }
            }

            session.markCompleted()
        } catch (e: Exception) {
            if (session.isRunning) {
                session.appendStatusLine("// [SSE ERROR] ${e.javaClass.simpleName}: ${e.message}")
                unregister(streamId)
            }
        }
    }
}
