package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpToK6GeneratorTest {

    @Test
    fun `should generate k6 load test script with thresholds, ENV variables, dynamic macros and checks`() {
        val rawHttp = """
            @host = https://staging.api.local

            ### Create Order
            POST {{host}}/api/v1/orders
            Content-Type: application/json
            Authorization: Bearer {{authToken}}
            X-Request-Id: {{$uuid}}

            {"sku": "ITEM-42", "qty": 1}

            > {%
                client.assert(response.status === 201);
                client.assert(response.body.status === "CREATED");
                client.assert(response.body.items[0].sku !== null);
            %}

            ### Get Orders GraphQL
            GRAPHQL {{host}}/graphql

            query { orders { id } }
        """.trimIndent()

        val js = HttpToK6Generator.generateFromHttpContent(
            rawHttpText = rawHttp,
            environmentVariables = mapOf("authToken" to "default-dev-token"),
            profile = K6LoadProfileConfig(
                virtualUsers = 25,
                duration = "1m",
                p95ThresholdMs = 350,
                maxErrorRate = 0.005,
                thinkTimeSeconds = 0.5
            )
        )

        // 1. Импорты и конфигурация нагрузки / SLA-порогов
        assertTrue(js.contains("import http from 'k6/http';"))
        assertTrue(js.contains("import { check, group, sleep } from 'k6';"))
        assertTrue(js.contains("import { randomUUID } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';"))
        assertTrue(js.contains("vus: __ENV.VUS ? parseInt(__ENV.VUS, 10) : 25"))
        assertTrue(js.contains("duration: __ENV.DURATION || '1m'"))
        assertTrue(js.contains("http_req_failed: ['rate<0.005']"))
        assertTrue(js.contains("http_req_duration: ['p(95)<350']"))
        assertTrue(js.contains("step_1_duration: ['p(95)<350']"))
        assertTrue(js.contains("step_2_duration: ['p(95)<350']"))

        // 2. Карта переменных ENV с возможностью переопределения через __ENV
        assertTrue(js.contains("host: __ENV['host'] || 'https://staging.api.local'"))
        assertTrue(js.contains("authToken: __ENV['authToken'] || 'default-dev-token'"))

        // 3. Подстановка динамического UUID и ENV-переменных
        assertTrue(js.contains("\${randomUUID()}"))
        assertTrue(js.contains("const res1 = http.post("))
        assertTrue(js.contains("step_1_duration.add(res1.timings.duration);"))

        // 4. Проверки check(...) из > {% ... %}
        assertTrue(js.contains("'status is 201': (r) => r.status === 201"))
        assertTrue(js.contains("'$.status === CREATED': (r) => { try { return r.json()?.status === 'CREATED'; }"))
        assertTrue(js.contains("'$.items[0].sku exists': (r) => { try { const v = r.json()?.items?.[0]?.sku;"))

        // 5. GraphQL запрос обёрнут в POST с JSON-полем query
        assertTrue(js.contains("const res2 = http.post("))
        assertTrue(js.contains("query { orders { id } }"))
        assertTrue(js.contains("sleep(0.5);"))
    }

    @Test
    fun `should skip gRPC requests without crashing and convert jsonPath accessors safely`() {
        val grpcOnlyHttp = """
            GRPC localhost:9090/pkg.Svc/Call

            {"id": "1"}
        """.trimIndent()

        val js = HttpToK6Generator.generateFromHttpContent(grpcOnlyHttp)
        assertFalse(js.contains("http.request('GRPC'"))
        assertTrue(js.contains("// No HTTP, GraphQL, or WebSocket requests found"))

        assertEquals("?.data?.items?.[0]?.id", HttpToK6Generator.jsonPathToJsAccessor("$.data.items[0].id"))
    }
}
