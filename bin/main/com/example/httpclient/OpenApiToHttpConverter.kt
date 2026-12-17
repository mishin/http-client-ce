package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Date

object OpenApiToHttpConverter {

    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    private val SUPPORTED_HTTP_METHODS = listOf(
        "get", "post", "put", "patch", "delete", "head", "options"
    )

    /**
     * Проверяет, является ли входной JSON или YAML валидной спецификацией OpenAPI 3.x или Swagger 2.0
     */
    fun isOpenApiSpec(rawContent: String): Boolean {
        val root = parseSpecToJsonObject(rawContent) ?: return false
        val hasVersion = root.has("openapi") || root.has("swagger")
        val hasPaths = root.has("paths") && root.get("paths").isJsonObject
        return hasVersion && hasPaths
    }

    /**
     * Конвертирует спецификацию OpenAPI 3.x или Swagger 2.0 (JSON или YAML) в готовый .http файл
     */
    fun convert(rawSpec: String, fallbackTitle: String = "OpenAPI"): String {
        val root = parseSpecToJsonObject(rawSpec)
            ?: throw IllegalArgumentException("Invalid OpenAPI/Swagger specification: expected JSON or YAML object")

        val isSwagger2 = root.has("swagger") && !root.has("openapi")
        val infoObj = root.getAsJsonObject("info")
        val apiTitle = infoObj?.get("title")?.takeIf { !it.isJsonNull }?.asString ?: fallbackTitle
        val apiVersion = infoObj?.get("version")?.takeIf { !it.isJsonNull }?.asString.orEmpty()

        val baseUrl = resolveBaseUrl(root, isSwagger2)
        val globalSecurityHeaders = extractGlobalSecurityHeaders(root, isSwagger2)

        val pathsObj = root.getAsJsonObject("paths")
            ?: throw IllegalArgumentException("Invalid OpenAPI/Swagger specification: missing 'paths' object")

        val generatedRequests = mutableListOf<String>()

        for ((rawPath, pathItemEl) in pathsObj.entrySet()) {
            if (!pathItemEl.isJsonObject) continue
            val pathItemObj = resolveRefIfNeeded(root, pathItemEl.asJsonObject, mutableSetOf())

            // Общие параметры на уровне всего пути (paths./users.parameters)
            val pathLevelParams = extractParametersList(root, pathItemObj)

            for (methodKey in SUPPORTED_HTTP_METHODS) {
                val operationEl = pathItemObj.get(methodKey) ?: continue
                if (!operationEl.isJsonObject) continue
                val operationObj = resolveRefIfNeeded(root, operationEl.asJsonObject, mutableSetOf())

                val snippet = buildOperationSnippet(
                    root = root,
                    isSwagger2 = isSwagger2,
                    httpMethod = methodKey.uppercase(),
                    rawPath = rawPath,
                    pathLevelParams = pathLevelParams,
                    operationObj = operationObj,
                    globalSecurityHeaders = globalSecurityHeaders
                )
                generatedRequests.add(snippet)
            }
        }

        return buildString {
            val versionSuffix = if (apiVersion.isNotBlank()) " ($apiVersion)" else ""
            appendLine("# $apiTitle$versionSuffix — Generated from OpenAPI/Swagger")
            appendLine("@host = $baseUrl")
            appendLine()

            if (generatedRequests.isEmpty()) {
                appendLine("# No HTTP operations found in specification paths.")
            } else {
                appendLine(generatedRequests.joinToString("\n\n"))
            }
        }.trimEnd() + "\n"
    }

    // =========================================================================
    // Сборка отдельного HTTP-запроса из Operation Object
    // =========================================================================

