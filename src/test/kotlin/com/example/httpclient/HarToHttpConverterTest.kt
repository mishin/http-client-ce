package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HarToHttpConverterTest {

    @Test
    fun `should filter out CSS, JS, images, fonts and OPTIONS preflight while importing REST and GraphQL API calls`() {
        val sampleHarJson = """
            {
              "log": {
                "version": "1.2",
                "creator": { "name": "WebInspector", "version": "537.36" },
                "pages": [ { "id": "page_1", "title": "Orders Dashboard" } ],
                "entries": [
                  {
                    "_resourceType": "stylesheet",
                    "request": { "method": "GET", "url": "https://cdn.example.com/assets/app.css", "headers": [] },
                    "response": { "status": 200, "content": { "mimeType": "text/css" } }
                  },
                  {
                    "_resourceType": "script",
                    "request": { "method": "GET", "url": "https://cdn.example.com/assets/bundle.js?v=12", "headers": [] },
                    "response": { "status": 200, "content": { "mimeType": "application/javascript" } }
                  },
                  {
                    "_resourceType": "image",
                    "request": { "method": "GET", "url": "https://cdn.example.com/logo.svg", "headers": [] },
                    "response": { "status": 200, "content": { "mimeType": "image/svg+xml" } }
                  },
                  {
                    "_resourceType": "preflight",
                    "request": { "method": "OPTIONS", "url": "https://api.example.com/v1/orders", "headers": [] },
                    "response": { "status": 204, "content": { "mimeType": "text/plain" } }
                  },
                  {
                    "_resourceType": "fetch",
                    "request": {
                      "method": "POST",
                      "url": "https://api.example.com/v1/orders",
                      "headers": [
                        { "name": ":method", "value": "POST" },
                        { "name": "Host", "value": "api.example.com" },
                        { "name": "sec-ch-ua-platform", "value": "\"Linux\"" },
                        { "name": "Authorization", "value": "Bearer jwt-token-123" },
                        { "name": "Content-Type", "value": "application/json" }
                      ],
                      "postData": {
                        "mimeType": "application/json",
                        "text": "{\"sku\":\"BOOK-1\",\"qty\":2}"
                      }
                    },
                    "response": { "status": 201, "content": { "mimeType": "application/json" } }
                  },
                  {
                    "_resourceType": "xhr",
                    "request": {
                      "method": "POST",
                      "url": "https://api.example.com/graphql",
                      "headers": [
                        { "name": "Content-Type", "value": "application/json" }
                      ],
                      "postData": {
                        "mimeType": "application/json",
                        "text": "{\"query\":\"query { orders { id } }\",\"variables\":{\"limit\":10}}"
                      }
                    },
                    "response": { "status": 200, "content": { "mimeType": "application/json" } }
                  }
                ]
              }
            }
        """.trimIndent()

        assertTrue(HarToHttpConverter.isHarArchiveJson(sampleHarJson))

        val result = HarToHttpConverter.convertHarToHttp(sampleHarJson)

        assertEquals(6, result.totalEntriesCount)
        assertEquals(2, result.importedRequestsCount)
        assertEquals(4, result.skippedEntriesCount)
        assertEquals("https://api.example.com", result.extractedHost)

        val http = result.httpText
        // Выделен @host и применён в URL
        assertTrue(http.contains("@host = https://api.example.com"))
        assertTrue(http.contains("POST {{host}}/v1/orders"))
        assertTrue(http.contains("Authorization: Bearer jwt-token-123"))
        assertTrue(http.contains("\"sku\": \"BOOK-1\""))
        assertTrue(http.contains("client.assert(response.status === 201);"))

        // GraphQL запрос преобразован в блок GRAPHQL
        assertTrue(http.contains("GRAPHQL {{host}}/graphql"))
        assertTrue(http.contains("query { orders { id } }"))

        // Статические ресурсы и браузерные псевдо-/sec-заголовки отфильтрованы
        assertFalse(http.contains("app.css"))
        assertFalse(http.contains("bundle.js"))
        assertFalse(http.contains("logo.svg"))
        assertFalse(http.contains("OPTIONS"))
        assertFalse(http.contains(":method"))
        assertFalse(http.contains("sec-ch-ua-platform"))
    }
}
