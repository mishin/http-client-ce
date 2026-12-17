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

class HttpGraphQlCompletionContributor : CompletionContributor() {

    data class GraphQlCaretContext(
        val operationKind: String, // "query" | "mutation" | "subscription"
        val fieldPath: List<String>,
        val insideArgumentsOfField: String? = null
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

                    val virtualFile = parameters.originalFile.virtualFile
                    val envVars = if (virtualFile != null) {
                        HttpEnvironmentService.loadActiveVariables(project, virtualFile)
                    } else {
                        emptyMap()
                    }
                    val mergedVars = LinkedHashMap(envVars).apply {
                        putAll(HttpGlobalVariablesService.getAll(project))
                    }

                    val parsedRequest = HttpParser.parseAtLine(doc.text, currentLine, mergedVars) ?: return
                    if (!LoadGraphQlSchemaAction.isGraphQlRequest(parsedRequest)) return

                    val schema = HttpGraphQlSchemaService.getSchema(project, parsedRequest.url) ?: return

                    // Находим начало тела запроса (после первой пустой строки за заголовками)
                    val bodyStartOffset = findRequestBodyStartOffset(doc.text, currentLine) ?: return
                    if (offset < bodyStartOffset) return

                    val queryPrefixBeforeCaret = doc.text.substring(bodyStartOffset, offset)
                    val caretCtx = analyzeCaretContext(queryPrefixBeforeCaret) ?: return

                    val targetType = schema.resolveTypeAtPath(caretCtx.operationKind, caretCtx.fieldPath) ?: return

                    // Ветка 1: каретка внутри скобок аргументов field(<caret>)
                    val argTargetField = caretCtx.insideArgumentsOfField
                    if (argTargetField != null) {
                        val fieldDef = targetType.fields[argTargetField] ?: return
                        for (arg in fieldDef.args) {
                            val tail = if (arg.defaultValue != null) " = ${arg.defaultValue}" else ""
                            result.addElement(
                                LookupElementBuilder.create("${arg.name}: ")
                                    .withPresentableText(arg.name)
                                    .withIcon(AllIcons.Nodes.Parameter)
                                    .withBoldness(arg.isRequired)
                                    .withTailText(tail, true)
                                    .withTypeText(arg.typeDisplay, true)
                            )
                        }
                        return
                    }

                    // Ветка 2: автодополнение полей текущего OBJECT / INTERFACE типа
                    for (field in targetType.fields.values) {
                        val returnTypeObj = schema.types[field.returnTypeName]
                        val hasSubSelection = returnTypeObj != null &&
                            returnTypeObj.kind in setOf("OBJECT", "INTERFACE", "UNION")

                        val argsSignature = if (field.args.isEmpty()) {
                            ""
                        } else {
                            "(${field.args.joinToString(", ") { "${it.name}: ${it.typeDisplay}" }})"
                        }

                        var builder = LookupElementBuilder.create(field.name)
                            .withIcon(AllIcons.Nodes.Field)
                            .withStrikeoutness(field.isDeprecated)
                            .withTailText(argsSignature, true)
                            .withTypeText(field.returnTypeDisplay, true)

                        // Если возвращаемый тип — объект, при выборе автоматически добавляем " {\n  \n}"
                        if (hasSubSelection) {
                            builder = builder.withInsertHandler(InsertHandler<LookupElement> { ctx, _ ->
                                val tailOffset = ctx.tailOffset
                                ctx.document.insertString(tailOffset, " {\n  \n}")
                                ctx.editor.caretModel.moveToOffset(tailOffset + 4)
                            })
                        }

                        result.addElement(builder)
                    }
                }
            }
        )
    }

    companion object {
        /**
         * Разбирает префикс GraphQL-запроса до позиции каретки, восстанавливая:
         * - тип корневой операции (query / mutation / subscription)
         * - путь вложенных полей по открытым фигурным скобкам '{'
         * - имя поля, если каретка находится внутри аргументов '(...)'
         */
        internal fun analyzeCaretContext(prefixBeforeCaret: String): GraphQlCaretContext? {
            // Убираем однострочные комментарии '#'
            val withoutComments = prefixBeforeCaret.lines().joinToString("\n") { line ->
                val hashIdx = line.indexOf('#')
                if (hashIdx >= 0) line.substring(0, hashIdx) else line
            }

            val trimmedStart = withoutComments.trimStart()
            val operationKind = when {
                trimmedStart.startsWith("mutation") -> "mutation"
                trimmedStart.startsWith("subscription") -> "subscription"
                else -> "query"
            }

            // Отслеживаем стек скобок '{' и имена полей перед каждой '{'
            val fieldStack = ArrayDeque<String>()
            var parenDepth = 0
            var fieldBeforeOpenParen: String? = null
            var lastIdentifierBeforeBrace: String? = null
            var inString = false

            var i = 0
            while (i < withoutComments.length) {
                val ch = withoutComments[i]
                if (ch == '"' && (i == 0 || withoutComments[i - 1] != '\\')) {
                    inString = !inString
                    i++
                    continue
                }
                if (inString) {
                    i++
                    continue
                }

                when (ch) {
                    '(' -> {
                        if (parenDepth == 0) {
                            fieldBeforeOpenParen = lastIdentifierBeforeBrace
                        }
                        parenDepth++
                        i++
                    }
                    ')' -> {
                        if (parenDepth > 0) parenDepth--
                        if (parenDepth == 0) fieldBeforeOpenParen = null
                        i++
                    }
                    '{' -> {
                        if (parenDepth == 0) {
                            // Если это не корневая скобка операции (query GetOrders { ... }), добавляем имя поля в путь
                            val candidate = lastIdentifierBeforeBrace
                            val isRootHeader = fieldStack.isEmpty() && isOperationHeaderKeyword(withoutComments, i)
                            if (!isRootHeader && !candidate.isNullOrEmpty()) {
                                fieldStack.addLast(candidate)
                            }
                            lastIdentifierBeforeBrace = null
                        }
                        i++
                    }
                    '}' -> {
                        if (parenDepth == 0 && fieldStack.isNotEmpty()) {
                            fieldStack.removeLast()
                        }
                        lastIdentifierBeforeBrace = null
                        i++
                    }
                    else -> {
                        if (ch.isLetter() || ch == '_') {
                            val start = i
                            while (i < withoutComments.length &&
                                (withoutComments[i].isLetterOrDigit() || withoutComments[i] == '_')
                            ) {
                                i++
                            }
                            val ident = withoutComments.substring(start, i)
                            // Если после идентификатора идёт ':', это алиас (alias: realField) — ждём realField
                            val afterIdent = withoutComments.substring(i).trimStart()
                            if (!afterIdent.startsWith(":")) {
                                lastIdentifierBeforeBrace = ident
                            }
                        } else {
                            i++
                        }
                    }
                }
            }

            // Если не открыта ни одна фигурная скобка '{' — мы ещё в заголовке операции
            if (!withoutComments.contains('{')) return null

            return GraphQlCaretContext(
                operationKind = operationKind,
                fieldPath = fieldStack.toList(),
                insideArgumentsOfField = if (parenDepth > 0) fieldBeforeOpenParen else null
            )
        }

        private fun isOperationHeaderKeyword(text: String, openBraceIdx: Int): Boolean {
            val headerPart = text.substring(0, openBraceIdx).trim()
            if (headerPart.isEmpty()) return true // анонимный query { ... }
            val firstWord = headerPart.takeWhile { it.isLetter() }
            return firstWord in setOf("query", "mutation", "subscription")
        }

        private fun findRequestBodyStartOffset(docText: String, caretLine: Int): Int? {
            val lines = docText.lines()
            var startLine = caretLine.coerceIn(0, (lines.size - 1).coerceAtLeast(0))
            while (startLine > 0 && !HttpParser.isRequestStartLine(lines[startLine].trim())) {
                startLine--
            }

            var lineIdx = startLine + 1
            var offset = lines.take(lineIdx).sumOf { it.length + 1 }
            while (lineIdx < lines.size) {
                val trimmed = lines[lineIdx].trim()
                if (trimmed.startsWith("###") || HttpParser.isRequestStartLine(trimmed)) return null
                offset += lines[lineIdx].length + 1
                if (trimmed.isEmpty()) {
                    return offset.coerceAtMost(docText.length)
                }
                lineIdx++
            }
            return null
        }
    }
}
