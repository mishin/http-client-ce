package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpCodeVisionAnchorScannerTest {

    @Test
    fun `should detect anchors and exact TextRanges for HTTP, GraphQL, gRPC and WebSocket requests`() {
        val docText = """
            @host = https://api.example.com

            ### 1. Get Orders
            GET {{host}}/api/v1/orders?page=1
            Accept: application/json

            ### 2. Create Order
              POST {{host}}/api/v1/orders
            Content-Type: application/json

            {"sku": "BOOK-1"}

            ### 3. GraphQL Query
            GRAPHQL {{host}}/graphql

            query { orders { id } }

            ### 4. gRPC Call
            GRPC localhost:9090/com.example.OrderService/Create

            {"id": "1"}

            ### 5. WebSocket Stream
            WS wss://api.example.com/ws
        """.trimIndent()

        val anchors = HttpCodeVisionAnchorScanner.scanRequestAnchors(docText)
        assertEquals(5, anchors.size)

        assertEquals("GET", anchors[0].method)
        assertEquals("{{host}}/api/v1/orders?page=1", anchors[0].url)
        assertEquals(
            "GET {{host}}/api/v1/orders?page=1",
            docText.substring(anchors[0].lineRange.startOffset, anchors[0].lineRange.endOffset)
        )

        assertEquals("POST", anchors[1].method)
        assertEquals(
            "POST {{host}}/api/v1/orders",
            docText.substring(anchors[1].lineRange.startOffset, anchors[1].lineRange.endOffset)
        )

        assertEquals("GRAPHQL", anchors[2].method)
        assertEquals("{{host}}/graphql", anchors[2].url)

        assertEquals("GRPC", anchors[3].method)
        assertEquals("localhost:9090/com.example.OrderService/Create", anchors[3].url)

        assertEquals("WS", anchors[4].method)
        assertEquals("wss://api.example.com/ws", anchors[4].url)
    }

    @Test
    fun `should return empty list for files containing only comments and variables`() {
        val docText = """
            # Only variables and comments
            @host = http://localhost:8080
            // GET http://commented-out.example.com
        """.trimIndent()

        assertTrue(HttpCodeVisionAnchorScanner.scanRequestAnchors(docText).isEmpty())
    }
}
