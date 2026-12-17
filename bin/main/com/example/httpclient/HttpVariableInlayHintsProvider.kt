package com.example.httpclient

import com.intellij.codeInsight.hints.declarative.InlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.SharedBypassCollector
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile

class HttpVariableInlayHintsProvider : InlayHintsProvider {

    companion object {
        const val PROVIDER_ID = "http.client.ce.variable.inlay.hints"

        private val VARIABLE_PLACEHOLDER_REGEX = Regex("""\{\{\s*([^{}]+?)\s*}}""")

        private val SENSITIVE_NAME_HINTS = listOf(
            "token", "secret", "password", "passwd", "apikey", "api_key", "auth", "credential"
        )

        /**
         * Чистая функция вычисления значения переменной и форматирования текста inlay-подсказки
         * (покрывается модульными JUnit 5 тестами без запуска UI).
         */
        internal fun resolveDisplayHint(
            rawVarExpr: String,
            resolvedVariables: Map<String, String>,
            authConfigs: Map<String, EnvAuthConfig> = emptyMap(),
            maxLength: Int = 36
        ): Pair<String, String>? {
            val expr = rawVarExpr.trim()
            if (expr.isEmpty()) return null

            // 1. Динамические переменные JetBrains HTTP Client
            when (expr) {
                "\$uuid", "\$random.uuid" ->
                    return "→ uuid" to "Dynamic UUID v4 generated at execution time"
                "\$timestamp" ->
                    return "→ ${System.currentTimeMillis() / 1000}" to "Dynamic Unix timestamp (seconds)"
                "\$isoTimestamp" ->
                    return "→ ISO-8601" to "Dynamic UTC ISO-8601 timestamp"
                "\$randomInt" ->
                    return "→ 0..1000" to "Dynamic random integer"
            }
            if (expr.startsWith("\$randomInt(")) {
                return "→ randomInt" to "Dynamic random integer in range: $expr"
            }

            // 2. Макросы секции Security.Auth
            val tokenMacro = Regex("""^\${'$'}auth\.token\(\s*["']([^"']+)["']\s*\)$""").find(expr)
            if (tokenMacro != null) {
                val authId = tokenMacro.groupValues[1]
                val exists = authConfigs[authId] is EnvAuthConfig.Bearer
                return if (exists) {
                    "→ Bearer ••••••" to "Bearer token from Security.Auth '$authId'"
                } else {
                    null
                }
            }

            val basicMacro = Regex("""^\${'$'}auth\.basic\(\s*["']([^"']+)["']\s*\)$""").find(expr)
            if (basicMacro != null) {
                val authId = basicMacro.groupValues[1]
                val basic = authConfigs[authId] as? EnvAuthConfig.Basic
                return if (basic != null) {
                    "→ Basic (${basic.username}:••••)" to "Basic credentials from Security.Auth '$authId'"
                } else {
                    null
                }
            }

            // 3. Обычные переменные (file @var, .env, http-client.env.json, client.global)
            val rawValue = resolvedVariables[expr] ?: return null
            val isSensitive = SENSITIVE_NAME_HINTS.any { expr.lowercase().contains(it) }

            val displayValue = if (isSensitive) {
                maskSecretValue(rawValue)
            } else {
                truncateSingleLine(rawValue, maxLength)
            }

            val tooltip = if (isSensitive) {
                "$expr = ${maskSecretValue(rawValue)} (masked)"
            } else {
                "$expr = $rawValue"
            }

            return "→ $displayValue" to tooltip
        }

        /**
         * Собирает все переменные файла @var = ... (раскрывая вложенные ссылки друг на друга)
         * и объединяет их с переменными окружения и client.global.
         */
        internal fun buildEffectiveVariablesMap(
            fileText: String,
            envAndGlobalVars: Map<String, String>
        ): Map<String, String> {
            val combined = LinkedHashMap<String, String>(envAndGlobalVars)

            for (rawLine in fileText.lines()) {
                val trimmed = rawLine.trim()
                if (!trimmed.startsWith("@")) continue
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx <= 1) continue

                val key = trimmed.substring(1, eqIdx).trim()
                val rawVal = trimmed.substring(eqIdx + 1).trim()
                if (key.isEmpty()) continue

                // Подставляем уже известные переменные в значение @var (например, @api = {{host}}/v1)
                val expandedVal = VARIABLE_PLACEHOLDER_REGEX.replace(rawVal) { match ->
                    val refName = match.groupValues[1].trim()
                    combined[refName] ?: match.value
                }
                combined[key] = expandedVal
            }

            return combined
        }

        private fun maskSecretValue(value: String): String {
            if (value.isEmpty()) return "\"\""
            return if (value.length <= 6) {
                "••••••"
            } else {
                "${value.take(3)}••••${value.takeLast(2)}"
            }
        }

        private fun truncateSingleLine(value: String, maxLength: Int): String {
            val singleLine = value.replace("\r", " ").replace("\n", " ")
            if (singleLine.isEmpty()) return "\"\""
            return if (singleLine.length <= maxLength) {
                singleLine
            } else {
                singleLine.take(maxLength - 1) + "…"
            }
        }
    }

    override fun createCollector(file: PsiFile, editor: Editor): InlayHintsCollector? {
        if (file.fileType != HttpFileType.INSTANCE) return null
        val project = file.project
        val virtualFile = file.virtualFile

        return object : SharedBypassCollector {
            private var cachedSnapshot: Snapshot? = null

            override fun collectFromElement(element: PsiElement, sink: InlayTreeSink) {
                // Обрабатываем документ один раз на корневом PsiFile, чтобы не дублировать подсказки на дочерних PSI-узлах
                if (element !== file) return

                val snapshot = getOrComputeSnapshot(project, virtualFile, file.text)
                val text = file.text

                for (match in VARIABLE_PLACEHOLDER_REGEX.findAll(text)) {
                    val varExpr = match.groupValues[1]
                    val (label, tooltip) = resolveDisplayHint(
                        rawVarExpr = varExpr,
                        resolvedVariables = snapshot.variables,
                        authConfigs = snapshot.authConfigs
                    ) ?: continue

                    val endOffset = match.range.last + 1
                    sink.addPresentation(
                        position = InlineInlayPosition(offset = endOffset, relatedToPrevious = true),
                        tooltip = tooltip,
                        hasBackground = true
                    ) {
                        text(label)
                    }
                }
            }
        }
    }

    private data class Snapshot(
        val variables: Map<String, String>,
        val authConfigs: Map<String, EnvAuthConfig>
    )

    private fun getOrComputeSnapshot(
        project: Project,
        virtualFile: VirtualFile?,
        fileText: String
    ): Snapshot {
        val envVars = if (virtualFile != null) {
            HttpEnvironmentService.loadActiveVariables(project, virtualFile)
        } else {
            emptyMap()
        }
        val mergedEnvAndGlobals = LinkedHashMap<String, String>(envVars).apply {
            putAll(HttpGlobalVariablesService.getAll(project))
        }
        val effectiveVars = buildEffectiveVariablesMap(fileText, mergedEnvAndGlobals)
        val authConfigs = if (virtualFile != null) {
            HttpEnvironmentService.loadSecurityAuthConfigs(project, virtualFile)
        } else {
            emptyMap()
        }
        return Snapshot(variables = effectiveVars, authConfigs = authConfigs)
    }
}


