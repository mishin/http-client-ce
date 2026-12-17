package com.example.httpclient

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.Files
import java.nio.file.Path

data class RenderedRequestPreview(
    val resolvedRequest: ParsedHttpRequest,
    val wireTextMasked: String,
    val wireTextUnmasked: String,
    val unresolvedVariables: List<String>,
    val appliedAuthSummary: String?,
    val preScriptExecuted: Boolean
)

object HttpRequestPreviewBuilder {

    private val UNRESOLVED_VAR_REGEX = Regex("""\{\{\s*([^{}]+?)\s*}}""")

    /**
     * Полный цикл вычисления запроса в контексте проекта и файла без выполнения сетевого вызова.
     */
    fun buildPreviewForFileLine(
        project: Project,
        virtualFile: VirtualFile?,
        documentText: String,
        caretLine: Int
    ): RenderedRequestPreview? {
        val envVars = if (virtualFile != null) {
            HttpEnvironmentService.loadActiveVariables(project, virtualFile)
        } else {
            emptyMap()
        }

        val combinedVars = LinkedHashMap<String, String>(envVars).apply {
            putAll(HttpGlobalVariablesService.getAll(project))
        }

        val parsedRaw = HttpParser.parseAtLine(documentText, caretLine, combinedVars) ?: return null
        val authConfigs = if (virtualFile != null) {
            HttpEnvironmentService.loadSecurityAuthConfigs(project, virtualFile)
        } else {
            emptyMap()
        }

        return renderPreview(
            rawRequest = parsedRaw,
            baseVariables = combinedVars,
            authConfigs = authConfigs,
            baseDirectory = virtualFile?.parent?.toNioPath()
        )
    }

    /**
     * Чистый метод вычисления итогового запроса (удобен для JUnit 5 тестирования).
     */
    fun renderPreview(
        rawRequest: ParsedHttpRequest,
        baseVariables: Map<String, String> = emptyMap(),
        authConfigs: Map<String, EnvAuthConfig> = emptyMap(),
        baseDirectory: Path? = null
    ): RenderedRequestPreview {
        val workingVars = LinkedHashMap<String, String>(baseVariables)
        var preScriptExecuted = false

        // 1. Выполняем pre-request скрипт в изолированном контексте переменных
        if (!rawRequest.preScript.isNullOrBlank()) {
            preScriptExecuted = true
            runCatching {
                HttpScriptEngine.executePreRequestScript(
                    script = rawRequest.preScript,
                    requestVariables = workingVars,
                    globalVariables = workingVars
                )
            }
        }

        // 2. Подставляем переменные и динамические макросы ({{$uuid}}, {{$timestamp}} и др.)
        var resolvedUrl = HttpVariableResolver.resolveText(rawRequest.url, workingVars)
        val resolvedHeaders = LinkedHashMap<String, String>()
        for ((k, v) in rawRequest.headers) {
            resolvedHeaders[k] = HttpVariableResolver.resolveText(v, workingVars)
        }

        var resolvedBody = rawRequest.body?.let { bodyText ->
            val expandedExternal = resolveExternalFileInclude(bodyText, baseDirectory)
            HttpVariableResolver.resolveText(expandedExternal, workingVars)
        }

        // 3. Применяем Security.Auth (макросы {{$auth.token(...)}} / {{$auth.basic(...)}} или автоподстановку)
        var appliedAuthSummary: String? = null
        val afterMacroHeaders = LinkedHashMap<String, String>()
        for ((k, v) in resolvedHeaders) {
            val replaced = resolveAuthMacrosInValue(v, authConfigs)
            if (replaced != v) {
                appliedAuthSummary = "Resolved \${'$'}auth macro in '$k'"
            }
            afterMacroHeaders[k] = replaced
        }
        resolvedUrl = resolveAuthMacrosInValue(resolvedUrl, authConfigs)
        if (resolvedBody != null) {
            resolvedBody = resolveAuthMacrosInValue(resolvedBody, authConfigs)
        }

        // Автоподстановка default auth из активного окружения, если Authorization ещё не задан
        if (afterMacroHeaders.keys.none { it.equals("Authorization", ignoreCase = true) } && authConfigs.isNotEmpty()) {
            val defaultAuth = authConfigs["default"] ?: authConfigs.values.firstOrNull()
            when (defaultAuth) {
                is EnvAuthConfig.Bearer -> {
                    afterMacroHeaders["Authorization"] = "Bearer ${defaultAuth.token}"
                    appliedAuthSummary = "Auto-applied Bearer auth ('${defaultAuth.id}')"
                }
                is EnvAuthConfig.Basic -> {
                    val encoded = java.util.Base64.getEncoder()
                        .encodeToString("${defaultAuth.username}:${defaultAuth.password}".toByteArray())
                    afterMacroHeaders["Authorization"] = "Basic $encoded"
                    appliedAuthSummary = "Auto-applied Basic auth ('${defaultAuth.id}')"
                }
                null -> Unit
            }
        }

        val finalRequest = rawRequest.copy(
            url = resolvedUrl,
            headers = afterMacroHeaders,
            body = resolvedBody
        )

        // 4. Собираем список неразрешённых плейсхолдеров {{...}} для предупреждения пользователя
        val unresolved = linkedSetOf<String>()
        collectUnresolvedNames(finalRequest.url, unresolved)
        finalRequest.headers.values.forEach { collectUnresolvedNames(it, unresolved) }
        finalRequest.body?.let { collectUnresolvedNames(it, unresolved) }

        val wireUnmasked = formatAsWireHttpText(finalRequest, maskSecrets = false)
        val wireMasked = formatAsWireHttpText(finalRequest, maskSecrets = true)

        return RenderedRequestPreview(
            resolvedRequest = finalRequest,
            wireTextMasked = wireMasked,
            wireTextUnmasked = wireUnmasked,
            unresolvedVariables = unresolved.toList(),
            appliedAuthSummary = appliedAuthSummary,
            preScriptExecuted = preScriptExecuted
        )
    }

