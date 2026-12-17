package com.example.httpclient

import com.google.gson.JsonParser
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

object HttpToPlaywrightTestGenerator {

    private val SUPPORTED_DIRECT_METHODS = setOf("get", "post", "put", "patch", "delete", "head")

    /**
     * Генерирует готовый файл тестов Playwright APIRequestContext (*.spec.ts)
     * из содержимого .http / .rest файла.
     */
    fun generateSpecFromHttpContent(
        rawHttpText: String,
        suiteName: String = "HTTP Client CE API Suite"
    ): String {
        val fileVars = HttpToMarkdownDocGenerator.extractFileLevelVariables(rawHttpText)
        val startLines = HttpParser.findAllRequestStartLines(rawHttpText)
        val requests = startLines.mapNotNull { line ->
            // Парсим без подстановки значений, чтобы сохранить {{var}} для шаблонной резолюции в runtime
            HttpParser.parseAtLine(rawHttpText, line, emptyMap())
        }.filter { req ->
            req.method.uppercase() !in setOf("WS", "WEBSOCKET", "GRPC")
        }

        return renderPlaywrightSpec(
            requests = requests,
            initialVariables = fileVars,
            suiteName = suiteName
        )
    }

    fun renderPlaywrightSpec(
        requests: List<ParsedHttpRequest>,
        initialVariables: Map<String, String> = emptyMap(),
        suiteName: String = "HTTP Client CE API Suite"
    ): String {
        val sb = StringBuilder()
        sb.appendLine("import { test, expect } from '@playwright/test';")
        sb.appendLine("import { randomUUID } from 'node:crypto';")
        sb.appendLine()
        sb.appendLine("function resolveTemplate(template: string, vars: Record<string, string>): string {")
        sb.appendLine("  return template.replace(/\\{\\{\\s*([^{}]+?)\\s*\\}\\}/g, (match, rawKey) => {")
        sb.appendLine("    const key = String(rawKey).trim();")
        sb.appendLine("    if (key === '\$uuid') return randomUUID();")
        sb.appendLine("    if (key === '\$timestamp') return String(Math.floor(Date.now() / 1000));")
        sb.appendLine("    if (key === '\$isoTimestamp') return new Date().toISOString();")
        sb.appendLine("    if (key === '\$randomInt') return String(Math.floor(Math.random() * 1000));")
        sb.appendLine("    if (Object.prototype.hasOwnProperty.call(vars, key)) return vars[key];")
        sb.appendLine("    if (process.env[key] !== undefined) return process.env[key] as string;")
        sb.appendLine("    return match;")
        sb.appendLine("  });")
        sb.appendLine("}")
        sb.appendLine()
        sb.appendLine("test.describe.serial('${escapeTsSingleQuote(suiteName)}', () => {")
        sb.appendLine("  const vars: Record<string, string> = {")
        for ((k, v) in initialVariables) {
            sb.appendLine("    '${escapeTsSingleQuote(k)}': '${escapeTsSingleQuote(v)}',")
        }
        sb.appendLine("  };")

        for ((index, req) in requests.withIndex()) {
            sb.appendLine()
            val testTitle = req.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${req.method.uppercase()} ${req.url.substringBefore('?')}"
            sb.appendLine("  test('${escapeTsSingleQuote("${index + 1}. $testTitle")}', async ({ request }) => {")
            renderSingleTestBody(sb, req)
            sb.appendLine("  });")
        }

        sb.appendLine("});")
        return sb.toString()
    }

