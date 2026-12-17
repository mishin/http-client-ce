package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ResponseDiffNormalizerTest {

    @Test
    fun `should produce identical normalized output for JSON responses with shuffled object keys and headers`() {
        val responseA = """
            HTTP/1.1 200 OK
            X-Trace-Id: abc-123
            Content-Type: application/json

            {"z_flag":true,"a_id":42,"nested":{"second":"B","first":"A"},"items":[{"y":2,"x":1}]}
        """.trimIndent()

        val responseB = """
            HTTP/1.1 200 OK
            Content-Type: application/json
            X-Trace-Id: abc-123

            {
              "items": [
                {
                  "x": 1,
                  "y": 2
                }
              ],
              "nested": {
                "first": "A",
                "second": "B"
              },
              "a_id": 42,
              "z_flag": true
            }
        """.trimIndent()

        val normalizedA = ResponseDiffNormalizer.normalizeForDiff(responseA)
        val normalizedB = ResponseDiffNormalizer.normalizeForDiff(responseB)

        assertEquals(normalizedA, normalizedB)
        assertTrue(normalizedA.indexOf("\"a_id\"") < normalizedA.indexOf("\"items\""))
        assertTrue(normalizedA.indexOf("\"items\"") < normalizedA.indexOf("\"nested\""))
        assertTrue(normalizedA.indexOf("\"nested\"") < normalizedA.indexOf("\"z_flag\""))
        assertTrue(normalizedA.indexOf("\"first\"") < normalizedA.indexOf("\"second\""))
    }

    @Test
    fun `should detect real value differences while preserving array element order`() {
        val arr1 = ResponseDiffNormalizer.sortAndPrettyPrintJson("""{"list":[1,2,3]}""")
        val arr2 = ResponseDiffNormalizer.sortAndPrettyPrintJson("""{"list":[3,2,1]}""")

        assertNotEquals(arr1, arr2)
    }

    @Test
    fun `should return null for non-JSON payloads and preserve plain text cleanly`() {
        assertNull(ResponseDiffNormalizer.sortAndPrettyPrintJson("<html><body>Hello</body></html>"))

        val plainResponse = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nHello World   "
        val normalized = ResponseDiffNormalizer.normalizeForDiff(plainResponse)
        assertEquals("HTTP/1.1 200 OK\nContent-Type: text/plain\n\nHello World", normalized)
    }
}
