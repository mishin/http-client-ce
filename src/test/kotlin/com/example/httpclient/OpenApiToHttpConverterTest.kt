package com.example.httpclient

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OpenApiToHttpConverterTest {

    @Test
    fun `should convert OpenAPI 3_1 YAML with server variables, securitySchemes, allOf and oneOf`() {
        val openApi31Yaml = """
            openapi: 3.1.0
            info:
              title: Billing & Orders Platform
              version: 2.4.0
            servers:
              - url: https://{env}.billing.example.com:{port}/api/v2
                variables:
                  env:
                    default: staging
                  port:
                    default: "8443"
            security:
              - BearerAuth: []
            components:
              securitySchemes:
                BearerAuth:
                  type: http
                  scheme: bearer
                  bearerFormat: JWT
              schemas:
                BaseEntity:
                  type: object
                  properties:
                    id:
                      type: string
                      format: uuid
                    createdAt:
                      type: string
                      format: date-time
                    internalFlag:
                      type: boolean
                      readOnly: true
                CardPayment:
                  type: object
                  properties:
                    method:
                      type: string
                      enum: [CARD, SBP]
                    last4:
                      type:
                        - string
                        - "null"
                      example: "4242"
                CryptoPayment:
                  type: object
                  properties:
                    wallet:
                      type: string
                CreateInvoiceRequest:
                  allOf:
                    - ${'$'}ref: '#/components/schemas/BaseEntity'
                    - type: object
                      properties:
                        customerEmail:
                          type: string
                          format: email
                        amount:
                          type: number
                          default: 150.5
                        payment:
                          oneOf:
                            - ${'$'}ref: '#/components/schemas/CardPayment'
                            - ${'$'}ref: '#/components/schemas/CryptoPayment'
            paths:
              /customers/{customerId}/invoices:
                parameters:
                  - name: X-Tenant-Id
                    in: header
                    required: true
                    schema:
                      type: string
                      default: tenant-main
                post:
                  tags: [Invoices]
                  summary: Create customer invoice
                  description: Issues a new invoice for the given customer.
                  parameters:
                    - name: dryRun
                      in: query
                      schema:
                        type: boolean
                        default: true
                  requestBody:
                    required: true
                    content:
                      application/json:
                        schema:
                          ${'$'}ref: '#/components/schemas/CreateInvoiceRequest'
                  responses:
                    201:
                      description: Invoice created
        """.trimIndent()

        assertTrue(OpenApiToHttpConverter.isOpenApiSpec(openApi31Yaml))

        val httpOutput = OpenApiToHttpConverter.convert(openApi31Yaml, "fallback")

        // 1. Заголовок и server variables подставлены в @host
        assertTrue(httpOutput.contains("# Billing & Orders Platform (2.4.0) — Generated from OpenAPI/Swagger"))
        assertTrue(httpOutput.contains("@host = https://staging.billing.example.com:8443/api/v2"))

        // 2. Секция запроса, теги, путь с {{customerId}} и query-параметр
        assertTrue(httpOutput.contains("### [Invoices] Create customer invoice"))
        assertTrue(httpOutput.contains("# Issues a new invoice for the given customer."))
        assertTrue(httpOutput.contains("POST {{host}}/customers/{{customerId}}/invoices?dryRun=true"))

        // 3. Заголовки безопасности и параметры уровня path
        assertTrue(httpOutput.contains("Authorization: Bearer {{auth_token}}"))
        assertTrue(httpOutput.contains("X-Tenant-Id: tenant-main"))
        assertTrue(httpOutput.contains("Content-Type: application/json"))

        // 4. Извлекаем сгенерированный JSON из тела запроса и проверяем поля allOf + oneOf
        val bodyJsonRaw = httpOutput.substringAfter("\n\n", "").substringAfter("\n\n").trim()
        val parsedBody = JsonParser.parseString(bodyJsonRaw).asJsonObject

        assertEquals("{{\$uuid}}", parsedBody.get("id").asString)
        assertEquals("{{\$isoTimestamp}}", parsedBody.get("createdAt").asString)
        assertFalse(parsedBody.has("internalFlag"), "readOnly fields must be excluded from request body")
        assertEquals("user@example.com", parsedBody.get("customerEmail").asString)
        assertEquals(150.5, parsedBody.get("amount").asDouble, 0.001)

        val paymentObj = parsedBody.getAsJsonObject("payment")
        assertNotNull(paymentObj)
        assertEquals("CARD", paymentObj.get("method").asString)
        assertEquals("4242", paymentObj.get("last4").asString)
    }

    @Test
    fun `should safely terminate on cyclic dollar-ref schemas without StackOverflowError`() {
        val cyclicYaml = """
            openapi: 3.0.3
            info:
              title: Catalog Tree API
              version: 1.0.0
            servers:
              - url: https://catalog.example.com
            components:
              schemas:
                CategoryNode:
                  type: object
                  properties:
                    title:
                      type: string
                      example: "Electronics"
                    parent:
                      ${'$'}ref: '#/components/schemas/CategoryNode'
                    children:
                      type: array
                      items:
                        ${'$'}ref: '#/components/schemas/CategoryNode'
            paths:
              /categories:
                post:
                  summary: Save category tree
                  requestBody:
                    content:
                      application/json:
                        schema:
                          ${'$'}ref: '#/components/schemas/CategoryNode'
                  responses:
                    200:
                      description: OK
        """.trimIndent()

        val httpOutput = OpenApiToHttpConverter.convert(cyclicYaml)

        assertTrue(httpOutput.contains("POST {{host}}/categories"))
        assertTrue(httpOutput.contains("\"title\": \"Electronics\""))
        assertTrue(httpOutput.contains("\"parent\": {}"))
        assertTrue(httpOutput.contains("\"children\": [\n    {}\n  ]"))
    }

    @Test
    fun `should convert Swagger 2_0 JSON with host, basePath, apiKey security, body and formData`() {
        val swagger2Json = """
            {
              "swagger": "2.0",
              "info": {
                "title": "Legacy Warehouse API",
                "version": "1.2"
              },
              "schemes": ["https"],
              "host": "warehouse.example.org",
              "basePath": "/v1",
              "securityDefinitions": {
                "ApiKeyHeader": {
                  "type": "apiKey",
                  "in": "header",
                  "name": "X-Warehouse-Key"
                }
              },
              "security": [
                { "ApiKeyHeader": [] }
              ],
              "definitions": {
                "StockAdjustment": {
                  "type": "object",
                  "properties": {
                    "warehouseId": { "type": "integer", "example": 7 },
                    "reason": { "type": "string", "enum": ["RESTOCK", "DAMAGE"] }
                  }
                }
              },
              "paths": {
                "/stock/adjust": {
                  "post": {
                    "operationId": "adjustStock",
                    "consumes": ["application/json"],
                    "parameters": [
                      {
                        "name": "body",
                        "in": "body",
                        "required": true,
                        "schema": { "${'$'}ref": "#/definitions/StockAdjustment" }
                      }
                    ],
                    "responses": { "200": { "description": "Adjusted" } }
                  }
                },
                "/stock/import": {
                  "post": {
                    "summary": "Import CSV batch",
                    "consumes": ["application/x-www-form-urlencoded"],
                    "parameters": [
                      {
                        "name": "batchName",
                        "in": "formData",
                        "type": "string",
                        "default": "morning-sync"
                      },
                      {
                        "name": "force",
                        "in": "formData",
                        "type": "boolean",
                        "default": "true"
                      }
                    ],
                    "responses": { "200": { "description": "Imported" } }
                  }
                }
              }
            }
        """.trimIndent()

        assertTrue(OpenApiToHttpConverter.isOpenApiSpec(swagger2Json))

        val httpOutput = OpenApiToHttpConverter.convert(swagger2Json)

        assertTrue(httpOutput.contains("@host = https://warehouse.example.org/v1"))
        assertTrue(httpOutput.contains("X-Warehouse-Key: {{api_key}}"))

        // Проверка body-параметра из Swagger 2.0
        assertTrue(httpOutput.contains("### adjustStock"))
        assertTrue(httpOutput.contains("POST {{host}}/stock/adjust"))
        assertTrue(httpOutput.contains("\"warehouseId\": 7"))
        assertTrue(httpOutput.contains("\"reason\": \"RESTOCK\""))

        // Проверка formData из Swagger 2.0
        assertTrue(httpOutput.contains("### Import CSV batch"))
        assertTrue(httpOutput.contains("POST {{host}}/stock/import"))
        assertTrue(httpOutput.contains("Content-Type: application/x-www-form-urlencoded"))
        assertTrue(httpOutput.contains("batchName=morning-sync&force=true"))
    }

    @Test
    fun `should reject non-OpenAPI JSON or YAML documents`() {
        val randomYaml = """
            service:
              name: my-app
              replicas: 3
        """.trimIndent()

        assertFalse(OpenApiToHttpConverter.isOpenApiSpec(randomYaml))
        assertThrows(IllegalArgumentException::class.java) {
            OpenApiToHttpConverter.convert(randomYaml)
        }
    }
}
