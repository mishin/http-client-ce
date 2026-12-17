package com.example.httpclient

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

data class JUnitTestCaseRecord(
    val className: String,
    val testName: String,
    val durationSec: Double,
    val status: JUnitCaseStatus,
    val failureMessage: String? = null,
    val systemOut: String? = null
)

enum class JUnitCaseStatus {
    PASSED,
    FAILED,
    ERROR
}

data class JUnitSuiteReport(
    val suiteName: String,
    val timestampIso: String,
    val totalDurationSec: Double,
    val testCases: List<JUnitTestCaseRecord>
)

object JUnitXmlReportGenerator {

    fun currentIsoTimestamp(): String {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME
            .withZone(ZoneOffset.UTC)
            .format(Instant.now())
    }

    fun generateXml(suite: JUnitSuiteReport): String {
        val totalTests = suite.testCases.size
        val failuresCount = suite.testCases.count { it.status == JUnitCaseStatus.FAILED }
        val errorsCount = suite.testCases.count { it.status == JUnitCaseStatus.ERROR }

        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine(
                String.format(
                    Locale.US,
                    """<testsuite name="%s" tests="%d" failures="%d" errors="%d" skipped="0" time="%.3f" timestamp="%s">""",
                    escapeXmlAttr(suite.suiteName),
                    totalTests,
                    failuresCount,
                    errorsCount,
                    suite.totalDurationSec,
                    escapeXmlAttr(suite.timestampIso)
                )
            )

            for (tc in suite.testCases) {
                appendLine(
                    String.format(
                        Locale.US,
                        """    <testcase classname="%s" name="%s" time="%.3f">""",
                        escapeXmlAttr(tc.className),
                        escapeXmlAttr(tc.testName),
                        tc.durationSec
                    )
                )

                when (tc.status) {
                    JUnitCaseStatus.FAILED -> {
                        val msg = tc.failureMessage ?: "Assertion failed"
                        appendLine("""        <failure message="${escapeXmlAttr(msg)}" type="AssertionError">${escapeXmlText(msg)}</failure>""")
                    }
                    JUnitCaseStatus.ERROR -> {
                        val msg = tc.failureMessage ?: "Request execution error"
                        appendLine("""        <error message="${escapeXmlAttr(msg)}" type="ExecutionError">${escapeXmlText(msg)}</error>""")
                    }
                    JUnitCaseStatus.PASSED -> Unit
                }

                if (!tc.systemOut.isNullOrBlank()) {
                    appendLine("        <system-out><![CDATA[${sanitizeCdata(tc.systemOut)}]]></system-out>")
                }

                appendLine("    </testcase>")
            }

            appendLine("</testsuite>")
        }
    }

    private fun escapeXmlAttr(value: String): String {
        return value
            .replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\n", " ")
            .replace("\r", "")
    }

    private fun escapeXmlText(value: String): String {
        return value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
    }

    private fun sanitizeCdata(value: String): String {
        return value.replace("]]>", "]]]]><![CDATA[>")
    }
}
