package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpGraphQlSchemaAndCompletionTest {

    private val sampleIntrospectionJson = """
        {
          "data": {
            "__schema": {
              "queryType": { "name": "Query" },
              "mutationType": { "name": "Mutation" },
              "subscriptionType": null,
              "types": [
                {
                  "kind": "OBJECT",
                  "name": "Query",
                  "fields": [
                    {
                      "name": "orders",
                      "description": "Fetch paginated orders",
                      "isDeprecated": false,
                      "args": [
                        {
                          "name": "limit",
                          "defaultValue": "20",
                          "type": { "kind": "SCALAR", "name": "Int", "ofType": null }
                        },
                        {
                          "name": "status",
                          "defaultValue": null,
                          "type": {
                            "kind": "NON_NULL",
                            "name": null,
                            "ofType": { "kind": "ENUM", "name": "OrderStatus", "ofType": null }
                          }
                        }
                      ],
                      "type": {
                        "kind": "NON_NULL",
                        "name": null,
                        "ofType": {
                          "kind": "LIST",
                          "name": null,
                          "ofType": {
                            "kind": "NON_NULL",
                            "name": null,
                            "ofType": { "kind": "OBJECT", "name": "Order", "ofType": null }
                          }
                        }
                      }
                    }
                  ]
                },
                {
                  "kind": "OBJECT",
                  "name": "Mutation",
                  "fields": [
                    {
                      "name": "cancelOrder",
                      "isDeprecated": false,
                      "args": [
                        {
                          "name": "orderId",
                          "type": {
                            "kind": "NON_NULL",
                            "name": null,
                            "ofType": { "kind": "SCALAR", "name": "ID", "ofType": null }
                          }
                        }
                      ],
                      "type": { "kind": "OBJECT", "name": "Order", "ofType": null }
                    }
                  ]
                },
                {
                  "kind": "OBJECT",
                  "name": "Order",
                  "fields": [
                    {
                      "name": "id",
                      "isDeprecated": false,
                      "args": [],
                      "type": {
                        "kind": "NON_NULL",
                        "name": null,
                        "ofType": { "kind": "SCALAR", "name": "ID", "ofType": null }
                      }
                    },
                    {
                      "name": "customer",
                      "isDeprecated": false,
                      "args": [],
                      "type": { "kind": "OBJECT", "name": "Customer", "ofType": null }
                    }
                  ]
                },
                {
                  "kind": "OBJECT",
                  "name": "Customer",
                  "fields": [
                    {
                      "name": "email",
                      "isDeprecated": false,
                      "args": [],
                      "type": { "kind": "SCALAR", "name": "String", "ofType": null }
                    }
                  ]
                },
                {
                  "kind": "ENUM",
                  "name": "OrderStatus",
                  "enumValues": [
                    { "name": "NEW" },
                    { "name": "PAID" }
                  ]
                }
              ]
            }
          }
        }
    """.trimIndent()

    @Test
    fun `should parse GraphQL Introspection JSON and unwrap nested NON_NULL and LIST types`() {
        val schema = HttpGraphQlSchemaService.parseIntrospectionResponse(
            endpointUrl = "https://api.example.com/graphql",
            rawJson = sampleIntrospectionJson
        )

        assertEquals("Query", schema.queryTypeName)
        assertEquals("Mutation", schema.mutationTypeName)
        assertNull(schema.subscriptionTypeName)

        val ordersField = schema.types["Query"]!!.fields["orders"]!!
        assertEquals("Order", ordersField.returnTypeName)
        assertEquals("[Order!]!", ordersField.returnTypeDisplay)
        assertEquals(2, ordersField.args.size)
        assertEquals("OrderStatus!", ordersField.args[1].typeDisplay)
        assertTrue(ordersField.args[1].isRequired)

        // Разрешение цепочки типов Query -> orders -> customer -> Customer
        val customerType = schema.resolveTypeAtPath("query", listOf("orders", "customer"))
        assertNotNull(customerType)
        assertEquals("Customer", customerType!!.name)
        assertTrue(customerType.fields.containsKey("email"))

        // Разрешение Mutation -> cancelOrder -> Order
        val mutationTarget = schema.resolveTypeAtPath("mutation", listOf("cancelOrder"))
        assertNotNull(mutationTarget)
        assertEquals("Order", mutationTarget!!.name)
    }

    @Test
    fun `should analyze GraphQL caret context for nested fields, aliases and field arguments`() {
        // 1. Вложенное поле внутри query с алиасом
        val nestedQueryPrefix = """
            query GetShopData(${'$'}status: OrderStatus!) {
              recentOrders: orders(limit: 10, status: ${'$'}status) {
                id
                customer {
                  
        """.trimIndent()

        val ctxNested = HttpGraphQlCompletionContributor.analyzeCaretContext(nestedQueryPrefix)
        assertNotNull(ctxNested)
        assertEquals("query", ctxNested!!.operationKind)
        assertEquals(listOf("orders", "customer"), ctxNested.fieldPath)
        assertNull(ctxNested.insideArgumentsOfField)

        // 2. Внутри скобок аргументов поля mutation
        val argsQueryPrefix = """
            mutation {
              cancelOrder(
        """.trimIndent()

        val ctxArgs = HttpGraphQlCompletionContributor.analyzeCaretContext(argsQueryPrefix)
        assertNotNull(ctxArgs)
        assertEquals("mutation", ctxArgs!!.operationKind)
        assertTrue(ctxArgs.fieldPath.isEmpty())
        assertEquals("cancelOrder", ctxArgs.insideArgumentsOfField)
    }
}
