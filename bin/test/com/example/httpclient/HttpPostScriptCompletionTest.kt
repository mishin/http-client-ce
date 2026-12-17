package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpPostScriptCompletionTest {

    @Test
    fun `should detect whether caret is inside an open post-response script block`() {
        val docWithOpenScript = """
            POST https://api.example.com/v1/orders
            Content-Type: application/json

            {"sku": "BOOK-1"}

            > {%
                client.test("Check response", function() {
                    const id = response.body.data.
        """.trimIndent()

        val prefix = HttpPostScriptCompletionContributor.extractActivePostScriptPrefix(
            documentText = docWithOpenScript,
            caretOffset = docWithOpenScript.length
        )
        assertNotNull(prefix)
        assertTrue(prefix!!.endsWith("response.body.data."))

        val docWithClosedScript = """
            GET https://api.example.com/v1/ping

            > {%
                client.assert(response.status === 200);
            %}

            GET https://api.example.com/v1/next
        """.trimIndent()

        assertNull(
            HttpPostScriptCompletionContributor.extractActivePostScriptPrefix(
                documentText = docWithClosedScript,
                caretOffset = docWithClosedScript.length
            )
        )
    }

    @Test
    fun `should analyze response body chains, header lookups, response and client members`() {
        val bodyCtx = HttpPostScriptCompletionContributor.analyzePostScriptContext(
            "client.assert(response.body.order.items[0].sk"
        ) as HttpPostScriptCompletionContributor.ScriptCompletionContext.ResponseBodyField

        assertEquals(listOf("order", "items[0]"), bodyCtx.propertySegments)
        assertEquals("sk", bodyCtx.currentPrefix)

        val headerCtx = HttpPostScriptCompletionContributor.analyzePostScriptContext(
            """const ct = response.headers.valueOf("Content-"""
        ) as HttpPostScriptCompletionContributor.ScriptCompletionContext.ResponseHeaderName
        assertEquals("Content-", headerCtx.currentPrefix)

        val respMemberCtx = HttpPostScriptCompletionContributor.analyzePostScriptContext(
            "if (response.st"
        ) as HttpPostScriptCompletionContributor.ScriptCompletionContext.ResponseMember
        assertEquals("st", respMemberCtx.currentPrefix)

        val clientCtx = HttpPostScriptCompletionContributor.analyzePostScriptContext(
            "client.gl"
        ) as HttpPostScriptCompletionContributor.ScriptCompletionContext.ClientMember
        assertEquals("gl", clientCtx.currentPrefix)
    }

    @Test
    fun `should navigate cached JSON response tree across nested objects and arrays`() {
        val sampleResponseJson = """
            {
              "status": "OK",
              "order": {
                "id": "ord-999",
                "items": [
                  {
                    "sku": "BOOK-42",
                    "quantity": 2,
                    "inStock": true
                  }
                ]
              }
            }
        """.trimIndent()

        val snapshot = HttpLastResponseCache.createSnapshot(
            method = "POST",
            url = "https://api.example.com/v1/orders",
            statusCode = 201,
            headers = mapOf("Content-Type" to "application/json", "X-Request-Id" to "req-1"),
            rawBody = sampleResponseJson
        )

        val rootObj = HttpPostScriptCompletionContributor.resolveJsonObjectAtSegments(
            rootJson = snapshot.parsedJson!!,
            segments = emptyList()
        )!!
        assertTrue(rootObj.has("status"))
        assertTrue(rootObj.has("order"))

        val itemObj = HttpPostScriptCompletionContributor.resolveJsonObjectAtSegments(
            rootJson = snapshot.parsedJson!!,
            segments = listOf("order", "items[0]")
        )!!
        assertEquals("BOOK-42", itemObj.get("sku").asString)
        assertEquals(2, itemObj.get("quantity").asInt)
        assertTrue(itemObj.get("inStock").asBoolean)
    }
}
