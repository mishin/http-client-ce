package com.example.httpclient

import java.net.URI

enum class GeneratedTestFramework(val displayName: String, val defaultFileExtension: String) {
    REST_ASSURED_JAVA("REST Assured (JUnit 5 / Java)", "java"),
    SPRING_MOCK_MVC_JAVA("Spring MockMvc (JUnit 5 / Java)", "java"),
    SPRING_WEB_TEST_CLIENT_KOTLIN("Spring WebTestClient (JUnit 5 / Kotlin)", "kt")
}

data class ExtractedAssertion(
    val expectedStatus: Int? = null,
    val jsonPathEquals: List<Pair<String, Any>> = emptyList(),
    val jsonPathExists: List<String> = emptyList(),
    val headerEquals: Map<String, String> = emptyMap(),
    val headerExists: List<String> = emptyList()
)

object HttpToTestGenerator {

    fun generateTests(
        requests: List<ParsedHttpRequest>,
        framework: GeneratedTestFramework,
        className: String = "GeneratedHttpApiTest",
        packageName: String = "com.example.api"
    ): String {
        val httpRequests = requests.filter { req ->
            val m = req.method.uppercase()
            m !in setOf("WS", "WEBSOCKET", "GRPC")
        }

        return when (framework) {
            GeneratedTestFramework.REST_ASSURED_JAVA ->
                generateRestAssuredJava(httpRequests, className, packageName)
            GeneratedTestFramework.SPRING_MOCK_MVC_JAVA ->
                generateSpringMockMvcJava(httpRequests, className, packageName)
            GeneratedTestFramework.SPRING_WEB_TEST_CLIENT_KOTLIN ->
                generateSpringWebTestClientKotlin(httpRequests, className, packageName)
        }
    }

    // =========================================================================
    // 1. Генератор Spring MockMvc (Java + JUnit 5)
    // =========================================================================

    private fun generateSpringMockMvcJava(
        requests: List<ParsedHttpRequest>,
        className: String,
        packageName: String
    ): String {
        return buildString {
            appendLine("package $packageName;")
            appendLine()
            appendLine("import org.junit.jupiter.api.Test;")
            appendLine("import org.springframework.beans.factory.annotation.Autowired;")
            appendLine("import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;")
            appendLine("import org.springframework.boot.test.context.SpringBootTest;")
            appendLine("import org.springframework.http.MediaType;")
            appendLine("import org.springframework.test.web.servlet.MockMvc;")
            appendLine()
            appendLine("import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;")
            appendLine("import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;")
            appendLine()
            appendLine("@SpringBootTest")
            appendLine("@AutoConfigureMockMvc")
            appendLine("class $className {")
            appendLine()
            appendLine("    @Autowired")
            appendLine("    private MockMvc mockMvc;")

            for ((index, req) in requests.withIndex()) {
                val methodName = buildTestMethodName(req, index)
                val pathAndQuery = extractRelativePathAndQuery(req.url)
                val assertions = parseScriptAssertions(req.postScript)
                val builderCall = resolveMockMvcBuilderCall(req.method, pathAndQuery)

                appendLine()
                appendLine("    @Test")
                appendLine("    void $methodName() throws Exception {")
                appendLine("        mockMvc.perform($builderCall")

                for ((k, v) in req.headers) {
                    if (k.equals("Content-Length", ignoreCase = true)) continue
                    if (k.equals("Content-Type", ignoreCase = true)) {
                        appendLine("                .contentType(MediaType.parseMediaType(\"${escapeJava(v)}\"))")
                    } else {
                        appendLine("                .header(\"${escapeJava(k)}\", \"${escapeJava(v)}\")")
                    }
                }

                if (!req.body.isNullOrBlank()) {
                    appendLine("                .content(\"\"\"")
                    req.body.lines().forEach { line ->
                        appendLine("                        $line")
                    }
                    appendLine("                        \"\"\")")
                }

                appendLine("        )")

                if (assertions.expectedStatus != null) {
                    appendLine("                .andExpect(status().isEqualTo(${assertions.expectedStatus}))")
                } else {
                    appendLine("                .andExpect(status().is2xxSuccessful())")
                }

                for (headerName in assertions.headerExists) {
                    appendLine("                .andExpect(header().exists(\"${escapeJava(headerName)}\"))")
                }

                for ((jsonPath, expectedVal) in assertions.jsonPathEquals) {
                    val formattedVal = formatJavaLiteral(expectedVal)
                    appendLine("                .andExpect(jsonPath(\"${escapeJava(jsonPath)}\").value($formattedVal))")
                }

                for (jsonPath in assertions.jsonPathExists) {
                    appendLine("                .andExpect(jsonPath(\"${escapeJava(jsonPath)}\").exists())")
                }

                // Завершаем цепочку точкой с запятой
                val lastNewline = lastIndexOf('\n')
                if (lastNewline > 0) {
                    insert(lastNewline, ";")
                }
                appendLine("    }")
            }

            appendLine("}")
        }
    }

