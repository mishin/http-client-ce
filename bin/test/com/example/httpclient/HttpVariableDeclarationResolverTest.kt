package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpVariableDeclarationResolverTest {

    @Test
    fun `should extract variable name at caret offset and ignore dynamic system macros`() {
        val sampleText = """
            GET {{baseUrl}}/api/v1/orders/{{orderId}}?req={{\$uuid}}
        """.trimIndent()

        val baseUrlOffset = sampleText.indexOf("baseUrl") + 2
        assertEquals("baseUrl", HttpVariableDeclarationResolver.extractVariableNameAtOffset(sampleText, baseUrlOffset))

        val orderIdOffset = sampleText.indexOf("orderId")
        assertEquals("orderId", HttpVariableDeclarationResolver.extractVariableNameAtOffset(sampleText, orderIdOffset))

        val uuidOffset = sampleText.indexOf("\$uuid")
        assertNull(HttpVariableDeclarationResolver.extractVariableNameAtOffset(sampleText, uuidOffset))

        // Вне {{...}} возвращается null
        assertNull(HttpVariableDeclarationResolver.extractVariableNameAtOffset(sampleText, 1))
    }

    @Test
    fun `should find variable declarations in current http file, http-client_env_json and dot-env`() {
        val httpText = """
            @baseUrl = https://staging.naukotheka.ru
            @apiVersion = v1

            ### Search Request
            GET {{baseUrl}}/api/{{apiVersion}}/search
        """.trimIndent()

        val httpMatches = HttpVariableDeclarationResolver.findDeclarationsInHttpText(
            variableName = "baseUrl",
            httpText = httpText,
            virtualFile = null
        )
        assertEquals(1, httpMatches.size)
        assertEquals(0, httpMatches[0].lineNumber)
        assertEquals("https://staging.naukotheka.ru", httpMatches[0].previewValue)
        assertEquals("@baseUrl", httpText.substring(httpMatches[0].textRange.startOffset, httpMatches[0].textRange.endOffset).trim())

        val envJson = """
            {
              "dev": {
                "apiToken": "dev-token-111",
                "baseUrl": "http://localhost:8080"
              },
              "prod": {
                "apiToken": "prod-token-999",
                "baseUrl": "https://api.naukotheka.ru"
              }
            }
        """.trimIndent()

        // Когда активное окружение "prod", оно должно идти первым в списке результатов
        val envMatches = HttpVariableDeclarationResolver.findDeclarationsInEnvJson(
            variableName = "apiToken",
            rawJson = envJson,
            virtualFile = null,
            source = VariableDefinitionSource.PUBLIC_ENV_JSON,
            activeEnvironment = "prod"
        )
        assertEquals(2, envMatches.size)
        assertEquals("prod", envMatches[0].environmentName)
        assertEquals("prod-token-999", envMatches[0].previewValue)
        assertEquals("dev", envMatches[1].environmentName)

        val dotEnvText = """
            # Local overrides
            export DB_HOST=127.0.0.1
            API_SECRET="super-secret"
        """.trimIndent()

        val dotEnvMatches = HttpVariableDeclarationResolver.findDeclarationsInDotEnvText(
            variableName = "API_SECRET",
            rawDotEnv = dotEnvText,
            virtualFile = null,
            source = VariableDefinitionSource.DOT_ENV
        )
        assertEquals(1, dotEnvMatches.size)
        assertEquals(2, dotEnvMatches[0].lineNumber)
        assertEquals("super-secret", dotEnvMatches[0].previewValue)
        assertTrue(dotEnvMatches[0].textRange.startOffset > 0)
    }
}
