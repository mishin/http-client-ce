package com.example.httpclient

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

object HttpWebSocketExecutor {

    private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

    /**
     * Выполняет WebSocket-сессию: подключается, последовательно отправляет все фреймы (разделённые ===)
     * с заданной задержкой между ними, собирает ответы сервера и корректно закрывает соединение.
     */
    fun executeSession(
        project: Project,
        request: ParsedHttpRequest,
        variables: Map<String, String>,
        sourceFile: VirtualFile? = null
    ): HttpHistoryEntry {
        val settings = HttpClientSettingsState.getInstance()
        val startNanos = System.nanoTime()
        val frames = WebSocketScriptParser.parseFrames(
            rawBody = request.body,
            defaultDelayMs = settings.wsDefaultFrameDelayMs
        )

        val transcript = CopyOnWriteArrayList<String>()
        val closedFuture = CompletableFuture<Int>()

        return try {
            val client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(settings.connectTimeoutSeconds.coerceAtLeast(1).toLong()))
                .build()

            val wsBuilder = client.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(settings.connectTimeoutSeconds.coerceAtLeast(1).toLong()))

            for ((k, v) in request.headers) {
                wsBuilder.header(k, v)
            }

            val listener = object : WebSocket.Listener {
                private val textAccumulator = StringBuilder()

                override fun onOpen(webSocket: WebSocket) {
                    transcript.add("[${nowStr()}] CONNECTED to ${request.url}")
                    webSocket.request(1)
                }

                override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                    textAccumulator.append(data)
                    if (last) {
                        val fullMsg = textAccumulator.toString()
                        textAccumulator.setLength(0)
                        transcript.add("[${nowStr()}] <<< $fullMsg")
                    }
                    webSocket.request(1)
                    return null
                }

                override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
                    transcript.add("[${nowStr()}] CLOSED ($statusCode ${reason.ifEmpty { "Normal Closure" }})")
                    closedFuture.complete(statusCode)
                    return null
                }

                override fun onError(webSocket: WebSocket, error: Throwable) {
                    transcript.add("[${nowStr()}] ERROR: ${error.message}")
                    closedFuture.completeExceptionally(error)
                }
            }

            val ws = wsBuilder.buildAsync(URI.create(request.url.trim()), listener)
                .get(settings.connectTimeoutSeconds.coerceAtLeast(1).toLong(), TimeUnit.SECONDS)

            // Последовательно отправляем серию фреймов с задержкой
            for (frame in frames) {
                if (frame.delayBeforeSendMs > 0L) {
                    transcript.add("[${nowStr()}] ... waiting ${frame.delayBeforeSendMs} ms before frame #${frame.index} ...")
                    Thread.sleep(frame.delayBeforeSendMs)
                }

                // Вычисляем {{var}}, {{$uuid}}, {{$timestamp}} заново для каждого фрейма
                val resolvedPayload = HttpVariableResolver.resolveText(frame.payloadTemplate, variables)
                ws.sendText(resolvedPayload, true).get(10, TimeUnit.SECONDS)
                transcript.add("[${nowStr()}] >>> [Frame #${frame.index}] $resolvedPayload")
            }

            // Даём серверу время прислать асинхронные ответы на последний фрейм
            val listenMs = settings.wsListenAfterSendMs.coerceAtLeast(100L)
            if (!closedFuture.isDone) {
                runCatching { closedFuture.get(listenMs, TimeUnit.MILLISECONDS) }
            }

            if (!closedFuture.isDone) {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "Client finished sending ${frames.size} frame(s)")
                    .get(3, TimeUnit.SECONDS)
            }

            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
            val fullLog = buildString {
                appendLine("HTTP/1.1 101 Switching Protocols")
                appendLine("X-WebSocket-Frames-Sent: ${frames.size}")
                appendLine()
                transcript.forEach { appendLine(it) }
            }.trimEnd()

            HttpHistoryEntry(
                request = request,
                statusCode = 101,
                elapsedMs = elapsedMs,
                formattedOutput = fullLog,
                responseSizeBytes = fullLog.toByteArray().size.toLong()
            )
        } catch (ex: Exception) {
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
            val errorLog = buildString {
                appendLine("// WebSocket session failed: ${ex.message}")
                if (transcript.isNotEmpty()) {
                    appendLine()
                    transcript.forEach { appendLine(it) }
                }
            }.trimEnd()

            HttpHistoryEntry(
                request = request,
                statusCode = null,
                elapsedMs = elapsedMs,
                formattedOutput = errorLog,
                responseSizeBytes = 0L
            )
        }
    }

    private fun nowStr(): String = TIME_FMT.format(Instant.now())
}