    // =========================================================================
    // 2. Генератор Spring WebTestClient (Kotlin + JUnit 5)
    // =========================================================================

    private fun generateSpringWebTestClientKotlin(
        requests: List<ParsedHttpRequest>,
        className: String,
        packageName: String
    ): String {
        return buildString {
            appendLine("package $packageName")
            appendLine()
            appendLine("import org.junit.jupiter.api.Test")
            appendLine("import org.springframework.beans.factory.annotation.Autowired")
            appendLine("import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient")
            appendLine("import org.springframework.boot.test.context.SpringBootTest")
            appendLine("import org.springframework.http.HttpMethod")
            appendLine("import org.springframework.http.MediaType")
            appendLine("import org.springframework.test.web.reactive.server.WebTestClient")
            appendLine()
            appendLine("@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)")
            appendLine("@AutoConfigureWebTestClient")
            appendLine("class $className {")
            appendLine()
            appendLine("    @Autowired")
            appendLine("    lateinit var webTestClient: WebTestClient")

            for ((index, req) in requests.withIndex()) {
                val methodName = buildTestMethodName(req, index)
                val pathAndQuery = extractRelativePathAndQuery(req.url)
                val assertions = parseScriptAssertions(req.postScript)
                val methodUpper = req.method.uppercase()

                appendLine()
                appendLine("    @Test")
                appendLine("    fun `$methodName`() {")
                appendLine("        webTestClient")
                when (methodUpper) {
                    "GET" -> appendLine("            .get()")
                    "POST" -> appendLine("            .post()")
                    "PUT" -> appendLine("            .put()")
                    "DELETE" -> appendLine("            .delete()")
                    "PATCH" -> appendLine("            .patch()")
                    else -> appendLine("            .method(HttpMethod.valueOf(\"$methodUpper\"))")
                }
                appendLine("            .uri(\"${escapeKotlin(pathAndQuery)}\")")

                for ((k, v) in req.headers) {
                    if (k.equals("Content-Length", ignoreCase = true)) continue
                    if (k.equals("Content-Type", ignoreCase = true)) {
                        appendLine("            .contentType(MediaType.parseMediaType(\"${escapeKotlin(v)}\"))")
                    } else {
                        appendLine("            .header(\"${escapeKotlin(k)}\", \"${escapeKotlin(v)}\")")
                    }
                }

                if (!req.body.isNullOrBlank()) {
                    appendLine("            .bodyValue(")
                    appendLine("                \"\"\"")
                    req.body.lines().forEach { line ->
                        appendLine("                $line")
                    }
                    appendLine("                \"\"\".trimIndent()")
                    appendLine("            )")
                }

                appendLine("            .exchange()")

                if (assertions.expectedStatus != null) {
                    appendLine("            .expectStatus().isEqualTo(${assertions.expectedStatus})")
                } else {
                    appendLine("            .expectStatus().is2xxSuccessful")
                }

                for (headerName in assertions.headerExists) {
                    appendLine("            .expectHeader().exists(\"${escapeKotlin(headerName)}\")")
                }

                if (assertions.jsonPathEquals.isNotEmpty() || assertions.jsonPathExists.isNotEmpty()) {
                    appendLine("            .expectBody()")
                    for ((jsonPath, expectedVal) in assertions.jsonPathEquals) {
                        val formattedVal = formatKotlinLiteral(expectedVal)
                        appendLine("            .jsonPath(\"${escapeKotlin(jsonPath)}\").isEqualTo($formattedVal)")
                    }
                    for (jsonPath in assertions.jsonPathExists) {
                        appendLine("            .jsonPath(\"${escapeKotlin(jsonPath)}\").exists()")
                    }
                }

                appendLine("    }")
            }

            appendLine("}")
        }
    }

