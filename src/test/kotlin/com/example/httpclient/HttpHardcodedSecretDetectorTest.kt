package com.example.httpclient

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpHardcodedSecretDetectorTest {

    @Test
    fun `should detect hardcoded tokens in headers, file variables and JSON body while ignoring placeholders`() {
        val httpText = """
            @safeHost = https://api.example.com
            @alreadyExternal = {{myToken}}
            @adminPassword = SuperSecretPassword123!

            ### Login & Call
            POST {{safeHost}}/api/v1/orders
            Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U
            X-Api-Key: sk-live-998877665544332211
            X-Safe-Header: {{apiKeyVar}}

            {
              "username": "nikolay",
              "clientSecret": "my-oauth-client-secret-value",
              "safeToken": "{{runtimeToken}}"
            }
        """.trimIndent()

        val findings = HttpHardcodedSecretDetector.findHardcodedSecrets(httpText)
        assertEquals(4, findings.size)

        // 1. @adminPassword
        assertEquals("SuperSecretPassword123!", findings[0].secretValue)
        assertEquals("adminPassword", findings[0].suggestedVarName)
        assertEquals(
            "SuperSecretPassword123!",
            httpText.substring(findings[0].textRange.startOffset, findings[0].textRange.endOffset)
        )

        // 2. Authorization: Bearer <jwt> (выделен только сам JWT, без префикса "Bearer ")
        assertTrue(findings[1].secretValue.startsWith("eyJhbGci"))
        assertEquals("bearerToken", findings[1].suggestedVarName)

        // 3. X-Api-Key
        assertEquals("sk-live-998877665544332211", findings[2].secretValue)
        assertEquals("xApiKey", findings[2].suggestedVarName)

        // 4. JSON clientSecret
        assertEquals("my-oauth-client-secret-value", findings[3].secretValue)
        assertEquals("clientSecret", findings[3].suggestedVarName)
    }

    @Test
    fun `should upsert secret into http-client_private_env_json and deduplicate colliding variable names`() {
        val initialPrivateJson = """
            {
              "dev": {
                "bearerToken": "existing-different-token"
              }
            }
        """.trimIndent()

        val (assignedName, updatedJson) = MoveSecretToPrivateEnvQuickFix.upsertSecretIntoPrivateEnvJson(
            existingPrivateJson = initialPrivateJson,
            environmentName = "dev",
            preferredVarName = "bearerToken",
            secretValue = "new-secret-jwt-value"
        )

        assertEquals("bearerToken_2", assignedName)

        val root = JsonParser.parseString(updatedJson).asJsonObject
        val devObj = root.getAsJsonObject("dev")
        assertEquals("existing-different-token", devObj.get("bearerToken").asString)
        assertEquals("new-secret-jwt-value", devObj.get("bearerToken_2").asString)
    }
}
