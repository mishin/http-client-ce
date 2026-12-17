package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpToPlaywrightTestGeneratorTest {

    @Test
    fun `should generate Playwright APIRequestContext TypeScript spec with request_post, request_get, status assertions and chained variables`() {
        val rawHttp = """
            @host = https://api.naukotheka.ru

            ### Create Search Index Job
            POST {{host}}/api/v1/search/jobs
            Content-Type: application/json
            Authorization: Bearer {{authToken}}

            {
              "requestId": "{{$uuid}}",
              "index": "publications"
            }

            > {%
                client.assert(response.status === 201);
                client.assert(response.body.state === "QUEUED");
                client.assert(response.body.jobId !== null);
                client.global.set("createdJobId", response.body.jobId);
            %}

            ### Poll Job Status
            GET {{host}}/api/v1/search/jobs/{{createdJobId}}
            Accept: application/json

            > {%
                client.assert(response.status === 200);
            %}
        """.trimIndent()

        val specTs = HttpToPlaywrightTestGenerator.generateSpecFromHttpContent(
            rawHttpText = rawHttp,
            suiteName = "Naukotheka Search Jobs API"
        )

        assertTrue(specTs.contains("import { test, expect } from '@playwright/test';"))
        assertTrue(specTs.contains("test.describe.serial('Naukotheka Search Jobs API', () => {"))
        assertTrue(specTs.contains("'host': 'https://api.naukotheka.ru',"))

        // 1-й шаг: POST с JSON-телом, проверками 201 и извлечением createdJobId в vars
        assertTrue(specTs.contains("const res = await request.post(url, { headers, data: payload });"))
        assertTrue(specTs.contains("expect(res.status()).toBe(201);"))
        assertTrue(specTs.contains("expect(body.state).toBe('QUEUED');"))
        assertTrue(specTs.contains("expect(body.jobId).not.toBeNull();"))
        assertTrue(specTs.contains("vars['createdJobId'] = String(body.jobId ?? '');"))

        // 2-й шаг: GET с подстановкой {{createdJobId}} и проверкой 200
        assertTrue(specTs.contains("const res = await request.get(url, { headers });"))
        assertTrue(specTs.contains("expect(res.status()).toBe(200);"))
    }
}
