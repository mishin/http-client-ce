package com.example.httpclient

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PostmanGlobalsConverterTest {

    @Test
    fun `should detect Postman Globals JSON and distinguish it from Postman Environment and Collection`() {
        val validGlobals = """
            {
              "id": "11111111-2222-3333-4444-555555555555",
              "name": "Dev Workspace Globals",
              "values": [],
              "_postman_variable_scope": "globals"
            }
        """.trimIndent()

        val postmanEnvironment = """
            {
              "id": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
              "name": "Staging Env",
              "values": [],
              "_postman_variable_scope": "environment"
            }
        """.trimIndent()

        val postmanCollection = """
            {
              "info": { "name": "API" },
              "item": []
            }
        """.trimIndent()

        assertTrue(PostmanGlobalsConverter.isPostmanGlobalsJson(validGlobals))
        assertFalse(PostmanGlobalsConverter.isPostmanGlobalsJson(postmanEnvironment))
        assertFalse(PostmanGlobalsConverter.isPostmanGlobalsJson(postmanCollection))
        assertFalse(PostmanGlobalsConverter.isPostmanGlobalsJson("not a json"))
    }

    @Test
    fun `should parse enabled variables and skip disabled ones from Postman Globals JSON`() {
        val globalsJson = """
            {
              "id": "99999999-1111-2222-3333-444444444444",
              "name": "Backend Core Globals",
              "values": [
                {
                  "key": "baseUrl",
                  "value": "https://api.staging.local",
                  "type": "default",
                  "enabled": true
                },
                {
                  "key": "authToken",
                  "value": "eyJhbGciOiJIUzI1NiJ9.payload.sig",
                  "type": "secret",
                  "enabled": true
                },
                {
                  "key": "legacyToken",
                  "value": "expired-token",
                  "type": "secret",
                  "enabled": false
                },
                {
                  "key": "implicitEnabledVar",
                  "value": "42"
                },
                {
                  "key": "nullValueVar",
                  "value": null,
                  "enabled": true
                }
              ],
              "_postman_variable_scope": "globals"
            }
        """.trimIndent()

        val result = PostmanGlobalsConverter.parseGlobals(globalsJson)

        assertEquals("Backend Core Globals", result.workspaceName)
        assertEquals(1, result.skippedDisabledCount)
        assertEquals(4, result.importedVariables.size)

        assertEquals("https://api.staging.local", result.importedVariables["baseUrl"])
        assertEquals("eyJhbGciOiJIUzI1NiJ9.payload.sig", result.importedVariables["authToken"])
        assertEquals("42", result.importedVariables["implicitEnabledVar"])
        assertEquals("", result.importedVariables["nullValueVar"])
        assertFalse(result.importedVariables.containsKey("legacyToken"))
    }

    @Test
    fun `should export variables to Postman Globals JSON with automatic secret type detection`() {
        val variables = linkedMapOf(
            "host" to "https://api.example.com",
            "apiVersion" to "v2",
            "accessToken" to "tok-12345",
            "dbPassword" to "s3cr3t!",
            "X_API_Key" to "key-999",
            "clientSecret" to "cs-abc",
            "userAuthHeader" to "Bearer xyz"
        )

        val exportedJson = PostmanGlobalsConverter.exportGlobalsToJson(
            variables = variables,
            workspaceName = "Naukotheka Globals"
        )

        assertTrue(PostmanGlobalsConverter.isPostmanGlobalsJson(exportedJson))

        val root = JsonParser.parseString(exportedJson).asJsonObject
        assertEquals("Naukotheka Globals", root.get("name").asString)
        assertEquals("globals", root.get("_postman_variable_scope").asString)
        assertEquals("HTTP Client CE", root.get("_postman_exported_using").asString)
        assertNotNull(root.get("id")?.asString)
        assertNotNull(root.get("_postman_exported_at")?.asString)

        val valuesArray = root.getAsJsonArray("values")
        assertEquals(7, valuesArray.size())

        val typesByKey = valuesArray.associate { el ->
            val obj = el.asJsonObject
            assertTrue(obj.get("enabled").asBoolean)
            obj.get("key").asString to obj.get("type").asString
        }

        // Обычные переменные помечены как "default"
        assertEquals("default", typesByKey["host"])
        assertEquals("default", typesByKey["apiVersion"])

        // Чувствительные ключи автоматически помечены как "secret"
        assertEquals("secret", typesByKey["accessToken"])
        assertEquals("secret", typesByKey["dbPassword"])
        assertEquals("secret", typesByKey["X_API_Key"])
        assertEquals("secret", typesByKey["clientSecret"])
        assertEquals("secret", typesByKey["userAuthHeader"])
    }

    @Test
    fun `should preserve all keys and values across export and re-import round-trip`() {
        val original = linkedMapOf(
            "tenantId" to "org-42",
            "refresh_token" to "ref-token-value",
            "emptyVar" to ""
        )

        val exported = PostmanGlobalsConverter.exportGlobalsToJson(original, "RoundTrip Suite")
        val reimported = PostmanGlobalsConverter.parseGlobals(exported)

        assertEquals("RoundTrip Suite", reimported.workspaceName)
        assertEquals(0, reimported.skippedDisabledCount)
        assertEquals(original, reimported.importedVariables)
    }

    @Test
    fun `should throw IllegalArgumentException when values array is missing`() {
        val invalidJson = """{ "name": "Broken Globals", "_postman_variable_scope": "globals" }"""

        assertThrows(IllegalArgumentException::class.java) {
            PostmanGlobalsConverter.parseGlobals(invalidJson)
        }
    }
}
