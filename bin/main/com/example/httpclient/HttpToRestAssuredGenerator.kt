package com.example.httpclient

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

enum class RestAssuredTargetLanguage(val label: String, val extension: String) {
    KOTLIN("Kotlin (JUnit 5 + REST Assured)", "kt"),
    JAVA("Java (JUnit 5 + REST Assured)", "java")
}

object HttpToRestAssuredGenerator {

    private val DIRECT_METHODS = setOf("get", "post", "put", "patch", "delete", "head", "options")

    /**
     * Генерирует готовый тестовый класс JUnit 5 + REST Assured (Kotlin или Java)
     * из содержимого .http / .rest файла.
     */
    fun generateTestClassFromHttpContent(
        rawHttpText: String,
        className: String = "GeneratedApiTest",
        packageName: String? = null,
        language: RestAssuredTargetLanguage = RestAssuredTargetLanguage.KOTLIN
    ): String {
        val fileVars = HttpToMarkdownDocGenerator.extractFileLevelVariables(rawHttpText)
        val startLines = HttpParser.findAllRequestStartLines(rawHttpText)
        val requests = startLines.mapNotNull { line ->
            HttpParser.parseAtLine(rawHttpText, line, emptyMap())
        }.filter { req ->
            req.method.uppercase() !in setOf("WS", "WEBSOCKET", "GRPC")
        }

        return when (language) {
            RestAssuredTargetLanguage.KOTLIN -> renderKotlinTestClass(requests, fileVars, className, packageName)
            RestAssuredTargetLanguage.JAVA -> renderJavaTestClass(requests, fileVars, className, packageName)
        }
    }

    // ==================== Генерация Kotlin JUnit 5 + REST Assured ====================

    private fun renderKotlinTestClass(
        requests: List<ParsedHttpRequest>,
        initialVars: Map<String, String>,
        className: String,
        packageName: String?
    ): String {
        val safeClassName = JsonToModelGenerator.toPascalCase(className).ifEmpty { "GeneratedApiTest" }
        val sb = StringBuilder()

        if (!packageName.isNullOrBlank()) {
            sb.appendLine("package $packageName")
            sb.appendLine()
        }

        sb.appendLine("import io.restassured.RestAssured.given")
        sb.appendLine("import org.hamcrest.Matchers.equalTo")
        sb.appendLine("import org.hamcrest.Matchers.notNullValue")
        sb.appendLine("import org.junit.jupiter.api.DisplayName")
        sb.appendLine("import org.junit.jupiter.api.MethodOrderer")
        sb.appendLine("import org.junit.jupiter.api.Order")
        sb.appendLine("import org.junit.jupiter.api.Test")
        sb.appendLine("import org.junit.jupiter.api.TestMethodOrder")
        sb.appendLine("import java.time.Instant")
        sb.appendLine("import java.util.UUID")
        sb.appendLine("import java.util.concurrent.ConcurrentHashMap")
        sb.appendLine("import java.util.concurrent.ThreadLocalRandom")
        sb.appendLine()
        sb.appendLine("@TestMethodOrder(MethodOrderer.OrderAnnotation::class)")
        sb.appendLine("class $safeClassName {")
        sb.appendLine()
        sb.appendLine("    companion object {")
        sb.appendLine("        private val vars = ConcurrentHashMap<String, String>().apply {")
        for ((k, v) in initialVars) {
            sb.appendLine("            put(\"${escapeString(k)}\", \"${escapeString(v)}\")")
        }
        sb.appendLine("        }")
        sb.appendLine()
        sb.appendLine("        private val PLACEHOLDER_REGEX = Regex(\"\"\"\\{\\{\\s*([^{}]+?)\\s*}}\"\"\")")
        sb.appendLine()
        sb.appendLine("        private fun resolveTemplate(template: String): String {")
        sb.appendLine("            return PLACEHOLDER_REGEX.replace(template) { match ->")
        sb.appendLine("                val key = match.groupValues[1].trim()")
        sb.appendLine("                when (key) {")
        sb.appendLine("                    \"\$uuid\" -> UUID.randomUUID().toString()")
        sb.appendLine("                    \"\$timestamp\" -> Instant.now().epochSecond.toString()")
        sb.appendLine("                    \"\$isoTimestamp\" -> Instant.now().toString()")
        sb.appendLine("                    \"\$randomInt\" -> ThreadLocalRandom.current().nextInt(0, 1000).toString()")
        sb.appendLine("                    else -> vars[key] ?: System.getenv(key) ?: match.value")
        sb.appendLine("                }")
        sb.appendLine("            }")
        sb.appendLine("        }")
        sb.appendLine("    }")

        val usedMethodNames = mutableSetOf<String>()
        for ((index, req) in requests.withIndex()) {
            sb.appendLine()
            val orderNum = index + 1
            val rawTitle = req.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${req.method.uppercase()} ${req.url.substringBefore('?')}"
            val methodName = allocateUniqueMethodName(rawTitle, orderNum, usedMethodNames)

            sb.appendLine("    @Test")
            sb.appendLine("    @Order($orderNum)")
            sb.appendLine("    @DisplayName(\"${escapeString("$orderNum. $rawTitle")}\")")
            sb.appendLine("    fun `$methodName`() {")
            renderKotlinTestMethodBody(sb, req)
            sb.appendLine("    }")
        }

        sb.appendLine("}")
        return sb.toString()
    }

