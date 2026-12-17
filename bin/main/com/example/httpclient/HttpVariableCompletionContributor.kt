package com.example.httpclient

import com.google.gson.JsonParser
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.PrioritizedLookupElement
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext
import javax.swing.Icon

class HttpVariableCompletionContributor : CompletionContributor(), DumbAware {

    data class PlaceholderCaretContext(
        val typedPrefix: String,
        val hasClosingBracesAfterCaret: Boolean
    )

    enum class VariableOrigin(val label: String, val priority: Double) {
        FILE_LOCAL("@var (Current File)", 100.0),
        RUNTIME_GLOBAL("client.global", 95.0),
        PRIVATE_ENV("http-client.private.env.json", 90.0),
        PUBLIC_ENV("http-client.env.json", 85.0),
        DOT_ENV(".env / .env.local", 80.0),
        SYSTEM_MACRO("Built-in Macro", 60.0)
    }

    data class VariableSuggestionItem(
        val name: String,
        val displayPreview: String,
        val origin: VariableOrigin,
        val isSecret: Boolean = false
    )

    data class BuiltInMacroSpec(
        val insertName: String,
        val presentableLabel: String,
        val description: String,
        val returnExample: String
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

                    val placeholderCtx = analyzePlaceholderAtCaret(doc.text, offset) ?: return
                    val customResult = result.withPrefixMatcher(placeholderCtx.typedPrefix)

                    val suggestions = collectAllVariableSuggestions(
                        project = project,
                        documentText = doc.text,
                        virtualFile = parameters.originalFile.virtualFile
                    )

                    for (item in suggestions) {
                        val icon = resolveIconForOrigin(item.origin, item.isSecret)
                        val tailText = if (item.displayPreview.isNotEmpty()) {
                            " = ${item.displayPreview}"
                        } else {
                            ""
                        }

                        var builder = LookupElementBuilder.create(item.name)
                            .withPresentableText(item.name)
                            .withIcon(icon)
                            .withTailText(tailText, true)
                            .withTypeText(item.origin.label, true)
                            .withInsertHandler(createBraceClosingInsertHandler(placeholderCtx.hasClosingBracesAfterCaret))

                        if (item.origin == VariableOrigin.FILE_LOCAL || item.origin == VariableOrigin.PRIVATE_ENV) {
                            builder = builder.withBoldness(true)
                        }

                        customResult.addElement(
                            PrioritizedLookupElement.withPriority(builder, item.origin.priority)
                        )
                    }

                    // Встроенные динамические макросы {{$uuid}}, {{$timestamp}}, {{$randomInt}}, {{$auth...}}
                    for (macro in BUILT_IN_MACROS) {
                        val builder = LookupElementBuilder.create(macro.insertName)
                            .withPresentableText(macro.presentableLabel)
                            .withIcon(AllIcons.Nodes.Function)
                            .withTailText("  ${macro.description} (e.g. ${macro.returnExample})", true)
                            .withTypeText(VariableOrigin.SYSTEM_MACRO.label, true)
                            .withInsertHandler(createBraceClosingInsertHandler(placeholderCtx.hasClosingBracesAfterCaret))

                        customResult.addElement(
                            PrioritizedLookupElement.withPriority(builder, VariableOrigin.SYSTEM_MACRO.priority)
                        )
                    }
                }
            }
        )
    }

    companion object {

        val BUILT_IN_MACROS: List<BuiltInMacroSpec> = listOf(
            BuiltInMacroSpec(
                insertName = "\$uuid",
                presentableLabel = "\$uuid",
                description = "Random RFC 4122 UUID v4",
                returnExample = "550e8400-e29b-41d4-a716-446655440000"
            ),
            BuiltInMacroSpec(
                insertName = "\$timestamp",
                presentableLabel = "\$timestamp",
                description = "Current Unix epoch timestamp in seconds",
                returnExample = "1735689600"
            ),
            BuiltInMacroSpec(
                insertName = "\$isoTimestamp",
                presentableLabel = "\$isoTimestamp",
                description = "Current UTC timestamp in ISO-8601 format",
                returnExample = "2026-12-16T01:08:00Z"
            ),
            BuiltInMacroSpec(
                insertName = "\$randomInt",
                presentableLabel = "\$randomInt",
                description = "Random integer between 0 and 1000",
                returnExample = "427"
            ),
            BuiltInMacroSpec(
                insertName = "\$randomInt 1 100",
                presentableLabel = "\$randomInt <min> <max>",
                description = "Random integer in custom inclusive range",
                returnExample = "73"
            ),
            BuiltInMacroSpec(
                insertName = "\$random.alphabetic(12)",
                presentableLabel = "\$random.alphabetic(len)",
                description = "Random alphabetic string of given length",
                returnExample = "aBcDeFgHiJkL"
            ),
            BuiltInMacroSpec(
                insertName = "\$random.alphanumeric(16)",
                presentableLabel = "\$random.alphanumeric(len)",
                description = "Random alphanumeric string of given length",
                returnExample = "x9K2mP7qR1vN4zT8"
            ),
            BuiltInMacroSpec(
                insertName = "\$random.hexadecimal(16)",
                presentableLabel = "\$random.hexadecimal(len)",
                description = "Random lowercase hex string of given length",
                returnExample = "9f86d081884c7d65"
            ),
            BuiltInMacroSpec(
                insertName = "\$random.email",
                presentableLabel = "\$random.email",
                description = "Random synthetic email address",
                returnExample = "user.4812@example.com"
            ),
            BuiltInMacroSpec(
                insertName = "\$auth.token(\"default\")",
                presentableLabel = "\$auth.token(\"configId\")",
                description = "OAuth2 / Bearer token from Security.Auth configuration",
                returnExample = "eyJhbGci..."
            ),
            BuiltInMacroSpec(
                insertName = "\$auth.basic(\"default\")",
                presentableLabel = "\$auth.basic(\"configId\")",
                description = "Base64 Basic credentials from Security.Auth configuration",
                returnExample = "dXNlcjpwYXNz"
            ),
            BuiltInMacroSpec(
                insertName = "\$dotenv ",
                presentableLabel = "\$dotenv <VAR_NAME>",
                description = "Read variable explicitly from .env file",
                returnExample = "API_KEY"
            ),
            BuiltInMacroSpec(
                insertName = "\$processEnv ",
                presentableLabel = "\$processEnv <VAR_NAME>",
                description = "Read OS environment variable",
                returnExample = "HOME"
            )
        )

        /**
         * Проверяет, находится ли каретка внутри незакрытого плейсхолдера `{{...` в текущей строке.
         * Возвращает префикс имени переменной до каретки и флаг наличия `}}` сразу после каретки.
         */
        internal fun analyzePlaceholderAtCaret(documentText: String, caretOffset: Int): PlaceholderCaretContext? {
            if (documentText.isEmpty()) return null
            val safeOffset = caretOffset.coerceIn(0, documentText.length)

            val lineStart = documentText.lastIndexOf('\n', (safeOffset - 1).coerceAtLeast(0))
                .let { if (it == -1) 0 else it + 1 }
            val lineEnd = documentText.indexOf('\n', safeOffset)
                .let { if (it == -1) documentText.length else it }

            if (safeOffset < lineStart) return null

            val beforeCaretInLine = documentText.substring(lineStart, safeOffset)
            val openIdx = beforeCaretInLine.lastIndexOf("{{")
            if (openIdx == -1) return null

            val insideBeforeCaret = beforeCaretInLine.substring(openIdx + 2)
            // Если между '{{' и кареткой уже есть закрывающие '}}' или новая открывающая '{', мы не внутри этого плейсхолдера
            if (insideBeforeCaret.contains("}}") || insideBeforeCaret.contains('{')) {
                return null
            }

            val afterCaretInLine = documentText.substring(safeOffset, lineEnd)
            val trimmedAfter = afterCaretInLine.trimStart()
            val hasClosingAfter = trimmedAfter.startsWith("}}")

            return PlaceholderCaretContext(
                typedPrefix = insideBeforeCaret.trimStart(),
                hasClosingBracesAfterCaret = hasClosingAfter
            )
        }

        /**
         * Собирает объединённый список подсказок переменных из всех доступных источников:
         * 1. @var в текущем .http файле
         * 2. client.global (переменные, установленные скриптами)
         * 3. http-client.private.env.json (с маскированием секретов)
         * 4. http-client.env.json (с учётом активного окружения и shared-секции)
         * 5. .env.local и .env
         */
        fun collectAllVariableSuggestions(
            project: Project,
            documentText: String,
            virtualFile: VirtualFile?
        ): List<VariableSuggestionItem> {
            val byName = linkedMapOf<String, VariableSuggestionItem>()

            // 1. Переменные уровня текущего файла (@var = value)
            val fileVars = HttpToMarkdownDocGenerator.extractFileLevelVariables(documentText)
            for ((k, v) in fileVars) {
                val isSensitive = isSensitiveVariableName(k)
                byName[k] = VariableSuggestionItem(
                    name = k,
                    displayPreview = if (isSensitive) "••••••••" else compactPreview(v),
                    origin = VariableOrigin.FILE_LOCAL,
                    isSecret = isSensitive
                )
            }

            // 2. Глобальные runtime-переменные из скриптов (client.global.set)
            for ((k, v) in HttpGlobalVariablesService.getAll(project)) {
                val isSensitive = isSensitiveVariableName(k)
                byName.putIfAbsent(
                    k,
                    VariableSuggestionItem(
                        name = k,
                        displayPreview = if (isSensitive) "••••••••" else compactPreview(v),
                        origin = VariableOrigin.RUNTIME_GLOBAL,
                        isSecret = isSensitive
                    )
                )
            }

            val activeEnv = HttpEnvironmentService.getSelectedEnvironment(project)
            val searchDirs = linkedSetOf<VirtualFile>()
            virtualFile?.parent?.let { searchDirs.add(it) }
            project.basePath?.let { LocalFileSystem.getInstance().findFileByPath(it) }?.let { searchDirs.add(it) }

            val visitedPaths = mutableSetOf<String>()
            for (dir in searchDirs) {
                // 3. http-client.private.env.json
                dir.findChild("http-client.private.env.json")?.takeIf { !it.isDirectory }?.let { privFile ->
                    if (visitedPaths.add(privFile.path)) {
                        val raw = runCatching { VfsUtil.loadText(privFile) }.getOrNull()
                        if (raw != null) {
                            for ((k, _) in extractVariablesFromEnvJson(raw, activeEnv)) {
                                byName.putIfAbsent(
                                    k,
                                    VariableSuggestionItem(
                                        name = k,
                                        displayPreview = "••••••••",
                                        origin = VariableOrigin.PRIVATE_ENV,
                                        isSecret = true
                                    )
                                )
                            }
                        }
                    }
                }

                // 4. http-client.env.json
                dir.findChild("http-client.env.json")?.takeIf { !it.isDirectory }?.let { pubFile ->
                    if (visitedPaths.add(pubFile.path)) {
                        val raw = runCatching { VfsUtil.loadText(pubFile) }.getOrNull()
                        if (raw != null) {
                            for ((k, v) in extractVariablesFromEnvJson(raw, activeEnv)) {
                                val isSensitive = isSensitiveVariableName(k)
                                byName.putIfAbsent(
                                    k,
                                    VariableSuggestionItem(
                                        name = k,
                                        displayPreview = if (isSensitive) "••••••••" else compactPreview(v),
                                        origin = VariableOrigin.PUBLIC_ENV,
                                        isSecret = isSensitive
                                    )
                                )
                            }
                        }
                    }
                }

                // 5. .env.local и .env
                for (dotEnvName in listOf(".env.local", ".env")) {
                    dir.findChild(dotEnvName)?.takeIf { !it.isDirectory }?.let { dotEnvFile ->
                        if (visitedPaths.add(dotEnvFile.path)) {
                            val raw = runCatching { VfsUtil.loadText(dotEnvFile) }.getOrNull()
                            if (raw != null) {
                                for ((k, v) in parseDotEnvPairs(raw)) {
                                    val isSensitive = isSensitiveVariableName(k)
                                    byName.putIfAbsent(
                                        k,
                                        VariableSuggestionItem(
                                            name = k,
                                            displayPreview = if (isSensitive) "••••••••" else compactPreview(v),
                                            origin = VariableOrigin.DOT_ENV,
                                            isSecret = isSensitive
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }

            return byName.values.toList()
        }

        /**
         * Извлекает переменные из http-client.env.json / http-client.private.env.json:
         * сначала из активного окружения (и секции "shared"), затем из остальных окружений.
         */
        internal fun extractVariablesFromEnvJson(
            rawJson: String,
            activeEnvironment: String?
        ): Map<String, String> {
            val root = runCatching { JsonParser.parseString(rawJson).asJsonObject }.getOrNull() ?: return emptyMap()
            val result = linkedMapOf<String, String>()

            fun readEnvSection(envName: String) {
                val obj = root.get(envName)?.takeIf { it.isJsonObject }?.asJsonObject ?: return
                for ((k, vEl) in obj.entrySet()) {
                    if (k.startsWith("$") || k.equals("Security", ignoreCase = true)) continue
                    val valStr = if (vEl.isJsonPrimitive) vEl.asString else vEl.toString()
                    result.putIfAbsent(k, valStr)
                }
            }

            if (!activeEnvironment.isNullOrBlank()) {
                readEnvSection(activeEnvironment)
            }
            readEnvSection("shared")

            for (envKey in root.keySet()) {
                if (envKey.startsWith("$")) continue
                readEnvSection(envKey)
            }
            return result
        }

        internal fun parseDotEnvPairs(rawDotEnv: String): Map<String, String> {
            val result = linkedMapOf<String, String>()
            for (rawLine in rawDotEnv.lines()) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                val withoutExport = if (trimmed.startsWith("export ")) {
                    trimmed.removePrefix("export ").trimStart()
                } else {
                    trimmed
                }
                val eqIdx = withoutExport.indexOf('=')
                if (eqIdx <= 0) continue
                val key = withoutExport.substring(0, eqIdx).trim()
                val value = withoutExport.substring(eqIdx + 1).trim().trim('"', '\'')
                if (key.isNotEmpty()) {
                    result[key] = value
                }
            }
            return result
        }

        private fun createBraceClosingInsertHandler(hasClosingBracesAfterCaret: Boolean): InsertHandler<LookupElement> {
            return InsertHandler { ctx, _ ->
                val doc = ctx.document
                val tailOffset = ctx.tailOffset
                if (!hasClosingBracesAfterCaret) {
                    doc.insertString(tailOffset, "}}")
                    ctx.editor.caretModel.moveToOffset(tailOffset + 2)
                } else {
                    val afterText = doc.text.substring(tailOffset)
                    val closingIdx = afterText.indexOf("}}")
                    if (closingIdx >= 0) {
                        ctx.editor.caretModel.moveToOffset(tailOffset + closingIdx + 2)
                    }
                }
            }
        }

        private fun resolveIconForOrigin(origin: VariableOrigin, isSecret: Boolean): Icon {
            if (isSecret) return AllIcons.Nodes.Padlock
            return when (origin) {
                VariableOrigin.FILE_LOCAL -> AllIcons.Nodes.Variable
                VariableOrigin.RUNTIME_GLOBAL -> AllIcons.Nodes.Static
                VariableOrigin.PRIVATE_ENV -> AllIcons.Nodes.Padlock
                VariableOrigin.PUBLIC_ENV -> AllIcons.FileTypes.Json
                VariableOrigin.DOT_ENV -> AllIcons.FileTypes.Properties
                VariableOrigin.SYSTEM_MACRO -> AllIcons.Nodes.Function
            }
        }

        private fun isSensitiveVariableName(name: String): Boolean {
            val lower = name.lowercase()
            return lower.contains("token") ||
                lower.contains("secret") ||
                lower.contains("password") ||
                lower.contains("passwd") ||
                lower.contains("apikey") ||
                lower.contains("api_key") ||
                lower.contains("credential")
        }

        private fun compactPreview(value: String): String {
            val singleLine = value.replace("\n", " ").trim()
            return if (singleLine.length > 42) singleLine.take(39) + "..." else singleLine
        }
    }
}
