package com.example.httpclient

import com.intellij.openapi.util.TextRange

data class HardcodedSecretFinding(
    val textRange: TextRange,
    val secretValue: String,
    val suggestedVarName: String,
    val categoryDescription: String
)

object HttpHardcodedSecretDetector {

    private val SENSITIVE_NAME_KEYWORDS = listOf(
        "token", "secret", "password", "passwd", "apikey", "api_key", "api-key", "credential", "private_key"
    )

    private val KNOWN_TOKEN_REGEXES = listOf(
        "JWT token" to Regex("""\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\b"""),
        "AWS Access Key ID" to Regex("""\bAKIA[0-9A-Z]{16}\b"""),
        "GitHub Personal Access Token" to Regex("""\b(?:ghp_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{22,})\b"""),
        "API Secret Key (sk-...)" to Regex("""\bsk-(?:live-|test-|proj-)?[A-Za-z0-9_-]{16,}\b"""),
        "Slack Token" to Regex("""\bxox[baprs]-[A-Za-z0-9-]{16,}\b""")
    )

    private val PLACEHOLDER_REGEX = Regex("""\{\{[^{}]+}}""")
    private val JSON_SECRET_FIELD_REGEX = Regex(
        """\"([A-Za-z0-9_-]*(?:token|secret|password|passwd|apiKey|api_key|clientSecret|accessToken)[A-Za-z0-9_-]*)\"\s*:\s*\"([^\"\\]{6,})\""""
    )

    /**
     * Сканирует текст .http / .rest файла и возвращает список всех захардкоженных секретов
     * с точными диапазонами смещений (TextRange) и предложенным именем переменной.
     */
    fun findHardcodedSecrets(documentText: String): List<HardcodedSecretFinding> {
        if (documentText.isBlank()) return emptyList()

        val findings = mutableListOf<HardcodedSecretFinding>()
        val lines = documentText.lines()
        var currentOffset = 0
        var inScriptBlock = false
        var inBodySection = false

        for (rawLine in lines) {
            val lineStart = currentOffset
            currentOffset += rawLine.length + 1
            val trimmed = rawLine.trim()

            // Пропускаем комментарии и разделители запросов
            if (trimmed.startsWith("#") || trimmed.startsWith("//")) {
                if (trimmed.startsWith("###")) {
                    inBodySection = false
                }
                continue
            }

            // Отслеживаем блоки скриптов < {% ... %} и > {% ... %}
            if (trimmed.startsWith("< {%") || trimmed.startsWith("> {%")) {
                inScriptBlock = !trimmed.contains("%}")
                continue
            }
            if (inScriptBlock) {
                if (trimmed.contains("%}")) inScriptBlock = false
                continue
            }

            if (HttpParser.isRequestStartLine(trimmed)) {
                inBodySection = false
                continue
            }

            if (trimmed.isEmpty()) {
                inBodySection = true
                continue
            }

            // 1. Объявления переменных файла: @authToken = real-secret-value
            if (!inBodySection && trimmed.startsWith("@")) {
                detectInVariableLine(rawLine, lineStart)?.let { findings.add(it) }
                continue
            }

            // 2. HTTP-заголовки: Authorization: Bearer ..., X-Api-Key: ...
            if (!inBodySection && rawLine.contains(':')) {
                detectInHeaderLine(rawLine, lineStart)?.let { findings.add(it) }
                continue
            }

            // 3. Тело запроса (JSON-поля и известные форматы токенов)
            if (inBodySection) {
                findings.addAll(detectInBodyLine(rawLine, lineStart))
            }
        }

        return findings
    }

    private fun detectInVariableLine(rawLine: String, lineStart: Int): HardcodedSecretFinding? {
        val eqIdx = rawLine.indexOf('=')
        if (eqIdx <= 1) return null

        val varName = rawLine.substring(0, eqIdx).trim().removePrefix("@").trim()
        val rawValWithLeading = rawLine.substring(eqIdx + 1)
        val valTrimmed = rawValWithLeading.trim()
        if (valTrimmed.length < 4 || isSafePlaceholderOrDummy(valTrimmed)) return null

        val isSensitiveName = SENSITIVE_NAME_KEYWORDS.any { varName.lowercase().contains(it) }
        val knownMatch = KNOWN_TOKEN_REGEXES.firstOrNull { it.second.containsMatchIn(valTrimmed) }
        if (!isSensitiveName && knownMatch == null) return null

        val valStartInLine = eqIdx + 1 + rawValWithLeading.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val valEndInLine = valStartInLine + valTrimmed.length

        return HardcodedSecretFinding(
            textRange = TextRange(lineStart + valStartInLine, lineStart + valEndInLine),
            secretValue = valTrimmed,
            suggestedVarName = sanitizeVarName(varName),
            categoryDescription = knownMatch?.first ?: "Hardcoded secret in file variable '@$varName'"
        )
    }

