package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID

object PostmanCollectionConverter {

    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    private const val POSTMAN_V21_SCHEMA =
        "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"

    private data class InheritedAuth(
        val type: String, // "bearer" | "basic" | "apikey" | "noauth"
        val token: String? = null,
        val username: String? = null,
        val password: String? = null,
        val apiKeyName: String? = null,
        val apiKeyValue: String? = null,
        val apiKeyIn: String = "header"
    )

    /**
     * Проверяет, является ли JSON-документ коллекцией Postman v2.0 / v2.1.
     */
    fun isPostmanCollectionJson(rawJson: String): Boolean {
        return try {
            val trimmed = rawJson.trimStart()
            if (!trimmed.startsWith("{")) return false
            val root = JsonParser.parseString(trimmed).asJsonObject
            if (!root.has("info") || !root.get("info").isJsonObject) return false
            if (!root.has("item") || !root.get("item").isJsonArray) return false
            val info = root.getAsJsonObject("info")
            val schema = info.get("schema")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            schema.contains("getpostman.com/json/collection") || info.has("_postman_id") || info.has("name")
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Импортирует Postman Collection v2.1 JSON в форматированный текст .http файла,
     * сохраняя переменные коллекции, иерархию папок, аутентификацию и скрипты тестов.
     */
    fun importCollectionToHttp(rawCollectionJson: String): String {
        val root = JsonParser.parseString(rawCollectionJson).asJsonObject
        val infoObj = root.getAsJsonObject("info")
            ?: throw IllegalArgumentException("Invalid Postman Collection: missing 'info' object")
        val itemsArray = root.getAsJsonArray("item")
            ?: throw IllegalArgumentException("Invalid Postman Collection: missing 'item' array")

        val collectionName = infoObj.get("name")?.takeIf { it.isJsonPrimitive }?.asString
            ?.trim()?.takeIf { it.isNotEmpty() } ?: "Imported Postman Collection"
        val collectionDesc = infoObj.get("description")?.takeIf { it.isJsonPrimitive }?.asString?.trim()

        val sb = StringBuilder()
        sb.appendLine("# $collectionName")
        if (!collectionDesc.isNullOrEmpty()) {
            collectionDesc.lines().forEach { sb.appendLine("# $it") }
        }

        // 1. Переменные уровня коллекции -> @var = value
        val variablesArr = root.getAsJsonArray("variable")
        if (variablesArr != null && variablesArr.size() > 0) {
            sb.appendLine()
            for (vEl in variablesArr) {
                if (!vEl.isJsonObject) continue
                val vObj = vEl.asJsonObject
                val disabled = vObj.get("disabled")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
                if (disabled) continue
                val key = vObj.get("key")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
                if (key.isNullOrEmpty()) continue
                val value = vObj.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                sb.appendLine("@$key = $value")
            }
        }

        val collectionAuth = parseAuthObject(root.get("auth"))
        val renderedRequests = mutableListOf<String>()

        fun traverseItems(items: JsonArray, folderPath: List<String>, parentAuth: InheritedAuth?) {
            for (el in items) {
                if (!el.isJsonObject) continue
                val itemObj = el.asJsonObject
                val itemName = itemObj.get("name")?.takeIf { it.isJsonPrimitive }?.asString
                    ?.trim()?.takeIf { it.isNotEmpty() } ?: "Unnamed Item"
                val itemAuth = parseAuthObject(itemObj.get("auth")) ?: parentAuth

                if (itemObj.has("item") && itemObj.get("item").isJsonArray) {
                    // Это папка — спускаемся рекурсивно
                    traverseItems(itemObj.getAsJsonArray("item"), folderPath + itemName, itemAuth)
                } else if (itemObj.has("request") && itemObj.get("request").isJsonObject) {
                    val reqBlock = renderPostmanItemToHttpBlock(
                        itemObj = itemObj,
                        folderPath = folderPath,
                        inheritedAuth = itemAuth
                    )
                    renderedRequests.add(reqBlock)
                }
            }
        }

        traverseItems(itemsArray, emptyList(), collectionAuth)

        if (renderedRequests.isNotEmpty()) {
            sb.appendLine()
            sb.append(renderedRequests.joinToString("\n\n"))
        }

        return sb.toString().trimEnd() + "\n"
    }

    /**
     * Экспортирует содержимое .http файла в валидный Postman Collection v2.1 JSON,
     * группируя запросы по папкам (через разделитель ' / ' в заголовке ###) и сохраняя скрипты.
     */
    fun exportHttpToCollection(
        rawHttpText: String,
        collectionName: String = "HTTP Client CE Collection",
        description: String = "Exported from HTTP Client CE"
    ): String {
        val fileVars = HttpToMarkdownDocGenerator.extractFileLevelVariables(rawHttpText)
        val startLines = HttpParser.findAllRequestStartLines(rawHttpText)
        val requests = startLines.mapNotNull { line ->
            // Парсим без подстановки значений, чтобы сохранить {{var}} в URL, заголовках и теле
            HttpParser.parseAtLine(rawHttpText, line, emptyMap())
        }

        return exportParsedRequestsToCollection(
            requests = requests,
            collectionVariables = fileVars,
            collectionName = collectionName,
            description = description
        )
    }

    fun exportParsedRequestsToCollection(
        requests: List<ParsedHttpRequest>,
        collectionVariables: Map<String, String> = emptyMap(),
        collectionName: String = "HTTP Client CE Collection",
        description: String = "Exported from HTTP Client CE"
    ): String {
        val rootItems = JsonArray()
        val folderCache = linkedMapOf<String, JsonArray>()

        for ((index, req) in requests.withIndex()) {
            val rawName = req.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${req.method.uppercase()} ${req.url.substringBefore('?')}"

            val segments = rawName.split(" / ").map { it.trim() }.filter { it.isNotEmpty() }
            val (folderSegments, leafName) = if (segments.size > 1) {
                segments.dropLast(1) to segments.last()
            } else {
                emptyList<String>() to rawName
            }

            val targetArray = ensureFolderArray(rootItems, folderCache, folderSegments)
            targetArray.add(buildPostmanRequestItem(req, leafName, index))
        }

        val variablesArray = JsonArray()
        for ((k, v) in collectionVariables) {
            variablesArray.add(JsonObject().apply {
                addProperty("key", k)
                addProperty("value", v)
                addProperty("type", "string")
            })
        }

        val root = JsonObject().apply {
            add("info", JsonObject().apply {
                addProperty("_postman_id", UUID.randomUUID().toString())
                addProperty("name", collectionName)
                addProperty("description", description)
                addProperty("schema", POSTMAN_V21_SCHEMA)
            })
            add("item", rootItems)
            if (variablesArray.size() > 0) {
                add("variable", variablesArray)
            }
        }

        return prettyGson.toJson(root) + "\n"
    }

    // ==================== Внутренние методы импорта ====================

    private fun renderPostmanItemToHttpBlock(
        itemObj: JsonObject,
        folderPath: List<String>,
        inheritedAuth: InheritedAuth?
    ): String {
        val itemName = itemObj.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        val fullTitle = (folderPath + itemName).filter { it.isNotEmpty() }.joinToString(" / ")

        val reqObj = itemObj.getAsJsonObject("request")
        val effectiveAuth = parseAuthObject(reqObj.get("auth")) ?: inheritedAuth

        var method = reqObj.get("method")?.takeIf { it.isJsonPrimitive }?.asString?.uppercase() ?: "GET"
        var url = extractPostmanUrl(reqObj.get("url"))

        val headers = linkedMapOf<String, String>()
        reqObj.get("header")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { hEl ->
            if (!hEl.isJsonObject) return@forEach
            val hObj = hEl.asJsonObject
            val disabled = hObj.get("disabled")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
            if (disabled) return@forEach
            val k = hObj.get("key")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
            val v = hObj.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
            if (!k.isNullOrEmpty()) {
                headers[k] = v
            }
        }

        // Применяем auth, если Authorization ещё не задан явно в заголовках
        if (effectiveAuth != null && effectiveAuth.type != "noauth") {
            when (effectiveAuth.type) {
                "bearer" -> {
                    if (headers.keys.none { it.equals("Authorization", ignoreCase = true) } && !effectiveAuth.token.isNullOrEmpty()) {
                        headers["Authorization"] = "Bearer ${effectiveAuth.token}"
                    }
                }
                "basic" -> {
                    if (headers.keys.none { it.equals("Authorization", ignoreCase = true) }) {
                        val u = effectiveAuth.username.orEmpty()
                        val p = effectiveAuth.password.orEmpty()
                        if (u.startsWith("{{") || p.startsWith("{{")) {
                            headers["Authorization"] = "Basic $u:$p"
                        } else {
                            val encoded = Base64.getEncoder().encodeToString("$u:$p".toByteArray(StandardCharsets.UTF_8))
                            headers["Authorization"] = "Basic $encoded"
                        }
                    }
                }
                "apikey" -> {
                    val keyName = effectiveAuth.apiKeyName
                    val keyVal = effectiveAuth.apiKeyValue
                    if (!keyName.isNullOrEmpty() && !keyVal.isNullOrEmpty()) {
                        if (effectiveAuth.apiKeyIn.equals("query", ignoreCase = true)) {
                            val sep = if (url.contains('?')) "&" else "?"
                            url = "$url$sep$keyName=$keyVal"
                        } else if (headers.keys.none { it.equals(keyName, ignoreCase = true) }) {
                            headers[keyName] = keyVal
                        }
                    }
                }
            }
        }

        // Разбор тела запроса (raw / graphql / urlencoded / formdata)
        var bodyText: String? = null
        val bodyObj = reqObj.get("body")?.takeIf { it.isJsonObject }?.asJsonObject
        if (bodyObj != null) {
            val mode = bodyObj.get("mode")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase()
            when (mode) {
                "raw" -> {
                    val raw = bodyObj.get("raw")?.takeIf { it.isJsonPrimitive }?.asString
                    if (!raw.isNullOrBlank()) {
                        val lang = bodyObj.getAsJsonObject("options")
                            ?.getAsJsonObject("raw")
                            ?.get("language")?.asString?.lowercase()
                        if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                            headers["Content-Type"] = when (lang) {
                                "json" -> "application/json"
                                "xml" -> "application/xml"
                                "html" -> "text/html"
                                else -> if (raw.trimStart().startsWith("{") || raw.trimStart().startsWith("[")) {
                                    "application/json"
                                } else {
                                    "text/plain"
                                }
                            }
                        }
                        bodyText = HttpCodeFormatter.prettyPrintJsonWithPlaceholders(raw) ?: raw
                    }
                }
                "graphql" -> {
                    val gqlObj = bodyObj.getAsJsonObject("graphql")
                    val queryStr = gqlObj?.get("query")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                    val varsStr = gqlObj?.get("variables")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                    method = "GRAPHQL"
                    bodyText = buildString {
                        append(queryStr)
                        if (varsStr.isNotEmpty() && varsStr != "{}") {
                            appendLine()
                            appendLine()
                            append(varsStr)
                        }
                    }
                }
                "urlencoded" -> {
                    if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                        headers["Content-Type"] = "application/x-www-form-urlencoded"
                    }
                    val pairs = mutableListOf<String>()
                    bodyObj.getAsJsonArray("urlencoded")?.forEach { pEl ->
                        if (!pEl.isJsonObject) return@forEach
                        val pObj = pEl.asJsonObject
                        if (pObj.get("disabled")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) return@forEach
                        val k = pObj.get("key")?.takeIf { it.isJsonPrimitive }?.asString ?: return@forEach
                        val v = pObj.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                        val encK = if (k.startsWith("{{")) k else URLEncoder.encode(k, StandardCharsets.UTF_8)
                        val encV = if (v.startsWith("{{")) v else URLEncoder.encode(v, StandardCharsets.UTF_8)
                        pairs.add("$encK=$encV")
                    }
                    bodyText = pairs.joinToString("&")
                }
                "formdata" -> {
                    val boundary = "----HttpClientCeBoundary"
                    if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                        headers["Content-Type"] = "multipart/form-data; boundary=$boundary"
                    }
                    bodyText = buildString {
                        bodyObj.getAsJsonArray("formdata")?.forEach { fEl ->
                            if (!fEl.isJsonObject) return@forEach
                            val fObj = fEl.asJsonObject
                            if (fObj.get("disabled")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) return@forEach
                            val k = fObj.get("key")?.takeIf { it.isJsonPrimitive }?.asString ?: return@forEach
                            val fType = fObj.get("type")?.takeIf { it.isJsonPrimitive }?.asString ?: "text"
                            appendLine("--$boundary")
                            if (fType == "file") {
                                val src = fObj.get("src")?.takeIf { it.isJsonPrimitive }?.asString ?: "file.bin"
                                val fName = src.substringAfterLast('/').substringAfterLast('\\')
                                appendLine("Content-Disposition: form-data; name=\"$k\"; filename=\"$fName\"")
                                appendLine("Content-Type: application/octet-stream")
                                appendLine()
                                appendLine("< $src")
                            } else {
                                val v = fObj.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                                appendLine("Content-Disposition: form-data; name=\"$k\"")
                                appendLine()
                                appendLine(v)
                            }
                        }
                        append("--$boundary--")
                    }
                }
            }
        }