    private fun renderSingleTestBody(sb: StringBuilder, req: ParsedHttpRequest) {
        val isGraphQl = req.method.equals("GRAPHQL", ignoreCase = true)
        val methodLower = if (isGraphQl) "post" else req.method.lowercase()

        // 1. Pre-request скрипт (< {% ... %}) — извлекаем request.variables.set(...) и client.global.set(...)
        if (!req.preScript.isNullOrBlank()) {
            val preAssignments = extractVariableAssignmentsFromScript(req.preScript)
            for ((varName, jsExpr) in preAssignments) {
                sb.appendLine("    vars['${escapeTsSingleQuote(varName)}'] = String($jsExpr);")
            }
        }

        // 2. Разрешение URL
        sb.appendLine("    const url = resolveTemplate('${escapeTsSingleQuote(req.url)}', vars);")

        // 3. Заголовки
        val effectiveHeaders = LinkedHashMap(req.headers)
        if (isGraphQl && effectiveHeaders.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
            effectiveHeaders["Content-Type"] = "application/json"
        }

        val hasHeaders = effectiveHeaders.isNotEmpty()
        if (hasHeaders) {
            sb.appendLine("    const headers: Record<string, string> = {")
            for ((k, v) in effectiveHeaders) {
                sb.appendLine("      '${escapeTsSingleQuote(k)}': resolveTemplate('${escapeTsSingleQuote(v)}', vars),")
            }
            sb.appendLine("    };")
        }

        // 4. Подготовка тела запроса (JSON / GraphQL / Form / Raw)
        val bodyKind = prepareRequestBodySnippet(sb, req, isGraphQl)

        // 5. Вызов Playwright request.<method>(url, options)
        val optionsProps = mutableListOf<String>()
        if (hasHeaders) optionsProps.add("headers")
        when (bodyKind) {
            BodyOptionKind.JSON_DATA -> optionsProps.add("data: payload")
            BodyOptionKind.FORM_DATA -> optionsProps.add("form: formPayload")
            BodyOptionKind.RAW_TEXT -> optionsProps.add("data: rawBody")
            BodyOptionKind.NONE -> Unit
        }

        val callExpr = if (methodLower in SUPPORTED_DIRECT_METHODS) {
            if (optionsProps.isEmpty()) {
                "await request.$methodLower(url)"
            } else {
                "await request.$methodLower(url, { ${optionsProps.joinToString(", ")} })"
            }
        } else {
            val fetchOpts = (listOf("method: '${req.method.uppercase()}'") + optionsProps).joinToString(", ")
            "await request.fetch(url, { $fetchOpts })"
        }
        sb.appendLine("    const res = $callExpr;")

        // 6. Проверки (Assertions) и сохранение переменных из > {% ... %}
        val assertions = HttpToTestGenerator.parseScriptAssertions(req.postScript)
        val expectedStatus = assertions.expectedStatus ?: 200
        sb.appendLine("    expect(res.status()).toBe($expectedStatus);")

        val hasBodyAssertions = assertions.jsonPathEquals.isNotEmpty() ||
            assertions.jsonPathExists.isNotEmpty() ||
            hasPostScriptVariableExtractions(req.postScript)

        if (hasBodyAssertions) {
            sb.appendLine("    const body = await res.json();")
        }

        for ((jsonPath, expectedVal) in assertions.jsonPathEquals) {
            val tsAccess = jsonPathToTsMemberAccess(jsonPath)
            val tsLiteral = formatKotlinValueAsTsLiteral(expectedVal)
            sb.appendLine("    expect($tsAccess).toBe($tsLiteral);")
        }

        for (jsonPath in assertions.jsonPathExists) {
            val tsAccess = jsonPathToTsMemberAccess(jsonPath)
            sb.appendLine("    expect($tsAccess).not.toBeNull();")
            sb.appendLine("    expect($tsAccess).toBeDefined();")
        }

        for ((headerName, expectedVal) in assertions.headerEquals) {
            sb.appendLine(
                "    expect(res.headers()['${escapeTsSingleQuote(headerName.lowercase())}']).toBe('${escapeTsSingleQuote(expectedVal)}');"
            )
        }

        if (!req.postScript.isNullOrBlank()) {
            val postAssignments = extractVariableAssignmentsFromScript(req.postScript)
            for ((varName, jsExpr) in postAssignments) {
                val normalizedExpr = jsExpr.replace("response.body", "body")
                sb.appendLine("    vars['${escapeTsSingleQuote(varName)}'] = String($normalizedExpr ?? '');")
            }
        }
    }

