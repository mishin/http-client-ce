package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsonToModelGeneratorTest {

    @Test
    fun `should extract JSON body from formatted HTTP response and generate Kotlin data classes with SerializedName`() {
        val fullHttpOutput = """
            HTTP/1.1 200 OK
            Content-Type: application/json

            {
              "order_id": "ord-100",
              "total_amount": 1499.5,
              "is_paid": true,
              "discount_code": null,
              "items": [
                {
                  "sku": "BOOK-1",
                  "qty": 2
                },
                {
                  "sku": "BOOK-2",
                  "qty": 1,
                  "gift_note": "Happy Birthday"
                }
              ]
            }
        """.trimIndent()

        val extractedJson = JsonToModelGenerator.extractJsonBodyFromFormattedResponse(fullHttpOutput)
        assertNotNull(extractedJson)

        val kotlinCode = JsonToModelGenerator.generateFromJson(
            rawJson = extractedJson!!,
            rootTypeName = "OrderResponse",
            language = TargetModelLanguage.KOTLIN,
            packageName = "ru.naukotheka.dto"
        )

        assertTrue(kotlinCode.contains("package ru.naukotheka.dto"))
        assertTrue(kotlinCode.contains("import com.google.gson.annotations.SerializedName"))
        assertTrue(kotlinCode.contains("data class OrderResponse("))
        assertTrue(kotlinCode.contains("@SerializedName(\"order_id\")\n    val orderId: String,"))
        assertTrue(kotlinCode.contains("@SerializedName(\"total_amount\")\n    val totalAmount: Double,"))
        assertTrue(kotlinCode.contains("@SerializedName(\"is_paid\")\n    val isPaid: Boolean,"))
        assertTrue(kotlinCode.contains("@SerializedName(\"discount_code\")\n    val discountCode: Any? = null,"))
        assertTrue(kotlinCode.contains("val items: List<Item>"))
        assertTrue(kotlinCode.contains("data class Item("))
        // gift_note присутствует только во 2-м элементе массива -> автоматически помечено как String? = null
        assertTrue(kotlinCode.contains("@SerializedName(\"gift_note\")\n    val giftNote: String? = null"))
    }

    @Test
    fun `should generate TypeScript interfaces for root JSON array responses`() {
        val rootArrayJson = """
            [
              { "id": 1, "title": "First" },
              { "id": 2, "title": "Second", "archived_at": "2026-12-01T10:00:00Z" }
            ]
        """.trimIndent()

        val tsCode = JsonToModelGenerator.generateFromJson(
            rawJson = rootArrayJson,
            rootTypeName = "ArticlesResponse",
            language = TargetModelLanguage.TYPESCRIPT
        )

        assertTrue(tsCode.contains("export type ArticlesResponse = ArticlesResponseItem[];"))
        assertTrue(tsCode.contains("export interface ArticlesResponseItem {"))
        assertTrue(tsCode.contains("id: number;"))
        assertTrue(tsCode.contains("title: string;"))
        assertTrue(tsCode.contains("archived_at?: string | null;"))
    }
}
