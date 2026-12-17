package com.example.httpclient

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PostmanCollectionConverterTest {

    @Test
    fun `should import Postman Collection v2_1 JSON into structured http file`() {
        val postmanJson = """
            {
              "info": {
                "name": "Demo Service API",
                "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"
              },
              "variable": [
                { "key": "baseUrl", "value": "https://api.demo.local" },
                { "key": "disabledVar", "value": "ignored", "disabled": true }
              ],
              "auth": {
                "type": "bearer",
                "bearer": [
                  { "key": "token", "value": "{{jwtToken}}", "type": "string" }
                ]
              },
              "item": [
                {
                  "name": "Users",
                  "item": [
                    {
                      "name": "Update User",
                      "request": {
                        "method": "PATCH",
                        "header": [
                          { "key": "X-Trace", "value": "123" },
                          { "key": "X-Ignored", "value": "0", "disabled": true }
                        ],
                        "url": {
                          "raw": "{{baseUrl}}/users/:userId?notify=true"
                        },
                        "body": {
                          "mode": "raw",
                          "raw": "{\"role\":\"ADMIN\"}",
                          "options": { "raw": { "language": "json" } }
                        }
                      },
                      "event": [
                        {
                          "listen": "test",
                          "script": {
                            "exec": [
                              "pm.test(\"Updated\", function () {",
                              "  pm.environment.set(\"lastUser\", pm.response.json().id);",
                              "});"
                            ]
                          }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        assertTrue(PostmanCollectionConverter.isPostmanCollectionJson(postmanJson))

        val httpResult = PostmanCollectionConverter.fromPostmanToHttp(postmanJson)

        assertTrue(httpResult.contains("@baseUrl = https://api.demo.local"))
        assertFalse(httpResult.contains("disabledVar"))
        assertTrue(httpResult.contains("### [Users] Update User"))
        assertTrue(httpResult.contains("PATCH {{baseUrl}}/users/{{userId}}?notify=true"))
        assertTrue(httpResult.contains("Authorization: Bearer {{jwtToken}}"))
        assertTrue(httpResult.contains("X-Trace: 123"))
        assertFalse(httpResult.contains("X-Ignored"))
        assertTrue(httpResult.contains("\"role\": \"ADMIN\""))
        assertTrue(httpResult.contains("client.test(\"Updated\""))
        assertTrue(httpResult.contains("client.global.set(\"lastUser\", response.body.id)"))
    }

    @Test
    fun `should export http file with variables and requests into valid Postman Collection v2_1`() {
        val httpText = """
            @host = http://localhost:8080
            @token = secret-123

            ### Create Item
            POST {{host}}/api/items?source=cli
            Authorization: Bearer {{token}}
            Content-Type: application/json

            {
              "title": "Test Item"
            }

            > {%
              client.test("Created", function() {
                client.assert(response.status === 201);
              });
            %}
        """.trimIndent()

        val exportedJson = PostmanCollectionConverter.fromHttpToPostman(httpText, "My Test Suite")
        assertTrue(PostmanCollectionConverter.isPostmanCollectionJson(exportedJson))

        val root = JsonParser.parseString(exportedJson).asJsonObject
        assertEquals("My Test Suite", root.getAsJsonObject("info").get("name").asString)

        val variables = root.getAsJsonArray("variable")
        assertEquals(2, variables.size())
        assertEquals("host", variables[0].asJsonObject.get("key").asString)

        val items = root.getAsJsonArray("item")
        assertEquals(1, items.size())

        val firstItem = items[0].asJsonObject
        assertEquals("Create Item", firstItem.get("name").asString)

        val reqObj = firstItem.getAsJsonObject("request")
        assertEquals("POST", reqObj.get("method").asString)
        assertEquals("{{host}}/api/items?source=cli", reqObj.getAsJsonObject("url").get("raw").asString)

        val bodyObj = reqObj.getAsJsonObject("body")
        assertEquals("raw", bodyObj.get("mode").asString)
        assertTrue(bodyObj.get("raw").asString.contains("\"title\": \"Test Item\""))

        val events = firstItem.getAsJsonArray("event")
        assertEquals("test", events[0].asJsonObject.get("listen").asString)
    }
}
