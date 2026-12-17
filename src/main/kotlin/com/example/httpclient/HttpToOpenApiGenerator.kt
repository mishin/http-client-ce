package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.Yaml
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

enum class OpenApiOutputFormat(val displayName: String, val extension: String) {
    YAML("OpenAPI 3.0 YAML (.yaml)", "yaml"),
    JSON("OpenAPI 3.0 JSON (.json)", "json")
}

object HttpToOpenApiGenerator {

    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    private val PATH_VAR_REGEX = Regex("""\{\{\s*([A-Za-z_][A-Za-z0-9_.-]*)\s*}}""")
    private val IGNORED_HOST_VARS = setOf("host", "baseurl", "base_url", "url")
    private val STANDARD_SKIPPED_HEADERS = setOf(
        "authorization", "content-type", "accept", "content-length", "host", "user-agent", "connection"
    )

    /**
     * Генерирует OpenAPI 3.0.3 спецификацию (в YAML или JSON) из сырого текста .http / .rest файла.
     */
    fun generateFromHttpContent(
        rawHttpText: String,
        apiTitle: String = "Generated API Specification",
        apiVersion: String = "1.0.0",
        format: OpenApiOutputFormat = OpenApiOutputFormat.YAML
    ): String {
        val fileVars = HttpToMarkdownDocGenerator.extractFileLevelVariables(rawHttpText)
        val startLines = HttpParser.findAllRequestStartLines(rawHttpText)
        val requests = startLines.mapNotNull { line ->
            // Парсим без подстановки переменных окружения, чтобы сохранить {{orderId}} как path-параметр
            HttpParser.parseAtLine(rawHttpText, line, emptyMap())
        }

        val specMap = buildOpenApiModel(
            requests = requests,
            fileVariables = fileVars,
            apiTitle = apiTitle,
            apiVersion = apiVersion
        )

        return when (format) {
            OpenApiOutputFormat.JSON -> prettyGson.toJson(specMap) + "\n"
            OpenApiOutputFormat.YAML -> dumpAsCleanYaml(specMap)
        }
    }

