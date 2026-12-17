package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpToSwaggerUiGeneratorTest {

    @Test
    fun `should generate standalone Swagger UI HTML portal with Try it out, requestInterceptor and safe spec escaping`() {
        val rawHttp = """
            @host = https://api.example.com

            ### Create Order
            POST {{host}}/api/v1/orders
            Content-Type: application/json
            Authorization: Bearer {{jwtToken}}

            {
              "note": "Malicious </script><script>alert('xss')</script> test",
              "amount": 500
            }

            > {%
                client.assert(response.status === 201);
            %}
        """.trimIndent()

        val html = HttpToSwaggerUiGenerator.generatePortalFromHttpContent(
            rawHttpText = rawHttp,
            apiTitle = "Orders Service API",
            apiVersion = "1.0.0"
        )

        assertTrue(html.contains("<!DOCTYPE html>"))
        assertTrue(html.contains("<title>Orders Service API — Swagger UI</title>"))
        assertTrue(html.contains("SwaggerUIBundle"))
        assertTrue(html.contains("tryItOutEnabled: true"))
        assertTrue(html.contains("requestInterceptor: applyCustomRequestOverrides"))
        assertTrue(html.contains("mountOfflineInteractiveRunner"))
        assertTrue(html.contains("/api/v1/orders"))
        assertTrue(html.contains("\"bearerAuth\""))

        // Проверка безопасного экранирования </script> внутри встроенного JSON
        assertFalse(html.contains("</script><script>alert('xss')</script>"))
        assertTrue(html.contains("<\\/script><script>alert('xss')<\\/script>"))
    }
}
