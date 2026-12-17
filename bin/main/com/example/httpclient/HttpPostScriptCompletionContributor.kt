package com.example.httpclient

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext

class HttpPostScriptCompletionContributor : CompletionContributor() {

    sealed interface ScriptCompletionContext {
        data class ResponseBodyField(
            val propertySegments: List<String>,
            val currentPrefix: String
        ) : ScriptCompletionContext

        data class ResponseHeaderName(
            val currentPrefix: String
        ) : ScriptCompletionContext

        data class ResponseMember(
            val currentPrefix: String
        ) : ScriptCompletionContext

        data class ClientMember(
            val currentPrefix: String
        ) : ScriptCompletionContext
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
                    val project = editor.project ?: return
                    val doc = editor.document
                    val offset = parameters.offset

                    val scriptBeforeCaret = extractActivePostScriptPrefix(doc.text, offset) ?: return
                    val completionCtx = analyzePostScriptContext(scriptBeforeCaret) ?: return

                    val currentLine = doc.getLineNumber(offset)
                    val virtualFile = parameters.originalFile.virtualFile
                    val envVars = if (virtualFile != null) {
                        HttpEnvironmentService.loadActiveVariables(project, virtualFile)
                    } else {
                        emptyMap()
                    }
                    val mergedVars = LinkedHashMap(envVars).apply {
                        putAll(HttpGlobalVariablesService.getAll(project))
                    }
                    val parsedRequest = HttpParser.parseAtLine(doc.text, currentLine, mergedVars)
                    val snapshot = HttpLastResponseCache.getSnapshotForRequest(project, parsedRequest)

