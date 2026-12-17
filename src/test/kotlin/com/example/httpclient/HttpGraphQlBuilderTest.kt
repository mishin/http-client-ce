package com.example.httpclient

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpGraphQlBuilderTest {

    @Test
    fun `should detect GraphQL requests by method and headers`() {
        val byMethod = ParsedHttpRequest("GRAPHQL", "https://api.example.com/graphql", emptyMap(), "{ users { id } }")
        val byContentType = ParsedHttpRequest(
            "POST",
            "https://api.example.com/graphql",
            mapOf("Content-Type" to "application/graphql"),
            "{ users { id } }"
        )
        val byRequestType = ParsedHttpRequest(
            "POST",
            "https://api.example.com/graphql",
            mapOf("X-Request-Type" to "GraphQL"),
            "{ users { id } }"
        )
        val plainRest = ParsedHttpRequest(
            "POST",
            "https://api.example.com/users",
            mapOf("Content-Type" to "application/json"),
            """{"name": "Alice"}"""
        )

        assertTrue(HttpGraphQlBuilder.isGraphQlRequest(byMethod))
        assertTrue(HttpGraphQlBuilder.isGraphQlRequest(byContentType))
        assertTrue(HttpGraphQlBuilder.isGraphQlRequest(byRequestType))
        assertFalse(HttpGraphQlBuilder.isGraphQlRequest(plainRest))
    }

    @Test
    fun `should pack query, operationName, and trailing JSON variables into standard JSON envelope`() {
        val rawBody = """
            query GetUserProfile(${'$'}id: ID!, ${'$'}includeRoles: Boolean!) {
              user(id: ${'$'}id) {
                id
                email
                roles @include(if: ${'$'}includeRoles)
              }
            }

            {
              "id": "user-101",
              "includeRoles": true
            }
        """.trimIndent()

        val request = ParsedHttpRequest(
            method = "GRAPHQL",
            url = "https://api.example.com/graphql",
            headers = mapOf(
                "Authorization" to "Bearer token-123",
                "X-Request-Type" to "GraphQL"
            ),
            body = rawBody
        )

        val (method, headers, jsonPayload) = HttpGraphQlBuilder.buildGraphQlPayload(request)

        assertEquals("POST", method)
        assertEquals("application/json", headers["Content-Type"])
        assertEquals("Bearer token-123", headers["Authorization"])
        assertFalse(headers.containsKey("X-Request-Type"))

        val root = JsonParser.parseString(jsonPayload).asJsonObject
        assertEquals("GetUserProfile", root.get("operationName").asString)
        assertTrue(root.get("query").asString.contains("user(id: \$id)"))
        assertFalse(root.get("query").asString.contains("\"includeRoles\""))

        val varsObj = root.getAsJsonObject("variables")
        assertEquals("user-101", varsObj.get("id").asString)
        assertTrue(varsObj.get("includeRoles").asBoolean)
    }

    @Test
    fun `should handle shorthand GraphQL query without variables`() {
        val shorthandBody = """
            {
              health {
                status
                uptime
              }
            }
        """.trimIndent()

        val request = ParsedHttpRequest(
            method = "POST",
            url = "https://api.example.com/graphql",
            headers = mapOf("Content-Type" to "application/graphql"),
            body = shorthandBody
        )

        val (method, _, jsonPayload) = HttpGraphQlBuilder.buildGraphQlPayload(request)
        assertEquals("POST", method)

        val root = JsonParser.parseString(jsonPayload).asJsonObject
        assertTrue(root.get("query").asString.contains("uptime"))
        assertNull(root.get("variables"))
        assertNull(root.get("operationName"))
    }
}
