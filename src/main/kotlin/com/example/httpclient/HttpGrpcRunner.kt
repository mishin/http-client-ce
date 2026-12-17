package com.example.httpclient

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import java.io.File
import java.nio.charset.StandardCharsets

data class ParsedGrpcTarget(
    val hostPort: String,
    val fullMethodName: String,
    val usePlaintext: Boolean
)

object HttpGrpcRunner {

    fun isGrpcRequest(request: ParsedHttpRequest): Boolean {
        val m = request.method.uppercase()
        val u = request.url.lowercase()
        return m == "GRPC" || u.startsWith("grpc://") || u.startsWith("grpcs://")
    }

    /**
     * Разбирает URL вида:
     * - localhost:9090/helloworld.Greeter/SayHello
     * - grpc://localhost:9090/helloworld.Greeter/SayHello
     * - grpcs://api.example.com/pkg.OrderService/CreateOrder
     */
    internal fun parseGrpcTarget(rawUrl: String, headers: Map<String, String>): ParsedGrpcTarget {
        val trimmed = rawUrl.trim()
        val explicitScheme = when {
            trimmed.startsWith("grpcs://", ignoreCase = true) -> "grpcs"
            trimmed.startsWith("grpc://", ignoreCase = true) -> "grpc"
            trimmed.startsWith("https://", ignoreCase = true) -> "grpcs"
            trimmed.startsWith("http://", ignoreCase = true) -> "grpc"
            else -> null
        }

        val withoutScheme = trimmed.substringAfter("://", trimmed)
        val slashIndex = withoutScheme.indexOf('/')
        if (slashIndex == -1 || slashIndex == withoutScheme.lastIndex) {
            throw IllegalArgumentException(
                "Invalid gRPC target '$rawUrl'. Expected format: host:port/package.Service/Method"
            )
        }

        val rawAuthority = withoutScheme.substring(0, slashIndex).trim()
        val methodPath = withoutScheme.substring(slashIndex + 1).trim().trimStart('/')
        if (!methodPath.contains('/')) {
            throw IllegalArgumentException(
                "Invalid gRPC method '$methodPath'. Expected 'package.Service/Method'"
            )
        }

        val hostPort = if (rawAuthority.contains(':')) {
            rawAuthority
        } else {
            val defaultPort = if (explicitScheme == "grpcs") 443 else 9090
            "$rawAuthority:$defaultPort"
        }

        val tlsHeaderOverride = headers.entries
            .firstOrNull { it.key.equals("X-Grpc-Tls", ignoreCase = true) }
            ?.value?.trim()?.lowercase()

        val usePlaintext = when {
            tlsHeaderOverride == "true" -> false
            tlsHeaderOverride == "false" -> true
            explicitScheme == "grpcs" -> false
            explicitScheme == "grpc" -> true
            hostPort.endsWith(":443") -> false
            else -> true
        }

        return ParsedGrpcTarget(
            hostPort = hostPort,
            fullMethodName = methodPath,
            usePlaintext = usePlaintext
        )
    }

    /**
     * Формирует аргументы командной строки grpcurl для вызова gRPC-метода
     */
    internal fun buildGrpcurlCommandLine(
        grpcurlExecutable: String,
        target: ParsedGrpcTarget,
        request: ParsedHttpRequest,
        settings: HttpClientSettingsState,
        baseDirPath: String?
    ): GeneralCommandLine {
        val cmd = GeneralCommandLine(grpcurlExecutable)
            .withCharset(StandardCharsets.UTF_8)

        if (baseDirPath != null) {
            val workDir = File(baseDirPath)
            if (workDir.isDirectory) {
                cmd.withWorkDirectory(workDir)
            }
        }

        if (target.usePlaintext) {
            cmd.addParameter("-plaintext")
        } else if (settings.trustAllCertificates) {
            cmd.addParameter("-insecure")
        }

        // Таймаут соединения и запроса
        cmd.addParameter("-connect-timeout")
        cmd.addParameter(settings.connectTimeoutSeconds.coerceAtLeast(1).toString())
        cmd.addParameter("-max-time")
        cmd.addParameter(settings.requestTimeoutSeconds.coerceAtLeast(1).toString())

        // Опциональный локальный .proto файл (если на сервере отключён Server Reflection)
        val protoFile = request.headers.entries
            .firstOrNull { it.key.equals("X-Proto-File", ignoreCase = true) }
            ?.value?.trim()
        if (!protoFile.isNullOrEmpty()) {
            val resolvedProto = File(protoFile)
            if (resolvedProto.parentFile != null && resolvedProto.parentFile.exists()) {
                cmd.addParameter("-import-path")
                cmd.addParameter(resolvedProto.parentFile.path)
            }
            cmd.addParameter("-proto")
            cmd.addParameter(protoFile)
        }

        // Передача HTTP-заголовков как gRPC metadata
        val ignoredMetaHeaders = setOf("content-type", "x-proto-file", "x-grpc-tls", "x-request-type")
        for ((k, v) in request.headers) {
            if (k.lowercase() in ignoredMetaHeaders) continue
            cmd.addParameter("-H")
            cmd.addParameter("$k: $v")
        }

        // Передача JSON-тела через stdin (-d @), поддержка нескольких сообщений через '==='
        val normalizedStdinPayload = normalizeGrpcStdinPayload(request.body)
        if (normalizedStdinPayload.isNotEmpty()) {
            cmd.addParameter("-d")
            cmd.addParameter("@")
        }

        cmd.addParameter(target.hostPort)
        cmd.addParameter(target.fullMethodName)

        return cmd
    }