    private fun buildOperationSnippet(
        root: JsonObject,
        isSwagger2: Boolean,
        httpMethod: String,
        rawPath: String,
        pathLevelParams: List<JsonObject>,
        operationObj: JsonObject,
        globalSecurityHeaders: Map<String, String>
    ): String {
        val summary = operationObj.get("summary")?.takeIf { !it.isJsonNull }?.asString?.trim()
        val operationId = operationObj.get("operationId")?.takeIf { !it.isJsonNull }?.asString?.trim()
        val description = operationObj.get("description")?.takeIf { !it.isJsonNull }?.asString?.trim()
        val tags = operationObj.getAsJsonArray("tags")
            ?.mapNotNull { it.takeIf { el -> el.isJsonPrimitive }?.asString }
            ?.joinToString(", ")

        val titleParts = buildList {
            if (!tags.isNullOrBlank()) add("[$tags]")
            add(summary?.takeIf { it.isNotEmpty() } ?: operationId ?: "$httpMethod $rawPath")
        }

        // Объединяем параметры пути и операции (параметры операции переопределяют параметры пути по name+in)
        val mergedParams = linkedMapOf<String, JsonObject>()
        for (p in pathLevelParams) {
            val key = "${p.get("in")?.asString}:${p.get("name")?.asString}"
            mergedParams[key] = p
        }
        for (p in extractParametersList(root, operationObj)) {
            val key = "${p.get("in")?.asString}:${p.get("name")?.asString}"
            mergedParams[key] = p
        }

        val queryPairs = mutableListOf<String>()
        val headers = linkedMapOf<String, String>()
        headers.putAll(globalSecurityHeaders)

        var swagger2BodyParam: JsonObject? = null
        val swagger2FormParams = mutableListOf<Pair<String, String>>()

        for (paramObj in mergedParams.values) {
            val location = paramObj.get("in")?.asString?.lowercase() ?: continue
            val name = paramObj.get("name")?.asString ?: continue

            when (location) {
                "query" -> {
                    val sampleVal = extractParameterSampleValue(root, paramObj, name)
                    queryPairs.add("${urlEncode(name)}=${encodeQueryValueKeepingVars(sampleVal)}")
                }
                "header" -> {
                    val sampleVal = extractParameterSampleValue(root, paramObj, name)
                    headers[name] = sampleVal
                }
                "body" -> {
                    if (isSwagger2) {
                        swagger2BodyParam = paramObj
                    }
                }
                "formdata" -> {
                    if (isSwagger2) {
                        val sampleVal = extractParameterSampleValue(root, paramObj, name)
                        swagger2FormParams.add(name to sampleVal)
                    }
                }
            }
        }

        // Заменяем {pathParam} на {{pathParam}}
        val normalizedPath = rawPath.replace(Regex("\\{([^}]+)}")) { match ->
            "{{${match.groupValues[1].trim()}}}"
        }
        val querySuffix = if (queryPairs.isNotEmpty()) "?${queryPairs.joinToString("&")}" else ""

        // Разбираем тело запроса (OpenAPI 3.x requestBody или Swagger 2.0 body/formData)
        var bodyContentType: String? = null
        var bodyPayload: String? = null

        if (!isSwagger2 && operationObj.has("requestBody") && operationObj.get("requestBody").isJsonObject) {
            val rawReqBody = operationObj.getAsJsonObject("requestBody")
            val reqBodyObj = resolveRefIfNeeded(root, rawReqBody, mutableSetOf())
            val contentObj = reqBodyObj.getAsJsonObject("content")

            if (contentObj != null && contentObj.size() > 0) {
                val chosenMediaType = selectPreferredMediaType(contentObj.keySet())
                bodyContentType = chosenMediaType
                val mediaTypeObj = contentObj.getAsJsonObject(chosenMediaType)

                val explicitExample = mediaTypeObj?.get("example")
                    ?: extractFirstNamedExample(root, mediaTypeObj?.getAsJsonObject("examples"))

                if (explicitExample != null && !explicitExample.isJsonNull) {
                    bodyPayload = formatBodyElement(explicitExample, chosenMediaType)
                } else {
                    val rawSchema = mediaTypeObj?.getAsJsonObject("schema")
                    if (rawSchema != null) {
                        val generated = buildSampleElement(root, rawSchema, mutableSetOf(), depth = 0)
                        bodyPayload = formatBodyElement(generated, chosenMediaType)
                    }
                }
            }
        } else if (isSwagger2) {
            val consumesList = operationObj.getAsJsonArray("consumes")
                ?.mapNotNull { it.takeIf { el -> el.isJsonPrimitive }?.asString }
                .orEmpty()

            if (swagger2BodyParam != null) {
                bodyContentType = consumesList.firstOrNull() ?: "application/json"
                val rawSchema = swagger2BodyParam.getAsJsonObject("schema")
                if (rawSchema != null) {
                    val generated = buildSampleElement(root, rawSchema, mutableSetOf(), depth = 0)
                    bodyPayload = formatBodyElement(generated, bodyContentType)
                }
            } else if (swagger2FormParams.isNotEmpty()) {
                bodyContentType = consumesList.firstOrNull() ?: "application/x-www-form-urlencoded"
                bodyPayload = swagger2FormParams.joinToString("&") { (k, v) ->
                    "${urlEncode(k)}=${encodeQueryValueKeepingVars(v)}"
                }
            }
        }

        if (bodyContentType != null && !headers.keys.any { it.equals("Content-Type", ignoreCase = true) }) {
            headers["Content-Type"] = bodyContentType
        }
        if (!headers.keys.any { it.equals("Accept", ignoreCase = true) }) {
            headers["Accept"] = "application/json"
        }

        return buildString {
            appendLine("### ${titleParts.joinToString(" ")}")
            if (!description.isNullOrBlank()) {
                description.lines().take(3).forEach { descLine ->
                    if (descLine.isNotBlank()) appendLine("# ${descLine.trim()}")
                }
            }
            appendLine("$httpMethod {{host}}$normalizedPath$querySuffix")
            headers.forEach { (k, v) ->
                appendLine("$k: $v")
            }
            if (!bodyPayload.isNullOrBlank()) {
                appendLine()
                appendLine(bodyPayload)
            }
        }.trimEnd()
    }

