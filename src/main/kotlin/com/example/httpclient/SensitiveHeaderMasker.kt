package com.example.httpclient

object SensitiveHeaderMasker {

    private val EXACT_SENSITIVE_HEADERS = setOf(
        "authorization",
        "proxy-authorization",
        "cookie",
        "set-cookie",
        "x-api-key",
        "apikey",
        "x-auth-token",
        "x-access-token",
        "x-csrf-token",
        "x-xsrf-token"
    )

    private val SENSITIVE_HEADER_SUBSTRINGS = listOf(
        "token",
        "secret",
        "password",
        "passwd",
        "api-key",
        "apikey",
        "credential",
        "private-key"
    )

    private val AUTH_SCHEMES = listOf("Bearer", "Basic", "Digest", "Token", "ApiKey", "OAuth")

    private val UNRESOLVED_PLACEHOLDER_REGEX = Regex("""^\{\{[^{}]+}}$""")

    /**
     * Проверяет, относится ли имя HTTP-заголовка к чувствительным.
     */
    fun isSensitiveHeaderName(headerName: String): Boolean {
        val lower = headerName.trim().lowercase()
        if (lower in EXACT_SENSITIVE_HEADERS) return true
        return SENSITIVE_HEADER_SUBSTRINGS.any { lower.contains(it) }
    }

    /**
     * Маскирует значение отдельного заголовка, сохраняя схему авторизации или имена cookie.
     */
    fun maskHeaderValue(headerName: String, rawValue: String): String {
        val trimmedVal = rawValue.trim()
        if (trimmedVal.isEmpty()) return ""

        // Не маскируем неразрешённые плейсхолдеры вида {{auth_token}}
        if (UNRESOLVED_PLACEHOLDER_REGEX.matches(trimmedVal)) {
            return rawValue
        }

        if (!isSensitiveHeaderName(headerName)) {
            return rawValue
        }

        val lowerName = headerName.trim().lowercase()

        // 1. Cookie / Set-Cookie: сохраняем имена cookie, маскируем значения
        if (lowerName == "cookie" || lowerName == "set-cookie") {
            return maskCookieHeader(rawValue, isSetCookie = lowerName == "set-cookie")
        }

        // 2. Заголовки со схемой (Authorization: Bearer <token>, Basic <base64>)
        for (scheme in AUTH_SCHEMES) {
            if (trimmedVal.startsWith("$scheme ", ignoreCase = true)) {
                val actualScheme = trimmedVal.substring(0, scheme.length)
                val credentialPart = trimmedVal.substring(scheme.length).trim()
                if (UNRESOLVED_PLACEHOLDER_REGEX.matches(credentialPart)) {
                    return rawValue
                }
                return "$actualScheme ********"
            }
        }

        // 3. Остальные секретные заголовки (X-Api-Key, X-Auth-Token и др.)
        return "********"
    }

    /**
     * Возвращает новую карту заголовков с замаскированными чувствительными значениями.
     */
    fun maskHeaders(headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty()) return emptyMap()
        val masked = LinkedHashMap<String, String>(headers.size)
        for ((key, value) in headers) {
            masked[key] = maskHeaderValue(key, value)
        }
        return masked
    }

    /**
     * Маскирует чувствительные заголовки внутри форматированного вывода ответа (formattedOutput),
     * чтобы Set-Cookie и Authorization не утекали в текстовый дамп.
     */
    fun maskFormattedOutputHeaders(formattedOutput: String): String {
        if (formattedOutput.isBlank()) return formattedOutput
        val lines = formattedOutput.lines()
        val result = ArrayList<String>(lines.size)
        var inHeadersSection = true

        for (line in lines) {
            if (inHeadersSection && line.isBlank()) {
                inHeadersSection = false
                result.add(line)
                continue
            }
            if (inHeadersSection && !line.startsWith("//") && !line.startsWith("HTTP/")) {
                val colonIdx = line.indexOf(':')
                if (colonIdx > 0) {
                    val headerName = line.substring(0, colonIdx).trim()
                    val headerVal = line.substring(colonIdx + 1).trimStart()
                    if (isSensitiveHeaderName(headerName)) {
                        result.add("$headerName: ${maskHeaderValue(headerName, headerVal)}")
                        continue
                    }
                }
            }
            result.add(line)
        }
        return result.joinToString("\n")
    }

    private fun maskCookieHeader(rawCookie: String, isSetCookie: Boolean): String {
        val parts = rawCookie.split(';')
        return parts.mapIndexed { idx, part ->
            val trimmedPart = part.trim()
            val eqIdx = trimmedPart.indexOf('=')
            if (eqIdx <= 0) {
                trimmedPart
            } else {
                val cookieName = trimmedPart.substring(0, eqIdx).trim()
                val cookieVal = trimmedPart.substring(eqIdx + 1).trim()
                // В Set-Cookie атрибуты Path, Domain, Max-Age, Expires, SameSite не являются секретами
                val isAttribute = isSetCookie && idx > 0 && cookieName.lowercase() in setOf(
                    "path", "domain", "max-age", "expires", "samesite"
                )
                if (isAttribute || UNRESOLVED_PLACEHOLDER_REGEX.matches(cookieVal)) {
                    "$cookieName=$cookieVal"
                } else {
                    "$cookieName=********"
                }
            }
        }.joinToString("; ")
    }
}
