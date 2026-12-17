package com.example.httpclient

import com.google.gson.JsonParser
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class VariableQuickFixTest : BasePlatformTestCase() {

    @BeforeEach
    fun setUpFixture() {
        super.setUp()
    }

    @AfterEach
    fun tearDownFixture() {
        super.tearDown()
    }

    @Test
    fun `should insert new variable into empty or existing http-client env json`() {
        val fix = CreateEnvVariableQuickFix(variableName = "tenantId", targetEnvironment = "staging")

        // 1. Создание структуры с нуля
        val createdJson = fix.insertVariableIntoEnvJson("", "staging", "tenantId")
        val parsedCreated = JsonParser.parseString(createdJson).asJsonObject
        assertEquals("", parsedCreated.getAsJsonObject("staging").get("tenantId").asString)

        // 2. Добавление в существующий файл без перезаписи старых ключей
        val existingJson = """
            {
              "dev": { "host": "http://localhost:8080" },
              "staging": { "host": "https://staging.example.com" }
            }
        """.trimIndent()

        val updatedJson = fix.insertVariableIntoEnvJson(existingJson, "staging", "tenantId")
        val parsedUpdated = JsonParser.parseString(updatedJson).asJsonObject
        assertEquals("https://staging.example.com", parsedUpdated.getAsJsonObject("staging").get("host").asString)
        assertEquals("", parsedUpdated.getAsJsonObject("staging").get("tenantId").asString)
    }

    @Test
    fun `should insert @varName at top of current http file and position caret after equals`() {
        val psiFile = myFixture.configureByText(
            "orders.http",
            """
            # Orders API suite
            @host = http://localhost:8080

            ### Get Order
            GET {{host}}/api/v1/orders/{{orderId}}
            """.trimIndent()
        )

        val quickFix = CreateFileVariableQuickFix("orderId")
        assertTrue(quickFix.isAvailable(project, myFixture.editor, psiFile))

        quickFix.invoke(project, myFixture.editor, psiFile)

        val updatedText = myFixture.editor.document.text
        assertTrue(updatedText.contains("@host = http://localhost:8080\n@orderId = \n\n### Get Order"))

        // Курсор стоит сразу после "@orderId = "
        val expectedCaret = updatedText.indexOf("@orderId = ") + "@orderId = ".length
        assertEquals(expectedCaret, myFixture.editor.caretModel.offset)
    }
}
