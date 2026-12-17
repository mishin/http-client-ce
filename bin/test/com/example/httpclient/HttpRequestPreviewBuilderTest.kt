package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpRequestPreviewBuilderTest {

    @Test
    fun `should resolve variables, pre-request script, dynamic macros and Security Auth with masked and unmasked views`() {
        val rawReq = ParsedHttpRequest(
            name = "Submit Signed Order",
            method = "POST",
            url = "{{host}}/api/v1/orders/{{missingOrderId}}",
            headers = linkedMapOf(
                "Content-Type" to "application/json",
                "X-Signature" to "{{computedSig}}",
                "X-Request-Id" to "{{$uuid}}"
            ),
            body = """{"amount": 100}""",
            preScript = """
                request.variables.set("computedSig", "hmac-sha256-abcdef");
            """.trimIndent()
        )

        val preview = HttpRequestPreviewBuilder.renderPreview(
            rawRequest = rawReq,
            baseVariables = mapOf("host" to "https://api.example.com"),
            authConfigs = mapOf(
                "default" to EnvAuthConfig.Bearer(id = "default", token = "secret-jwt-token-999")
            )
        )

        assertTrue(preview.preScriptExecuted)
        assertNotNull(preview.appliedAuthSummary)

        // Переменная {{host}} и вычисленная в pre-request {{computedSig}} подставлены
        assertEquals("https://api.example.com/api/v1/orders/{{missingOrderId}}", preview.resolvedRequest.url)
        assertEquals("hmac-sha256-abcdef", preview.resolvedRequest.headers["X-Signature"])
        assertFalse(preview.resolvedRequest.headers["X-Request-Id"]!!.contains("{{\$uuid}}"))

        // Неразрешённая переменная зафиксирована в отчёте предпросмотра
        assertEquals(listOf("missingOrderId"), preview.unresolvedVariables)

        // В маскированном режиме Bearer-токен скрыт, в немаскированном — виден полностью
        assertTrue(preview.wireTextMasked.contains("Authorization: Bearer ********"))
        assertFalse(preview.wireTextMasked.contains("secret-jwt-token-999"))

        assertTrue(preview.wireTextUnmasked.contains("Authorization: Bearer secret-jwt-token-999"))
    }
}