    // =========================================================================
    // 3. Генератор REST Assured (Java + JUnit 5)
    // =========================================================================

    private fun generateRestAssuredJava(
        requests: List<ParsedHttpRequest>,
        className: String,
        packageName: String
    ): String {
        return buildString {
            appendLine("package $packageName;")
            appendLine()
            appendLine("import io.restassured.RestAssured;")
            appendLine("import org.junit.jupiter.api.Test;")
            appendLine("import static io.restassured.RestAssured.given;")
            appendLine("import static org.hamcrest.Matchers.*;")
            appendLine()
            appendLine("class $className {")

            for ((index, req) in requests.withIndex()) {
                val methodName = buildTestMethodName(req, index)
                val assertions = parseScriptAssertions(req.postScript)
                val expectedCode = assertions.expectedStatus ?: 200

                appendLine()
                appendLine("    @Test")
                appendLine("    void $methodName() {")
                appendLine("        given()")
                for ((k, v) in req.headers) {
                    appendLine("            .header(\"${escapeJava(k)}\", \"${escapeJava(v)}\")")
                }
                if (!req.body.isNullOrBlank()) {
                    appendLine("            .body(\"\"\"")
                    req.body.lines().forEach { appendLine("                $it") }
                    appendLine("                \"\"\")")
                }
                appendLine("        .when()")
                appendLine("            .request(\"${req.method.uppercase()}\", \"${escapeJava(req.url)}\")")
                appendLine("        .then()")
                appendLine("            .statusCode($expectedCode);")
                appendLine("    }")
            }
            appendLine("}")
        }
    }

    // =========================================================================
    // Разбор проверок (status, response.body.*, response.headers) из > {% ... %}
    // =========================================================================

    internal fun parseScriptAssertions(postScript: String?): ExtractedAssertion {
        if (postScript.isNullOrBlank()) return ExtractedAssertion()

        // 1. Статус: response.status === 200 / response.status == 201
        val statusMatch = Regex("""response\.status\s*===?\s*(\d{3})""").find(postScript)
        val expectedStatus = statusMatch?.groupValues?.get(1)?.toIntOrNull()

        val jsonPathEquals = mutableListOf<Pair<String, Any>>()
        val jsonPathExists = linkedSetOf<String>()
        val headerExists = linkedSetOf<String>()

        // 2. Сравнение строк: response.body.a.b[0].c === "PAID" или 'PAID'
        val stringEqRegex = Regex("""response\.body((?:\.[A-Za-z_][A-Za-z0-9_]*|\[\d+])+)\s*===?\s*["']([^"']*)["']""")
        for (m in stringEqRegex.findAll(postScript)) {
            val path = toJsonPath(m.groupValues[1])
            jsonPathEquals.add(path to m.groupValues[2])
        }

        // 3. Сравнение чисел и boolean: response.body.count === 5 / response.body.ok === true
        val primitiveEqRegex = Regex("""response\.body((?:\.[A-Za-z_][A-Za-z0-9_]*|\[\d+])+)\s*===?\s*(-?\d+(?:\.\d+)?|true|false)\b""")
        for (m in primitiveEqRegex.findAll(postScript)) {
            val path = toJsonPath(m.groupValues[1])
            val rawVal = m.groupValues[2]
            val typedVal: Any = when {
                rawVal == "true" -> true
                rawVal == "false" -> false
                rawVal.contains('.') -> rawVal.toDouble()
                else -> rawVal.toInt()
            }
            jsonPathEquals.add(path to typedVal)
        }

        // 4. Проверка наличия поля: client.assert(response.body.id) или response.body.id !== null / undefined
        val alreadyMatchedPaths = jsonPathEquals.map { it.first }.toSet()
        val existsRegex = Regex("""response\.body((?:\.[A-Za-z_][A-Za-z0-9_]*|\[\d+])+)""")
        for (m in existsRegex.findAll(postScript)) {
            val path = toJsonPath(m.groupValues[1])
            if (path !in alreadyMatchedPaths) {
                jsonPathExists.add(path)
            }
        }

        // 5. Проверка заголовков: response.headers.valueOf("X-Request-Id")
        val headerRegex = Regex("""response\.headers\.values?Of\(\s*["']([^"']+)["']\s*\)""")
        for (m in headerRegex.findAll(postScript)) {
            headerExists.add(m.groupValues[1])
        }

        return ExtractedAssertion(
            expectedStatus = expectedStatus,
            jsonPathEquals = jsonPathEquals,
            jsonPathExists = jsonPathExists.toList(),
            headerExists = headerExists.toList()
        )
    }

