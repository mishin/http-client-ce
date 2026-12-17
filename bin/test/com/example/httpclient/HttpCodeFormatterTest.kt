package com.example.httpclient

import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class HttpCodeFormatterTest : BasePlatformTestCase() {

    @BeforeEach
    fun setUpFixture() {
        super.setUp()
    }

    @AfterEach
    fun tearDownFixture() {
        super.tearDown()
    }

    @Test
    fun `should align headers, variables and pretty-print JSON bodies with unquoted placeholders`() {
        val messyHttp = """
            @host=https://api.example.com
              @limit   =   25
            ###Create   Order
              post    {{host}}/api/v1/orders
            Content-Type   :   application/json
              Authorization:Bearer {{token}}

            {"sku":"BOOK-42","qty":{{limit}},"tags":["new","sale"],"meta":{"source":"web"}}

            > {%
                client.assert(response.status === 201);
            %}
        """.trimIndent()

        val expectedFormatted = """
            @host = https://api.example.com
            @limit = 25

            ### Create   Order
            POST {{host}}/api/v1/orders
            Content-Type: application/json
            Authorization: Bearer {{token}}

            {
              "sku": "BOOK-42",
              "qty": {{limit}},
              "tags": [
                "new",
                "sale"
              ],
              "meta": {
                "source": "web"
              }
            }

            > {%
                client.assert(response.status === 201);
            %}
        """.trimIndent() + "\n"

        val actual = HttpCodeFormatter.formatHttpDocument(messyHttp, indentSpaces = 2)
        assertEquals(expectedFormatted, actual)
    }

    @Test
    fun `should reformat HTTP file via IntelliJ CodeStyleManager`() {
        val psiFile = myFixture.configureByText(
            "sample.http",
            """
            get   https://api.example.com/v1/users
            Accept  :application/json
            """.trimIndent()
        )

        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) {
            CodeStyleManager.getInstance(project).reformat(psiFile)
        }

        val expected = """
            GET https://api.example.com/v1/users
            Accept: application/json
        """.trimIndent() + "\n"

        assertEquals(expected, psiFile.text)
    }
}
