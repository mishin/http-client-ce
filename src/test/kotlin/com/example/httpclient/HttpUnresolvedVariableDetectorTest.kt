package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpUnresolvedVariableDetectorTest {

    @Test
    fun `should detect unresolved placeholders while ignoring file vars, env vars, script-set vars and built-in macros`() {
        val sampleHttp = """
            @host = https://api.naukotheka.ru

            ### Step 1: Login
            POST {{host}}/api/v1/auth/login
            X-Request-Id: {{\$uuid}}
            X-Unknown-Header: {{missingHeaderVar}}

            {
              "clientId": "{{configuredEnvClientId}}",
              "secret": "{{unconfiguredSecret}}"
            }

            > {%
                client.global.set("runtimeAccessToken", response.body.token);
            %}

            ### Step 2: Authorized Search
            GET {{host}}/api/v1/search?q={{missingQueryParam}}
            Authorization: Bearer {{runtimeAccessToken}}
        """.trimIndent()

        val findings = HttpUnresolvedVariableDetector.findUnresolvedVariables(
            documentText = sampleHttp,
            knownVariables = setOf("configuredEnvClientId")
        )

        assertEquals(3, findings.size)
        assertEquals("missingHeaderVar", findings[0].variableName)
        assertEquals(
            "{{missingHeaderVar}}",
            sampleHttp.substring(findings[0].textRange.startOffset, findings[0].textRange.endOffset)
        )

        assertEquals("unconfiguredSecret", findings[1].variableName)
        assertEquals("missingQueryParam", findings[2].variableName)
    }

    @Test
    fun `should compute insertion offset right after existing file-level @var block`() {
        val httpWithVars = """
            @host = https://api.example.com
            @apiVersion = v1

            ### Get Users
            GET {{host}}/{{apiVersion}}/users
        """.trimIndent()

        val insertOffset = DefineVariableInFileQuickFix.findHeaderVariableInsertionOffset(httpWithVars)
        val updated = StringBuilder(httpWithVars).insert(insertOffset, "@newVar = \n").toString()

        assertTrue(updated.contains("@apiVersion = v1\n@newVar = \n"))
        assertTrue(updated.contains("### Get Users"))
    }
}
