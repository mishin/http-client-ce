package com.example.httpclient

import com.google.gson.JsonParser
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile

enum class VariableDefinitionSource(val label: String) {
    CURRENT_FILE("Current .http file"),
    PRIVATE_ENV_JSON("http-client.private.env.json"),
    PUBLIC_ENV_JSON("http-client.env.json"),
    DOT_ENV_LOCAL(".env.local"),
    DOT_ENV(".env")
}

data class VariableDefinitionLocation(
    val variableName: String,
    val source: VariableDefinitionSource,
    val virtualFile: VirtualFile?,
    val lineNumber: Int,
    val textRange: TextRange,
    val environmentName: String? = null,
    val previewValue: String = ""
)

object HttpVariableDeclarationResolver {

    private val PLACEHOLDER_AT_OFFSET_REGEX = Regex("""\{\{\s*([^{}]+?)\s*}}""")

    /**
     * Извлекает имя переменной из плейсхолдера {{var}} в позиции offset.
     * Возвращает null, если курсор не внутри {{...}} или если это встроенный макрос ({{$uuid}}, {{$auth...}}).
     */
    fun extractVariableNameAtOffset(documentText: String, offset: Int): String? {
        if (documentText.isEmpty()) return null
        val safeOffset = offset.coerceIn(0, documentText.length)

        for (match in PLACEHOLDER_AT_OFFSET_REGEX.findAll(documentText)) {
            // Включаем правую границу закрывающих скобок, чтобы Ctrl+Click срабатывал на всём токене {{var}}
            if (safeOffset in match.range.first..(match.range.last + 1)) {
                val rawName = match.groupValues[1].trim()
                if (rawName.isEmpty() || rawName.startsWith("$")) {
                    return null
                }
                return rawName
            }
        }
        return null
    }

    /**
     * Находит все объявления переменной [variableName] в текущем документе и соседних файлах окружений
     * (`http-client.private.env.json`, `http-client.env.json`, `.env.local`, `.env`).
     */
    fun resolveDefinitions(
        variableName: String,
        currentDocumentText: String,
        currentVirtualFile: VirtualFile?,
        activeEnvironment: String? = null,
        projectBaseDir: VirtualFile? = null
    ): List<VariableDefinitionLocation> {
        val results = mutableListOf<VariableDefinitionLocation>()

        // 1. Объявления @var = value в текущем .http / .rest файле
        results.addAll(
            findDeclarationsInHttpText(
                variableName = variableName,
                httpText = currentDocumentText,
                virtualFile = currentVirtualFile
            )
        )

        val searchDirs = linkedSetOf<VirtualFile>()
        currentVirtualFile?.parent?.let { searchDirs.add(it) }
        projectBaseDir?.let { searchDirs.add(it) }

        val visitedFilePaths = mutableSetOf<String>()

        for (dir in searchDirs) {
            // 2. http-client.private.env.json (высший приоритет среди env-файлов)
            dir.findChild("http-client.private.env.json")?.takeIf { !it.isDirectory }?.let { privFile ->
                if (visitedFilePaths.add(privFile.path)) {
                    val raw = runCatching { VfsUtil.loadText(privFile) }.getOrNull()
                    if (raw != null) {
                        results.addAll(
                            findDeclarationsInEnvJson(
                                variableName = variableName,
                                rawJson = raw,
                                virtualFile = privFile,
                                source = VariableDefinitionSource.PRIVATE_ENV_JSON,
                                activeEnvironment = activeEnvironment
                            )
                        )
                    }
                }
            }

            // 3. http-client.env.json
            dir.findChild("http-client.env.json")?.takeIf { !it.isDirectory }?.let { pubFile ->
                if (visitedFilePaths.add(pubFile.path)) {
                    val raw = runCatching { VfsUtil.loadText(pubFile) }.getOrNull()
                    if (raw != null) {
                        results.addAll(
                            findDeclarationsInEnvJson(
                                variableName = variableName,
                                rawJson = raw,
                                virtualFile = pubFile,
                                source = VariableDefinitionSource.PUBLIC_ENV_JSON,
                                activeEnvironment = activeEnvironment
                            )
                        )
                    }
                }
            }

            // 4. .env.local и .env
            for ((fileName, srcEnum) in listOf(
                ".env.local" to VariableDefinitionSource.DOT_ENV_LOCAL,
                ".env" to VariableDefinitionSource.DOT_ENV
            )) {
                dir.findChild(fileName)?.takeIf { !it.isDirectory }?.let { dotEnvFile ->
                    if (visitedFilePaths.add(dotEnvFile.path)) {
                        val raw = runCatching { VfsUtil.loadText(dotEnvFile) }.getOrNull()
                        if (raw != null) {
                            results.addAll(
                                findDeclarationsInDotEnvText(
                                    variableName = variableName,
                                    rawDotEnv = raw,
                                    virtualFile = dotEnvFile,
                                    source = srcEnum
                                )
                            )
                        }
                    }
                }
            }
        }

        return results
    }