    private fun renderKotlinTestMethodBody(sb: StringBuilder, req: ParsedHttpRequest) {
        val isGraphQl = req.method.equals("GRAPHQL", ignoreCase = true)
        val methodLower = if (isGraphQl) "post" else req.method.lowercase()

        // 1. Pre-request assignments
        if (!req.preScript.isNullOrBlank()) {
            for ((k, expr) in HttpToPlaywrightTestGenerator.extractVariableAssignmentsFromScript(req.preScript)) {
                sb.appendLine("        vars[\"${escapeString(k)}\"] = ($expr).toString()")
            }
        }

        // 2. Разделение URL и query-параметров
        val rawBaseUrl = req.url.substringBefore('?')
        val queryPart = req.url.substringAfter('?', "")
        sb.appendLine("        val targetUrl = resolveTemplate(\"${escapeString(rawBaseUrl)}\")")

        // 3. Тело запроса
        val hasBody = prepareKotlinBodyVariable(sb, req, isGraphQl)

        // 4. Цепочка given() ... when() ... then()
        sb.appendLine("        val validatable = given()")
        for ((k, v) in req.headers) {
            sb.appendLine("            .header(\"${escapeString(k)}\", resolveTemplate(\"${escapeString(v)}\"))")
        }
        if (isGraphQl && req.headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
            sb.appendLine("            .contentType(\"application/json\")")
        }

        if (queryPart.isNotEmpty()) {
            for (pair in queryPart.split('&')) {
                if (pair.isBlank()) continue
                val eqIdx = pair.indexOf('=')
                val qk = if (eqIdx == -1) pair else pair.substring(0, eqIdx)
                val qv = if (eqIdx == -1) "" else pair.substring(eqIdx + 1)
                val decK = runCatching { URLDecoder.decode(qk, StandardCharsets.UTF_8) }.getOrDefault(qk)
                val decV = runCatching { URLDecoder.decode(qv, StandardCharsets.UTF_8) }.getOrDefault(qv)
                sb.appendLine("            .queryParam(\"${escapeString(decK)}\", resolveTemplate(\"${escapeString(decV)}\"))")
            }
        }

        if (hasBody) {
            sb.appendLine("            .body(requestBody)")
        }

        sb.appendLine("        .`when`()")
        if (methodLower in DIRECT_METHODS) {
            sb.appendLine("            .$methodLower(targetUrl)")
        } else {
            sb.appendLine("            .request(\"${req.method.uppercase()}\", targetUrl)")
        }
        sb.appendLine("        .then()")

        // 5. Проверки статуса, JSON-полей и заголовков
        val assertions = HttpToTestGenerator.parseScriptAssertions(req.postScript)
        val expectedStatus = assertions.expectedStatus ?: 200
        sb.appendLine("            .statusCode($expectedStatus)")

        for ((jsonPath, expectedVal) in assertions.jsonPathEquals) {
            val raPath = toRestAssuredJsonPath(jsonPath)
            val matcherExpr = formatHamcrestEqualTo(expectedVal)
            sb.appendLine("            .body(\"${escapeString(raPath)}\", $matcherExpr)")
        }

        for (jsonPath in assertions.jsonPathExists) {
            val raPath = toRestAssuredJsonPath(jsonPath)
            sb.appendLine("            .body(\"${escapeString(raPath)}\", notNullValue())")
        }

        for ((headerName, expectedVal) in assertions.headerEquals) {
            sb.appendLine(
                "            .header(\"${escapeString(headerName)}\", equalTo(\"${escapeString(expectedVal)}\"))"
            )
        }

        // 6. Извлечение переменных из post-script (client.global.set("id", response.body.id))
        val extractions = extractResponseBodyVarExtractions(req.postScript)
        if (extractions.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("        val extractedJson = validatable.extract().jsonPath()")
            for ((varName, raJsonPath) in extractions) {
                sb.appendLine(
                    "        vars[\"${escapeString(varName)}\"] = extractedJson.getString(\"${escapeString(raJsonPath)}\") ?: \"\""
                )
            }
        }
    }

