package com.example.httpclient

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext

class HttpHeaderCompletionContributor : CompletionContributor() {

    data class HeaderSpec(
        val name: String,
        val category: String,
        val hint: String,
        val priority: Double = 10.0
    )

    data class HeaderValueSpec(
        val value: String,
        val description: String,
        val typeLabel: String = "Value"
    )

    sealed interface HeaderCaretContext {
        data class HeaderName(
            val typedPrefix: String,
            val hasColonAfterCaret: Boolean
        ) : HeaderCaretContext

        data class HeaderValue(
            val headerName: String,
            val typedValuePrefix: String
        ) : HeaderCaretContext
    }

    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement().withLanguage(HttpLanguage.INSTANCE),
            object : CompletionProvider<CompletionParameters>() {
                override fun addCompletions(
                    parameters: CompletionParameters,
                    context: ProcessingContext,
                    result: CompletionResultSet
                ) {
                    val editor = parameters.editor
                    val doc = editor.document
                    val offset = parameters.offset

                    val caretCtx = analyzeCaretInHeadersSection(doc.text, offset) ?: return

                    when (caretCtx) {
                        is HeaderCaretContext.HeaderName -> {
                            val customResult = result.withPrefixMatcher(caretCtx.typedPrefix)
                            for (spec in STANDARD_HEADERS) {
                                val insertText = if (caretCtx.hasColonAfterCaret) spec.name else "${spec.name}: "
                                var builder = LookupElementBuilder.create(insertText)
                                    .withPresentableText(spec.name)
                                    .withIcon(AllIcons.Nodes.Property)
                                    .withTailText("  ${spec.hint}", true)
                                    .withTypeText(spec.category, true)

                                // Если после ": " есть значения для этого заголовка — сразу открываем автодополнение значений
                                if (!caretCtx.hasColonAfterCaret && hasPredefinedValuesFor(spec.name)) {
                                    builder = builder.withInsertHandler(InsertHandler<LookupElement> { ctx, _ ->
                                        com.intellij.codeInsight.AutoPopupController.getInstance(ctx.project)
                                            .scheduleAutoPopup(ctx.editor)
                                    })
                                }

                                customResult.addElement(
                                    com.intellij.codeInsight.completion.PrioritizedLookupElement.withPriority(
                                        builder,
                                        spec.priority
                                    )
                                )
                            }
                        }

                        is HeaderCaretContext.HeaderValue -> {
                            val suggestions = getValuesForHeader(caretCtx.headerName)
                            if (suggestions.isEmpty()) return

                            val customResult = result.withPrefixMatcher(caretCtx.typedValuePrefix)
                            for (valSpec in suggestions) {
                                customResult.addElement(
                                    LookupElementBuilder.create(valSpec.value)
                                        .withIcon(AllIcons.Nodes.Parameter)
                                        .withTailText("  ${valSpec.description}", true)
                                        .withTypeText(valSpec.typeLabel, true)
                                )
                            }
                        }
                    }
                }
            }
        )
    }

    companion object {

        val STANDARD_HEADERS: List<HeaderSpec> = listOf(
            HeaderSpec("Authorization", "Auth", "Bearer / Basic / ApiKey credentials", 100.0),
            HeaderSpec("Content-Type", "Content", "Media type of the request body", 99.0),
            HeaderSpec("Accept", "Negotiation", "Expected response media types", 98.0),
            HeaderSpec("Cache-Control", "Caching", "Caching directives for requests and responses", 90.0),
            HeaderSpec("User-Agent", "Client", "Client application identifier", 85.0),
            HeaderSpec("Accept-Language", "Negotiation", "Preferred natural languages", 82.0),
            HeaderSpec("Accept-Encoding", "Negotiation", "Supported content encodings (gzip, br)", 80.0),
            HeaderSpec("Cookie", "State", "HTTP cookies sent to server", 78.0),
            HeaderSpec("Origin", "CORS", "Origin scheme, host, and port", 75.0),
            HeaderSpec("Referer", "Navigation", "Address of the previous web page", 72.0),
            HeaderSpec("If-None-Match", "Conditional", "ETag for conditional GET (304 Not Modified)", 70.0),
            HeaderSpec("If-Modified-Since", "Conditional", "Timestamp for conditional GET", 68.0),
            HeaderSpec("If-Match", "Conditional", "ETag for optimistic concurrency control", 67.0),
            HeaderSpec("Idempotency-Key", "Reliability", "Unique key for safe retry of mutating requests", 66.0),
            HeaderSpec("X-Request-Id", "Tracing", "Unique request correlation identifier", 65.0),
            HeaderSpec("X-Correlation-Id", "Tracing", "Distributed trace correlation ID", 64.0),
            HeaderSpec("X-Api-Key", "Auth", "Custom API key header", 63.0),
            HeaderSpec("X-Forwarded-For", "Proxy", "Originating client IP address", 60.0),
            HeaderSpec("X-Forwarded-Proto", "Proxy", "Original protocol (http or https)", 59.0),
            HeaderSpec("X-Requested-With", "AJAX", "XMLHttpRequest / Fetch marker", 58.0),
            HeaderSpec("Connection", "Transport", "Control options for current connection", 55.0),
            HeaderSpec("Content-Encoding", "Content", "Encoding applied to request payload", 52.0),
            HeaderSpec("Content-Disposition", "Multipart", "Inline or attachment filename metadata", 50.0),
            HeaderSpec("Range", "Partial", "Byte range for partial content requests", 48.0),
            HeaderSpec("Pragma", "Legacy Cache", "HTTP/1.0 backwards-compatible cache directive", 45.0)
        )

        val COMMON_MIME_TYPES: List<HeaderValueSpec> = listOf(
            HeaderValueSpec("application/json", "JSON payload", "MIME"),
            HeaderValueSpec("application/json; charset=utf-8", "UTF-8 JSON payload", "MIME"),
            HeaderValueSpec("application/graphql+json", "GraphQL over HTTP JSON", "MIME"),
            HeaderValueSpec("application/x-www-form-urlencoded", "URL-encoded form fields", "MIME"),
            HeaderValueSpec("multipart/form-data", "Multipart file & field upload", "MIME"),
            HeaderValueSpec("application/xml", "XML document", "MIME"),
            HeaderValueSpec("text/plain", "Plain UTF-8 text", "MIME"),
            HeaderValueSpec("text/plain; charset=utf-8", "Plain text with explicit UTF-8", "MIME"),
            HeaderValueSpec("text/html", "HTML document", "MIME"),
            HeaderValueSpec("text/event-stream", "Server-Sent Events (SSE) stream", "MIME"),
            HeaderValueSpec("application/octet-stream", "Raw binary stream", "MIME"),
            HeaderValueSpec("application/pdf", "PDF document", "MIME"),
            HeaderValueSpec("application/problem+json", "RFC 9457 Problem Details JSON", "MIME"),
            HeaderValueSpec("application/vnd.api+json", "JSON:API specification media type", "MIME"),
            HeaderValueSpec("*/*", "Any media type", "MIME")
        )

        val CACHE_CONTROL_VALUES: List<HeaderValueSpec> = listOf(
            HeaderValueSpec("no-cache", "Revalidate with origin server before using cached copy", "Directive"),
            HeaderValueSpec("no-store", "Do not store any part of request or response in cache", "Directive"),
            HeaderValueSpec("max-age=0", "Treat cached response as immediately stale", "Directive"),
            HeaderValueSpec("max-age=60", "Cache fresh for 60 seconds", "Directive"),
            HeaderValueSpec("max-age=3600", "Cache fresh for 1 hour", "Directive"),
            HeaderValueSpec("must-revalidate", "Strictly enforce expiration once stale", "Directive"),
            HeaderValueSpec("no-transform", "Forbid intermediate proxies from altering payload", "Directive"),
            HeaderValueSpec("only-if-cached", "Return cached response only, without network fetch", "Directive")
        )

        val AUTHORIZATION_VALUES: List<HeaderValueSpec> = listOf(
            HeaderValueSpec("Bearer {{token}}", "Bearer JWT / OAuth2 token from variable", "Auth"),
            HeaderValueSpec("Bearer {{\$auth.token(\"default\")}}", "Bearer token from Security.Auth config", "Auth"),
            HeaderValueSpec("Basic {{\$auth.basic(\"default\")}}", "Basic credentials from Security.Auth config", "Auth"),
            HeaderValueSpec("ApiKey {{apiKey}}", "Custom API key scheme", "Auth")
        )

        fun hasPredefinedValuesFor(headerName: String): Boolean =
            getValuesForHeader(headerName).isNotEmpty()

        fun getValuesForHeader(headerName: String): List<HeaderValueSpec> {
            return when (headerName.trim().lowercase()) {
                "content-type" -> COMMON_MIME_TYPES.filterNot { it.value == "*/*" }
                "accept" -> COMMON_MIME_TYPES
                "cache-control", "pragma" -> CACHE_CONTROL_VALUES
                "authorization", "proxy-authorization" -> AUTHORIZATION_VALUES
                "accept-encoding", "content-encoding" -> listOf(
                    HeaderValueSpec("gzip, deflate, br", "Standard compressed encodings", "Encoding"),
                    HeaderValueSpec("gzip", "Gzip compression", "Encoding"),
                    HeaderValueSpec("br", "Brotli compression", "Encoding"),
                    HeaderValueSpec("zstd", "Zstandard compression", "Encoding"),
                    HeaderValueSpec("identity", "No transformation or compression", "Encoding")
                )
                "accept-language" -> listOf(
                    HeaderValueSpec("ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7", "Russian primary, English fallback", "Locale"),
                    HeaderValueSpec("en-US,en;q=0.9", "US English", "Locale"),
                    HeaderValueSpec("*", "Any language", "Locale")
                )
                "connection" -> listOf(
                    HeaderValueSpec("keep-alive", "Persistent HTTP connection", "Transport"),
                    HeaderValueSpec("close", "Close connection after response", "Transport"),
                    HeaderValueSpec("Upgrade", "Upgrade protocol (e.g. WebSocket)", "Transport")
                )
                "x-request-id", "x-correlation-id", "idempotency-key" -> listOf(
                    HeaderValueSpec("{{\$uuid}}", "Dynamic random UUID v4", "Dynamic Var")
                )
                "x-requested-with" -> listOf(
                    HeaderValueSpec("XMLHttpRequest", "Standard XHR header", "AJAX")
                )
                else -> emptyList()
            }
        }

        /**
         * Проверяет, находится ли каретка в секции заголовков HTTP/GraphQL/gRPC/WS запроса
         * (после строки старта метода и до пустой строки тела / разделителя ### / блока скрипта),
         * и определяет, заполняет ли пользователь имя заголовка или его значение после ':'.
         */
        internal fun analyzeCaretInHeadersSection(documentText: String, caretOffset: Int): HeaderCaretContext? {
            val safeOffset = caretOffset.coerceIn(0, documentText.length)
            val lines = documentText.lines()

            // Определяем номер строки каретки и смещение начала этой строки
            var runningOffset = 0
            var caretLineIdx = 0
            var caretLineStart = 0
            for (i in lines.indices) {
                val lineEnd = runningOffset + lines[i].length
                if (safeOffset <= lineEnd) {
                    caretLineIdx = i
                    caretLineStart = runningOffset
                    break
                }
                runningOffset = lineEnd + 1
            }

            if (caretLineIdx !in lines.indices) return null
            val currentLineFull = lines[caretLineIdx]
            val currentLineTrimmed = currentLineFull.trim()

            // Не срабатываем на строках старта запроса, комментариях, @var и скриптах
            if (HttpParser.isRequestStartLine(currentLineTrimmed) ||
                currentLineTrimmed.startsWith("#") ||
                currentLineTrimmed.startsWith("//") ||
                currentLineTrimmed.startsWith("@") ||
                currentLineTrimmed.startsWith("< {%") ||
                currentLineTrimmed.startsWith("> {%")
            ) {
                return null
            }

            // Идём вверх от текущей строки: должны встретить строку старта запроса
            // БЕЗ пустых строк (тела), разделителей ### или незакрытых скриптов между ними
            var foundRequestStart = false
            for (idx in (caretLineIdx - 1) downTo 0) {
                val trimmed = lines[idx].trim()
                if (trimmed.isEmpty() ||
                    trimmed.startsWith("###") ||
                    trimmed.startsWith("< {%") ||
                    trimmed.startsWith("> {%") ||
                    trimmed.contains("%}")
                ) {
                    break
                }
                if (HttpParser.isRequestStartLine(trimmed)) {
                    foundRequestStart = true
                    break
                }
            }

            if (!foundRequestStart) return null

            val colInLine = (safeOffset - caretLineStart).coerceIn(0, currentLineFull.length)
            val beforeCaretInLine = currentLineFull.substring(0, colInLine)
            val afterCaretInLine = currentLineFull.substring(colInLine)

            val colonIdx = beforeCaretInLine.indexOf(':')
            return if (colonIdx == -1) {
                HeaderCaretContext.HeaderName(
                    typedPrefix = beforeCaretInLine.trimStart(),
                    hasColonAfterCaret = afterCaretInLine.trimStart().startsWith(":")
                )
            } else {
                val headerName = beforeCaretInLine.substring(0, colonIdx).trim()
                if (headerName.isEmpty()) return null
                val rawTypedVal = beforeCaretInLine.substring(colonIdx + 1).trimStart()
                HeaderCaretContext.HeaderValue(
                    headerName = headerName,
                    typedValuePrefix = rawTypedVal
                )
            }
        }
    }
}