    /**
     * Ищет строки вида `@varName = value` в тексте .http файла.
     */
    internal fun findDeclarationsInHttpText(
        variableName: String,
        httpText: String,
        virtualFile: VirtualFile?
    ): List<VariableDefinitionLocation> {
        val matches = mutableListOf<VariableDefinitionLocation>()
        val lines = httpText.lines()
        var currentOffset = 0
        var inScript = false

        for (lineIdx in lines.indices) {
            val rawLine = lines[lineIdx]
            val lineStart = currentOffset
            currentOffset += rawLine.length + 1
            val trimmed = rawLine.trim()

            if (trimmed.startsWith("< {%") || trimmed.startsWith("> {%")) {
                inScript = !trimmed.contains("%}")
                continue
            }
            if (inScript) {
                if (trimmed.contains("%}")) inScript = false
                continue
            }

            if (!trimmed.startsWith("@")) continue
            val eqIdx = rawLine.indexOf('=')
            if (eqIdx <= 1) continue

            val atIdx = rawLine.indexOf('@')
            val declaredName = rawLine.substring(atIdx + 1, eqIdx).trim()
            if (declaredName == variableName) {
                val valPreview = rawLine.substring(eqIdx + 1).trim()
                matches.add(
                    VariableDefinitionLocation(
                        variableName = variableName,
                        source = VariableDefinitionSource.CURRENT_FILE,
                        virtualFile = virtualFile,
                        lineNumber = lineIdx,
                        textRange = TextRange(lineStart + atIdx, lineStart + eqIdx),
                        previewValue = valPreview
                    )
                )
            }
        }
        return matches
    }

    /**
     * Ищет ключи `"variableName": ...` внутри окружений `http-client.env.json` / `http-client.private.env.json`,
     * ставя активное окружение [activeEnvironment] первым в списке.
     */
    internal fun findDeclarationsInEnvJson(
        variableName: String,
        rawJson: String,
        virtualFile: VirtualFile?,
        source: VariableDefinitionSource,
        activeEnvironment: String?
    ): List<VariableDefinitionLocation> {
        val rootObj = runCatching { JsonParser.parseString(rawJson).asJsonObject }.getOrNull() ?: return emptyList()

        // Собираем значения переменной по окружениям через Gson, чтобы не ловить ложные совпадения в комментариях
        val matchingEnvs = linkedMapOf<String, String>()
        for ((envKey, envEl) in rootObj.entrySet()) {
            if (envKey.startsWith("$") || !envEl.isJsonObject) continue
            val envObj = envEl.asJsonObject
            if (envObj.has(variableName)) {
                val valEl = envObj.get(variableName)
                val preview = if (valEl.isJsonPrimitive) valEl.asString else valEl.toString()
                matchingEnvs[envKey] = if (source == VariableDefinitionSource.PRIVATE_ENV_JSON) "••••••••" else preview
            }
        }

        if (matchingEnvs.isEmpty()) return emptyList()

        // Находим точные строковые диапазоны ключа `"variableName"` внутри каждого блока окружения
        val lines = rawJson.lines()
        val lineStarts = IntArray(lines.size)
        var offset = 0
        for (i in lines.indices) {
            lineStarts[i] = offset
            offset += lines[i].length + 1
        }

        val locationsByEnv = linkedMapOf<String, VariableDefinitionLocation>()
        var currentEnvSection: String? = null
        var braceDepth = 0
        val envHeaderRegex = Regex("""^\s*\"([^\"]+)\"\s*:\s*\{""")
        val keyRegex = Regex("""\"${Regex.escape(variableName)}\"\s*:""")

        for (i in lines.indices) {
            val line = lines[i]
            if (braceDepth == 1) {
                val envMatch = envHeaderRegex.find(line)
                if (envMatch != null) {
                    currentEnvSection = envMatch.groupValues[1]
                }
            }

            if (braceDepth >= 2 && currentEnvSection != null && currentEnvSection in matchingEnvs) {
                val keyMatch = keyRegex.find(line)
                if (keyMatch != null && !locationsByEnv.containsKey(currentEnvSection)) {
                    val startOff = lineStarts[i] + keyMatch.range.first
                    val endOff = startOff + variableName.length + 2
                    locationsByEnv[currentEnvSection] = VariableDefinitionLocation(
                        variableName = variableName,
                        source = source,
                        virtualFile = virtualFile,
                        lineNumber = i,
                        textRange = TextRange(startOff, endOff),
                        environmentName = currentEnvSection,
                        previewValue = matchingEnvs[currentEnvSection].orEmpty()
                    )
                }
            }

            braceDepth += line.count { it == '{' } - line.count { it == '}' }
            if (braceDepth <= 1) {
                currentEnvSection = null
            }
        }

        // Сортируем так, чтобы активное окружение было первым
        return locationsByEnv.values.sortedBy { loc ->
            if (activeEnvironment != null && loc.environmentName == activeEnvironment) 0 else 1
        }
    }

    /**
     * Ищет объявления `VAR_NAME=value` или `export VAR_NAME=value` в `.env` / `.env.local`.
     */
    internal fun findDeclarationsInDotEnvText(
        variableName: String,
        rawDotEnv: String,
        virtualFile: VirtualFile?,
        source: VariableDefinitionSource
    ): List<VariableDefinitionLocation> {
        val matches = mutableListOf<VariableDefinitionLocation>()
        val lines = rawDotEnv.lines()
        var currentOffset = 0

        for (lineIdx in lines.indices) {
            val rawLine = lines[lineIdx]
            val lineStart = currentOffset
            currentOffset += rawLine.length + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

            val withoutExport = if (trimmed.startsWith("export ")) trimmed.removePrefix("export ").trimStart() else trimmed
            val eqIdx = withoutExport.indexOf('=')
            if (eqIdx <= 0) continue

            val key = withoutExport.substring(0, eqIdx).trim()
            if (key == variableName) {
                val keyStartInLine = rawLine.indexOf(key).coerceAtLeast(0)
                val valPreview = withoutExport.substring(eqIdx + 1).trim().trim('"', '\'')
                matches.add(
                    VariableDefinitionLocation(
                        variableName = variableName,
                        source = source,
                        virtualFile = virtualFile,
                        lineNumber = lineIdx,
                        textRange = TextRange(lineStart + keyStartInLine, lineStart + keyStartInLine + key.length),
                        previewValue = valPreview
                    )
                )
            }
        }
        return matches
    }
}
