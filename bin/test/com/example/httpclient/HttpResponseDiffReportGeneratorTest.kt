package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpResponseDiffReportGeneratorTest {

    @Test
    fun `should detect added, removed and modified JSON fields and render structured Markdown and HTML diff reports`() {
        val req = ParsedHttpRequest(
            method = "GET",
            url = "https://api.naukotheka.ru/api/v1/orders/42",
            headers = emptyMap(),
            body = null
        )

        val baselineEntry = HttpHistoryEntry(
            request = req,
            statusCode = 200,
            elapsedMs = 120L,
            formattedOutput = """
                HTTP/1.1 200 OK
                Content-Type: application/json
                X-Cache: MISS

                {
                  "id": 42,
                  "status": "PENDING",
                  "legacyFlag": true,
                  "items": [
                    { "sku": "BOOK-1", "price": 500 }
                  ]
                }
            """.trimIndent(),
            responseSizeBytes = 140L
        )

        val candidateEntry = HttpHistoryEntry(
            request = req,
            statusCode = 200,
            elapsedMs = 45L,
            formattedOutput = """
                HTTP/1.1 200 OK
                Content-Type: application/json
                X-Cache: HIT

                {
                  "id": 42,
                  "status": "CONFIRMED",
                  "confirmedAt": "2026-12-16T01:15:00Z",
                  "items": [
                    { "sku": "BOOK-1", "price": 550 }
                  ]
                }
            """.trimIndent(),
            responseSizeBytes = 165L
        )

        val summary = HttpResponseDiffAnalyzer.compareEntries(
            baselineEntry = baselineEntry,
            candidateEntry = candidateEntry,
            baselineLabel = "Staging v1",
            candidateLabel = "Staging v2"
        )

        assertTrue(summary.hasAnyDifference)
        assertEquals(1, summary.addedCount)    // $.confirmedAt
        assertEquals(1, summary.removedCount)  // $.legacyFlag
        assertEquals(2, summary.modifiedCount) // $.status, $.items[0].price

        val byPath = summary.jsonFieldDiffs.associateBy { it.jsonPath }
        assertEquals(JsonDiffChangeType.MODIFIED, byPath["$.status"]?.changeType)
        assertEquals("\"PENDING\"", byPath["$.status"]?.oldValue)
        assertEquals("\"CONFIRMED\"", byPath["$.status"]?.newValue)

        assertEquals(JsonDiffChangeType.REMOVED, byPath["$.legacyFlag"]?.changeType)
        assertEquals(JsonDiffChangeType.ADDED, byPath["$.confirmedAt"]?.changeType)
        assertEquals(JsonDiffChangeType.MODIFIED, byPath["$.items[0].price"]?.changeType)

        // Проверка Markdown-отчёта
        val mdReport = HttpResponseDiffReportGenerator.generateMarkdownReport(summary)
        assertTrue(mdReport.contains("# HTTP Response Diff Report"))
        assertTrue(mdReport.contains("`+1` added, `-1` removed, `~2` modified"))
        assertTrue(mdReport.contains("| **~ MODIFIED** | `$.status` | `string` | `\"PENDING\"` | `\"CONFIRMED\"` |"))
        assertTrue(mdReport.contains("| **+ ADDED** | `$.confirmedAt` | `string` | — | `\"2026-12-16T01:15:00Z\"` |"))
        assertTrue(mdReport.contains("| **- REMOVED** | `$.legacyFlag` | `boolean` | `true` | — |"))
        assertTrue(mdReport.contains("| **~ MODIFIED** | `X-Cache` | `MISS` | `HIT` |"))

        // Проверка HTML-отчёта
        val htmlReport = HttpResponseDiffReportGenerator.generateHtmlReport(summary)
        assertTrue(htmlReport.contains("<!DOCTYPE html>"))
        assertTrue(htmlReport.contains("data-change-type=\"added\""))
        assertTrue(htmlReport.contains("data-change-type=\"removed\""))
        assertTrue(htmlReport.contains("data-change-type=\"modified\""))
        assertTrue(htmlReport.contains("$.items[0].price"))
    }
}