    private fun prepareKotlinBodyVariable(
        sb: StringBuilder,
        req: ParsedHttpRequest,
        isGraphQl: Boolean
    ): Boolean {
        val rawBody = req.body?.trim()
        if (rawBody.isNullOrEmpty()) return false

        if (isGraphQl) {
            val wrappedJson = """{"query": "${escapeString(rawBody)}"}"""
            sb.appendLine("        val requestBody = resolveTemplate(\"${escapeString(wrappedJson)}\")")
            return true
        }

        sb.appendLine("        val requestBody = resolveTemplate(\"${escapeString(rawBody)}\")")
        return true
    }

    // ==================== Генерация Java JUnit 5 + REST Assured ====================

    private fun renderJavaTestClass(
        requests: List<ParsedHttpRequest>,
        initialVars: Map<String, String>,
        className: String,
        packageName: String?
    ): String {
        val safeClassName = JsonToModelGenerator.toPascalCase(className).ifEmpty { "GeneratedApiTest" }
        val sb = StringBuilder()

        if (!packageName.isNullOrBlank()) {
            sb.appendLine("package $packageName;")
            sb.appendLine()
        }

        sb.appendLine("import io.restassured.path.json.JsonPath;")
        sb.appendLine("import io.restassured.response.ValidatableResponse;")
        sb.appendLine("import io.restassured.specification.RequestSpecification;")
        sb.appendLine("import org.junit.jupiter.api.DisplayName;")
        sb.appendLine("import org.junit.jupiter.api.MethodOrderer;")
        sb.appendLine("import org.junit.jupiter.api.Order;")
        sb.appendLine("import org.junit.jupiter.api.Test;")
        sb.appendLine("import org.junit.jupiter.api.TestMethodOrder;")
        sb.appendLine("import java.time.Instant;")
        sb.appendLine("import java.util.Map;")
        sb.appendLine("import java.util.UUID;")
        sb.appendLine("import java.util.concurrent.ConcurrentHashMap;")
        sb.appendLine("import java.util.concurrent.ThreadLocalRandom;")
        sb.appendLine("import java.util.regex.Matcher;")
        sb.appendLine("import java.util.regex.Pattern;")
        sb.appendLine()
        sb.appendLine("import static io.restassured.RestAssured.given;")
        sb.appendLine("import static org.hamcrest.Matchers.equalTo;")
        sb.appendLine("import static org.hamcrest.Matchers.notNullValue;")
        sb.appendLine()
        sb.appendLine("@TestMethodOrder(MethodOrderer.OrderAnnotation.class)")
        sb.appendLine("public class $safeClassName {")
        sb.appendLine()
        sb.appendLine("    private static final Map<String, String> VARS = new ConcurrentHashMap<>();")
        sb.appendLine("    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile(\"\\\\{\\\\{\\\\s*([^{}]+?)\\\\s*}}\");")
        sb.appendLine()
        sb.appendLine("    static {")
        for ((k, v) in initialVars) {
            sb.appendLine("        VARS.put(\"${escapeString(k)}\", \"${escapeString(v)}\");")
        }
        sb.appendLine("    }")
        sb.appendLine()
        sb.appendLine("    private static String resolveTemplate(String template) {")
        sb.appendLine("        Matcher matcher = PLACEHOLDER_PATTERN.matcher(template);")
        sb.appendLine("        StringBuilder result = new StringBuilder();")
        sb.appendLine("        while (matcher.find()) {")
        sb.appendLine("            String key = matcher.group(1).trim();")
        sb.appendLine("            String replacement = switch (key) {")
        sb.appendLine("                case \"\$uuid\" -> UUID.randomUUID().toString();")
        sb.appendLine("                case \"\$timestamp\" -> String.valueOf(Instant.now().getEpochSecond());")
        sb.appendLine("                case \"\$isoTimestamp\" -> Instant.now().toString();")
        sb.appendLine("                case \"\$randomInt\" -> String.valueOf(ThreadLocalRandom.current().nextInt(0, 1000));")
        sb.appendLine("                default -> VARS.getOrDefault(key, System.getenv().getOrDefault(key, matcher.group(0)));")
        sb.appendLine("            };")
        sb.appendLine("            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));")
        sb.appendLine("        }")
        sb.appendLine("        matcher.appendTail(result);")
        sb.appendLine("        return result.toString();")
        sb.appendLine("    }")

        val usedMethodNames = mutableSetOf<String>()
        for ((index, req) in requests.withIndex()) {
            sb.appendLine()
            val orderNum = index + 1
            val rawTitle = req.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${req.method.uppercase()} ${req.url.substringBefore('?')}"
            val methodName = allocateUniqueMethodName(rawTitle, orderNum, usedMethodNames)

            sb.appendLine("    @Test")
            sb.appendLine("    @Order($orderNum)")
            sb.appendLine("    @DisplayName(\"${escapeString("$orderNum. $rawTitle")}\")")
            sb.appendLine("    void $methodName() {")
            renderJavaTestMethodBody(sb, req)
            sb.appendLine("    }")
        }

        sb.appendLine("}")
        return sb.toString()
    }