    /**
     * Строит объектно-карточную модель OpenAPI 3.0.3, готовую для сериализации в YAML или JSON.
     */
    fun buildOpenApiModel(
        requests: List<ParsedHttpRequest>,
        fileVariables: Map<String, String> = emptyMap(),
        apiTitle: String = "Generated API Specification",
        apiVersion: String = "1.0.0"
    ): Map<String, Any> {
        val httpRequests = requests.filter { req ->
            val m = req.method.uppercase()
            m !in setOf("WS", "WEBSOCKET", "GRPC")
        }

        val servers = collectServers(httpRequests, fileVariables)
        val securitySchemes = linkedMapOf<String, Any>()
        val pathsMap = linkedMapOf<String, MutableMap<String, Any>>()
        val usedOperationIds = mutableSetOf<String>()

        for ((index, req) in httpRequests.withIndex()) {
            val isGraphQl = req.method.equals("GRAPHQL", ignoreCase = true)
            val httpMethodLower = if (isGraphQl) "post" else req.method.lowercase()

            val (openApiPath, pathParamNames) = extractNormalizedPathAndParams(req.url)
            val pathItem = pathsMap.getOrPut(openApiPath) { linkedMapOf() }

            val operation = linkedMapOf<String, Any>()
            val summary = req.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${httpMethodLower.uppercase()} $openApiPath"
            operation["summary"] = summary
            operation["operationId"] = generateUniqueOperationId(req, httpMethodLower, openApiPath, index, usedOperationIds)
            operation["tags"] = listOf(inferTagFromPath(openApiPath))

            // Параметры: path + query + custom headers
            val parameters = mutableListOf<Map<String, Any>>()
            for (pName in pathParamNames) {
                parameters.add(
                    linkedMapOf(
                        "name" to pName,
                        "in" to "path",
                        "required" to true,
                        "schema" to linkedMapOf("type" to "string")
                    )
                )
            }
            parameters.addAll(extractQueryParameters(req.url))
            parameters.addAll(extractCustomHeaderParameters(req.headers))
            if (parameters.isNotEmpty()) {
                operation["parameters"] = parameters
            }

            // Security scheme (Bearer / Basic) из заголовка Authorization
            val authHeader = req.headers.entries
                .firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
                ?.value?.trim()
            if (authHeader != null) {
                when {
                    authHeader.startsWith("Bearer ", ignoreCase = true) -> {
                        securitySchemes.putIfAbsent(
                            "bearerAuth",
                            linkedMapOf(
                                "type" to "http",
                                "scheme" to "bearer",
                                "bearerFormat" to "JWT"
                            )
                        )
                        operation["security"] = listOf(mapOf("bearerAuth" to emptyList<String>()))
                    }
                    authHeader.startsWith("Basic ", ignoreCase = true) -> {
                        securitySchemes.putIfAbsent(
                            "basicAuth",
                            linkedMapOf(
                                "type" to "http",
                                "scheme" to "basic"
                            )
                        )
                        operation["security"] = listOf(mapOf("basicAuth" to emptyList<String>()))
                    }
                }
            }

            // Request Body (если тело присутствует)
            if (!req.body.isNullOrBlank()) {
                operation["requestBody"] = buildRequestBodySpec(req, isGraphQl)
            }

            // Responses (из > {% ... %} или дефолтный 200)
            operation["responses"] = buildResponsesSpec(req.postScript)

            pathItem[httpMethodLower] = operation
        }

        val root = linkedMapOf<String, Any>(
            "openapi" to "3.0.3",
            "info" to linkedMapOf(
                "title" to apiTitle,
                "version" to apiVersion,
                "description" to "Generated automatically from .http requests by HTTP Client CE"
            ),
            "servers" to servers,
            "paths" to pathsMap
        )

        if (securitySchemes.isNotEmpty()) {
            root["components"] = linkedMapOf(
                "securitySchemes" to securitySchemes
            )
        }

        return root
    }

    private fun collectServers(
        requests: List<ParsedHttpRequest>,
        fileVariables: Map<String, String>
    ): List<Map<String, Any>> {
        val urls = linkedSetOf<String>()

        for ((k, v) in fileVariables) {
            if (k.lowercase() in IGNORED_HOST_VARS && (v.startsWith("http://") || v.startsWith("https://"))) {
                urls.add(v.trimEnd('/'))
            }
        }

        for (req in requests) {
            val raw = req.url.trim()
            if (raw.startsWith("http://") || raw.startsWith("https://")) {
                runCatching {
                    val uri = URI.create(raw.replace("{{", "var_").replace("}}", ""))
                    if (uri.scheme != null && uri.host != null) {
                        val portPart = if (uri.port != -1) ":${uri.port}" else ""
                        urls.add("${uri.scheme}://${uri.host}$portPart")
                    }
                }
            }
        }

        if (urls.isEmpty()) {
            urls.add("http://localhost:8080")
        }

        return urls.mapIndexed { idx, url ->
            linkedMapOf(
                "url" to url,
                "description" to if (idx == 0) "Primary API Server" else "Server ${idx + 1}"
            )
        }
    }

