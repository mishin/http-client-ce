package com.example.httpclient

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpToInsomniaConverterTest {

    @Test
    fun `should export HTTP, GraphQL, WebSocket and gRPC requests to valid Insomnia v4 JSON`() {
        val rawHttp = """
            @host = https://api.example.com
            @tenantId = org-42

            ### Create Order
            POST {{host}}/api/v1/orders?dryRun=false&source={{tenantId}}
            Content-Type: application/json
            Authorization: Bearer {{authToken}}
            X-Trace-Id: {{$uuid}}

            {"sku": "BOOK-101", "qty": 3}

            ### Fetch Orders GraphQL
            GRAPHQL {{host}}/graphql

            query { orders { id } }

            ### Order Events Stream
            WS wss://api.example.com/ws/orders

            ### Reserve Inventory gRPC
            GRPC localhost:9090/com.example.StockService/Reserve

            {"sku": "BOOK-101"}
        """.trimIndent()

        val exportedJson = HttpToInsomniaConverter.convertFromHttpContent(
            rawHttpText = rawHttp,
            workspaceName = "Naukotheka API"
        )

        val root = JsonParser.parseString(exportedJson).asJsonObject
        assertEquals("export", root.get("_type").asString)
        assertEquals(4, root.get("__export_format").asInt)

        val resources = root.getAsJsonArray("resources")
        // 1 workspace + 1 environment + 4 requests = 6 ресурсов
        assertEquals(6, resources.size())

        val byType = resources.map { it.asJsonObject }.groupBy { it.get("_type").asString }

        // 1. Workspace
        val workspace = byType["workspace"]!!.single()
        assertEquals("Naukotheka API", workspace.get("name").asString)

        // 2. Base Environment
        val env = byType["environment"]!!.single()
        val envData = env.getAsJsonObject("data")
        assertEquals("https://api.example.com", envData.get("host").asString)
        assertEquals("org-42", envData.get("tenantId").asString)

        // 3. HTTP & GraphQL requests
        val httpRequests = byType["request"]!!
        assertEquals(2, httpRequests.size)

        val postOrder = httpRequests[0]
        assertEquals("Create Order", postOrder.get("name").asString)
        assertEquals("POST", postOrder.get("method").asString)
        assertEquals("{{ _.host }}/api/v1/orders", postOrder.get("url").asString)

        // Bearer токен вынесен в секцию authentication
        val authObj = postOrder.getAsJsonObject("authentication")
        assertEquals("bearer", authObj.get("type").asString)
        assertEquals("{{ _.authToken }}", authObj.get("token").asString)

        // Query-параметры вынесены в parameters, {{$uuid}} в заголовке остался без _.
        val params = postOrder.getAsJsonArray("parameters")
        assertEquals(2, params.size())
        assertEquals("dryRun", params[0].asJsonObject.get("name").asString)
        assertEquals("false", params[0].asJsonObject.get("value").asString)
        assertEquals("source", params[1].asJsonObject.get("name").asString)
        assertEquals("{{ _.tenantId }}", params[1].asJsonObject.get("value").asString)

        val headers = postOrder.getAsJsonArray("headers")
        val traceHeader = headers.first { it.asJsonObject.get("name").asString == "X-Trace-Id" }.asJsonObject
        assertEquals("{{\$uuid}}", traceHeader.get("value").asString)

        // GraphQL запрос преобразован в POST с mimeType application/graphql
        val graphqlReq = httpRequests[1]
        assertEquals("POST", graphqlReq.get("method").asString)
        assertEquals("application/graphql", graphqlReq.getAsJsonObject("body").get("mimeType").asString)

        // 4. WebSocket запрос
        val wsReq = byType["websocket_request"]!!.single()
        assertEquals("wss://api.example.com/ws/orders", wsReq.get("url").asString)

        // 5. gRPC запрос
        val grpcReq = byType["grpc_request"]!!.single()
        assertEquals("localhost:9090", grpcReq.get("url").asString)
        assertEquals("/com.example.StockService/Reserve", grpcReq.get("protoMethodName").asString)
        assertNotNull(grpcReq.getAsJsonObject("body").get("text"))
    }

    @Test
    fun `should convert user variables to Insomnia syntax while leaving dynamic macros intact`() {
        val converted = HttpToInsomniaConverter.convertVariablesToInsomniaSyntax(
            "{{host}}/items/{{itemId}}?req={{$uuid}}&ts={{$timestamp}}"
        )
        assertEquals("{{ _.host }}/items/{{ _.itemId }}?req={{$uuid}}&ts={{$timestamp}}", converted)
        assertTrue(converted.contains("{{ _.host }}"))
    }
}
