package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HtmlReportGeneratorTest {

    @Test
    fun `should generate self-contained HTML report with KPI metrics, status categories and escaped payloads`() {
        val entries = listOf(
            HttpHistoryEntry(
                request = ParsedHttpRequest(
                    name = "List Orders",
                    method = "GET",
                    url = "https://api.example.com/v1/orders",
                    headers = mapOf("Accept" to "application/json"),
                    body = null
                ),
                statusCode = 200,
                elapsedMs = 120,
                formattedOutput = "HTTP/1.1 200 OK\n\n{\"items\":[]}",
                responseSizeBytes = 512
            ),
            HttpHistoryEntry(
                request = ParsedHttpRequest(
                    name = "Create Invalid Order",
                    method = "POST",
                    url = "https://api.example.com/v1/orders",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"bad": "<script>alert('xss')</script>"}"""
                ),
                statusCode = 422,
                elapsedMs = 680,
                formattedOutput = "HTTP/1.1 422 Unprocessable Entity\n\n{\"error\":\"<img src=x onerror=alert(1)>\"}",
                responseSizeBytes = 256
            ),
            HttpHistoryEntry(
                request = ParsedHttpRequest(
                    name = "Downstream Timeout",
                    method = "GET",
                    url = "https://api.example.com/v1/slow-report",
                    headers = emptyMap(),
                    body = null
                ),
                statusCode = null,
                elapsedMs = 5000,
                formattedOutput = "// Connection timed out",
                responseSizeBytes = 0
            ),
            // Сводная запись SUMMARY не должна учитываться в количестве запросов
            HttpHistoryEntry(
                request = ParsedHttpRequest(method = "SUMMARY", url = "Batch Run", headers = emptyMap(), body = null),
                statusCode = 500,
                elapsedMs = 5800,
                formattedOutput = "Summary"
            )
        )

        val html = HtmlReportGenerator.generateReport(
            entries = entries,
            reportTitle = "Smoke Suite Report",
            environmentName = "staging"
        )

        assertTrue(html.contains("<title>Smoke Suite Report</title>"))
        assertTrue(html.contains(">staging</span>"))

        // KPI: 3 реальных запроса, 1 passed (33%), 1 client-err (4xx), 1 server-err
        assertTrue(html.contains("33%"))
        assertTrue(html.contains("All (3)"))
        assertTrue(html.contains("Passed (1)"))
        assertTrue(html.contains("4xx (1)"))
        assertTrue(html.contains("5xx / Error (1)"))

        // Атрибуты фильтрации карточек по статусу и медленным ответам (> 500 ms)
        assertTrue(html.contains("data-status=\"passed\" data-slow=\"false\""))
        assertTrue(html.contains("data-status=\"client-err\" data-slow=\"true\""))
        assertTrue(html.contains("data-status=\"server-err\" data-slow=\"true\""))

        // XSS / HTML-теги из тела запроса и ответа экранированы
        assertFalse(html.contains("<script>alert('xss')</script>"))
        assertFalse(html.contains("<img src=x onerror=alert(1)>"))
        assertTrue(html.contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;"))
        assertTrue(html.contains("&lt;img src=x onerror=alert(1)&gt;"))
    }
}