    // =========================================================================
    // Разрешение $ref и рекурсивная генерация примеров схем
    // =========================================================================

    private fun resolveRefIfNeeded(
        root: JsonObject,
        obj: JsonObject,
        visitedRefs: MutableSet<String>
    ): JsonObject {
        var current = obj
        while (current.has("\$ref")) {
            val refPath = current.get("\$ref")?.takeIf { it.isJsonPrimitive }?.asString ?: break
            if (!refPath.startsWith("#/") || !visitedRefs.add(refPath)) {
                break
            }
            val resolved = lookupJsonPointer(root, refPath) ?: break
            current = resolved
        }
        return current
    }

    private fun lookupJsonPointer(root: JsonObject, pointer: String): JsonObject? {
        val tokens = pointer.removePrefix("#/").split('/')
        var current: JsonElement = root
        for (rawToken in tokens) {
            val unescaped = rawToken.replace("~1", "/").replace("~0", "~")
            if (!current.isJsonObject) return null
            current = current.asJsonObject.get(unescaped) ?: return null
        }
        return if (current.isJsonObject) current.asJsonObject else null
    }

    private fun buildSampleElement(
        root: JsonObject,
        rawSchema: JsonObject,
        visitedRefs: MutableSet<String>,
        depth: Int
    ): JsonElement {
        if (depth > 6) return JsonObject()

        val localVisited = HashSet(visitedRefs)
        val schema = resolveRefIfNeeded(root, rawSchema, localVisited)

        // 1. Явные example / default / enum
        schema.get("example")?.takeIf { !it.isJsonNull }?.let { return it }
        schema.get("default")?.takeIf { !it.isJsonNull }?.let { return it }

        val enumArr = schema.getAsJsonArray("enum")
        if (enumArr != null && enumArr.size() > 0) {
            return enumArr[0]
        }

        // 2. Композиция схем: allOf / oneOf / anyOf
        val allOfArr = schema.getAsJsonArray("allOf")
        if (allOfArr != null && allOfArr.size() > 0) {
            val mergedObj = JsonObject()
            for (subEl in allOfArr) {
                if (!subEl.isJsonObject) continue
                val part = buildSampleElement(root, subEl.asJsonObject, localVisited, depth + 1)
                if (part.isJsonObject) {
                    for ((k, v) in part.asJsonObject.entrySet()) {
                        mergedObj.add(k, v)
                    }
                }
            }
            if (mergedObj.size() > 0) return mergedObj
        }

        val oneOfOrAnyOf = schema.getAsJsonArray("oneOf") ?: schema.getAsJsonArray("anyOf")
        if (oneOfOrAnyOf != null && oneOfOrAnyOf.size() > 0) {
            val firstBranch = oneOfOrAnyOf[0]
            if (firstBranch.isJsonObject) {
                return buildSampleElement(root, firstBranch.asJsonObject, localVisited, depth + 1)
            }
        }

        // 3. Определение типа (в OpenAPI 3.1 type может быть строкой или массивом ["string", "null"])
        val schemaType = resolvePrimarySchemaType(schema)
        val format = schema.get("format")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase().orEmpty()

        return when (schemaType) {
            "object" -> {
                val obj = JsonObject()
                val props = schema.getAsJsonObject("properties")
                if (props != null) {
                    for ((propName, propSchemaEl) in props.entrySet()) {
                        if (!propSchemaEl.isJsonObject) continue
                        val propObj = propSchemaEl.asJsonObject
                        if (propObj.get("readOnly")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) {
                            continue
                        }
                        obj.add(propName, buildSampleElement(root, propObj, localVisited, depth + 1))
                    }
                } else if (schema.has("additionalProperties") && schema.get("additionalProperties").isJsonObject) {
                    val addPropsSchema = schema.getAsJsonObject("additionalProperties")
                    obj.add("key", buildSampleElement(root, addPropsSchema, localVisited, depth + 1))
                }
                obj
            }

            "array" -> {
                val arr = JsonArray()
                val itemsEl = schema.get("items")
                if (itemsEl != null && itemsEl.isJsonObject) {
                    arr.add(buildSampleElement(root, itemsEl.asJsonObject, localVisited, depth + 1))
                }
                arr
            }

            "integer" -> JsonPrimitive(0)
            "number" -> JsonPrimitive(0.0)
            "boolean" -> JsonPrimitive(true)

            "string" -> generateSampleStringByFormat(format)

            else -> {
                if (schema.has("properties")) {
                    val fallbackObj = schema.deepCopy().apply { addProperty("type", "object") }
                    buildSampleElement(root, fallbackObj, localVisited, depth)
                } else {
                    JsonPrimitive("string")
                }
            }
        }
    }