    private fun renderJavaTestMethodBody(sb: StringBuilder, req: ParsedHttpRequest) {
        val isGraphQl = req.method.equals("GRAPHQL", ignoreCase = true)
        val methodLower = if (isGraphQl) "post" else req.method.lowercase()

        val rawBaseUrl = req.url.substringBefore('?')
        val queryPart = req.url.substringAfter('?', "")
        sb.appendLine("        String targetUrl = resolveTemplate(\"${escapeString(rawBaseUrl)}\");")

        val rawBody = req.body?.trim()
        val hasBody = !rawBody.isNullOrEmpty()
        if (hasBody) {
            val payloadStr = if (isGraphQl) """{"query": "${escapeString(rawBody!!)}"}""" else rawBody!!
            sb.appendLine("        String requestBody = resolveTemplate(\"${escapeString(payloadStr)}\");")
        }

        sb.appendLine("        RequestSpecification spec = given();")
        for ((k, v) in req.headers) {
            sb.appendLine("        spec.header(\"${escapeString(k)}\", resolveTemplate(\"${escapeString(v)}\"));")
        }
        if (isGraphQl && req.headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
            sb.appendLine("        spec.contentType(\"application/json\");")
        }

        if (queryPart.isNotEmpty()) {
            for (pair in queryPart.split('&')) {
                if (pair.isBlank()) continue
                val eqIdx = pair.indexOf('=')
                val qk = if (eqIdx == -1) pair else pair.substring(0, eqIdx)
                val qv = if (eqIdx == -1) "" else pair.substring(eqIdx + 1)
                val decK = runCatching { URLDecoder.decode(qk, StandardCharsets.UTF_8) }.getOrDefault(qk)
                val decV = runCatching { URLDecoder.decode(qv, StandardCharsets.UTF_8) }.getOrDefault(qv)
                sb.appendLine("        spec.queryParam(\"${escapeString(decK)}\", resolveTemplate(\"${escapeString(decV)}\"));")
            }
        }

        if (hasBody) {
            sb.appendLine("        spec.body(requestBody);")
        }

        val invokeLine = if (methodLower in DIRECT_METHODS) {
            "        ValidatableResponse validatable = spec.when().$methodLower(targetUrl).then()"
        } else {
            "        ValidatableResponse validatable = spec.when().request(\"${req.method.uppercase()}\", targetUrl).then()"
        }
        sb.appendLine(invokeLine)

        val assertions = HttpToTestGenerator.parseScriptAssertions(req.postScript)
        val expectedStatus = assertions.expectedStatus ?: 200
        sb.appendLine("            .statusCode($expectedStatus)")

        for ((jsonPath, expectedVal) in assertions.jsonPathEquals) {
            val raPath = toRestAssuredJsonPath(jsonPath)
            val matcherExpr = formatHamcrestEqualTo(expectedVal)
            sb.appendLine("            .body(\"${escapeString(raPath)}\", $matcherExpr)")
        }

        for (jsonPath in assertions.jsonPathExists) {
            val raPath = toRestAssuredJsonPath(jsonPath)
            sb.appendLine("            .body(\"${escapeString(raPath)}\", notNullValue())")
        }

        for ((headerName, expectedVal) in assertions.headerEquals) {
            sb.appendLine(
                "            .header(\"${escapeString(headerName)}\", equalTo(\"${escapeString(expectedVal)}\"))"
            )
        }
        sb.appendLine("        ;")

        val extractions = extractResponseBodyVarExtractions(req.postScript)
        if (extractions.isNotEmpty()) {
            sb.appendLine("        JsonPath extractedJson = validatable.extract().jsonPath();")
            for ((varName, raJsonPath) in extractions) {
                sb.appendLine(
                    "        VARS.put(\"${escapeString(varName)}\", String.valueOf(extractedJson.get(\"${escapeString(raJsonPath)}\")));"
                )
            }
        }
    }

