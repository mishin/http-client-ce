package com.example.httpclient

import com.google.gson.JsonParser
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile

sealed class EnvAuthConfig {
    abstract val id: String

    data class Bearer(
        override val id: String,
        val token: String
    ) : EnvAuthConfig()

    data class Basic(
        override val id: String,
        val username: String,
        val password: String
    ) : EnvAuthConfig() {
        fun toBase64Credentials(): String =
            java.util.Base64.getEncoder()
                .encodeToString("$username:$password".toByteArray(java.nio.charset.StandardCharsets.UTF_8))
    }
}

object HttpEnvironmentService {

    const val PUBLIC_ENV_FILE = "http-client.env.json"
    const val PRIVATE_ENV_FILE = "http-client.private.env.json"
    const val NO_ENV = "No Environment"

    private const val SELECTED_ENV_KEY = "http.client.ce.selected.environment"

    fun getSelectedEnvironment(project: Project): String {
        return PropertiesComponent.getInstance(project).getValue(SELECTED_ENV_KEY, NO_ENV)
    }

    fun setSelectedEnvironment(project: Project, envName: String) {
        PropertiesComponent.getInstance(project).setValue(SELECTED_ENV_KEY, envName)
    }

    /**
     * Возвращает список имён доступных окружений без "No Environment" (например, ["dev", "stage", "prod"]).
     */
    fun getAvailableEnvironmentNames(project: Project, contextFile: VirtualFile?): List<String> {
        val envNames = linkedSetOf<String>()
        val (pubFile, privFile) = if (contextFile != null) {
            findEnvFilesPair(project, contextFile)
        } else {
            findRootHttpEnvFilesPair(project)
        }

        for (file in listOfNotNull(pubFile, privFile)) {
            val content = runCatching { VfsUtil.loadText(file) }.getOrNull() ?: continue
            val root = runCatching { JsonParser.parseString(content).asJsonObject }.getOrNull() ?: continue
            for (key in root.keySet()) {
                if (!key.startsWith("$")) {
                    envNames.add(key)
                }
            }
        }
        return envNames.toList()
    }

    /**
     * Возвращает полный список окружений для UI-селектора (начиная с "No Environment").
     */
    fun getAvailableEnvironments(project: Project, contextFile: VirtualFile?): List<String> {
        return listOf(NO_ENV) + getAvailableEnvironmentNames(project, contextFile)
    }

    /**
     * Возвращает карту переменных для выбранного окружения (совместимость со всеми модулями).
     */
    fun getVariablesForSelectedEnvironment(project: Project, contextFile: VirtualFile?): Map<String, String> {
        return loadActiveVariables(project, contextFile)
    }

    /**
     * Загружает переменные с учётом приоритета:
     * 1. .env (низший приоритет)
     * 2. .env.local
     * 3. http-client.env.json (для активного окружения)
     * 4. http-client.private.env.json (высший среди файлов окружений)
     */
    fun loadActiveVariables(project: Project, contextFile: VirtualFile?): Map<String, String> {
        val merged = linkedMapOf<String, String>()

        // 1. Загружаем .env и .env.local из корня проекта и цепочки каталогов до contextFile
        val dotenvFiles = findDotenvFiles(project, contextFile)
        for (envFile in dotenvFiles) {
            val content = runCatching { VfsUtil.loadText(envFile) }.getOrNull() ?: continue
            merged.putAll(parseDotenvContent(content))
        }

        // 2. Поверх накладываем переменные активного окружения из http-client.env.json и http-client.private.env.json
        val selectedEnv = getSelectedEnvironment(project)
        if (selectedEnv.isNotBlank() && selectedEnv != NO_ENV) {
            val (pubFile, privFile) = if (contextFile != null) {
                findEnvFilesPair(project, contextFile)
            } else {
                findRootHttpEnvFilesPair(project)
            }

            pubFile?.let { file ->
                val text = runCatching { VfsUtil.loadText(file) }.getOrNull()
                if (text != null) {
                    merged.putAll(extractVariablesFromEnvJson(text, selectedEnv))
                }
            }

            privFile?.let { file ->
                val text = runCatching { VfsUtil.loadText(file) }.getOrNull()
                if (text != null) {
                    merged.putAll(extractVariablesFromEnvJson(text, selectedEnv))
                }
            }
        }

        return merged
    }

    /**
     * Ищет пару (http-client.env.json, http-client.private.env.json) от директории contextFile вверх до корня проекта.
     */
    fun findEnvFilesPair(project: Project, contextFile: VirtualFile?): Pair<VirtualFile?, VirtualFile?> {
        val projectRoot = project.guessProjectDir()
        var currentDir = if (contextFile?.isDirectory == true) contextFile else contextFile?.parent ?: projectRoot

        while (currentDir != null) {
            val pub = currentDir.findChild(PUBLIC_ENV_FILE)?.takeIf { !it.isDirectory }
            val priv = currentDir.findChild(PRIVATE_ENV_FILE)?.takeIf { !it.isDirectory }
            if (pub != null || priv != null) {
                return pub to priv
            }
            if (currentDir == projectRoot) break
            currentDir = currentDir.parent
        }

        return findRootHttpEnvFilesPair(project)
    }

