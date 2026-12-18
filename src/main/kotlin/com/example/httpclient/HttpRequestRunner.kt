package com.example.httpclient

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

object HttpRequestRunner {
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(15))
        .build()

    fun execute(project: Project, request: ParsedHttpRequest, baseDirPath: String? = null) {
        object : Task.Backgroundable(project, "Executing ${request.method} ${request.url}", true) {
            override fun run(indicator: ProgressIndicator) {
                val startTime = System.currentTimeMillis()
                try {
                    val builder = HttpRequest.newBuilder()
                        .uri(URI.create(request.url))
                        .timeout(Duration.ofSeconds(30))

                    request.headers.forEach { (k, v) ->
                        builder.header(k, v)
                    }

                    val bodyPublisher = if (request.body != null) {
                        HttpRequest.BodyPublishers.ofString(request.body)
                    } else {
                        HttpRequest.BodyPublishers.noBody()
                    }

                    builder.method(request.method, bodyPublisher)

                    val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
                    val elapsedMs = System.currentTimeMillis() - startTime

                    val scriptReport = request.postScript?.let { script ->
                        HttpResponseScriptRunner.runScript(
                            project = project,
                            script = script,
                            statusCode = response.statusCode(),
                            headers = response.headers().map(),
                            rawBody = response.body()
                        )
                    }

                    val formattedOutput = buildString {
                        appendLine("// ${request.method} ${request.url}")
                        appendLine("// HTTP/1.1 ${response.statusCode()} (${elapsedMs} ms)")

                        if (scriptReport != null) {
                            if (scriptReport.testResults.isNotEmpty()) {
                                appendLine("// Tests:")
                                scriptReport.testResults.forEach { (name, passed) ->
                                    appendLine("//   ${if (passed) "[PASS]" else "[FAIL]"} $name")
                                }
                            }
                            if (scriptReport.logs.isNotEmpty()) {
                                appendLine("// Console:")
                                scriptReport.logs.forEach { line -> appendLine("//   $line") }
                            }
                            if (scriptReport.error != null) {
                                appendLine("// Script Error: ${scriptReport.error}")
                            }
                        }

                        appendLine()
                        response.headers().map().forEach { (k, values) ->
                            if (!k.startsWith(":")) {
                                appendLine("$k: ${values.joinToString(", ")}")
                            }
                        }
                        appendLine()
                        appendLine(prettyPrintJsonIfPossible(response.body()))
                    }

                    val entry = HttpHistoryEntry(
                        request = request,
                        statusCode = response.statusCode(),
                        elapsedMs = elapsedMs,
                        formattedOutput = formattedOutput
                    )
                    recordAndShow(project, entry)
                } catch (e: Exception) {
                    val elapsedMs = System.currentTimeMillis() - startTime
                    val errorOutput = buildString {
                        appendLine("// FAILED: ${request.method} ${request.url}")
                        appendLine("// Error: ${e.javaClass.simpleName}: ${e.message}")
                    }
                    val entry = HttpHistoryEntry(
                        request = request,
                        statusCode = null,
                        elapsedMs = elapsedMs,
                        formattedOutput = errorOutput
                    )
                    recordAndShow(project, entry)
                }
            }
        }.queue()
    }

    private fun recordAndShow(project: Project, entry: HttpHistoryEntry) {
        ApplicationManager.getApplication().invokeLater {
            val toolWindow = ToolWindowManager.getInstance(project).getToolWindow("HTTP Response")
            toolWindow?.show {
                HttpResponseToolWindowFactory.addHistoryEntry(project, entry)
            }
        }
    }

    private fun prettyPrintJsonIfPossible(body: String): String {
        val trimmed = body.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return body
        return buildString {
            var indent = 0
            var inQuotes = false
            var escape = false
            for (ch in trimmed) {
                if (escape) {
                    append(ch)
                    escape = false
                    continue
                }
                if (ch == '\\' && inQuotes) {
                    append(ch)
                    escape = true
                    continue
                }
                if (ch == '"') {
                    inQuotes = !inQuotes
                    append(ch)
                    continue
                }
                if (!inQuotes) {
                    when (ch) {
                        '{', '[' -> {
                            append(ch).append('\n')
                            indent += 2
                            append(" ".repeat(indent))
                        }
                        '}', ']' -> {
                            append('\n')
                            indent = (indent - 2).coerceAtLeast(0)
                            append(" ".repeat(indent)).append(ch)
                        }
                        ',' -> {
                            append(ch).append('\n')
                            append(" ".repeat(indent))
                        }
                        ':' -> append(": ")
                        else -> if (!ch.isWhitespace()) append(ch)
                    }
                } else {
                    append(ch)
                }
            }
        }
    }

        fun executeAllInFile(
        project: Project,
        documentText: String,
        virtualFile: com.intellij.openapi.vfs.VirtualFile?
    ) {
        val startLines = HttpParser.findAllRequestStartLines(documentText)
        val baseDirPath = virtualFile?.parent?.path
        for (line in startLines) {
            val combinedVars = LinkedHashMap(
                HttpEnvironmentService.getVariablesForSelectedEnvironment(project, virtualFile)
            ).apply {
                putAll(HttpGlobalVariablesService.getAll(project))
            }
            val parsed = HttpParser.parseAtLine(documentText, line, combinedVars) ?: continue
            val withAuth = HttpEnvironmentService.applyEnvironmentSecurityAuth(project, virtualFile, parsed)
            execute(project, withAuth, baseDirPath)
        }
    }


    fun executeAsync(
        project: Project,
        request: ParsedHttpRequest,
        virtualFile: com.intellij.openapi.vfs.VirtualFile? = null
    ) {
        execute(project, request, virtualFile?.parent?.path)
    }

    fun applyEnvironmentSecurityAuth(
        project: Project,
        contextFile: com.intellij.openapi.vfs.VirtualFile?,
        request: ParsedHttpRequest
    ): ParsedHttpRequest {
        return HttpEnvironmentService.applyEnvironmentSecurityAuth(project, contextFile, request)
    }
}
