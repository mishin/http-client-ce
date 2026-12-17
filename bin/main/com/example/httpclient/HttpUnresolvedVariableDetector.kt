package com.example.httpclient

import com.intellij.openapi.util.TextRange

data class UnresolvedVariableFinding(
    val variableName: String,
    val textRange: TextRange,
    val lineNumber: Int
)

object HttpUnresolvedVariableDetector {

    private val PLACEHOLDER_REGEX = Regex("""\{\{\s*([^{}]+?)\s*}}""")
    private val SCRIPT_SET_VAR_REGEX = Regex(
        """(?:client\.global|request\.variables)\.set\(\s*["']([^"']+)["']"""
    )

    /**
     * Находит все плейсхолдеры {{unknownVar}} в тексте .http / .rest файла,
     * которые не являются системными макросами ({{$...}}) и не определены ни в одном из источников:
     * - @var в текущем файле
     * - вызовах client.global.set("var", ...) / request.variables.set("var", ...) в скриптах файла
     * - переданном множестве knownVariables (окружения http-client.env.json, http-client.private.env.json, .env, runtime globals)
     */
    fun findUnresolvedVariables(
        documentText: String,
        knownVariables: Set<String>
    ): List<UnresolvedVariableFinding> {
        if (documentText.isBlank()) return emptyList()

        val allKnown = LinkedHashSet<String>(knownVariables).apply {
            addAll(HttpToMarkdownDocGenerator.extractFileLevelVariables(documentText).keys)
            addAll(extractScriptAssignedVariableNames(documentText))
        }

        val findings = mutableListOf<UnresolvedVariableFinding>()
        val lines = documentText.lines()
        var currentOffset = 0
        var inScriptBlock = false

        for (lineIdx in lines.indices) {
            val rawLine = lines[lineIdx]
            val lineStart = currentOffset
            currentOffset += rawLine.length + 1
            val trimmed = rawLine.trim()

            // Отслеживаем многострочные и однострочные блоки скриптов < {% ... %} и > {% ... %}
            if (trimmed.startsWith("< {%") || trimmed.startsWith("> {%")) {
                inScriptBlock = !trimmed.contains("%}")
                continue
            }
            if (inScriptBlock) {
                if (trimmed.contains("%}")) inScriptBlock = false
                continue
            }

            // Пропускаем комментарии # и //
            if (trimmed.startsWith("#") || trimmed.startsWith("//")) {
                continue
            }

            for (match in PLACEHOLDER_REGEX.findAll(rawLine)) {
                val varName = match.groupValues[1].trim()
                if (varName.isEmpty() || varName.startsWith("$")) continue
                if (varName in allKnown) continue

                findings.add(
                    UnresolvedVariableFinding(
                        variableName = varName,
                        textRange = TextRange(
                            lineStart + match.range.first,
                            lineStart + match.range.last + 1
                        ),
                        lineNumber = lineIdx
                    )
                )
            }
        }

        return findings
    }

    /**
     * Извлекает имена переменных, которые устанавливаются динамически внутри скриптов файла:
     * client.global.set("authToken", ...) или request.variables.set("signature", ...).
     */
    internal fun extractScriptAssignedVariableNames(documentText: String): Set<String> {
        return SCRIPT_SET_VAR_REGEX.findAll(documentText)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }
}
