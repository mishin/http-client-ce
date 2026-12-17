package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpGraphQlSchemaServiceTest {

    @Test
    fun `should parse GraphQL introspection response with nested NON_NULL, LIST types, args, and enums`() {
        val introspectionJson = """
            {
              "data": {
                "__schema": {
                  "queryType": { "name": "Query" },
                  "mutationType": { "name": "Mutation" },
                  "subscriptionType": null,
                  "types": [
                    {
                      "kind": "OBJECT",
                      "name": "__Schema",
                      "fields": []
                    },
                    {
                      "kind": "OBJECT",
                      "name": "Query",
                      "fields": [
                        {
                          "name": "user",
                          "description": "Find user by ID",
                          "args": [
                            {
                              "name": "id",
                              "type": {
                                "kind": "NON_NULL",
                                "name": null,
                                "ofType": { "kind": "SCALAR", "name": "ID", "ofType": null }
                              }
                            }
                          ],
                          "type": { "kind": "OBJECT", "name": "User", "ofType": null }
                        }
                      ]
                    },
                    {
                      "kind": "OBJECT",
                      "name": "Mutation",
                      "fields": [
                        {
                          "name": "updateRole",
                          "args": [
                            {
                              "name": "role",
                              "type": {
                                "kind": "NON_NULL",
                                "name": null,
                                "ofType": { "kind": "ENUM", "name": "UserRole", "ofType": null }
                              }
                            }
                          ],
                          "type": { "kind": "OBJECT", "name": "User", "ofType": null }
                        }
                      ]
                    },
                    {
                      "kind": "OBJECT",
                      "name": "User",
                      "fields": [
                        {
                          "name": "id",
                          "args": [],
                          "type": {
                            "kind": "NON_NULL",
                            "name": null,
                            "ofType": { "kind": "SCALAR", "name": "ID", "ofType": null }
                          }
                        },
                        {
                          "name": "orders",
                          "args": [
                            {
                              "name": "limit",
                              "type": { "kind": "SCALAR", "name": "Int", "ofType": null }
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
                      "name": "Order",
                      "fields": [
                        {
                          "name": "totalAmount",
                          "args": [],
                          "type": { "kind": "SCALAR", "name": "Float", "ofType": null }
                        }
                      ]
                    },
                    {
                      "kind": "ENUM",
                      "name": "UserRole",
                      "fields": null,
                      "enumValues": [
                        { "name": "ADMIN" },
                        { "name": "CUSTOMER" }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val schema = HttpGraphQlSchemaService.parseIntrospectionResponse(
            endpointUrl = "https://api.example.com/graphql",
            responseJson = introspectionJson
        )

        assertEquals("Query", schema.queryTypeName)
        assertEquals("Mutation", schema.mutationTypeName)
        assertNull(schema.subscriptionTypeName)

        // Системные типы '__*' отфильтрованы
        assertFalse(schema.types.containsKey("__Schema"))
        assertTrue(schema.types.containsKey("Query"))
        assertTrue(schema.types.containsKey("User"))
        assertTrue(schema.types.containsKey("Order"))

        // Проверяем поле Query.user и его обязательный аргумент id: ID!
        val queryType = schema.types["Query"]!!
        val userField = queryType.fields["user"]
        assertNotNull(userField)
        assertEquals("User", userField!!.returnTypeDisplay)
        assertEquals("User", userField.unwrappedReturnTypeName)
        assertEquals(1, userField.args.size)
        assertEquals("id", userField.args[0].name)
        assertEquals("ID!", userField.args[0].typeDisplay)

        // Проверяем разворачивание сложного типа [Order!]! в User.orders
        val userType = schema.types["User"]!!
        val ordersField = userType.fields["orders"]
        assertNotNull(ordersField)
        assertEquals("[Order!]!", ordersField!!.returnTypeDisplay)
        assertEquals("Order", ordersField.unwrappedReturnTypeName)
        assertEquals("limit", ordersField.args.single().name)
        assertEquals("Int", ordersField.args.single().typeDisplay)

        // Проверяем значения перечисления UserRole
        val roleEnum = schema.types["UserRole"]!!
        assertEquals("ENUM", roleEnum.kind)
        assertEquals(listOf("ADMIN", "CUSTOMER"), roleEnum.enumValues)
    }

    @Test
    fun `should throw clear exception when introspection response misses data or schema`() {
        val errorResponse = """
            {
              "errors": [
                { "message": "GraphQL introspection is not allowed in production" }
              ]
            }
        """.trimIndent()

        val ex = assertThrows(IllegalStateException::class.java) {
            HttpGraphQlSchemaService.parseIntrospectionResponse("https://prod.example.com/graphql", errorResponse)
        }
        assertTrue(ex.message!!.contains("Missing 'data'"))
    }
}