    internal fun formatAsWireHttpText(req: ParsedHttpRequest, maskSecrets: Boolean): String {
        val headersToRender = if (maskSecrets) {
            SensitiveHeaderMasker.maskHeaders(req.headers)
        } else {
            req.headers
        }

        return buildString {
            if (!req.name.isNullOrBlank()) {
                appendLine("### ${req.name}")
            }
            appendLine("${req.method.uppercase()} ${req.url}")
            for ((k, v) in headersToRender) {
                appendLine("$k: $v")
            }
            if (!req.body.isNullOrBlank()) {
                appendLine()
                appendLine(req.body)
            }
        }.trimEnd() + "\n"
    }

    private fun resolveExternalFileInclude(bodyText: String, baseDirectory: Path?): String {
        val trimmed = bodyText.trim()
        if (!trimmed.startsWith("< ") || baseDirectory == null) return bodyText
        val relPath = trimmed.removePrefix("< ").trim()
        val candidate = baseDirectory.resolve(relPath).normalize()
        return if (Files.isRegularFile(candidate)) {
            runCatching { Files.readString(candidate) }.getOrDefault(bodyText)
        } else {
            bodyText
        }
    }

    private fun resolveAuthMacrosInValue(value: String, authConfigs: Map<String, EnvAuthConfig>): String {
        if (!value.contains("\${'$'}auth.")) return value
        var result = value

        result = Regex("""\{\{\s*\${'$'}auth\.token\(\s*["']([^"']+)["']\s*\)\s*}}""").replace(result) { m ->
            val id = m.groupValues[1]
            val cfg = authConfigs[id] as? EnvAuthConfig.Bearer
            cfg?.token ?: m.value
        }

        result = Regex("""\{\{\s*\${'$'}auth\.basic\(\s*["']([^"']+)["']\s*\)\s*}}""").replace(result) { m ->
            val id = m.groupValues[1]
            val cfg = authConfigs[id] as? EnvAuthConfig.Basic
            if (cfg != null) {
                java.util.Base64.getEncoder().encodeToString("${cfg.username}:${cfg.password}".toByteArray())
            } else {
                m.value
            }
        }
        return result
    }

    private fun collectUnresolvedNames(text: String, target: MutableSet<String>) {
        for (m in UNRESOLVED_VAR_REGEX.findAll(text)) {
            target.add(m.groupValues[1].trim())
        }
    }
}