    // ==================== Вспомогательные утилиты ====================

    internal fun extractResponseBodyVarExtractions(postScript: String?): List<Pair<String, String>> {
        if (postScript.isNullOrBlank()) return emptyList()
        val assignments = HttpToPlaywrightTestGenerator.extractVariableAssignmentsFromScript(postScript)
        return assignments.mapNotNull { (varName, jsExpr) ->
            val trimmedExpr = jsExpr.trim()
            if (trimmedExpr.startsWith("response.body.")) {
                val path = trimmedExpr.removePrefix("response.body.").trim()
                if (path.isNotEmpty()) varName to path else null
            } else {
                null
            }
        }
    }

    private fun toRestAssuredJsonPath(jsonPath: String): String =
        jsonPath.removePrefix("$.").removePrefix("$")

    private fun formatHamcrestEqualTo(value: Any): String = when (value) {
        is String -> "equalTo(\"${escapeString(value)}\")"
        is Boolean -> "equalTo($value)"
        is Int -> "equalTo($value)"
        is Long -> "equalTo(${value}L)"
        is Double, is Float -> "equalTo(${value}f)"
        else -> "equalTo(\"${escapeString(value.toString())}\")"
    }

    private fun allocateUniqueMethodName(
        rawTitle: String,
        orderNum: Int,
        usedNames: MutableSet<String>
    ): String {
        val parts = rawTitle.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
        val base = if (parts.isEmpty()) {
            "testStep$orderNum"
        } else {
            val camel = parts.mapIndexed { idx, part ->
                if (idx == 0) part.replaceFirstChar { it.lowercaseChar() }
                else part.replaceFirstChar { it.uppercaseChar() }
            }.joinToString("")
            if (camel.first().isDigit()) "step$camel" else camel
        }

        var candidate = base
        var suffix = 2
        while (!usedNames.add(candidate)) {
            candidate = "${base}_$suffix"
            suffix++
        }
        return candidate
    }

    private fun escapeString(raw: String): String =
        raw.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "")
            .replace("\n", "\\n")
}



