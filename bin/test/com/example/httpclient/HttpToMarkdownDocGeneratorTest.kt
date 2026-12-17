package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpToMarkdownDocGeneratorTest {

    @Test
    fun `should generate complete Markdown documentation with variables, TOC, tables, and cURL`() {
        val httpText = """
            # Public Orders API Specification
            # Base service endpoints for order management.
            @host = https://api.example.com
            @api_version = v1

            ### Create Order
            # Creates a new order and returns its identifier.
            < {%
              // Pre-request script comment must not leak into endpoint description
              request.variables.set("sig", "abc");
            %}
            POST {{host}}/api/{{api_version}}/orders?dryRun=true&source=web%20portal
            Authorization: Bearer {{auth_token}}
            Content-Type: application/json
            X-Custom-Pipe: val1|val2

            {
              "itemId": 100,
              "quantity": 2
            }

            ### Получение статуса заказа
            GET {{host}}/api/{{api_version}}/orders/{{orderId}}
            Accept: application/json
        """.trimIndent()

        val md = HttpToMarkdownDocGenerator.generate(httpText, "Orders API")

        // 1. Заголовок и вводные комментарии
        assertTrue(md.startsWith("# Orders API — API Documentation"))
        assertTrue(md.contains("Public Orders API Specification"))
        assertTrue(md.contains("Base service endpoints for order management."))

        // 2. Таблица переменных
        assertTrue(md.contains("## Variables"))
        assertTrue(md.contains("| `{{host}}` | `https://api.example.com` |"))
        assertTrue(md.contains("| `{{api_version}}` | `v1` |"))

        // 3. Оглавление с якорями (латиница и кириллица)
        assertTrue(md.contains("## Endpoints Overview"))
        assertTrue(md.contains("| 1 | **POST** | `{{host}}/api/{{api_version}}/orders` | [Create Order](#create-order) |"))
        assertTrue(md.contains("| 2 | **GET** | `{{host}}/api/{{api_version}}/orders/{{orderId}}` | [Получение статуса заказа](#получение-статуса-заказа) |"))

        // 4. Описание эндпоинта без утечки комментариев из pre-request скрипта
        assertTrue(md.contains("Creates a new order and returns its identifier."))
        assertFalse(md.contains("Pre-request script comment must not leak"))

        // 5. Таблицы Query-параметров и заголовков с экранированием '|'
        assertTrue(md.contains("| `dryRun` | `true` |"))
        assertTrue(md.contains("| `source` | `web portal` |"))
        assertTrue(md.contains("| `X-Custom-Pipe` | `val1\\|val2` |"))

        // 6. Тело JSON и пример cURL
        assertTrue(md.contains("```json"))
        assertTrue(md.contains("\"itemId\": 100"))
        assertTrue(md.contains("<summary>cURL Example</summary>"))
        assertTrue(md.contains("curl -X POST"))
    }

    @Test
    fun `should generate unique anchors for duplicate section titles and handle file body directives`() {
        val httpText = """
            ### Health Check
            GET [https://service.local/health](https://service.local/health)

            ### Health Check
            POST [https://service.local/health/probe](https://service.local/health/probe)
            Content-Type: application/json

            < ./fixtures/probe-payload.json
        """.trimIndent()

        val md = HttpToMarkdownDocGenerator.generate(httpText, "Health")

        assertTrue(md.contains("[Health Check](#health-check)"))
        assertTrue(md.contains("[Health Check](#health-check-1)"))
        assertTrue(md.contains("**Request Body (from file):** `./fixtures/probe-payload.json`"))
    }

    @Test
    fun `should detect GraphQL fence language for GraphQL requests`() {
        val httpText = """
            ### Fetch Users GraphQL
            GRAPHQL https://api.example.com/graphql
            Authorization: Bearer {{token}}

            query GetUsers {
              users {
                id
                name
              }
            }
        """.trimIndent()

        val md = HttpToMarkdownDocGenerator.generate(httpText, "GraphQL")

        assertTrue(md.contains("| 1 | **GRAPHQL** | `https://api.example.com/graphql` | [Fetch Users GraphQL](#fetch-users-graphql) |"))
        assertTrue(md.contains("```graphql"))
        assertTrue(md.contains("query GetUsers {"))
    }

    @Test
    fun `should render fallback message when file contains no HTTP requests`() {
        val emptyHttp = """
            # Just a comment file
            @host = http://localhost:8080
        """.trimIndent()

        val md = HttpToMarkdownDocGenerator.generate(emptyHttp, "Empty")

        assertTrue(md.contains("## Endpoints Overview"))
        assertTrue(md.contains("_No HTTP requests found in file._"))
    }
}
