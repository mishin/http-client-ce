package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

class JUnitXmlReportGeneratorTest {

    @Test
    fun `should generate well-formed JUnit XML with passed, failed, and error test cases`() {
        val suite = JUnitSuiteReport(
            suiteName = "auth-flow.http",
            timestampIso = "2026-12-15T20:15:00Z",
            totalDurationSec = 1.452,
            testCases = listOf(
                JUnitTestCaseRecord(
                    className = "auth-flow.http",
                    testName = "[1/3] POST /api/login :: Status is 200",
                    durationSec = 0.250,
                    status = JUnitCaseStatus.PASSED
                ),
                JUnitTestCaseRecord(
                    className = "auth-flow.http",
                    testName = "[2/3] GET /api/profile :: Role == \"ADMIN\" & active < 5",
                    durationSec = 0.402,
                    status = JUnitCaseStatus.FAILED,
                    failureMessage = "Expected role \"ADMIN\" but got \"USER\" & status < 400",
                    systemOut = """{"role":"USER","note":"contains ]]> CDATA terminator"}"""
                ),
                JUnitTestCaseRecord(
                    className = "auth-flow.http",
                    testName = "[3/3] DELETE /api/session",
                    durationSec = 0.800,
                    status = JUnitCaseStatus.ERROR,
                    failureMessage = "ConnectException: Connection refused",
                    systemOut = "// Connection refused to localhost:8080"
                )
            )
        )

        val xml = JUnitXmlReportGenerator.generateXml(suite)

        // Парсим сгенерированный XML стандартным DOM-парсером для проверки полной валидности синтаксиса
        val factory = DocumentBuilderFactory.newInstance()
        val builder = factory.newDocumentBuilder()
        val doc = builder.parse(InputSource(StringReader(xml)))
        doc.documentElement.normalize()

        val root: Element = doc.documentElement
        assertEquals("testsuite", root.tagName)
        assertEquals("auth-flow.http", root.getAttribute("name"))
        assertEquals("3", root.getAttribute("tests"))
        assertEquals("1", root.getAttribute("failures"))
        assertEquals("1", root.getAttribute("errors"))
        assertEquals("0", root.getAttribute("skipped"))
        assertEquals("1.452", root.getAttribute("time"))
        assertEquals("2026-12-15T20:15:00Z", root.getAttribute("timestamp"))

        val testCaseNodes = root.getElementsByTagName("testcase")
        assertEquals(3, testCaseNodes.length)

        // 1-й кейс: PASSED (без failure/error)
        val tc1 = testCaseNodes.item(0) as Element
        assertEquals(0, tc1.getElementsByTagName("failure").length)
        assertEquals(0, tc1.getElementsByTagName("error").length)

        // 2-й кейс: FAILED (проверяем корректное декодирование атрибутов и CDATA с ']]>')
        val tc2 = testCaseNodes.item(1) as Element
        assertEquals("[2/3] GET /api/profile :: Role == \"ADMIN\" & active < 5", tc2.getAttribute("name"))
        val failureEl = tc2.getElementsByTagName("failure").item(0) as Element
        assertNotNull(failureEl)
        assertEquals("Expected role \"ADMIN\" but got \"USER\" & status < 400", failureEl.getAttribute("message"))

        val sysOutEl = tc2.getElementsByTagName("system-out").item(0) as Element
        assertTrue(sysOutEl.textContent.contains("contains ]]> CDATA terminator"))

        // 3-й кейс: ERROR
        val tc3 = testCaseNodes.item(2) as Element
        val errorEl = tc3.getElementsByTagName("error").item(0) as Element
        assertNotNull(errorEl)
        assertEquals("ConnectException: Connection refused", errorEl.getAttribute("message"))
    }
}
