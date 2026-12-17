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

class HttpGrpcCompletionContributor : CompletionContributor() {

    data class GrpcLineCaretContext(
        val authority: String,
        val methodPathPrefix: String,
        val lineNumber: Int
    )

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
                    val currentLine = doc.getLineNumber(offset)

                    val lineStart = doc.getLineStartOffset(currentLine)
                    val linePrefixBeforeCaret = doc.text.substring(lineStart, offset)

                    val virtualFile = parameters.originalFile.virtualFile
                    val envVars = if (virtualFile != null) {
                        HttpEnvironmentService.loadActiveVariables(project, virtualFile)
                    } else {
                        emptyMap()
                    }
                    val mergedVars = LinkedHashMap<String, String>(envVars).apply {
                        putAll(HttpGlobalVariablesService.getAll(project))
                    }

                    val resolvedLinePrefix = HttpVariableResolver.resolveText(linePrefixBeforeCaret, mergedVars)
                    val grpcCtx = parseGrpcLinePrefix(resolvedLinePrefix, currentLine) ?: return

                    val schema = HttpGrpcReflectionService.getSchema(project, grpcCtx.authority) ?: return
                    val customResult = result.withPrefixMatcher(grpcCtx.methodPathPrefix)

                    for (methodSpec in schema.allMethods) {
                        val shortIn = methodSpec.inputTypeFullName.substringAfterLast('.')
                        val shortOut = methodSpec.outputTypeFullName.substringAfterLast('.')

                        val element = LookupElementBuilder.create(methodSpec.fullPath)
                            .withIcon(AllIcons.Nodes.Method)
                            .withTailText("  ($shortIn -> $shortOut)", true)
                            .withTypeText(methodSpec.streamingBadge, true)
                            .withInsertHandler(InsertHandler<LookupElement> { ctx, _ ->
                                insertSampleBodyIfEmpty(ctx.document, grpcCtx.lineNumber, methodSpec.sampleRequestJson)
                            })

                        customResult.addElement(element)
                    }
                }
            }
        )
    }

    companion object {
        private val GRPC_PREFIX_REGEX = Regex(
            """^\s*GRPC\s+(?:grpcs?://|https?://)?([^/\s]+)/([^\s]*)$""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Разбирает префикс строки `GRPC host:port/package.Service/Met` до каретки.
         * Возвращает null, если каретка не в строке GRPC или ещё до первого '/' после authority.
         */
        internal fun parseGrpcLinePrefix(linePrefixBeforeCaret: String, lineNumber: Int): GrpcLineCaretContext? {
            val match = GRPC_PREFIX_REGEX.matchEntire(linePrefixBeforeCaret) ?: return null
            val authority = match.groupValues[1].trim()
            val methodPrefix = match.groupValues[2]
            if (authority.isEmpty()) return null

            return GrpcLineCaretContext(
                authority = authority,
                methodPathPrefix = methodPrefix,
                lineNumber = lineNumber
            )
        }

        private fun insertSampleBodyIfEmpty(
            document: com.intellij.openapi.editor.Document,
            requestLineNumber: Int,
            sampleJson: String
        ) {
            val lines = document.text.lines()
            var idx = requestLineNumber + 1
            // Пропускаем заголовки метаданных до пустой строки или конца блока
            while (idx < lines.size) {
                val trimmed = lines[idx].trim()
                if (trimmed.isEmpty() || trimmed.startsWith("###") || HttpParser.isRequestStartLine(trimmed)) {
                    break
                }
                idx++
            }

            // Если сразу после заголовков уже есть непустое тело до следующего ### — не перезаписываем его
            var checkBodyIdx = idx
            while (checkBodyIdx < lines.size && lines[checkBodyIdx].trim().isEmpty()) {
                checkBodyIdx++
            }
            if (checkBodyIdx < lines.size) {
                val nextNonEmpty = lines[checkBodyIdx].trim()
                if (!nextNonEmpty.startsWith("###") &&
                    !HttpParser.isRequestStartLine(nextNonEmpty) &&
                    !nextNonEmpty.startsWith("> {%")
                ) {
                    return
                }
            }

            val insertLine = (idx - 1).coerceAtLeast(requestLineNumber)
            val insertOffset = document.getLineEndOffset(insertLine)
            document.insertString(insertOffset, "\n\n$sampleJson\n")
        }
    }
}