        // Разбор скриптов (prerequest и test)
        val (preScript, postScript) = extractAndTranslateEvents(itemObj.get("event"))

        return buildString {
            appendLine("### ${fullTitle.ifEmpty { "$method $url" }}")
            if (!preScript.isNullOrBlank()) {
                appendLine("< {%")
                preScript.lines().forEach { appendLine("    $it") }
                appendLine("%}")
            }
            appendLine("$method $url")
            for ((k, v) in headers) {
                appendLine("$k: $v")
            }
            if (!bodyText.isNullOrBlank()) {
                appendLine()
                appendLine(bodyText)
            }
            if (!postScript.isNullOrBlank()) {
                appendLine()
                appendLine("> {%")
                postScript.lines().forEach { appendLine("    $it") }
                appendLine("%}")
            }
        }.trimEnd()
    }

    private fun extractPostmanUrl(urlEl: JsonElement?): String {
        if (urlEl == null || urlEl.isJsonNull) return ""
        if (urlEl.isJsonPrimitive) return urlEl.asString.trim()
        if (!urlEl.isJsonObject) return ""

        val urlObj = urlEl.asJsonObject
        val raw = urlObj.get("raw")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
        if (!raw.isNullOrEmpty()) return raw

        val protocol = urlObj.get("protocol")?.takeIf { it.isJsonPrimitive }?.asString ?: "https"
        val hostParts = urlObj.getAsJsonArray("host")?.mapNotNull {
            it.takeIf { p -> p.isJsonPrimitive }?.asString
        } ?: emptyList()
        val host = hostParts.joinToString(".")
        val port = urlObj.get("port")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotEmpty() }
        val pathParts = urlObj.getAsJsonArray("path")?.mapNotNull {
            it.takeIf { p -> p.isJsonPrimitive }?.asString
        } ?: emptyList()

        val queryPairs = mutableListOf<String>()
        urlObj.getAsJsonArray("query")?.forEach { qEl ->
            if (!qEl.isJsonObject) return@forEach
            val qObj = qEl.asJsonObject
            if (qObj.get("disabled")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) return@forEach
            val k = qObj.get("key")?.takeIf { it.isJsonPrimitive }?.asString ?: return@forEach
            val v = qObj.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
            queryPairs.add("$k=$v")
        }

        return buildString {
            if (host.startsWith("{{")) {
                append(host)
            } else {
                append("$protocol://$host")
            }
            if (port != null) append(":$port")
            if (pathParts.isNotEmpty()) {
                append("/${pathParts.joinToString("/")}")
            }
            if (queryPairs.isNotEmpty()) {
                append("?${queryPairs.joinToString("&")}")
            }
        }
    }

    private fun parseAuthObject(authEl: JsonElement?): InheritedAuth? {
        if (authEl == null || !authEl.isJsonObject) return null
        val authObj = authEl.asJsonObject
        val type = authObj.get("type")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase() ?: return null
        if (type == "noauth") return InheritedAuth(type = "noauth")

        fun readParamMap(arr: JsonArray?): Map<String, String> {
            val map = mutableMapOf<String, String>()
            arr?.forEach { el ->
                if (!el.isJsonObject) return@forEach
                val obj = el.asJsonObject
                val k = obj.get("key")?.takeIf { it.isJsonPrimitive }?.asString ?: return@forEach
                val v = obj.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                map[k] = v
            }
            return map
        }

        return when (type) {
            "bearer" -> {
                val params = readParamMap(authObj.getAsJsonArray("bearer"))
                InheritedAuth(type = "bearer", token = params["token"])
            }
            "basic" -> {
                val params = readParamMap(authObj.getAsJsonArray("basic"))
                InheritedAuth(type = "basic", username = params["username"], password = params["password"])
            }
            "apikey" -> {
                val params = readParamMap(authObj.getAsJsonArray("apikey"))
                InheritedAuth(
                    type = "apikey",
                    apiKeyName = params["key"],
                    apiKeyValue = params["value"],
                    apiKeyIn = params["in"] ?: "header"
                )
            }
            else -> null
        }
    }

    private fun extractAndTranslateEvents(eventEl: JsonElement?): Pair<String?, String?> {
        if (eventEl == null || !eventEl.isJsonArray) return null to null
        val preLines = mutableListOf<String>()
        val testLines = mutableListOf<String>()

        for (evEl in eventEl.asJsonArray) {
            if (!evEl.isJsonObject) continue
            val evObj = evEl.asJsonObject
            if (evObj.get("disabled")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) continue
            val listen = evObj.get("listen")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase() ?: continue
            val execArr = evObj.getAsJsonObject("script")?.getAsJsonArray("exec") ?: continue

            val rawScript = execArr.mapNotNull { it.takeIf { p -> p.isJsonPrimitive }?.asString }
                .joinToString("\n")
                .trim()
            if (rawScript.isEmpty()) continue

            val translated = translatePostmanJsToHttpClientJs(rawScript)
            when (listen) {
                "prerequest" -> preLines.add(translated)
                "test" -> testLines.add(translated)
            }
        }

        return (preLines.joinToString("\n").takeIf { it.isNotBlank() }) to
            (testLines.joinToString("\n").takeIf { it.isNotBlank() })
    }

    internal fun translatePostmanJsToHttpClientJs(postmanJs: String): String {
        var js = postmanJs
        // Переменные окружения/глобальные/коллекции -> client.global
        js = js.replace(
            Regex("""pm\.(?:environment|globals|collectionVariables)\.set\("""),
            "client.global.set("
        )
        js = js.replace(
            Regex("""pm\.(?:environment|globals|collectionVariables)\.get\("""),
            "client.global.get("
        )
        js = js.replace(
            Regex("""pm\.variables\.set\("""),
            "request.variables.set("
        )
        // Тесты и проверки статуса
        js = js.replace("pm.test(", "client.test(")
        js = js.replace(
            Regex("""pm\.response\.to\.have\.status\((\d+)\)"""),
            "client.assert(response.status === $1)"
        )
        js = js.replace("pm.response.code", "response.status")
        js = js.replace("pm.response.json()", "response.body")
        js = js.replace(
            Regex("""pm\.expect\(([^)]+)\)\.to\.eql\(([^)]+)\)"""),
            "client.assert($1 === $2)"
        )
        js = js.replace(
            Regex("""pm\.expect\(([^)]+)\)\.to\.equal\(([^)]+)\)"""),
            "client.assert($1 === $2)"
        )
        return js.trim()
    }

    // ==================== Внутренние методы экспорта ====================

    private fun ensureFolderArray(
        rootItems: JsonArray,
        folderCache: MutableMap<String, JsonArray>,
        folderSegments: List<String>
    ): JsonArray {
        if (folderSegments.isEmpty()) return rootItems

        var currentArray = rootItems
        val pathAccumulator = mutableListOf<String>()
        for (segment in folderSegments) {
            pathAccumulator.add(segment)
            val cacheKey = pathAccumulator.joinToString(" / ")
            val existing = folderCache[cacheKey]
            if (existing != null) {
                currentArray = existing
            } else {
                val childItems = JsonArray()
                val folderObj = JsonObject().apply {
                    addProperty("name", segment)
                    add("item", childItems)
                }
                currentArray.add(folderObj)
                folderCache[cacheKey] = childItems
                currentArray = childItems
            }
        }
        return currentArray
    }

    private fun buildPostmanRequestItem(
        req: ParsedHttpRequest,
        leafName: String,
        index: Int
    ): JsonObject {
        val methodUpper = req.method.uppercase()
        val isGraphQl = methodUpper == "GRAPHQL" ||
            req.headers.any { it.key.equals("Content-Type", ignoreCase = true) && it.value.contains("graphql", ignoreCase = true) }

        val effectiveMethod = if (isGraphQl) "POST" else methodUpper

        // Заголовки и извлечение Bearer / Basic auth
        val headersArray = JsonArray()
        var authObj: JsonObject? = null
        for ((k, v) in req.headers) {
            if (k.equals("Authorization", ignoreCase = true)) {
                if (v.startsWith("Bearer ", ignoreCase = true)) {
                    val token = v.substring(7).trim()
                    authObj = JsonObject().apply {
                        addProperty("type", "bearer")
                        add("bearer", JsonArray().apply {
                            add(JsonObject().apply {
                                addProperty("key", "token")
                                addProperty("value", token)
                                addProperty("type", "string")
                            })
                        })
                    }
                    continue
                }
            }
            headersArray.add(JsonObject().apply {
                addProperty("key", k)
                addProperty("value", v)
                addProperty("type", "text")
            })
        }

        val requestObj = JsonObject().apply {
            addProperty("method", effectiveMethod)
            add("header", headersArray)
            if (authObj != null) {
                add("auth", authObj)
            }
            add("url", buildPostmanUrlObject(req.url))
            if (!req.body.isNullOrBlank()) {
                add("body", buildPostmanBodyObject(req, isGraphQl))
            }
        }

        val eventsArray = JsonArray()
        if (!req.preScript.isNullOrBlank()) {
            eventsArray.add(buildPostmanEventObject("prerequest", translateHttpClientJsToPostmanJs(req.preScript)))
        }
        if (!req.postScript.isNullOrBlank()) {
            eventsArray.add(buildPostmanEventObject("test", translateHttpClientJsToPostmanJs(req.postScript)))
        }

        return JsonObject().apply {
            addProperty("id", "item_${index + 1}_${UUID.randomUUID().toString().take(8)}")
            addProperty("name", leafName)
            if (eventsArray.size() > 0) {
                add("event", eventsArray)
            }
            add("request", requestObj)
            add("response", JsonArray())
        }
    }

    private fun buildPostmanUrlObject(rawUrl: String): JsonObject {
        val trimmed = rawUrl.trim()
        val basePart = trimmed.substringBefore('?')
        val queryPart = trimmed.substringAfter('?', "")

        val urlObj = JsonObject().apply {
            addProperty("raw", trimmed)
        }

        // Разбираем host и path с поддержкой {{host}}
        val withoutScheme = if (basePart.contains("://")) {
            val scheme = basePart.substringBefore("://")
            urlObj.addProperty("protocol", scheme)
            basePart.substringAfter("://")
        } else {
            basePart
        }

        val authority = withoutScheme.substringBefore('/')
        val pathStr = withoutScheme.substringAfter('/', "")

        if (authority.isNotEmpty()) {
            val hostOnly = authority.substringBefore(':')
            val port = authority.substringAfter(':', "")
            val hostArray = JsonArray()
            if (hostOnly.startsWith("{{")) {
                hostArray.add(hostOnly)
            } else {
                hostOnly.split('.').forEach { hostArray.add(it) }
            }
            urlObj.add("host", hostArray)
            if (port.isNotEmpty()) {
                urlObj.addProperty("port", port)
            }
        }

        if (pathStr.isNotEmpty()) {
            val pathArray = JsonArray()
            pathStr.split('/').filter { it.isNotEmpty() }.forEach { pathArray.add(it) }
            urlObj.add("path", pathArray)
        }

        if (queryPart.isNotEmpty()) {
            val queryArray = JsonArray()
            for (pair in queryPart.split('&')) {
                if (pair.isBlank()) continue
                val eqIdx = pair.indexOf('=')
                val k = if (eqIdx == -1) pair else pair.substring(0, eqIdx)
                val v = if (eqIdx == -1) "" else pair.substring(eqIdx + 1)
                queryArray.add(JsonObject().apply {
                    addProperty("key", runCatching { URLDecoder.decode(k, StandardCharsets.UTF_8) }.getOrDefault(k))
                    addProperty("value", runCatching { URLDecoder.decode(v, StandardCharsets.UTF_8) }.getOrDefault(v))
                })
            }
            urlObj.add("query", queryArray)
        }

        return urlObj
    }

    private fun buildPostmanBodyObject(req: ParsedHttpRequest, isGraphQl: Boolean): JsonObject {
        val bodyStr = req.body!!.trim()
        if (isGraphQl) {
            return JsonObject().apply {
                addProperty("mode", "graphql")
                add("graphql", JsonObject().apply {
                    addProperty("query", bodyStr)
                    addProperty("variables", "{}")
                })
            }
        }

        val contentType = req.headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value?.lowercase().orEmpty()

        if (contentType.contains("x-www-form-urlencoded")) {
            val arr = JsonArray()
            for (pair in bodyStr.split('&')) {
                if (pair.isBlank()) continue
                val eqIdx = pair.indexOf('=')
                val k = if (eqIdx == -1) pair else pair.substring(0, eqIdx)
                val v = if (eqIdx == -1) "" else pair.substring(eqIdx + 1)
                arr.add(JsonObject().apply {
                    addProperty("key", runCatching { URLDecoder.decode(k, StandardCharsets.UTF_8) }.getOrDefault(k))
                    addProperty("value", runCatching { URLDecoder.decode(v, StandardCharsets.UTF_8) }.getOrDefault(v))
                    addProperty("type", "text")
                })
            }
            return JsonObject().apply {
                addProperty("mode", "urlencoded")
                add("urlencoded", arr)
            }
        }

        val rawLang = when {
            contentType.contains("json") || bodyStr.startsWith("{") || bodyStr.startsWith("[") -> "json"
            contentType.contains("xml") || bodyStr.startsWith("<") -> "xml"
            else -> "text"
        }

        return JsonObject().apply {
            addProperty("mode", "raw")
            addProperty("raw", bodyStr)
            add("options", JsonObject().apply {
                add("raw", JsonObject().apply {
                    addProperty("language", rawLang)
                })
            })
        }
    }

    private fun buildPostmanEventObject(listen: String, scriptText: String): JsonObject {
        val execArray = JsonArray()
        scriptText.trim().lines().forEach { execArray.add(it) }
        return JsonObject().apply {
            addProperty("listen", listen)
            add("script", JsonObject().apply {
                addProperty("type", "text/javascript")
                add("exec", execArray)
            })
        }
    }

    internal fun translateHttpClientJsToPostmanJs(httpClientJs: String): String {
        var js = httpClientJs
        js = js.replace("client.global.set(", "pm.collectionVariables.set(")
        js = js.replace("client.global.get(", "pm.collectionVariables.get(")
        js = js.replace("request.variables.set(", "pm.variables.set(")
        js = js.replace("client.test(", "pm.test(")
        js = js.replace(
            Regex("""client\.assert\(response\.status\s*===\s*(\d+)(?:,\s*["'][^"']*["'])?\);?"""),
            "pm.response.to.have.status($1);"
        )
        return js.trim()
    }
}
