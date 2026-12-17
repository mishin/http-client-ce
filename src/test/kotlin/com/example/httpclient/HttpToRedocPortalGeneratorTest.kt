package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpToRedocPortalGeneratorTest {

    @Test
    fun `should generate standalone Redoc HTML portal with embedded OpenAPI 3_0 spec and safe script escaping`() {
        val rawHttp = """
            @host = https://api.naukotheka.ru

            ### Search Publications
            POST {{host}}/api/v1/search/publications
            Content-Type: application/json
            Authorization: Bearer {{token}}

            {
              "query": "Павел Флоренский </script><script>alert(1)</script>",
              "limit": 10
            }

            > {%
                client.assert(response.status === 200);
            %}
        """.trimIndent()

        val html = HttpToRedocPortalGenerator.generatePortalFromHttpContent(
            rawHttpText = rawHttp,
            apiTitle = "Naukotheka Search API",
            apiVersion = "1.2.0"
        )

        assertTrue(html.contains("<!DOCTYPE html>"))
        assertTrue(html.contains("<title>Naukotheka Search API — Redoc API Portal</title>"))
        assertTrue(html.contains("OpenAPI 3.0.3 • Redoc"))
        assertTrue(html.contains("Redoc.init("))
        assertTrue(html.contains("renderOfflineFallback"))
        assertTrue(html.contains("/api/v1/search/publications"))
        assertTrue(html.contains("\"bearerAuth\""))

        // Проверка защиты от разрыва тега <script id="embedded-openapi-spec">
        assertFalse(html.contains("</script><script>alert(1)</script>"))
        assertTrue(html.contains("<\\/script><script>alert(1)<\\/script>"))
    }
}
