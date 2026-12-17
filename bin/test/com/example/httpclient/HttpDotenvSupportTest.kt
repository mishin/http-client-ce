package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class HttpDotenvSupportTest {

    @Test
    fun `should parse dotenv syntax with quotes, export, inline comments, escapes and interpolation`() {
        val dotenv = """
            # Main project dotenv configuration
            API_HOST=http://localhost:8080
            export API_BASE_URL="${'$'}{API_HOST}/api/v1"
            SINGLE_QUOTED='value with # hash and ${'$'}{API_HOST} literal'
            DOUBLE_QUOTED="line1\nline2\t\"quoted\""
            WITH_COMMENT=plain_value # trailing comment should be stripped
            EMPTY_VAR=
            INVALID KEY=ignored
        """.trimIndent()

        val vars = HttpEnvironmentService.parseDotenvContent(dotenv)

        assertEquals("http://localhost:8080", vars["API_HOST"])
        assertEquals("http://localhost:8080/api/v1", vars["API_BASE_URL"])
        assertEquals("value with # hash and \${API_HOST} literal", vars["SINGLE_QUOTED"])
        assertEquals("line1\nline2\t\"quoted\"", vars["DOUBLE_QUOTED"])
        assertEquals("plain_value", vars["WITH_COMMENT"])
        assertEquals("", vars["EMPTY_VAR"])
        assertFalse(vars.containsKey("INVALID KEY"))
    }

    @Test
    fun `should enforce priority order dotenv lower than env json lower than private env json`() {
        val dotenv = """
            HOST=http://from-dotenv:8080
            API_KEY=dotenv-key
            ONLY_IN_DOTENV=shared-secret-from-dotenv
        """.trimIndent()

        val dotenvLocal = """
            API_KEY=dotenv-local-key
        """.trimIndent()

        val publicEnvJson = """
            {
              "dev": {
                "HOST": "https://dev.example.com",
                "API_KEY": "public-env-key",
                "Security": {
                  "Auth": {
                    "default": { "Type": "Bearer" }
                  }
                }
              }
            }
        """.trimIndent()

        val privateEnvJson = """
            {
              "dev": {
                "API_KEY": "private-env-secret-key"
              }
            }
        """.trimIndent()

        // 1. При выбранном окружении 'dev':
        // - HOST переопределён из http-client.env.json
        // - API_KEY переопределён из http-client.private.env.json
        // - ONLY_IN_DOTENV сохранился из .env
        // - служебная секция Security не попала в обычные переменные
        val withDevSelected = HttpEnvironmentService.mergeAllEnvironmentSources(
            dotenvContent = dotenv,
            dotenvLocalContent = dotenvLocal,
            publicEnvJson = publicEnvJson,
            privateEnvJson = privateEnvJson,
            selectedEnv = "dev"
        )

        assertEquals("https://dev.example.com", withDevSelected["HOST"])
        assertEquals("private-env-secret-key", withDevSelected["API_KEY"])
        assertEquals("shared-secret-from-dotenv", withDevSelected["ONLY_IN_DOTENV"])
        assertFalse(withDevSelected.containsKey("Security"))

        // 2. Когда окружение в http-client.env.json не выбрано (null), работают .env и .env.local
        val withoutSelectedEnv = HttpEnvironmentService.mergeAllEnvironmentSources(
            dotenvContent = dotenv,
            dotenvLocalContent = dotenvLocal,
            publicEnvJson = publicEnvJson,
            privateEnvJson = privateEnvJson,
            selectedEnv = null
        )

        assertEquals("http://from-dotenv:8080", withoutSelectedEnv["HOST"])
        assertEquals("dotenv-local-key", withoutSelectedEnv["API_KEY"])
        assertEquals("shared-secret-from-dotenv", withoutSelectedEnv["ONLY_IN_DOTENV"])
    }
}