    private fun resolvePrimarySchemaType(schema: JsonObject): String {
        val typeEl = schema.get("type") ?: return ""
        if (typeEl.isJsonPrimitive) {
            return typeEl.asString.lowercase()
        }
        if (typeEl.isJsonArray) {
            for (item in typeEl.asJsonArray) {
                if (item.isJsonPrimitive && item.asString != "null") {
                    return item.asString.lowercase()
                }
            }
        }
        return ""
    }

    private fun generateSampleStringByFormat(format: String): JsonPrimitive = when (format) {
        "uuid" -> JsonPrimitive("{{\$uuid}}")
        "date-time" -> JsonPrimitive("{{\$isoTimestamp}}")
        "date" -> JsonPrimitive("2026-12-15")
        "time" -> JsonPrimitive("12:00:00Z")
        "email" -> JsonPrimitive("user@example.com")
        "uri", "url" -> JsonPrimitive("https://example.com")
        "ipv4" -> JsonPrimitive("127.0.0.1")
        "ipv6" -> JsonPrimitive("::1")
        "password" -> JsonPrimitive("********")
        "byte" -> JsonPrimitive("SGVsbG8=")
        else -> JsonPrimitive("string")
    }

    // =========================================================================
    // Вспомогательные методы извлечения параметров, URL, безопасности и YAML
    // =========================================================================

