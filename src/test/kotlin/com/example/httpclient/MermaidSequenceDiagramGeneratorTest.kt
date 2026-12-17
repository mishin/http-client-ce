package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MermaidSequenceDiagramGeneratorTest {

    @Test
    fun `should generate Mermaid sequenceDiagram for multi-service HTTP, GraphQL, gRPC and error flows`() {
        val entries = listOf(
            HttpHistoryEntry(
                request = ParsedHttpRequest(
                    name = "Authenticate User",
                    method = "POST",
                    url = "https://auth.example.com/oauth/token",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"grant_type":"password"}"""
                ),
                statusCode = 200,
                elapsedMs = 85,
                formattedOutput = "HTTP/1.1 200 OK"
            ),
            HttpHistoryEntry(
                request = ParsedHttpRequest(
                    name = "Fetch Orders via GraphQL",
                    method = "GRAPHQL",
                    url = "https://api.example.com:8443/graphql",
                    headers = emptyMap(),
                    body = "query GetActiveOrders { orders { id } }"
                ),
                statusCode = 200,
                elapsedMs = 140,
                formattedOutput = "HTTP/1.1 200 OK"
            ),
            HttpHistoryEntry(
                request = ParsedHttpRequest(
                    method = "GRPC",
                    url = "localhost:9090/com.example.inventory.StockService/ReserveStock",
                    headers = emptyMap(),
                    body = """{"sku":"BOOK-1"}"""
                ),
                statusCode = 200,
                elapsedMs = 22,
                formattedOutput = "// GRPC OK"
            ),
            HttpHistoryEntry(
                request = ParsedHttpRequest(
                    method = "POST",
                    url = "https://api.example.com:8443/api/v1/payments",
                    headers = emptyMap(),
                    body = "{}"
                ),
                statusCode = 502,
                elapsedMs = 1200,
                formattedOutput = "HTTP/1.1 502 Bad Gateway"
            )
        )

        val mermaid = MermaidSequenceDiagramGenerator.generateSequenceDiagram(
            entries = entries,
            title = "Checkout End-to-End Flow",
            environmentName = "staging",
            wrapInMarkdownFence = true
        )

        assertTrue(mermaid.startsWith("```mermaid\n"))
        assertTrue(mermaid.endsWith("```\n"))
        assertTrue(mermaid.contains("title: Checkout End-to-End Flow"))
        assertTrue(mermaid.contains("sequenceDiagram"))
        assertTrue(mermaid.contains("autonumber"))
        assertTrue(mermaid.contains("actor Client as HTTP Client CE (staging)"))

        // Уникальные участники по хостам (api.example.com:8443 объявлен один раз для 2 запросов)
        assertTrue(mermaid.contains("participant auth_example_com as auth.example.com"))
        assertTrue(mermaid.contains("participant api_example_com_8443 as api.example.com:8443"))
        assertTrue(mermaid.contains("participant localhost_9090 as localhost:9090"))
        assertEquals(
            1,
            Regex("participant api_example_com_8443 as").findAll(mermaid).count()
        )

        // Заметки и стрелки вызовов / ответов
        assertTrue(mermaid.contains("Note over Client,auth_example_com: Authenticate User"))
        assertTrue(mermaid.contains("Client->>auth_example_com: POST /oauth/token"))
        assertTrue(mermaid.contains("auth_example_com-->>Client: 200 OK (85 ms)"))

        assertTrue(mermaid.contains("Client->>api_example_com_8443: GRAPHQL query GetActiveOrders (/graphql)"))
        assertTrue(mermaid.contains("Client->>localhost_9090: GRPC StockService/ReserveStock"))
        assertTrue(mermaid.contains("localhost_9090-->>Client: gRPC OK (22 ms)"))

        // Ошибочный ответ использует пунктирную стрелку с крестиком (--x)
        assertTrue(mermaid.contains("api_example_com_8443--xClient: 502 Bad Gateway (1200 ms)"))
    }

    @Test
    fun `should sanitize Mermaid control characters in titles and labels`() {
        val sanitized = MermaidSequenceDiagramGenerator.sanitizeMermaidText("Step #1; line1\nline2")
        assertEquals("Step 1, line1 line2", sanitized)
    }
}
