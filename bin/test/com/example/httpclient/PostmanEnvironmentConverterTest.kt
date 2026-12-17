package com.example.httpclient

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PostmanEnvironmentConverterTest {

    @Test
    fun `should distinguish Postman Environment from Postman Globals and Collection`() {
        val envJson = """{ "name": "Staging", "values": [], "_postman_variable_scope": "environment" }"""
        val globalsJson = """{ "name": "Globals", "values": [], "_postman_variable_scope": "globals" }"""
        val collectionJson = """{ "info": { "name": "Col" }, "item": [] }"""

        assertTrue(PostmanEnvironmentConverter.isPostmanEnvironmentJson(envJson))
        assertFalse(PostmanEnvironmentConverter.isPostmanEnvironmentJson(globalsJson))
        assertFalse(PostmanEnvironmentConverter.isPostmanEnvironmentJson(collectionJson))
    }

    @Test
    fun `should split public and secret variables during import and merge cleanly into env files`() {
        val postmanEnv = """
            {
              "id": "env-123",
              "name": "staging",
              "values": [
                { "key": "host", "value": "https://staging.api.local", "type": "default", "enabled": true },
                { "key": "jwtToken", "value": "tok-secret-1", "type": "secret", "enabled": true },
                { "key": "servicePassword", "value": "p@ssword", "type": "default", "enabled": true },
                { "key": "disabledFlag", "value": "true", "type": "default", "enabled": false }
              ],
              "_postman_variable_scope": "environment"
            }
        """.trimIndent()

        val parsed = PostmanEnvironmentConverter.parsePostmanEnvironment(postmanEnv)

        assertEquals("staging", parsed.environmentName)
        assertEquals(1, parsed.skippedDisabledCount)
        assertEquals(mapOf("host" to "https://staging.api.local"), parsed.publicVariables)
        assertEquals(
            mapOf(
                "jwtToken" to "tok-secret-1",
                "servicePassword" to "p@ssword"
            ),
            parsed.privateSecretVariables
        )

        val existingPub = """
            {
              "dev": { "host": "http://localhost:8080" },
              "staging": { "jwtToken": "old-leaked-token" }
            }
        """.trimIndent()

        val (mergedPub, mergedPriv) = PostmanEnvironmentConverter.mergeIntoHttpClientEnvFiles(
            importResult = parsed,
            existingPublicEnvJson = existingPub,
            existingPrivateEnvJson = null
        )

        val pubObj = JsonParser.parseString(mergedPub).asJsonObject
        assertEquals("http://localhost:8080", pubObj.getAsJsonObject("dev").get("host").asString)
        assertEquals("https://staging.api.local", pubObj.getAsJsonObject("staging").get("host").asString)
        // Ключ jwtToken удалён из публичного файла и перенесён в private
        assertFalse(pubObj.getAsJsonObject("staging").has("jwtToken"))

        assertNotNull(mergedPriv)
        val privObj = JsonParser.parseString(mergedPriv!!).asJsonObject
        assertEquals("tok-secret-1", privObj.getAsJsonObject("staging").get("jwtToken").asString)
        assertEquals("p@ssword", privObj.getAsJsonObject("staging").get("servicePassword").asString)
    }

    @Test
    fun `should export public and private env files to Postman Environment JSON with secret types`() {
        val publicJson = """
            {
              "prod": {
                "host": "https://api.example.com",
                "timeout": "30",
                "api_key": "public-placed-key",
                "Security": {
                  "Auth": {
                    "default": { "Type": "Bearer" }
                  }
                }
              }
            }
        """.trimIndent()

        val privateJson = """
            {
              "prod": {
                "customVarFromPrivate": "secret-val-999"
              }
            }
        """.trimIndent()

        val exported = PostmanEnvironmentConverter.exportToPostmanEnvironment(
            publicEnvJson = publicJson,
            privateEnvJson = privateJson,
            environmentName = "prod"
        )

        assertTrue(PostmanEnvironmentConverter.isPostmanEnvironmentJson(exported))

        val root = JsonParser.parseString(exported).asJsonObject
        assertEquals("prod", root.get("name").asString)
        assertEquals("environment", root.get("_postman_variable_scope").asString)

        val values = root.getAsJsonArray("values")
        val entriesByKey = values.associate { el ->
            val obj = el.asJsonObject
            obj.get("key").asString to (obj.get("value").asString to obj.get("type").asString)
        }

        // Служебная секция Security не попадает в плоские переменные
        assertFalse(entriesByKey.containsKey("Security"))

        // Обычные переменные из public -> default
        assertEquals("https://api.example.com" to "default", entriesByKey["host"])
        assertEquals("30" to "default", entriesByKey["timeout"])

        // Переменная с именем api_key из public и любая переменная из private -> secret
        assertEquals("public-placed-key" to "secret", entriesByKey["api_key"])
        assertEquals("secret-val-999" to "secret", entriesByKey["customVarFromPrivate"])

        // Round-trip: обратный импорт восстанавливает исходное разделение public / private
        val reimported = PostmanEnvironmentConverter.parsePostmanEnvironment(exported)
        assertEquals(mapOf("host" to "https://api.example.com", "timeout" to "30"), reimported.publicVariables)
        assertEquals(
            mapOf("api_key" to "public-placed-key", "customVarFromPrivate" to "secret-val-999"),
            reimported.privateSecretVariables
        )
    }
}
