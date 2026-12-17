package com.example.httpclient

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpToOpenApiGeneratorTest {

    @Test
    fun `should generate valid OpenAPI 3_0_3 JSON and YAML with paths, schemas, security and responses`() {
        val rawHttp = """
            @host = https://api.shop.example.com

            ### Get Order Details
            GET {{host}}/api/v1/orders/{{orderId}}?includeItems=true&limit=20
            Authorization: Bearer {{jwtToken}}
            X-Tenant-Id: tenant-42

            ### Create Order
            POST {{host}}/api/v1/orders
            Content-Type: application/json
            Authorization: Bearer {{jwtToken}}

            {
              "customerId": "{{$uuid}}",
              "email": "buyer@example.com",
              "totalAmount": 149.95,
              "items": [
                {
                  "sku": "BOOK-1",
                  "qty": 2
                }
              ]
            }

            > {%
                client.assert(response.status === 201);
                client.assert(response.body.status === "CREATED");
                client.assert(response.body.orderId !== null);
            %}
        """.trimIndent()

        // 1. Проверяем JSON-вывод
        val openApiJson = HttpToOpenApiGenerator.generateFromHttpContent(
            rawHttpText = rawHttp,
            apiTitle = "Shop Orders API",
            apiVersion = "2.1.0",
            format = OpenApiOutputFormat.JSON
        )

        val root = JsonParser.parseString(openApiJson).asJsonObject
        assertEquals("3.0.3", root.get("openapi").asString)
        assertEquals("Shop Orders API", root.getAsJsonObject("info").get("title").asString)
        assertEquals("2.1.0", root.getAsJsonObject("info").get("version").asString)

        // Сервер извлечён из @host
        val servers = root.getAsJsonArray("servers")
        assertEquals("https://api.shop.example.com", servers[0].asJsonObject.get("url").asString)

        // SecurityScheme bearerAuth создан автоматически
        val bearerScheme = root.getAsJsonObject("components")
            .getAsJsonObject("securitySchemes")
            .getAsJsonObject("bearerAuth")
        assertEquals("http", bearerScheme.get("type").asString)
        assertEquals("bearer", bearerScheme.get("scheme").asString)

        // Пути /api/v1/orders/{orderId} и /api/v1/orders
        val paths = root.getAsJsonObject("paths")
        assertTrue(paths.has("/api/v1/orders/{orderId}"))
        assertTrue(paths.has("/api/v1/orders"))

        val getOp = paths.getAsJsonObject("/api/v1/orders/{orderId}").getAsJsonObject("get")
        assertEquals("getOrderDetails", getOp.get("operationId").asString)
        assertEquals("Orders", getOp.getAsJsonArray("tags")[0].asString)

        val params = getOp.getAsJsonArray("parameters").map { it.asJsonObject }
        val orderIdParam = params.first { it.get("name").asString == "orderId" }
        assertEquals("path", orderIdParam.get("in").asString)
        assertTrue(orderIdParam.get("required").asBoolean)

        val includeItemsParam = params.first { it.get("name").asString == "includeItems" }
        assertEquals("query", includeItemsParam.get("in").asString)
        assertEquals("boolean", includeItemsParam.getAsJsonObject("schema").get("type").asString)

        val tenantHeaderParam = params.first { it.get("name").asString == "X-Tenant-Id" }
        assertEquals("header", tenantHeaderParam.get("in").asString)

        // Проверка выведенной JSON Schema тела POST /api/v1/orders
        val postOp = paths.getAsJsonObject("/api/v1/orders").getAsJsonObject("post")
        val bodySchema = postOp.getAsJsonObject("requestBody")
            .getAsJsonObject("content")
            .getAsJsonObject("application/json")
            .getAsJsonObject("schema")
        val props = bodySchema.getAsJsonObject("properties")
        assertEquals("uuid", props.getAsJsonObject("customerId").get("format").asString)
        assertEquals("email", props.getAsJsonObject("email").get("format").asString)
        assertEquals("number", props.getAsJsonObject("totalAmount").get("type").asString)
        assertEquals("array", props.getAsJsonObject("items").get("type").asString)

        // Ответ 201 извлечён из post-response скрипта
        val responses = postOp.getAsJsonObject("responses")
        assertNotNull(responses.getAsJsonObject("201"))

        // 2. Проверяем YAML-вывод
        val openApiYaml = HttpToOpenApiGenerator.generateFromHttpContent(
            rawHttpText = rawHttp,
            apiTitle = "Shop Orders API",
            format = OpenApiOutputFormat.YAML
        )
        assertTrue(openApiYaml.contains("openapi: 3.0.3"))
        assertTrue(openApiYaml.contains("/api/v1/orders/{orderId}:"))
        assertTrue(openApiYaml.contains("bearerAuth:"))
    }
}