    private fun toJsonPath(propertyChain: String): String = "$$propertyChain"

    internal fun extractRelativePathAndQuery(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        // Если URL начинается с переменной {{host}}/api/v1/orders?page=1
        if (trimmed.startsWith("{{")) {
            val afterVar = trimmed.substringAfter("}}", "")
            return if (afterVar.startsWith("/")) afterVar else "/$afterVar"
        }
        return try {
            val uri = URI.create(trimmed)
            val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            "$path$query"
        } catch (_: Exception) {
            val withoutScheme = trimmed.substringAfter("://", trimmed)
            val slashIdx = withoutScheme.indexOf('/')
            if (slashIdx == -1) "/" else withoutScheme.substring(slashIdx)
        }
    }

    private fun resolveMockMvcBuilderCall(method: String, pathAndQuery: String): String {
        val escaped = escapeJava(pathAndQuery)
        return when (method.uppercase()) {
            "GET" -> "get(\"$escaped\")"
            "POST" -> "post(\"$escaped\")"
            "PUT" -> "put(\"$escaped\")"
            "DELETE" -> "delete(\"$escaped\")"
            "PATCH" -> "patch(\"$escaped\")"
            "HEAD" -> "head(\"$escaped\")"
            "OPTIONS" -> "options(\"$escaped\")"
            else -> "request(org.springframework.http.HttpMethod.valueOf(\"${method.uppercase()}\"), \"$escaped\")"
        }
    }

    private fun buildTestMethodName(req: ParsedHttpRequest, index: Int): String {
        val rawTitle = req.name?.takeIf { it.isNotBlank() }
            ?: "${req.method.lowercase()}_${extractRelativePathAndQuery(req.url).substringBefore('?')}"
        val sanitized = rawTitle
            .replace(Regex("[^A-Za-z0-9]+"), "_")
            .trim('_')
            .ifEmpty { "request" }
        val camel = sanitized.split('_')
            .filter { it.isNotEmpty() }
            .mapIndexed { idx, part ->
                if (idx == 0) part.lowercase()
                else part.lowercase().replaceFirstChar { it.uppercaseChar() }
            }
            .joinToString("")
        val safePrefix = if (camel.firstOrNull()?.isDigit() == true) "test$camel" else camel
        return "${safePrefix}_${index + 1}"
    }

    private fun formatJavaLiteral(value: Any): String = when (value) {
        is String -> "\"${escapeJava(value)}\""
        else -> value.toString()
    }

    private fun formatKotlinLiteral(value: Any): String = when (value) {
        is String -> "\"${escapeKotlin(value)}\""
        else -> value.toString()
    }

    private fun escapeJava(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun escapeKotlin(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
}
