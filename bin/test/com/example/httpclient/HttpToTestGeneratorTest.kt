package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpToTestGeneratorTest {

    @Test
    fun `should extract status, jsonPath equals, jsonPath exists and headers from post-response script`() {
        val script = """
            client.test("Order created", function() {
                client.assert(response.status === 201, "Expected 201");
                client.assert(response.body.status === "CREATED");
                client.assert(response.body.items[0].quantity === 2);
                client.assert(response.body.isPaid === false);
                client.assert(response.body.orderId !== null);
                client.assert(response.headers.valueOf("Location") !== null);
            });
        """.trimIndent()

        val extracted = HttpToTestGenerator.parseScriptAssertions(script)

        assertEquals(201, extracted.expectedStatus)
        assertEquals(
            listOf(
                "$.status" to "CREATED",
                "$.items[0].quantity" to 2,
                "$.isPaid" to false
            ),
            extracted.jsonPathEquals
        )
        assertEquals(listOf("$.orderId"), extracted.jsonPathExists)
        assertEquals(listOf("Location"), extracted.headerExists)
    }

    @Test
    fun `should generate Spring MockMvc Java test class with jsonPath and status expectations`() {
        val requests = listOf(
            ParsedHttpRequest(
                name = "Create Order",
                method = "POST",
                url = "{{host}}/api/v1/orders?dryRun=false",
                headers = linkedMapOf(
                    "Content-Type" to "application/json",
                    "Authorization" to "Bearer token-123"
                ),
                body = """{"sku": "BOOK-1", "qty": 2}""",
                postScript = """
                    client.assert(response.status === 201);
                    client.assert(response.body.status === "NEW");
                    client.assert(response.body.id !== undefined);
                """.trimIndent()
            )
        )

        val javaCode = HttpToTestGenerator.generateTests(
            requests = requests,
            framework = GeneratedTestFramework.SPRING_MOCK_MVC_JAVA,
            className = "OrderControllerMockMvcTest",
            packageName = "com.example.orders"
        )

        assertTrue(javaCode.contains("package com.example.orders;"))
        assertTrue(javaCode.contains("@AutoConfigureMockMvc"))
        assertTrue(javaCode.contains("class OrderControllerMockMvcTest {"))
        assertTrue(javaCode.contains("void createOrder_1() throws Exception {"))
        assertTrue(javaCode.contains("mockMvc.perform(post(\"/api/v1/orders?dryRun=false\")"))
        assertTrue(javaCode.contains(".contentType(MediaType.parseMediaType(\"application/json\"))"))
        assertTrue(javaCode.contains(".header(\"Authorization\", \"Bearer token-123\")"))
        assertTrue(javaCode.contains(".andExpect(status().isEqualTo(201))"))
        assertTrue(javaCode.contains(".andExpect(jsonPath(\"$.status\").value(\"NEW\"))"))
        assertTrue(javaCode.contains(".andExpect(jsonPath(\"$.id\").exists());"))
    }

    @Test
    fun `should generate Spring WebTestClient Kotlin test class`() {
        val requests = listOf(
            ParsedHttpRequest(
                name = "Get Profile",
                method = "GET",
                url = "https://api.example.com/api/v1/profile",
                headers = linkedMapOf("Accept" to "application/json"),
                body = null,
                postScript = """
                    client.assert(response.status === 200);
                    client.assert(response.body.user.role === "ADMIN");
                """.trimIndent()
            )
        )

        val kotlinCode = HttpToTestGenerator.generateTests(
            requests = requests,
            framework = GeneratedTestFramework.SPRING_WEB_TEST_CLIENT_KOTLIN,
            className = "ProfileWebTest",
            packageName = "com.example.users"
        )

        assertTrue(kotlinCode.contains("package com.example.users"))
        assertTrue(kotlinCode.contains("@AutoConfigureWebTestClient"))
        assertTrue(kotlinCode.contains("fun `getProfile_1`() {"))
        assertTrue(kotlinCode.contains(".get()"))
        assertTrue(kotlinCode.contains(".uri(\"/api/v1/profile\")"))
        assertTrue(kotlinCode.contains(".expectStatus().isEqualTo(200)"))
        assertTrue(kotlinCode.contains(".jsonPath(\"$.user.role\").isEqualTo(\"ADMIN\")"))
    }
}
