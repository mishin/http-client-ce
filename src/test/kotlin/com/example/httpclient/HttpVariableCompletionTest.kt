package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpVariableCompletionTest {

    @Test
    fun `should detect open placeholder prefix and whether closing braces already exist`() {
        val unclosedUrl = "GET {{base"
        val ctx1 = HttpVariableCompletionContributor.analyzePlaceholderAtCaret(unclosedUrl, unclosedUrl.length)
        assertNotNull(ctx1)
        assertEquals("base", ctx1!!.typedPrefix)
        assertFalse(ctx1.hasClosingBracesAfterCaret)

        val closedPlaceholder = "Authorization: Bearer {{authTok}}"
        val caretInsideClosed = closedPlaceholder.indexOf("}}")
        val ctx2 = HttpVariableCompletionContributor.analyzePlaceholderAtCaret(closedPlaceholder, caretInsideClosed)
        assertNotNull(ctx2)
        assertEquals("authTok", ctx2!!.typedPrefix)
        assertTrue(ctx2.hasClosingBracesAfterCaret)

        val macroPrefix = "X-Request-Id: {{\$uu"
        val ctx3 = HttpVariableCompletionContributor.analyzePlaceholderAtCaret(macroPrefix, macroPrefix.length)
        assertNotNull(ctx3)
        assertEquals("\$uu", ctx3!!.typedPrefix)
        assertFalse(ctx3.hasClosingBracesAfterCaret)

        // Вне {{...}} или после уже закрытого плейсхолдера — null
        val outsidePlaceholder = "GET {{host}}/api/orders"
        assertNull(HttpVariableCompletionContributor.analyzePlaceholderAtCaret(outsidePlaceholder, outsidePlaceholder.length))
    }

    @Test
    fun `should extract variables from multi-environment JSON prioritizing active environment and parse dot-env`() {
        val envJson = """
            {
              "shared": {
                "apiVersion": "v1"
              },
              "dev": {
                "host": "http://localhost:8080",
                "tenant": "dev-tenant"
              },
              "prod": {
                "host": "https://api.naukotheka.ru",
                "prodOnlyFlag": "true"
              }
            }
        """.trimIndent()

        val resolvedForProd = HttpVariableCompletionContributor.extractVariablesFromEnvJson(
            rawJson = envJson,
            activeEnvironment = "prod"
        )

        assertEquals("https://api.naukotheka.ru", resolvedForProd["host"])
        assertEquals("v1", resolvedForProd["apiVersion"])
        assertEquals("true", resolvedForProd["prodOnlyFlag"])
        assertEquals("dev-tenant", resolvedForProd["tenant"])

        val dotEnvRaw = """
            # Local environment
            export ELASTIC_URL=http://localhost:9200
            KEYCLOAK_SECRET="my-secret-value"
        """.trimIndent()

        val dotEnvVars = HttpVariableCompletionContributor.parseDotEnvPairs(dotEnvRaw)
        assertEquals("http://localhost:9200", dotEnvVars["ELASTIC_URL"])
        assertEquals("my-secret-value", dotEnvVars["KEYCLOAK_SECRET"])

        val macroNames = HttpVariableCompletionContributor.BUILT_IN_MACROS.map { it.insertName }
        assertTrue(macroNames.contains("\$uuid"))
        assertTrue(macroNames.contains("\$timestamp"))
        assertTrue(macroNames.contains("\$randomInt"))
    }
}
