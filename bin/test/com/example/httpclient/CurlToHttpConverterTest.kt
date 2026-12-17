package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CurlToHttpConverterTest {

    @Test
    fun `should convert multiline Chrome DevTools cURL with ANSI-C quotes, headers and JSON body`() {
        val chromeCurl = """
            curl 'https://api.example.com/v1/orders' \
              -H 'Accept: application/json' \
              -H 'Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.token' \
              -b 'session_id=xyz123; locale=ru' \
              --data-raw ${'$'}'{"customer":"Николай","items":[{"sku":"BOOK-1","qty":2}]}' \
              --compressed
        """.trimIndent()

        assertTrue(CurlToHttpConverter.looksLikeCurlCommand(chromeCurl))

        val parsed = CurlToHttpConverter.parseSingleCurlCommand(chromeCurl)
        assertEquals("POST", parsed.method)
        assertEquals("https://api.example.com/v1/orders", parsed.url)
        assertEquals("application/json", parsed.headers["Accept"])
        assertEquals("Bearer eyJhbGciOiJIUzI1NiJ9.token", parsed.headers["Authorization"])
        assertEquals("session_id=xyz123; locale=ru", parsed.headers["Cookie"])
        assertEquals("application/json", parsed.headers["Content-Type"])
        assertNotNull(parsed.body)
        assertTrue(parsed.body!!.contains("\"customer\": \"Николай\""))

        val renderedHttp = CurlToHttpConverter.convertToHttpFormat(chromeCurl)
        assertTrue(renderedHttp.startsWith("### POST /v1/orders\nPOST https://api.example.com/v1/orders"))
    }

    @Test
    fun `should handle --get with --data-urlencode and Basic Auth -u flag`() {
        val curlGet = """
            curl -G -u "admin:s3cr3t" \
              --data-urlencode "q=hello world" \
              --data-urlencode "page=2" \
              "https://search.example.com/api/items?active=true"
        """.trimIndent()

        val parsed = CurlToHttpConverter.parseSingleCurlCommand(curlGet)
        assertEquals("GET", parsed.method)
        assertEquals("https://search.example.com/api/items?active=true&q=hello+world&page=2", parsed.url)
        assertEquals("Basic YWRtaW46czNjcjN0", parsed.headers["Authorization"])
    }

    @Test
    fun `should convert multipart --form and multiple sequential cURL commands`() {
        val multiCurl = """
            curl -X DELETE https://api.example.com/v1/cache/orders

            curl -F "title=Report" -F "document=@/tmp/report.pdf" https://api.example.com/v1/files
        """.trimIndent()

        val httpText = CurlToHttpConverter.convertToHttpFormat(multiCurl)
        assertTrue(httpText.contains("DELETE https://api.example.com/v1/cache/orders"))
        assertTrue(httpText.contains("POST https://api.example.com/v1/files"))
        assertTrue(httpText.contains("Content-Disposition: form-data; name=\"document\"; filename=\"report.pdf\""))
        assertTrue(httpText.contains("< /tmp/report.pdf"))

        assertFalse(CurlToHttpConverter.looksLikeCurlCommand("GET https://example.com"))
        assertThrows(IllegalArgumentException::class.java) {
            CurlToHttpConverter.parseSingleCurlCommand("curl -H 'Accept: application/json'")
        }
    }
}