    private fun extractParametersList(root: JsonObject, container: JsonObject): List<JsonObject> {
        val arr = container.getAsJsonArray("parameters") ?: return emptyList()
        return arr.mapNotNull { el ->
            if (el.isJsonObject) resolveRefIfNeeded(root, el.asJsonObject, mutableSetOf()) else null
        }
    }

    private fun extractParameterSampleValue(root: JsonObject, paramObj: JsonObject, paramName: String): String {
        paramObj.get("example")?.takeIf { it.isJsonPrimitive }?.asString?.let { return it }
        paramObj.get("default")?.takeIf { it.isJsonPrimitive }?.asString?.let { return it }

        val rawSchema = paramObj.getAsJsonObject("schema")
        if (rawSchema != null) {
            val schema = resolveRefIfNeeded(root, rawSchema, mutableSetOf())
            schema.get("example")?.takeIf { it.isJsonPrimitive }?.asString?.let { return it }
            schema.get("default")?.takeIf { it.isJsonPrimitive }?.asString?.let { return it }
            val enumArr = schema.getAsJsonArray("enum")
            if (enumArr != null && enumArr.size() > 0 && enumArr[0].isJsonPrimitive) {
                return enumArr[0].asString
            }
        }
        return "{{$paramName}}"
    }

    private fun extractFirstNamedExample(root: JsonObject, examplesObj: JsonObject?): JsonElement? {
        if (examplesObj == null || examplesObj.size() == 0) return null
        val firstEntry = examplesObj.entrySet().firstOrNull()?.value ?: return null
        if (!firstEntry.isJsonObject) return firstEntry
        val resolved = resolveRefIfNeeded(root, firstEntry.asJsonObject, mutableSetOf())
        return resolved.get("value")
    }

    private fun selectPreferredMediaType(mediaTypes: Set<String>): String {
        return mediaTypes.firstOrNull { it.equals("application/json", ignoreCase = true) }
            ?: mediaTypes.firstOrNull { it.contains("json", ignoreCase = true) }
            ?: mediaTypes.firstOrNull { it.contains("x-www-form-urlencoded", ignoreCase = true) }
            ?: mediaTypes.first()
    }

    private fun formatBodyElement(element: JsonElement, mediaType: String): String {
        if (element is JsonNull) return ""
        if (mediaType.contains("x-www-form-urlencoded", ignoreCase = true) && element.isJsonObject) {
            return element.asJsonObject.entrySet().joinToString("&") { (k, v) ->
                val strVal = if (v.isJsonPrimitive) v.asString else v.toString()
                "${urlEncode(k)}=${encodeQueryValueKeepingVars(strVal)}"
            }
        }
        if (element.isJsonPrimitive && element.asJsonPrimitive.isString && !mediaType.contains("json", ignoreCase = true)) {
            return element.asString
        }
        return prettyGson.toJson(element)
    }

