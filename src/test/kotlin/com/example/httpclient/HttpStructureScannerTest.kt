package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HttpStructureScannerTest {

    @Test
    fun `should scan variables and all HTTP, GraphQL, gRPC and WebSocket requests with accurate offsets`() {
        val rawHttp = """
            @host = https://api.naukotheka.ru
            @version = v1

            ### Search Articles
            POST {{host}}/api/{{version}}/search
            Content-Type: application/json

            {"query": "Флоренский"}

            > {%
                // POST внутри скрипта не должен восприниматься как отдельный запрос
                client.assert(response.status === 200);
            %}

            GET {{host}}/api/{{version}}/health

            ### GraphQL Publications
            GRAPHQL {{host}}/graphql

            query { publications { id } }

            ### Order gRPC Service
            GRPC localhost:9090/com.example.OrderService/CreateOrder

            {"id": "1"}

            ### Live Notifications
            WS wss://api.naukotheka.ru/ws
        """.trimIndent()

        val items = HttpStructureScanner.scanFileStructure(rawHttp)
        assertEquals(7, items.size)

        // 1-2. Переменные файла
        assertEquals(HttpStructureNodeKind.VARIABLE, items[0].kind)
        assertEquals("@host", items[0].title)
        assertEquals("https://api.naukotheka.ru", items[0].subtitle)

        assertEquals(HttpStructureNodeKind.VARIABLE, items[1].kind)
        assertEquals("@version", items[1].title)

        // 3. Именованный POST-запрос (из секции ### Search Articles)
        assertEquals(HttpStructureNodeKind.HTTP_MUTATION, items[2].kind)
        assertEquals("Search Articles", items[2].title)
        assertEquals("POST {{host}}/api/{{version}}/search", items[2].subtitle)
        assertEquals("POST", rawHttp.substring(items[2].startOffset, items[2].startOffset + 4))

        // 4. Безымянный GET-запрос
        assertEquals(HttpStructureNodeKind.HTTP_GET_LIKE, items[3].kind)
        assertEquals("GET {{host}}/api/{{version}}/health", items[3].title)
        assertNull(items[3].subtitle)

        // 5. GraphQL
        assertEquals(HttpStructureNodeKind.GRAPHQL, items[4].kind)
        assertEquals("GraphQL Publications", items[4].title)

        // 6. gRPC
        assertEquals(HttpStructureNodeKind.GRPC, items[5].kind)
        assertEquals("Order gRPC Service", items[5].title)

        // 7. WebSocket
        assertEquals(HttpStructureNodeKind.WEBSOCKET, items[6].kind)
        assertEquals("Live Notifications", items[6].title)
    }
}
