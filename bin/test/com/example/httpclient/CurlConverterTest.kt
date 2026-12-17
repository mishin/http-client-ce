package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CurlConverterTest {

    @Test
    fun `should convert ParsedHttpRequest to cURL command`() {
        val request = ParsedHttpRequest(
            method = "POST",
            url = "https://api.example.com/v1/orders",
            headers = linkedMapOf(
                "Authorization" to "Bearer my-token",
                "Content-Type" to "application/json"
            ),
            body = """{"item":"book","qty":2}"""
        )

        val curl = CurlConverter.toCurl(request)

        assertTrue(curl.startsWith("curl -X POST"))
        assertTrue(curl.contains("'https://api.example.com/v1/orders'"))
        assertTrue(curl.contains("-H 'Authorization: Bearer my-token'"))
        assertTrue(curl.contains("-H 'Content-Type: application/json'"))
        assertTrue(curl.contains("""-d '{"item":"book","qty":2}'"""))
    }

    @Test
    fun `should parse multiline cURL command into formatted http snippet`() {
        val curlCommand = """
            curl --location --request PUT 'https://api.example.com/v1/users/77' \
              --header 'Content-Type: application/json' \
              --header 'X-Client-Id: web-app' \
              --data-raw '{"name": "Nikolay", "active": true}'
        """.trimIndent()

        val httpSnippet = CurlConverter.fromCurlToHttp(curlCommand)

        assertNotNull(httpSnippet)
        assertTrue(httpSnippet!!.contains("PUT https://api.example.com/v1/users/77"))
        assertTrue(httpSnippet.contains("Content-Type: application/json"))
        assertTrue(httpSnippet.contains("X-Client-Id: web-app"))
        assertTrue(httpSnippet.contains("\"name\": \"Nikolay\""))
    }
}
