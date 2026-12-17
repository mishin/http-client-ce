package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpToRestAssuredGeneratorTest {

    private val sampleHttp = """
        @host = https://api.naukotheka.ru

        ### Create Search Task
        POST {{host}}/api/v1/search/tasks?async=true
        Content-Type: application/json
        Authorization: Bearer {{token}}

        {
          "query": "Флоренский",
          "limit": 20
        }

        > {%
            client.assert(response.status === 201);
            client.assert(response.body.status === "ACCEPTED");
            client.assert(response.body.taskId !== null);
            client.global.set("createdTaskId", response.body.taskId);
        %}

        ### Get Search Task
        GET {{host}}/api/v1/search/tasks/{{createdTaskId}}
        Accept: application/json

        > {%
            client.assert(response.status === 200);
        %}
    """.trimIndent()

    @Test
    fun `should generate Kotlin JUnit 5 and REST Assured test suite with Hamcrest assertions and chained variables`() {
        val ktCode = HttpToRestAssuredGenerator.generateTestClassFromHttpContent(
            rawHttpText = sampleHttp,
            className = "NaukothekaSearchApiTest",
            packageName = "ru.naukotheka.tests",
            language = RestAssuredTargetLanguage.KOTLIN
        )

        assertTrue(ktCode.contains("package ru.naukotheka.tests"))
        assertTrue(ktCode.contains("@TestMethodOrder(MethodOrderer.OrderAnnotation::class)"))
        assertTrue(ktCode.contains("class NaukothekaSearchApiTest {"))
        assertTrue(ktCode.contains("put(\"host\", \"https://api.naukotheka.ru\")"))

        // Проверка 1-го шага (POST + queryParam + statusCode(201) + Hamcrest body + jsonPath extraction)
        assertTrue(ktCode.contains(".queryParam(\"async\", resolveTemplate(\"true\"))"))
        assertTrue(ktCode.contains(".post(targetUrl)"))
        assertTrue(ktCode.contains(".statusCode(201)"))
        assertTrue(ktCode.contains(".body(\"status\", equalTo(\"ACCEPTED\"))"))
        assertTrue(ktCode.contains(".body(\"taskId\", notNullValue())"))
        assertTrue(ktCode.contains("vars[\"createdTaskId\"] = extractedJson.getString(\"taskId\") ?: \"\""))

        // Проверка 2-го шага (GET + statusCode(200))
        assertTrue(ktCode.contains("@Order(2)"))
        assertTrue(ktCode.contains(".get(targetUrl)"))
        assertTrue(ktCode.contains(".statusCode(200)"))
    }

    @Test
    fun `should generate Java JUnit 5 and REST Assured test suite`() {
        val javaCode = HttpToRestAssuredGenerator.generateTestClassFromHttpContent(
            rawHttpText = sampleHttp,
            className = "NaukothekaSearchApiTest",
            packageName = "ru.naukotheka.tests",
            language = RestAssuredTargetLanguage.JAVA
        )

        assertTrue(javaCode.contains("package ru.naukotheka.tests;"))
        assertTrue(javaCode.contains("public class NaukothekaSearchApiTest {"))
        assertTrue(javaCode.contains("VARS.put(\"host\", \"https://api.naukotheka.ru\");"))
        assertTrue(javaCode.contains("ValidatableResponse validatable = spec.when().post(targetUrl).then()"))
        assertTrue(javaCode.contains(".statusCode(201)"))
        assertTrue(javaCode.contains(".body(\"status\", equalTo(\"ACCEPTED\"))"))
        assertTrue(javaCode.contains("VARS.put(\"createdTaskId\", String.valueOf(extractedJson.get(\"taskId\")));"))
    }
}