    private fun findRootHttpEnvFilesPair(project: Project): Pair<VirtualFile?, VirtualFile?> {
        val root = project.guessProjectDir() ?: return null to null
        val pub = root.findChild(PUBLIC_ENV_FILE)?.takeIf { !it.isDirectory }
        val priv = root.findChild(PRIVATE_ENV_FILE)?.takeIf { !it.isDirectory }
        return pub to priv
    }

    internal fun mergeAllEnvironmentSources(
        dotenvContent: String?,
        dotenvLocalContent: String?,
        publicEnvJson: String?,
        privateEnvJson: String?,
        selectedEnv: String?
    ): Map<String, String> {
        val result = linkedMapOf<String, String>()

        if (!dotenvContent.isNullOrBlank()) {
            result.putAll(parseDotenvContent(dotenvContent))
        }
        if (!dotenvLocalContent.isNullOrBlank()) {
            result.putAll(parseDotenvContent(dotenvLocalContent))
        }
        if (!selectedEnv.isNullOrBlank() && selectedEnv != NO_ENV) {
            if (!publicEnvJson.isNullOrBlank()) {
                result.putAll(extractVariablesFromEnvJson(publicEnvJson, selectedEnv))
            }
            if (!privateEnvJson.isNullOrBlank()) {
                result.putAll(extractVariablesFromEnvJson(privateEnvJson, selectedEnv))
            }
        }
        return result
    }

    internal fun parseDotenvContent(rawContent: String): Map<String, String> {
        val parsed = linkedMapOf<String, String>()

        for (rawLine in rawContent.lines()) {
            var line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue

            if (line.startsWith("export ") || line.startsWith("export\t")) {
                line = line.removePrefix("export").trimStart()
            }

            val eqIdx = line.indexOf('=')
            if (eqIdx <= 0) continue

            val key = line.substring(0, eqIdx).trim()
            if (!isValidEnvKey(key)) continue

            val rawValuePart = line.substring(eqIdx + 1).trim()
            val unquotedValue = parseDotenvValue(rawValuePart)
            val interpolatedValue = interpolateDotenvReferences(unquotedValue, parsed)

            parsed[key] = interpolatedValue
        }

        return parsed
    }

    private fun parseDotenvValue(rawVal: String): String {
        if (rawVal.isEmpty()) return ""

        if (rawVal.startsWith("\"")) {
            val closingQuote = findClosingQuote(rawVal, '"')
            val inner = if (closingQuote > 0) rawVal.substring(1, closingQuote) else rawVal.substring(1)
            return unescapeDoubleQuoted(inner)
        }

        if (rawVal.startsWith("'")) {
            val closingQuote = rawVal.indexOf('\'', startIndex = 1)
            return if (closingQuote > 0) rawVal.substring(1, closingQuote) else rawVal.substring(1)
        }

        val commentMatch = Regex("""\s+#""").find(rawVal)
        val withoutInlineComment = if (commentMatch != null) {
            rawVal.substring(0, commentMatch.range.first)
        } else {
            rawVal
        }
        return withoutInlineComment.trim()
    }

