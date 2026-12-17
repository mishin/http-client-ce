package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SensitiveHeaderMaskerTest {

    @Test
    fun `should mask Authorization, X-Api-Key and Cookie headers while preserving schemes and non-sensitive headers`() {
        val rawHeaders = linkedMapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
            "Authorization" to "Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.secret",
            "Proxy-Authorization" to "Basic dXNlcjpwYXNzd29yZA==",
            "X-Api-Key" to "sk-live-987654321",
            "X-Custom-Secret-Token" to "tok-abc",
            "Cookie" to "JSESSIONID=ABCDEF123456; theme=dark",
            "X-Unresolved-Token" to "{{auth_token}}"
        )

        val masked = SensitiveHeaderMasker.maskHeaders(rawHeaders)

        // Обычные заголовки не изменяются
        assertEquals("application/json", masked["Accept"])
        assertEquals("application/json", masked["Content-Type"])

        // Схемы авторизации сохраняются, сами токены замаскированы
        assertEquals("Bearer ********", masked["Authorization"])
        assertEquals("Basic ********", masked["Proxy-Authorization"])

        // API-ключи и токены замаскированы
        assertEquals("********", masked["X-Api-Key"])
        assertEquals("********", masked["X-Custom-Secret-Token"])

        // Имена cookie сохраняются, значения скрыты
        assertEquals("JSESSIONID=********; theme=********", masked["Cookie"])

        // Неразрешённый плейсхолдер переменной не затирается
        assertEquals("{{auth_token}}", masked["X-Unresolved-Token"])
    }

    @Test
    fun `should mask Set-Cookie in formatted response headers while preserving cookie attributes and body`() {
        val rawResponseDump = """
            HTTP/1.1 200 OK
            Content-Type: application/json
            Set-Cookie: refresh_token=super-secret-value; Path=/api; HttpOnly; SameSite=Strict

            {"Authorization": "kept-inside-body-json"}
        """.trimIndent()

        val sanitizedDump = SensitiveHeaderMasker.maskFormattedOutputHeaders(rawResponseDump)

        assertFalse(sanitizedDump.contains("super-secret-value"))
        assertTrue(sanitizedDump.contains("Set-Cookie: refresh_token=********; Path=/api; HttpOnly; SameSite=Strict"))
        assertTrue(sanitizedDump.contains("{\"Authorization\": \"kept-inside-body-json\"}"))
    }

    @Test
    fun `should sanitize HttpHistoryEntry before persistence in HttpHistoryState`() {
        val historyState = HttpHistoryState()
        val entry = HttpHistoryEntry(
            request = ParsedHttpRequest(
                name = "Get Secret Profile",
                method = "GET",
                url = "https://api.example.com/me",
                headers = linkedMapOf(
                    "Authorization" to "Bearer real-token-value",
                    "X-Request-Id" to "req-101"
                ),
                body = null
            ),
            statusCode = 200,
            elapsedMs = 45,
            formattedOutput = "HTTP/1.1 200 OK\nSet-Cookie: sid=xyz999; Path=/\n\n{\"ok\":true}"
        )

        val sanitized = historyState.sanitizeForPersistence(entry, maskEnabled = true)

        assertEquals("Bearer ********", sanitized.request.headers["Authorization"])
        assertEquals("req-101", sanitized.request.headers["X-Request-Id"])
        assertFalse(sanitized.formattedOutput.contains("xyz999"))
        assertTrue(sanitized.formattedOutput.contains("Set-Cookie: sid=********; Path=/"))
    }
}