    private fun resolveBaseUrl(root: JsonObject, isSwagger2: Boolean): String {
        if (!isSwagger2) {
            val servers = root.getAsJsonArray("servers")
            val firstServer = servers?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            if (firstServer != null) {
                var url = firstServer.get("url")?.takeIf { it.isJsonPrimitive }?.asString ?: "http://localhost:8080"
                val varsObj = firstServer.getAsJsonObject("variables")
                if (varsObj != null) {
                    for ((varName, varDefEl) in varsObj.entrySet()) {
                        if (!varDefEl.isJsonObject) continue
                        val defaultVal = varDefEl.asJsonObject.get("default")?.takeIf { it.isJsonPrimitive }?.asString
                        if (defaultVal != null) {
                            url = url.replace("{$varName}", defaultVal)
                        }
                    }
                }
                return url.trimEnd('/')
            }
            return "http://localhost:8080"
        }

        // Swagger 2.0
        val schemes = root.getAsJsonArray("schemes")
        val scheme = schemes?.firstOrNull()?.takeIf { it.isJsonPrimitive }?.asString ?: "https"
        val host = root.get("host")?.takeIf { it.isJsonPrimitive }?.asString ?: "localhost:8080"
        val basePath = root.get("basePath")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        return "$scheme://$host${basePath.trimEnd('/')}"
    }

    private fun extractGlobalSecurityHeaders(root: JsonObject, isSwagger2: Boolean): Map<String, String> {
        val securityArr = root.getAsJsonArray("security") ?: return emptyMap()
        if (securityArr.size() == 0) return emptyMap()

        val firstRequirement = securityArr[0]?.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyMap()
        val schemeName = firstRequirement.keySet().firstOrNull() ?: return emptyMap()

        val schemesContainer = if (isSwagger2) {
            root.getAsJsonObject("securityDefinitions")
        } else {
            root.getAsJsonObject("components")?.getAsJsonObject("securitySchemes")
        } ?: return emptyMap()

        val rawScheme = schemesContainer.getAsJsonObject(schemeName) ?: return emptyMap()
        val schemeObj = resolveRefIfNeeded(root, rawScheme, mutableSetOf())
        val type = schemeObj.get("type")?.asString?.lowercase().orEmpty()

        return when (type) {
            "http" -> {
                val scheme = schemeObj.get("scheme")?.asString?.lowercase()
                if (scheme == "basic") {
                    mapOf("Authorization" to "Basic {{basic_auth}}")
                } else {
                    mapOf("Authorization" to "Bearer {{auth_token}}")
                }
            }
            "oauth2", "openidconnect" -> mapOf("Authorization" to "Bearer {{auth_token}}")
            "apikey" -> {
                val location = schemeObj.get("in")?.asString?.lowercase()
                val headerName = schemeObj.get("name")?.asString ?: "X-API-Key"
                if (location == "header") mapOf(headerName to "{{api_key}}") else emptyMap()
            }
            else -> emptyMap()
        }
    }

    internal fun parseSpecToJsonObject(rawContent: String): JsonObject? {
        val trimmed = rawContent.trimStart()
        if (trimmed.isEmpty()) return null

        if (trimmed.startsWith("{")) {
            return try {
                val parsed = JsonParser.parseString(trimmed)
                if (parsed.isJsonObject) parsed.asJsonObject else null
            } catch (_: Exception) {
                null
            }
        }

        return try {
            val loaderOptions = LoaderOptions().apply {
                maxAliasesForCollections = 50
                isAllowDuplicateKeys = false
            }
            val yaml = Yaml(SafeConstructor(loaderOptions))
            val loaded: Any? = yaml.load(trimmed)
            if (loaded !is Map<*, *>) return null

            val normalized = normalizeYamlKeys(loaded)
            val tree = prettyGson.toJsonTree(normalized)
            if (tree.isJsonObject) tree.asJsonObject else null
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizeYamlKeys(value: Any?): Any? = when (value) {
        is Map<*, *> -> value.entries
            .filter { it.key != null }
            .associate { it.key.toString() to normalizeYamlKeys(it.value) }
        is List<*> -> value.map { normalizeYamlKeys(it) }
        is Date -> value.toInstant().toString()
        else -> value
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8)

    private fun encodeQueryValueKeepingVars(value: String): String {
        if (value.startsWith("{{") && value.endsWith("}}")) return value
        return urlEncode(value)
    }
}