    private fun findClosingQuote(text: String, quoteChar: Char): Int {
        var escaped = false
        for (i in 1 until text.length) {
            val ch = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\') {
                escaped = true
                continue
            }
            if (ch == quoteChar) return i
        }
        return -1
    }

    private fun unescapeDoubleQuoted(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '$' -> sb.append('$')
                    else -> {
                        sb.append('\\')
                        sb.append(next)
                    }
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun interpolateDotenvReferences(value: String, knownVars: Map<String, String>): String {
        if (!value.contains('$')) return value
        return Regex("""\$\{([A-Za-z_][A-Za-z0-9_]*)}|\$([A-Za-z_][A-Za-z0-9_]*)""").replace(value) { match ->
            val refName = match.groupValues[1].ifEmpty { match.groupValues[2] }
            knownVars[refName] ?: System.getenv(refName) ?: match.value
        }
    }

    private fun isValidEnvKey(key: String): Boolean =
        key.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*$"))

    private fun findDotenvFiles(project: Project, contextFile: VirtualFile?): List<VirtualFile> {
        val orderedDirs = linkedSetOf<VirtualFile>()
        project.guessProjectDir()?.let { orderedDirs.add(it) }

        var dir = if (contextFile?.isDirectory == true) contextFile else contextFile?.parent
        val projectRoot = project.guessProjectDir()
        val ancestorChain = mutableListOf<VirtualFile>()
        while (dir != null) {
            ancestorChain.add(dir)
            if (dir == projectRoot) break
            dir = dir.parent
        }
        orderedDirs.addAll(ancestorChain.asReversed())

        val files = mutableListOf<VirtualFile>()
        for (d in orderedDirs) {
            d.findChild(".env")?.takeIf { !it.isDirectory }?.let { files.add(it) }
            d.findChild(".env.local")?.takeIf { !it.isDirectory }?.let { files.add(it) }
        }
        return files
    }

    internal fun extractVariablesFromEnvJson(rawJson: String, envName: String): Map<String, String> {
        val root = runCatching { JsonParser.parseString(rawJson).asJsonObject }.getOrNull() ?: return emptyMap()
        val envObj = root.getAsJsonObject(envName) ?: return emptyMap()
        val result = linkedMapOf<String, String>()

        for ((key, el) in envObj.entrySet()) {
            if (key.equals("Security", ignoreCase = true)) continue
            if (el == null || el.isJsonNull) continue
            result[key] = if (el.isJsonPrimitive) el.asString else el.toString()
        }
        return result
    }

    fun loadSecurityAuthConfigs(project: Project, contextFile: VirtualFile?): Map<String, EnvAuthConfig> {
        val selectedEnv = getSelectedEnvironment(project)
        if (selectedEnv.isBlank() || selectedEnv == NO_ENV) return emptyMap()

        val (pubFile, privFile) = findEnvFilesPair(project, contextFile)
        val pubText = pubFile?.let { runCatching { VfsUtil.loadText(it) }.getOrNull() }
        val privText = privFile?.let { runCatching { VfsUtil.loadText(it) }.getOrNull() }
        return parseSecurityAuthFromJsonStrings(pubText, privText, selectedEnv)
    }

    internal fun parseSecurityAuthFromJsonStrings(
        publicEnvJson: String?,
        privateEnvJson: String?,
        envName: String
    ): Map<String, EnvAuthConfig> {
        data class RawEntry(var type: String = "", var token: String = "", var user: String = "", var pass: String = "")
        val rawMap = linkedMapOf<String, RawEntry>()

        for (raw in listOfNotNull(publicEnvJson, privateEnvJson)) {
            val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: continue
            val envObj = root.getAsJsonObject(envName) ?: continue
            val secObj = envObj.getAsJsonObject("Security")?.getAsJsonObject("Auth") ?: continue

            for ((authId, authEl) in secObj.entrySet()) {
                if (!authEl.isJsonObject) continue
                val cfg = authEl.asJsonObject
                val entry = rawMap.getOrPut(authId) { RawEntry() }
                cfg.get("Type")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.type = it }
                cfg.get("type")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.type = it }
                cfg.get("Token")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.token = it }
                cfg.get("token")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.token = it }
                cfg.get("Username")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.user = it }
                cfg.get("username")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.user = it }
                cfg.get("Password")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.pass = it }
                cfg.get("password")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.pass = it }
            }
        }

        val result = linkedMapOf<String, EnvAuthConfig>()
        for ((id, raw) in rawMap) {
            when (raw.type.lowercase()) {
                "basic" -> if (raw.user.isNotEmpty() || raw.pass.isNotEmpty()) {
                    result[id] = EnvAuthConfig.Basic(id, raw.user, raw.pass)
                }
                else -> if (raw.token.isNotEmpty()) {
                    result[id] = EnvAuthConfig.Bearer(id, raw.token)
                }
            }
        }
        return result
    }

    internal fun resolveAuthorizationHeader(
        existingHeaders: Map<String, String>,
        authConfigs: Map<String, EnvAuthConfig>
    ): String? {
        if (authConfigs.isEmpty()) return null
        val authEntry = existingHeaders.entries.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
        if (authEntry != null) {
            val v = authEntry.value
            val bearerMatch = Regex("""\{\{\s*\${'$'}auth\.token\(\s*["']([^"']+)["']\s*\)\s*}}""").find(v)
            if (bearerMatch != null) {
                val cfg = authConfigs[bearerMatch.groupValues[1]] as? EnvAuthConfig.Bearer ?: return null
                return v.replace(bearerMatch.value, cfg.token)
            }
            val basicMatch = Regex("""\{\{\s*\${'$'}auth\.basic\(\s*["']([^"']+)["']\s*\)\s*}}""").find(v)
            if (basicMatch != null) {
                val cfg = authConfigs[basicMatch.groupValues[1]] as? EnvAuthConfig.Basic ?: return null
                return v.replace(basicMatch.value, cfg.toBase64Credentials())
            }
            return null
        }

        val chosen = authConfigs["default"] ?: authConfigs.values.singleOrNull() ?: return null
        return when (chosen) {
            is EnvAuthConfig.Bearer -> "Bearer ${chosen.token}"
            is EnvAuthConfig.Basic -> "Basic ${chosen.toBase64Credentials()}"
        }
    }

    fun applyEnvironmentSecurityAuth(
        project: Project,
        contextFile: VirtualFile?,
        request: ParsedHttpRequest
    ): ParsedHttpRequest {
        val configs = loadSecurityAuthConfigs(project, contextFile)
        val resolvedAuth = resolveAuthorizationHeader(request.headers, configs) ?: return request
        val updatedHeaders = LinkedHashMap(request.headers)
        val existingKey = updatedHeaders.keys.firstOrNull { it.equals("Authorization", ignoreCase = true) } ?: "Authorization"
        updatedHeaders[existingKey] = resolvedAuth
        return request.copy(headers = updatedHeaders)
    }
}


