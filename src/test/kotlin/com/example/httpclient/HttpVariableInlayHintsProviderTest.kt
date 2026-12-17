package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpVariableInlayHintsProviderTest {

    @Test
    fun `should resolve transitive file variables and merge with environment variables`() {
        val envVars = mapOf(
            "host" to "https://staging.example.com",
            "apiVersion" to "v2",
            "overriddenVar" to "from-env"
        )
        val fileText = """
            @baseUrl = {{host}}/api/{{apiVersion}}
            @overriddenVar = from-file

            GET {{baseUrl}}/orders
            X-Source: {{overriddenVar}}
        """.trimIndent()

        val effective = HttpVariableInlayHintsProvider.buildEffectiveVariablesMap(fileText, envVars)

        assertEquals("https://staging.example.com/api/v2", effective["baseUrl"])
        assertEquals("from-file", effective["overriddenVar"])

        val hint = HttpVariableInlayHintsProvider.resolveDisplayHint("baseUrl", effective)
        assertNotNull(hint)
        assertEquals("→ https://staging.example.com/api/v2", hint!!.first)
        assertEquals("baseUrl = https://staging.example.com/api/v2", hint.second)
    }

    @Test
    fun `should mask sensitive variables and truncate long non-sensitive values`() {
        val vars = mapOf(
            "authToken" to "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9",
            "db_password" to "1234",
            "longEndpointPath" to "https://api.example.com/v1/organizations/12345/departments/67890/members"
        )

        val tokenHint = HttpVariableInlayHintsProvider.resolveDisplayHint("authToken", vars)!!
        assertEquals("→ eyJ••••J9", tokenHint.first)
        assertFalse(tokenHint.second.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"))

        val shortSecretHint = HttpVariableInlayHintsProvider.resolveDisplayHint("db_password", vars)!!
        assertEquals("→ ••••••", shortSecretHint.first)

        val longUrlHint = HttpVariableInlayHintsProvider.resolveDisplayHint("longEndpointPath", vars, maxLength = 30)!!
        assertEquals(32, longUrlHint.first.length) // "→ " (2) + 29 chars + "…" (1)
        assertTrue(longUrlHint.first.endsWith("…"))
        assertTrue(longUrlHint.second.contains("/members"))
    }

    @Test
    fun `should resolve dynamic variables and Security Auth macros`() {
        val authConfigs = mapOf(
            "default" to EnvAuthConfig.Bearer(id = "default", token = "super-secret-jwt"),
            "admin" to EnvAuthConfig.Basic(id = "admin", username = "ops-user", password = "pwd")
        )

        val uuidHint = HttpVariableInlayHintsProvider.resolveDisplayHint("\$uuid", emptyMap())!!
        assertEquals("→ uuid", uuidHint.first)

        val bearerHint = HttpVariableInlayHintsProvider.resolveDisplayHint(
            """${'$'}auth.token("default")""",
            emptyMap(),
            authConfigs
        )!!
        assertEquals("→ Bearer ••••••", bearerHint.first)
        assertFalse(bearerHint.first.contains("super-secret-jwt"))

        val basicHint = HttpVariableInlayHintsProvider.resolveDisplayHint(
            """${'$'}auth.basic("admin")""",
            emptyMap(),
            authConfigs
        )!!
        assertEquals("→ Basic (ops-user:••••)", basicHint.first)

        // Неизвестная переменная возвращает null (не отображаем inlay hint)
        assertNull(HttpVariableInlayHintsProvider.resolveDisplayHint("unknownVariable", emptyMap()))
    }
}
