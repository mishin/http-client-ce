package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpFoldingScannerTest {

    @Test
    fun `should detect folding regions for sections, pre-post scripts, header lists and JSON or GraphQL bodies`() {
        val sampleHttp = """
            @host = https://api.example.com

            ### Create Order
            < {%
                const sig = crypto.hmacSha256("secret", "payload").toHex();
                request.variables.set("sig", sig);
            %}
            POST {{host}}/api/v1/orders
            Content-Type: application/json
            Accept: application/json
            Authorization: Bearer {{token}}
            X-Signature: {{sig}}

            {
              "sku": "BOOK-42",
              "qty": 3,
              "notes": "Priority delivery"
            }

            > {%
                client.test("Status 201", function() {
                    client.assert(response.status === 201);
                });
            %}

            ### Fetch Orders GraphQL
            GRAPHQL {{host}}/graphql

            query GetOrders {
              orders {
                id
                status
              }
            }
        """.trimIndent()

        val regions = HttpFoldingScanner.scanFoldingRegions(sampleHttp)

        // Ожидаем 6 регионов:
        // 1) Секция "### Create Order"
        // 2) Pre-request скрипт "< {% ... %}"
        // 3) Список из 4 заголовков
        // 4) JSON-тело POST-запроса
        // 5) Post-response скрипт "> {% ... %}"
        // 6) Секция "### Fetch Orders GraphQL" + GraphQL-тело (итого 7 регионов)
        assertEquals(7, regions.size)

        val placeholders = regions.map { it.placeholderText }
        assertTrue(placeholders.any { it == " [POST {{host}}/api/v1/orders]" })
        assertTrue(placeholders.count { it == "{% ... %}" } == 2)
        assertTrue(placeholders.any { it == " ... (4 headers)" })
        assertTrue(placeholders.any { it == " ... }" })
        assertTrue(placeholders.any { it == " [GRAPHQL {{host}}/graphql]" })
        assertTrue(placeholders.any { it.startsWith(" ... } (6 lines)") })

        // Проверяем валидность границ всех TextRange внутри документа
        for (region in regions) {
            assertTrue(region.textRange.startOffset >= 0)
            assertTrue(region.textRange.endOffset <= sampleHttp.length)
            assertTrue(region.textRange.endOffset > region.textRange.startOffset)
        }
    }
}