    private enum class BodyOptionKind {
        NONE, JSON_DATA, FORM_DATA, RAW_TEXT
    }

    private fun prepareRequestBodySnippet(
        sb: StringBuilder,
        req: ParsedHttpRequest,
        isGraphQl: Boolean
    ): BodyOptionKind {
        val rawBody = req.body?.trim()
        if (rawBody.isNullOrEmpty()) return BodyOptionKind.NONE

        if (isGraphQl) {
            val escapedQuery = escapeTsTemplateLiteral(rawBody)
            sb.appendLine("    const payload = {")
            sb.appendLine("      query: resolveTemplate(`$escapedQuery`, vars),")
            sb.appendLine("    };")
            return BodyOptionKind.JSON_DATA
        }

        val contentType = req.headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value?.lowercase().orEmpty()

        if (contentType.contains("x-www-form-urlencoded")) {
            sb.appendLine("    const formPayload: Record<string, string> = {")
            for (pair in rawBody.split('&')) {
                if (pair.isBlank()) continue
                val eqIdx = pair.indexOf('=')
                val k = if (eqIdx == -1) pair else pair.substring(0, eqIdx)
                val v = if (eqIdx == -1) "" else pair.substring(eqIdx + 1)
                val decK = runCatching { URLDecoder.decode(k, StandardCharsets.UTF_8) }.getOrDefault(k)
                val decV = runCatching { URLDecoder.decode(v, StandardCharsets.UTF_8) }.getOrDefault(v)
                sb.appendLine(
                    "      '${escapeTsSingleQuote(decK)}': resolveTemplate('${escapeTsSingleQuote(decV)}', vars),"
                )
            }
            sb.appendLine("    };")
            return BodyOptionKind.FORM_DATA
        }

        val isJson = contentType.contains("json") || rawBody.startsWith("{") || rawBody.startsWith("[")
        if (isJson) {
            val escapedBody = escapeTsTemplateLiteral(rawBody)
            sb.appendLine("    const rawJsonBody = resolveTemplate(`$escapedBody`, vars);")
            sb.appendLine("    const payload = JSON.parse(rawJsonBody);")
            return BodyOptionKind.JSON_DATA
        }

        val escapedRaw = escapeTsTemplateLiteral(rawBody)
        sb.appendLine("    const rawBody = resolveTemplate(`$escapedRaw`, vars);")
        return BodyOptionKind.RAW_TEXT
    }

    private fun hasPostScriptVariableExtractions(postScript: String?): Boolean {
        if (postScript.isNullOrBlank()) return false
        return extractVariableAssignmentsFromScript(postScript).any { (_, expr) ->
            expr.contains("response.body")
        }
    }

    /**
     * Извлекает вызовы client.global.set("k", expr) и request.variables.set("k", expr) из JS-скрипта.
     */
    internal fun extractVariableAssignmentsFromScript(script: String): List<Pair<String, String>> {
        val regex = Regex(
            """(?:client\.global|request\.variables)\.set\(\s*["']([^"']+)["']\s*,\s*([^;)]+)\s*\)"""
        )
        return regex.findAll(script).map { m ->
            m.groupValues[1].trim() to m.groupValues[2].trim()
        }.toList()
    }

    private fun jsonPathToTsMemberAccess(jsonPath: String): String {
        val clean = jsonPath.removePrefix("$.").removePrefix("$")
        return if (clean.isEmpty()) "body" else "body.$clean"
    }

    private fun formatKotlinValueAsTsLiteral(value: Any): String = when (value) {
        is String -> "'${escapeTsSingleQuote(value)}'"
        is Boolean, is Number -> value.toString()
        else -> "'${escapeTsSingleQuote(value.toString())}'"
    }

    private fun escapeTsSingleQuote(raw: String): String =
        raw.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\r", "")
            .replace("\n", "\\n")

    private fun escapeTsTemplateLiteral(raw: String): String =
        raw.replace("\\", "\\\\")
            .replace("`", "\\`")
            .replace("\${", "\\\${")
}



