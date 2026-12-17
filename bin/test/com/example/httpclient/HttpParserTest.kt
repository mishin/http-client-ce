package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpParserTest {

    @Test
    fun `should extract file variables and substitute with external environment priority`() {
        val httpText = """
            @host = http://localhost:8080
            @api_version = v1
            @timeout = 5000

            ### Get user profile
            GET {{host}}/api/{{api_version}}/users/{{userId}}?timeout={{timeout}}
            Authorization: Bearer {{token}}
        """.trimIndent()

        val externalVars = mapOf(
            "host" to "https://staging.example.com",
            "userId" to "42",
            "token" to "jwt-secret-token"
        )

        val requestLine = HttpParser.findAllRequestStartLines(httpText).single()
        val parsed = HttpParser.parseAtLine(httpText, requestLine, externalVars)

        assertNotNull(parsed)
        assertEquals("GET", parsed!!.method)
        assertEquals("https://staging.example.com/api/v1/users/42?timeout=5000", parsed.url)
        assertEquals("Bearer jwt-secret-token", parsed.headers["Authorization"])
    }

    @Test
    fun `should resolve built-in dynamic variables`() {
        val template = """
            {
              "requestId": "{{\$uuid}}",
              "timestamp": "{{\$timestamp}}",
              "isoDate": "{{\$isoTimestamp}}",
              "randomNumber": "{{\$randomInt 10 50}}"
            }
        """.trimIndent()

        val resolved = HttpParser.substituteVariables(template, emptyMap())

        assertFalse(resolved.contains("{{\$uuid}}"))
        assertFalse(resolved.contains("{{\$timestamp}}"))
        assertFalse(resolved.contains("{{\$isoTimestamp}}"))
        assertFalse(resolved.contains("{{\$randomInt"))

        val uuidRegex = Regex("\"requestId\": \"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\"")
        assertTrue(uuidRegex.containsMatchIn(resolved), "Expected valid UUID in: $resolved")

        val randomMatch = Regex("\"randomNumber\": \"(\\d+)\"").find(resolved)
        assertNotNull(randomMatch)
        val randomValue = randomMatch!!.groupValues[1].toInt()
        assertTrue(randomValue in 10..49, "Expected randomInt in [10, 50), got $randomValue")
    }

    @Test
    fun `should parse pre-request and post-response scripts and reapply updated variables`() {
        val httpText = """
            @host = https://api.example.com

            ### Signed payment request
            < {%
              var sig = crypto.hmacSha256Hex("secret", "payload");
              request.variables.set("signature", sig);
            %}
            POST {{host}}/payments
            X-Signature: {{signature}}
            Content-Type: application/json

            {
              "orderId": "{{orderId}}"
            }

            > {%
              client.test("Status is 200", function() {
                client.assert(response.status === 200);
              });
            %}
        """.trimIndent()

        val requestLine = HttpParser.findAllRequestStartLines(httpText).single()
        val initial = HttpParser.parseAtLine(httpText, requestLine, emptyMap())

        assertNotNull(initial)
        assertNotNull(initial!!.preScript)
        assertTrue(initial.preScript!!.contains("crypto.hmacSha256Hex"))
        assertNotNull(initial.postScript)
        assertTrue(initial.postScript!!.contains("client.test"))

        // Симулируем обновление переменных после выполнения pre-request скрипта
        val updatedVars = initial.resolvedVariables + mapOf(
            "signature" to "deadbeef123456",
            "orderId" to "ORD-900"
        )
        val reapplied = HttpParser.reapplyVariables(initial, updatedVars)

        assertEquals("deadbeef123456", reapplied.headers["X-Signature"])
        assertTrue(reapplied.body!!.contains("\"orderId\": \"ORD-900\""))
    }

    @Test
    fun `should preserve multipart body boundaries and file directives`() {
        val httpText = """
            ### Upload avatar
            POST https://api.example.com/upload
            Content-Type: multipart/form-data; boundary=WebAppBoundary

            --WebAppBoundary
            Content-Disposition: form-data; name="description"

            User profile photo
            --WebAppBoundary
            Content-Disposition: form-data; name="file"; filename="avatar.png"
            Content-Type: image/png

            < ./fixtures/avatar.png
            --WebAppBoundary--
        """.trimIndent()

        val requestLine = HttpParser.findAllRequestStartLines(httpText).single()
        val parsed = HttpParser.parseAtLine(httpText, requestLine, emptyMap())

        assertNotNull(parsed)
        assertEquals("POST", parsed!!.method)
        assertEquals("multipart/form-data; boundary=WebAppBoundary", parsed.headers["Content-Type"])
        assertNotNull(parsed.body)
        assertTrue(parsed.body!!.contains("Content-Disposition: form-data; name=\"file\"; filename=\"avatar.png\""))
        assertTrue(parsed.body!!.contains("< ./fixtures/avatar.png"))
    }

    @Test
    fun `should find all request start lines ignoring comments and scripts`() {
        val httpText = """
            # GET https://commented-out.example.com
            ### First request
            GET https://api.example.com/items

            > {%
              // POST https://inside-script.example.com
              client.log("done");
            %}

            ### Second request
            DELETE https://api.example.com/items/1

            ### Third GraphQL request
            GRAPHQL https://api.example.com/graphql
        """.trimIndent()

        val startLines = HttpParser.findAllRequestStartLines(httpText)
        assertEquals(3, startLines.size)

        val lines = httpText.lines()
        assertEquals("GET https://api.example.com/items", lines[startLines[0]].trim())
        assertEquals("DELETE https://api.example.com/items/1", lines[startLines[1]].trim())
        assertEquals("GRAPHQL https://api.example.com/graphql", lines[startLines[2]].trim())
    }
}