    /**
     * Преобразует {{host}}/api/v1/orders/{{orderId}}?page=1 в пару ("/api/v1/orders/{orderId}", ["orderId"])
     */
    internal fun extractNormalizedPathAndParams(rawUrl: String): Pair<String, List<String>> {
        val withoutQuery = rawUrl.substringBefore('?').trim()
        var pathPart = withoutQuery

        // Снимаем префикс {{host}} / {{baseUrl}}
        for (hostVar in IGNORED_HOST_VARS) {
            val prefixRegex = Regex("""^\{\{\s*$hostVar\s*}}""", RegexOption.IGNORE_CASE)
            if (prefixRegex.containsMatchIn(pathPart)) {
                pathPart = pathPart.replace(prefixRegex, "")
                break
            }
        }

        // Если осталась схема http(s)://authority/path — вырезаем схему и хост
        if (pathPart.startsWith("http://", ignoreCase = true) || pathPart.startsWith("https://", ignoreCase = true)) {
            val afterScheme = pathPart.substringAfter("://")
            val slashIdx = afterScheme.indexOf('/')
            pathPart = if (slashIdx == -1) "/" else afterScheme.substring(slashIdx)
        }

        if (!pathPart.startsWith("/")) {
            pathPart = "/$pathPart"
        }

        val pathParams = linkedSetOf<String>()
        val normalizedPath = PATH_VAR_REGEX.replace(pathPart) { match ->
            val rawVarName = match.groupValues[1].trim()
            val cleanParamName = rawVarName.removePrefix("$").replace(Regex("[^A-Za-z0-9_]"), "_")
                .ifEmpty { "param" }
            pathParams.add(cleanParamName)
            "{$cleanParamName}"
        }

        return normalizedPath to pathParams.toList()
    }