    private fun detectInHeaderLine(rawLine: String, lineStart: Int): HardcodedSecretFinding? {
        val colonIdx = rawLine.indexOf(':')
        if (colonIdx <= 0) return null

        val headerName = rawLine.substring(0, colonIdx).trim()
        val lowerHeader = headerName.lowercase()
        val afterColon = rawLine.substring(colonIdx + 1)
        val valTrimmed = afterColon.trim()
        if (valTrimmed.isEmpty() || isSafePlaceholderOrDummy(valTrimmed)) return null

        val valStartInLine = colonIdx + 1 + afterColon.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)

        // Authorization / Proxy-Authorization: выделяем только сам токен после "Bearer " или "Basic "
        if (lowerHeader == "authorization" || lowerHeader == "proxy-authorization") {
            val schemes = listOf("Bearer", "Basic", "Token", "ApiKey")
            for (scheme in schemes) {
                if (valTrimmed.startsWith("$scheme ", ignoreCase = true)) {
                    val afterScheme = valTrimmed.substring(scheme.length)
                    val credential = afterScheme.trim()
                    if (credential.length < 4 || isSafePlaceholderOrDummy(credential)) return null

                    val credOffsetInVal = scheme.length + afterScheme.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                    val startOffset = lineStart + valStartInLine + credOffsetInVal
                    val suggested = when (scheme.lowercase()) {
                        "bearer" -> "bearerToken"
                        "basic" -> "basicAuthCredentials"
                        else -> "authToken"
                    }
                    return HardcodedSecretFinding(
                        textRange = TextRange(startOffset, startOffset + credential.length),
                        secretValue = credential,
                        suggestedVarName = suggested,
                        categoryDescription = "Hardcoded $scheme credential in '$headerName' header"
                    )
                }
            }
        }

        val isSensitiveHeader = SensitiveHeaderMasker.isSensitiveHeaderName(headerName) &&
            lowerHeader != "cookie" && lowerHeader != "set-cookie"
        val knownToken = KNOWN_TOKEN_REGEXES.firstOrNull { it.second.containsMatchIn(valTrimmed) }

        if (!isSensitiveHeader && knownToken == null) return null
        if (valTrimmed.length < 6) return null

        val startOffset = lineStart + valStartInLine
        return HardcodedSecretFinding(
            textRange = TextRange(startOffset, startOffset + valTrimmed.length),
            secretValue = valTrimmed,
            suggestedVarName = headerNameToCamelCase(headerName),
            categoryDescription = knownToken?.first ?: "Hardcoded secret in '$headerName' header"
        )
    }

    private fun detectInBodyLine(rawLine: String, lineStart: Int): List<HardcodedSecretFinding> {
        val results = mutableListOf<HardcodedSecretFinding>()

        for (match in JSON_SECRET_FIELD_REGEX.findAll(rawLine)) {
            val fieldName = match.groupValues[1]
            val fieldValue = match.groupValues[2]
            if (isSafePlaceholderOrDummy(fieldValue)) continue

            val valGroupRange = match.groups[2]?.range ?: continue
            results.add(
                HardcodedSecretFinding(
                    textRange = TextRange(lineStart + valGroupRange.first, lineStart + valGroupRange.last + 1),
                    secretValue = fieldValue,
                    suggestedVarName = sanitizeVarName(fieldName),
                    categoryDescription = "Hardcoded secret in JSON field '$fieldName'"
                )
            )
        }

        // Проверяем известные форматы ключей (JWT / AWS / GitHub / sk-...), если строка ещё не покрыта JSON-полем
        if (results.isEmpty()) {
            for ((label, regex) in KNOWN_TOKEN_REGEXES) {
                for (m in regex.findAll(rawLine)) {
                    val tokenVal = m.value
                    if (isSafePlaceholderOrDummy(tokenVal)) continue
                    results.add(
                        HardcodedSecretFinding(
                            textRange = TextRange(lineStart + m.range.first, lineStart + m.range.last + 1),
                            secretValue = tokenVal,
                            suggestedVarName = "apiSecretToken",
                            categoryDescription = "Hardcoded $label in request body"
                        )
                    )
                }
            }
        }

        return results
    }

    private fun isSafePlaceholderOrDummy(value: String): Boolean {
        val lower = value.trim().lowercase()
        if (PLACEHOLDER_REGEX.containsMatchIn(value)) return true
        return lower in setOf(
            "changeme", "change_me", "your_token_here", "your-api-key", "<token>", "<api_key>",
            "example", "sample", "dummy", "********", "null", "true", "false"
        )
    }

    private fun headerNameToCamelCase(headerName: String): String {
        val parts = headerName.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "secretHeader"
        return parts.mapIndexed { idx, part ->
            if (idx == 0) part.lowercase() else part.lowercase().replaceFirstChar { it.uppercaseChar() }
        }.joinToString("")
    }

    private fun sanitizeVarName(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9_]"), "_")
        return if (cleaned.isEmpty() || cleaned.first().isDigit()) "secret_$cleaned" else cleaned
    }
}
