package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpHeaderCompletionTest {

    @Test
    fun `should detect header name and header value contexts strictly inside request headers block`() {
        val docWithHeaderNameCaret = """
            POST https://api.example.com/v1/orders
            Authorization: Bearer {{token}}
            Con
        """.trimIndent()

        val nameCtx = HttpHeaderCompletionContributor.analyzeCaretInHeadersSection(
            documentText = docWithHeaderNameCaret,
            caretOffset = docWithHeaderNameCaret.length
        ) as? HttpHeaderCompletionContributor.HeaderCaretContext.HeaderName

        assertNotNull(nameCtx)
        assertEquals("Con", nameCtx!!.typedPrefix)
        assertFalse(nameCtx.hasColonAfterCaret)

        val docWithHeaderValueCaret = """
            POST https://api.example.com/v1/orders
            Content-Type: application/js
        """.trimIndent()

        val valCtx = HttpHeaderCompletionContributor.analyzeCaretInHeadersSection(
            documentText = docWithHeaderValueCaret,
            caretOffset = docWithHeaderValueCaret.length
        ) as? HttpHeaderCompletionContributor.HeaderCaretContext.HeaderValue

        assertNotNull(valCtx)
        assertEquals("Content-Type", valCtx!!.headerName)
        assertEquals("application/js", valCtx.typedValuePrefix)
    }

    @Test
    fun `should NOT trigger header completion inside request body or outside request block`() {
        val docWithBodyCaret = """
            POST https://api.example.com/v1/orders
            Content-Type: application/json

            {
              "Content-Type": "not-a-header"
            }
        """.trimIndent()

        val bodyOffset = docWithBodyCaret.indexOf("\"not-a-header\"")
        assertNull(
            HttpHeaderCompletionContributor.analyzeCaretInHeadersSection(
                documentText = docWithBodyCaret,
                caretOffset = bodyOffset
            )
        )

        val topOfFileDoc = """
            @host = https://api.example.com
            Con
        """.trimIndent()
        assertNull(
            HttpHeaderCompletionContributor.analyzeCaretInHeadersSection(
                documentText = topOfFileDoc,
                caretOffset = topOfFileDoc.length
            )
        )
    }

    @Test
    fun `should provide rich MIME types, Cache-Control directives and Authorization schemes`() {
        val contentTypeValues = HttpHeaderCompletionContributor.getValuesForHeader("Content-Type").map { it.value }
        assertTrue(contentTypeValues.contains("application/json"))
        assertTrue(contentTypeValues.contains("application/x-www-form-urlencoded"))
        assertTrue(contentTypeValues.contains("multipart/form-data"))
        assertFalse(contentTypeValues.contains("*/*"))

        val acceptValues = HttpHeaderCompletionContributor.getValuesForHeader("Accept").map { it.value }
        assertTrue(acceptValues.contains("application/json"))
        assertTrue(acceptValues.contains("*/*"))

        val cacheValues = HttpHeaderCompletionContributor.getValuesForHeader("Cache-Control").map { it.value }
        assertTrue(cacheValues.contains("no-cache"))
        assertTrue(cacheValues.contains("no-store"))
        assertTrue(cacheValues.contains("max-age=0"))

        val authValues = HttpHeaderCompletionContributor.getValuesForHeader("Authorization").map { it.value }
        assertTrue(authValues.any { it.startsWith("Bearer ") })
        assertTrue(authValues.any { it.startsWith("Basic ") })
    }
}