    private fun extractQueryParameters(rawUrl: String): List<Map<String, Any>> {
        val queryPart = rawUrl.substringAfter('?', "")
        if (queryPart.isEmpty()) return emptyList()

        val result = mutableListOf<Map<String, Any>>()
        for (pair in queryPart.split('&')) {
            if (pair.isBlank()) continue
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx == -1) pair else pair.substring(0, eqIdx)
            val rawVal = if (eqIdx == -1) "" else pair.substring(eqIdx + 1)

            val name = runCatching { URLDecoder.decode(rawKey, StandardCharsets.UTF_8) }.getOrDefault(rawKey)
            val decodedVal = runCatching { URLDecoder.decode(rawVal, StandardCharsets.UTF_8) }.getOrDefault(rawVal)

            val paramObj = linkedMapOf<String, Any>(
                "name" to name,
                "in" to "query",
                "required" to false,
                "schema" to inferPrimitiveSchemaFromLiteral(decodedVal)
            )
            if (decodedVal.isNotEmpty() && !decodedVal.startsWith("{{")) {
                paramObj["example"] = parseTypedLiteral(decodedVal)
            }
            result.add(paramObj)
        }
        return result
    }

    private fun extractCustomHeaderParameters(headers: Map<String, String>): List<Map<String, Any>> {
        val result = mutableListOf<Map<String, Any>>()
        for ((k, v) in headers) {
            if (k.trim().lowercase() in STANDARD_SKIPPED_HEADERS) continue
            val headerParam = linkedMapOf<String, Any>(
                "name" to k,
                "in" to "header",
                "required" to true,
                "schema" to linkedMapOf("type" to "string")
            )
            if (v.isNotBlank() && !v.startsWith("{{")) {
                headerParam["example"] = v
            }
            result.add(headerParam)
        }
        return result
    }

    private fun buildRequestBodySpec(req: ParsedHttpRequest, isGraphQl: Boolean): Map<String, Any> {
        val rawBody = req.body!!.trim()
        val contentType = when {
            isGraphQl -> "application/json"
            else -> req.headers.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value?.substringBefore(';')?.trim()
                ?: if (rawBody.startsWith("{") || rawBody.startsWith("[")) "application/json" else "text/plain"
        }

        val mediaTypeObj = linkedMapOf<String, Any>()
        if (isGraphQl) {
            mediaTypeObj["schema"] = linkedMapOf(
                "type" to "object",
                "required" to listOf("query"),
                "properties" to linkedMapOf(
                    "query" to linkedMapOf("type" to "string"),
                    "variables" to linkedMapOf("type" to "object")
                )
            )
            mediaTypeObj["example"] = linkedMapOf("query" to rawBody)
        } else if (contentType.contains("json")) {
            val parsedJson = runCatching { JsonParser.parseString(rawBody) }.getOrNull()
            if (parsedJson != null) {
                mediaTypeObj["schema"] = inferJsonSchema(parsedJson)
                mediaTypeObj["example"] = jsonElementToKotlinValue(parsedJson) ?: rawBody
            } else {
                mediaTypeObj["schema"] = linkedMapOf("type" to "object")
                mediaTypeObj["example"] = rawBody
            }
        } else {
            mediaTypeObj["schema"] = linkedMapOf("type" to "string")
            mediaTypeObj["example"] = rawBody
        }

        return linkedMapOf(
            "required" to true,
            "content" to linkedMapOf(
                contentType to mediaTypeObj
            )
        )
    }

    private fun buildResponsesSpec(postScript: String?): Map<String, Any> {
        val assertions = HttpToTestGenerator.parseScriptAssertions(postScript)
        val statusCode = (assertions.expectedStatus ?: 200).toString()
        val description = when (statusCode) {
            "200" -> "Successful response"
            "201" -> "Resource created"
            "204" -> "No content"
            else -> "Expected HTTP $statusCode response"
        }

        val responseObj = linkedMapOf<String, Any>(
            "description" to description
        )

        // Если в > {% ... %} проверялись поля response.body.*, формируем базовую JSON-схему ответа
        val rootProps = linkedMapOf<String, Any>()
        for ((jsonPath, expectedVal) in assertions.jsonPathEquals) {
            val topProp = jsonPath.removePrefix("$.").substringBefore('.').substringBefore('[')
            if (topProp.isNotEmpty() && !rootProps.containsKey(topProp)) {
                rootProps[topProp] = inferSchemaFromKotlinSample(expectedVal)
            }
        }
        for (jsonPath in assertions.jsonPathExists) {
            val topProp = jsonPath.removePrefix("$.").substringBefore('.').substringBefore('[')
            if (topProp.isNotEmpty() && !rootProps.containsKey(topProp)) {
                rootProps[topProp] = linkedMapOf("type" to "string")
            }
        }

        if (rootProps.isNotEmpty()) {
            responseObj["content"] = linkedMapOf(
                "application/json" to linkedMapOf(
                    "schema" to linkedMapOf(
                        "type" to "object",
                        "properties" to rootProps
                    )
                )
            )
        }

        return linkedMapOf(statusCode to responseObj)
    }

    /**
     * Рекурсивно выводит OpenAPI 3.0 JSON Schema из распарсенного JsonElement.
     */
    internal fun inferJsonSchema(element: JsonElement): Map<String, Any> {
        return when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                val props = linkedMapOf<String, Any>()
                val required = mutableListOf<String>()
                for ((k, v) in obj.entrySet()) {
                    props[k] = inferJsonSchema(v)
                    if (!v.isJsonNull) {
                        required.add(k)
                    }
                }
                val schema = linkedMapOf<String, Any>(
                    "type" to "object",
                    "properties" to props
                )
                if (required.isNotEmpty()) {
                    schema["required"] = required
                }
                schema
            }
            element.isJsonArray -> {
                val arr = element.asJsonArray
                val itemSchema = if (arr.size() > 0) {
                    inferJsonSchema(arr[0])
                } else {
                    linkedMapOf("type" to "string")
                }
                linkedMapOf(
                    "type" to "array",
                    "items" to itemSchema
                )
            }
            element.isJsonPrimitive -> {
                val prim = element.asJsonPrimitive
                when {
                    prim.isBoolean -> linkedMapOf("type" to "boolean")
                    prim.isNumber -> {
                        val numStr = prim.asString
                        if (numStr.contains('.') || numStr.contains('e', ignoreCase = true)) {
                            linkedMapOf("type" to "number", "format" to "double")
                        } else {
                            linkedMapOf("type" to "integer", "format" to "int64")
                        }
                    }
                    else -> inferStringFormatSchema(prim.asString)
                }
            }
            else -> linkedMapOf("type" to "string", "nullable" to true)
        }
    }

    private fun inferStringFormatSchema(strVal: String): Map<String, Any> {
        val trimmed = strVal.trim()
        return when {
            trimmed == "{{\$uuid}}" || trimmed.matches(Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")) ->
                linkedMapOf("type" to "string", "format" to "uuid")
            trimmed == "{{\$isoTimestamp}}" || trimmed.matches(Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}.*")) ->
                linkedMapOf("type" to "string", "format" to "date-time")
            trimmed.matches(Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) ->
                linkedMapOf("type" to "string", "format" to "email")
            else -> linkedMapOf("type" to "string")
        }
    }

    private fun inferPrimitiveSchemaFromLiteral(literal: String): Map<String, Any> {
        if (literal.equals("true", ignoreCase = true) || literal.equals("false", ignoreCase = true)) {
            return linkedMapOf("type" to "boolean")
        }
        if (literal.toIntOrNull() != null || literal.toLongOrNull() != null) {
            return linkedMapOf("type" to "integer")
        }
        if (literal.toDoubleOrNull() != null) {
            return linkedMapOf("type" to "number")
        }
        return linkedMapOf("type" to "string")
    }

    private fun parseTypedLiteral(literal: String): Any {
        if (literal.equals("true", ignoreCase = true)) return true
        if (literal.equals("false", ignoreCase = true)) return false
        literal.toIntOrNull()?.let { return it }
        literal.toDoubleOrNull()?.let { return it }
        return literal
    }

    private fun inferSchemaFromKotlinSample(value: Any): Map<String, Any> = when (value) {
        is Boolean -> linkedMapOf("type" to "boolean")
        is Int, is Long -> linkedMapOf("type" to "integer")
        is Double, is Float -> linkedMapOf("type" to "number")
        else -> linkedMapOf("type" to "string")
    }

    private fun jsonElementToKotlinValue(el: JsonElement): Any? = when {
        el.isJsonNull -> null
        el.isJsonPrimitive -> {
            val p = el.asJsonPrimitive
            when {
                p.isBoolean -> p.asBoolean
                p.isNumber -> if (p.asString.contains('.')) p.asDouble else p.asLong
                else -> p.asString
            }
        }
        el.isJsonArray -> el.asJsonArray.map { jsonElementToKotlinValue(it) }
        el.isJsonObject -> el.asJsonObject.entrySet().associate { it.key to jsonElementToKotlinValue(it.value) }
        else -> null
    }

    private fun inferTagFromPath(openApiPath: String): String {
        val segments = openApiPath.split('/').filter { it.isNotBlank() && !it.startsWith("{") }
        val meaningful = segments.firstOrNull { seg ->
            seg.lowercase() !in setOf("api", "v1", "v2", "v3", "v4", "rest", "public", "internal")
        } ?: segments.firstOrNull() ?: "default"
        return meaningful.replaceFirstChar { it.uppercaseChar() }
    }

    private fun generateUniqueOperationId(
        req: ParsedHttpRequest,
        methodLower: String,
        openApiPath: String,
        index: Int,
        usedIds: MutableSet<String>
    ): String {
        val base = req.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${methodLower}_${openApiPath.replace(Regex("[^A-Za-z0-9]+"), "_")}"
        val camel = base.split(Regex("[^A-Za-z0-9]+"))
            .filter { it.isNotEmpty() }
            .mapIndexed { idx, part ->
                if (idx == 0) part.lowercase() else part.lowercase().replaceFirstChar { it.uppercaseChar() }
            }
            .joinToString("")
            .ifEmpty { "operation${index + 1}" }

        var candidate = camel
        var suffix = 2
        while (!usedIds.add(candidate)) {
            candidate = "${camel}_$suffix"
            suffix++
        }
        return candidate
    }

    private fun dumpAsCleanYaml(data: Map<String, Any>): String {
        val options = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isPrettyFlow = true
            indent = 2
            indicatorIndent = 0
            width = 120
        }
        val yaml = Yaml(options)
        return yaml.dump(data)
    }
}