    /**
     * Преобразует разделители '===' для client-streaming в поток JSON-объектов, понятный grpcurl -d @
     */
    internal fun normalizeGrpcStdinPayload(rawBody: String?): String {
        if (rawBody.isNullOrBlank()) return ""
        return rawBody.lines()
            .filterNot { it.trim().startsWith("===") }
            .joinToString("\n")
            .trim()
    }

    fun executeGrpcSync(
        project: Project,
        request: ParsedHttpRequest,
        baseDirPath: String?,
        indicator: ProgressIndicator?
    ): HttpHistoryEntry {
        val startTime = System.currentTimeMillis()
        val settings = HttpClientSettingsState.getInstance()

        return try {
            val target = parseGrpcTarget(request.url, request.headers)
            val executable = settings.grpcurlPath.trim().ifEmpty { "grpcurl" }
            val cmd = buildGrpcurlCommandLine(executable, target, request, settings, baseDirPath)
            val stdinPayload = normalizeGrpcStdinPayload(request.body)

            val handler = CapturingProcessHandler(cmd)
            if (stdinPayload.isNotEmpty()) {
                handler.processInput.write(stdinPayload.toByteArray(StandardCharsets.UTF_8))
                handler.processInput.flush()
            }
            handler.processInput.close()

            val timeoutMs = (settings.requestTimeoutSeconds.coerceAtLeast(1) + 2) * 1000
            val output = if (indicator != null) {
                handler.runProcessWithProgressIndicator(indicator, timeoutMs)
            } else {
                handler.runProcess(timeoutMs)
            }

            val elapsedMs = System.currentTimeMillis() - startTime
            val stdout = output.stdout.trim()
            val stderr = output.stderr.trim()
            val isSuccess = output.exitCode == 0 && !output.isTimeout && !output.isCancelled
            val statusCode = if (isSuccess) 200 else 500

            val bodyText = when {
                stdout.isNotEmpty() && stderr.isNotEmpty() -> "$stdout\n\n// stderr:\n$stderr"
                stdout.isNotEmpty() -> stdout
                stderr.isNotEmpty() -> stderr
                output.isTimeout -> "// gRPC request timed out after ${settings.requestTimeoutSeconds}s"
                else -> "{}"
            }

            val formattedOutput = buildString {
                appendLine("// GRPC ${target.hostPort}/${target.fullMethodName}")
                appendLine("// gRPC Status: ${if (isSuccess) "OK (0)" else "FAILED (exitCode=${output.exitCode})"} (${elapsedMs} ms)")
                appendLine("Content-Type: application/json")
                appendLine()
                appendLine(bodyText)
            }

            HttpHistoryEntry(
                request = request,
                statusCode = statusCode,
                elapsedMs = elapsedMs,
                formattedOutput = formattedOutput,
                rawBody = stdout.ifEmpty { bodyText },
                responseSizeBytes = bodyText.toByteArray(StandardCharsets.UTF_8).size.toLong()
            )
        } catch (e: Exception) {
            val elapsedMs = System.currentTimeMillis() - startTime
            val hint = if (e.message?.contains("Cannot run program", ignoreCase = true) == true) {
                "\n// Hint: Install 'grpcurl' (e.g. brew install grpcurl / apt install grpcurl) or set its path in Settings -> Tools -> HTTP Client CE."
            } else {
                ""
            }
            HttpHistoryEntry(
                request = request,
                statusCode = null,
                elapsedMs = elapsedMs,
                formattedOutput = "// GRPC ${request.url}\n// Execution Error: ${e.message}$hint"
            )
        }
    }
}