                    when (completionCtx) {
                        is ScriptCompletionContext.ResponseBodyField -> {
                            val rootJson = snapshot?.parsedJson ?: return
                            val targetObj = resolveJsonObjectAtSegments(rootJson, completionCtx.propertySegments) ?: return
                            val customResult = result.withPrefixMatcher(completionCtx.currentPrefix)

                            for ((key, valueEl) in targetObj.entrySet()) {
                                val (typeLabel, previewTail) = describeJsonElement(valueEl)
                                customResult.addElement(
                                    LookupElementBuilder.create(key)
                                        .withIcon(AllIcons.Nodes.Field)
                                        .withTailText(previewTail, true)
                                        .withTypeText(typeLabel, true)
                                )
                            }
                        }

                        is ScriptCompletionContext.ResponseHeaderName -> {
                            val headers = snapshot?.headers ?: return
                            val customResult = result.withPrefixMatcher(completionCtx.currentPrefix)
                            for ((headerName, headerVal) in headers) {
                                customResult.addElement(
                                    LookupElementBuilder.create(headerName)
                                        .withIcon(AllIcons.Nodes.Parameter)
                                        .withTailText("  (${headerVal.take(32)})", true)
                                        .withTypeText("Header", true)
                                )
                            }
                        }

                        is ScriptCompletionContext.ResponseMember -> {
                            val customResult = result.withPrefixMatcher(completionCtx.currentPrefix)
                            val members = listOf(
                                Triple("body", "Parsed JSON or raw text body", "Object | String"),
                                Triple("status", "HTTP status code (e.g. 200)", "Number"),
                                Triple("headers", "Response HTTP headers accessor", "ResponseHeaders"),
                                Triple("contentType", "Parsed Content-Type header", "ContentType"),
                                Triple("cookies", "Response Set-Cookie entries", "Cookies")
                            )
                            for ((name, desc, type) in members) {
                                customResult.addElement(
                                    LookupElementBuilder.create(name)
                                        .withIcon(AllIcons.Nodes.Property)
                                        .withTailText("  $desc", true)
                                        .withTypeText(type, true)
                                )
                            }
                        }

                        is ScriptCompletionContext.ClientMember -> {
                            val customResult = result.withPrefixMatcher(completionCtx.currentPrefix)
                            val clientMembers = listOf(
                                Triple("test(\"\", function() {\n  \n});", "test(name, fn)", "Define a test suite"),
                                Triple("assert(response.status === 200, \"\");", "assert(condition, message)", "Assert condition"),
                                Triple("global.set(\"\", \"\");", "global.set(key, value)", "Save global variable"),
                                Triple("global.get(\"\")", "global.get(key)", "Read global variable"),
                                Triple("log();", "log(message)", "Print message to console")
                            )
                            for ((insertText, presentable, desc) in clientMembers) {
                                customResult.addElement(
                                    LookupElementBuilder.create(insertText)
                                        .withPresentableText(presentable)
                                        .withIcon(AllIcons.Nodes.Method)
                                        .withTailText("  $desc", true)
                                )
                            }
                        }
                    }
                }
            }
        )
    }

    companion object {
        /**
         * Проверяет, что каретка находится внутри блока post-response скрипта `> {% ... %}`
         * и возвращает текст скрипта от `> {%` до позиции каретки.
         */
        internal fun extractActivePostScriptPrefix(documentText: String, caretOffset: Int): String? {
            val safeOffset = caretOffset.coerceIn(0, documentText.length)
            val beforeCaret = documentText.substring(0, safeOffset)

            val openMatch = Regex(""">\s*\{%""").findAll(beforeCaret).lastOrNull() ?: return null
            val scriptStart = openMatch.range.last + 1
            val insidePrefix = beforeCaret.substring(scriptStart)

            // Если блок уже был закрыт с помощью '%}' до каретки — мы вне скрипта
            if (insidePrefix.contains("%}")) return null
            return insidePrefix
        }

        /**
         * Разбирает выражение перед кареткой внутри post-response скрипта:
         * - response.body.user.items[0].na -> ResponseBodyField(["user", "items[0]"], "na")
         * - response.headers.valueOf("Con -> ResponseHeaderName("Con")
         * - response.st -> ResponseMember("st")
         * - client.te -> ClientMember("te")
         */
        internal fun analyzePostScriptContext(scriptBeforeCaret: String): ScriptCompletionContext? {
            // 1. response.headers.valueOf("... или valuesOf('...
            val headerCallMatch = Regex("""\bresponse\.headers\.values?Of\(\s*["']([^"']*)$""")
                .find(scriptBeforeCaret)
            if (headerCallMatch != null) {
                return ScriptCompletionContext.ResponseHeaderName(headerCallMatch.groupValues[1])
            }

            // 2. response.body.<chain>.<prefix>
            val bodyChainMatch = Regex("""\bresponse\.body((?:\.[A-Za-z_$][A-Za-z0-9_$]*|\[\d+])*)\.([A-Za-z0-9_$]*)$""")
                .find(scriptBeforeCaret)
            if (bodyChainMatch != null) {
                val rawChain = bodyChainMatch.groupValues[1]
                val currentPrefix = bodyChainMatch.groupValues[2]
                val segments = rawChain
                    .split('.')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                return ScriptCompletionContext.ResponseBodyField(
                    propertySegments = segments,
                    currentPrefix = currentPrefix
                )
            }

            // 3. response.<prefix>
            val responseMemberMatch = Regex("""\bresponse\.([A-Za-z0-9_$]*)$""").find(scriptBeforeCaret)
            if (responseMemberMatch != null) {
                return ScriptCompletionContext.ResponseMember(responseMemberMatch.groupValues[1])
            }

            // 4. client.<prefix>
            val clientMemberMatch = Regex("""\bclient\.([A-Za-z0-9_$]*)$""").find(scriptBeforeCaret)
            if (clientMemberMatch != null) {
                return ScriptCompletionContext.ClientMember(clientMemberMatch.groupValues[1])
            }

            return null
        }

        /**
         * Проходит по цепочке сегментов (например, ["data", "orders[0]", "customer"]) в JsonElement
         * и возвращает целевой JsonObject, поля которого нужно предложить пользователю.
         */
        internal fun resolveJsonObjectAtSegments(
            rootJson: JsonElement,
            segments: List<String>
        ): JsonObject? {
            var current: JsonElement? = rootJson
            // Если корень ответа — массив (например, [ { "id": 1 } ]), при обращении к свойствам берём первый элемент
            if (current != null && current.isJsonArray && segments.isEmpty()) {
                val arr = current.asJsonArray
                current = if (arr.size() > 0) arr[0] else return null
            }

            for (rawSegment in segments) {
                val el = current ?: return null
                val propName = rawSegment.substringBefore('[')
                val hasArrayIndex = rawSegment.contains('[')

                val nextEl = when {
                    propName.isNotEmpty() && el.isJsonObject -> el.asJsonObject.get(propName)
                    propName.isEmpty() && el.isJsonArray -> el
                    else -> return null
                } ?: return null

                current = if (hasArrayIndex && nextEl.isJsonArray) {
                    val arr = nextEl.asJsonArray
                    val idxMatch = Regex("""\[(\d+)]""").find(rawSegment)
                    val requestedIdx = idxMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    when {
                        requestedIdx in 0 until arr.size() -> arr[requestedIdx]
                        arr.size() > 0 -> arr[0]
                        else -> return null
                    }
                } else {
                    nextEl
                }
            }

            return if (current != null && current.isJsonObject) current.asJsonObject else null
        }

        private fun describeJsonElement(el: JsonElement): Pair<String, String> {
            return when {
                el.isJsonNull -> "null" to " = null"
                el.isJsonObject -> "Object" to " { ... }"
                el.isJsonArray -> "Array[${el.asJsonArray.size()}]" to " [ ... ]"
                el.isJsonPrimitive -> {
                    val p = el.asJsonPrimitive
                    when {
                        p.isBoolean -> "boolean" to " = ${p.asBoolean}"
                        p.isNumber -> "number" to " = ${p.asString}"
                        else -> {
                            val str = p.asString
                            val preview = if (str.length > 28) str.take(27) + "…" else str
                            "string" to " = \"$preview\""
                        }
                    }
                }
                else -> "any" to ""
            }
        }
    }
}
