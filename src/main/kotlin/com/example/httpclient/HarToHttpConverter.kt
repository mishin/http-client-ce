package com.example.httpclient

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class HarImportFilterOptions(
    val excludeStaticAssets: Boolean = true,
    val excludeOptionsPreflight: Boolean = true,
    val stripBrowserSecHeaders: Boolean = true,
    val extractPrimaryHostVariable: Boolean = true,
    val generateStatusAssertions: Boolean = true,
    val allowedHostSubstring: String? = null
)

data class HarImportResult(
    val httpText: String,
    val totalEntriesCount: Int,
    val importedRequestsCount: Int,
    val skippedEntriesCount: Int,
    val extractedHost: String?
)

object HarToHttpConverter {

    private val STATIC_RESOURCE_TYPES = setOf(
        "stylesheet", "script", "image", "font", "media", "manifest", "texttrack", "cspviolationreport"
    )

    private val STATIC_URL_EXTENSIONS = setOf(
        "css", "js", "mjs", "cjs", "map",
        "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp", "tiff",
        "woff", "woff2", "ttf", "otf", "eot",
        "mp3", "mp4", "webm", "ogg", "wav", "avi", "mov",
        "pdf", "zip", "gz", "wasm"
    )

    private val STATIC_MIME_PREFIXES = listOf(
        "text/css",
        "text/javascript",
        "application/javascript",
        "application/x-javascript",
        "application/ecmascript",
        "image/",
        "font/",
        "application/font-",
        "application/vnd.ms-fontobject",
        "audio/",
        "video/"
    )

    private val TRANSPORT_NOISE_HEADERS = setOf(
        "host",
        "content-length",
        "connection",
        "keep-alive",
        "proxy-connection",
        "transfer-encoding",
        "upgrade",
        "accept-encoding",
        "te"
    )

    /**
     * Проверяет, является ли JSON-документ файлом HTTP Archive (HAR v1.1 / v1.2).
     */
    fun isHarArchiveJson(rawJson: String): Boolean {
        return try {
            val trimmed = rawJson.trimStart()
            if (!trimmed.startsWith("{")) return false
            val root = JsonParser.parseString(trimmed).asJsonObject
            val logObj = root.getAsJsonObject("log") ?: return false
            logObj.has("entries") && logObj.get("entries").isJsonArray
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Конвертирует HAR v1.2 JSON в .http формат с фильтрацией статических ресурсов и служебных заголовков.
     */
    fun convertHarToHttp(
        rawHarJson: String,
        options: HarImportFilterOptions = HarImportFilterOptions()
    ): HarImportResult {
        val root = JsonParser.parseString(rawHarJson).asJsonObject
        val logObj = root.getAsJsonObject("log")
            ?: throw IllegalArgumentException("Invalid HAR archive: missing root 'log' object")
        val entriesArray = logObj.getAsJsonArray("entries")
            ?: throw IllegalArgumentException("Invalid HAR archive: missing 'log.entries' array")

        val totalEntries = entriesArray.size()
        val keptEntries = mutableListOf<JsonObject>()

        for (el in entriesArray) {
            if (!el.isJsonObject) continue
            val entryObj = el.asJsonObject
            if (!shouldSkipEntry(entryObj, options)) {
                keptEntries.add(entryObj)
            }
        }

        // Определяем наиболее частый origin (scheme://host[:port]) для выноса в @host
        val primaryOrigin = if (options.extractPrimaryHostVariable) {
            detectMostFrequentOrigin(keptEntries)
        } else {
            null
        }

        val renderedBlocks = keptEntries.mapIndexed { idx, entryObj ->
            renderHarEntryToHttpBlock(
                entryObj = entryObj,
                index = idx + 1,
                primaryOrigin = primaryOrigin,
                options = options
            )
        }

        val sb = StringBuilder()
        val creatorName = logObj.getAsJsonObject("creator")?.get("name")?.takeIf { it.isJsonPrimitive }?.asString
        val pageTitle = logObj.getAsJsonArray("pages")
            ?.firstOrNull()?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("title")?.takeIf { it.isJsonPrimitive }?.asString

        sb.appendLine("# Imported from HAR${if (!creatorName.isNullOrBlank()) " ($creatorName)" else ""}")
        if (!pageTitle.isNullOrBlank()) {
            sb.appendLine("# Page: $pageTitle")
        }
        sb.appendLine("# Entries: ${keptEntries.size} imported, ${totalEntries - keptEntries.size} filtered out")

        if (primaryOrigin != null) {
            sb.appendLine()
            sb.appendLine("@host = $primaryOrigin")
        }

        if (renderedBlocks.isNotEmpty()) {
            sb.appendLine()
            sb.append(renderedBlocks.joinToString("\n\n"))
        }

        return HarImportResult(
            httpText = sb.toString().trimEnd() + "\n",
            totalEntriesCount = totalEntries,
            importedRequestsCount = keptEntries.size,
            skippedEntriesCount = totalEntries - keptEntries.size,
            extractedHost = primaryOrigin
        )
    }

    /**
     * Определяет, нужно ли отфильтровать запись HAR (статика, data/blob URL, CORS OPTIONS и др.).
     */
    internal fun shouldSkipEntry(entryObj: JsonObject, options: HarImportFilterOptions): Boolean {
        val reqObj = entryObj.getAsJsonObject("request") ?: return true
        val method = reqObj.get("method")?.takeIf { it.isJsonPrimitive }?.asString?.uppercase().orEmpty()
        val rawUrl = reqObj.get("url")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

        if (rawUrl.isEmpty()) return true

        // Нерелевантные браузерные схемы
        val lowerUrl = rawUrl.lowercase()
        if (lowerUrl.startsWith("data:") ||
            lowerUrl.startsWith("blob:") ||
            lowerUrl.startsWith("chrome-extension:") ||
            lowerUrl.startsWith("about:")
        ) {
            return true
        }

        // Фильтр по домену, если задан
        val hostFilter = options.allowedHostSubstring?.trim()?.takeIf { it.isNotEmpty() }
        if (hostFilter != null && !lowerUrl.contains(hostFilter.lowercase())) {
            return true
        }

        // CORS preflight OPTIONS
        if (options.excludeOptionsPreflight && method == "OPTIONS") {
            return true
        }

        if (!options.excludeStaticAssets) {
            return false
        }

        // 1. Проверка Chrome / Edge DevTools поля `_resourceType`
        val resourceType = entryObj.get("_resourceType")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase()
        if (resourceType != null && resourceType in STATIC_RESOURCE_TYPES) {
            return true
        }

        // 2. Проверка расширения файла в пути URL (до '?' и '#')
        val pathOnly = lowerUrl.substringBefore('?').substringBefore('#')
        val lastSegment = pathOnly.substringAfterLast('/', "")
        val ext = lastSegment.substringAfterLast('.', "")
        if (ext.isNotEmpty() && ext in STATIC_URL_EXTENSIONS) {
            return true
        }

        // 3. Проверка MIME-типа ответа (response.content.mimeType)
        val respObj = entryObj.getAsJsonObject("response")
        val mimeType = respObj?.getAsJsonObject("content")
            ?.get("mimeType")?.takeIf { it.isJsonPrimitive }?.asString
            ?.substringBefore(';')?.trim()?.lowercase().orEmpty()

        if (mimeType.isNotEmpty() && STATIC_MIME_PREFIXES.any { mimeType.startsWith(it) }) {
            return true
        }

        return false
    }

    private fun detectMostFrequentOrigin(entries: List<JsonObject>): String? {
        if (entries.isEmpty()) return null
        val counts = linkedMapOf<String, Int>()
        for (entry in entries) {
            val urlStr = entry.getAsJsonObject("request")
                ?.get("url")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            val origin = extractOrigin(urlStr) ?: continue
            counts[origin] = (counts[origin] ?: 0) + 1
        }
        val best = counts.maxByOrNull { it.value } ?: return null
        // Выносим в @host, если origin встречается хотя бы 2 раза или в коллекции 1 запрос
        return if (best.value >= 2 || entries.size == 1) best.key else null
    }

    private fun extractOrigin(rawUrl: String): String? {
        return try {
            val uri = URI.create(rawUrl.trim())
            val scheme = uri.scheme ?: return null
            val host = uri.host ?: return null
            val port = if (uri.port != -1) ":${uri.port}" else ""
            "$scheme://$host$port"
        } catch (_: Exception) {
            null
        }
    }

    private fun renderHarEntryToHttpBlock(
        entryObj: JsonObject,
        index: Int,
        primaryOrigin: String?,
        options: HarImportFilterOptions
    ): String {
        val reqObj = entryObj.getAsJsonObject("request")
        var method = reqObj.get("method")?.takeIf { it.isJsonPrimitive }?.asString?.uppercase() ?: "GET"
        val rawUrl = reqObj.get("url")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

        var formattedUrl = if (primaryOrigin != null && rawUrl.startsWith(primaryOrigin, ignoreCase = true)) {
            val suffix = rawUrl.substring(primaryOrigin.length)
            if (suffix.isEmpty()) "{{host}}/" else "{{host}}$suffix"
        } else {
            rawUrl
        }

        // Собираем заголовки, отбрасывая HTTP/2 псевдозаголовки и транспортный шум
        val headers = linkedMapOf<String, String>()
        reqObj.getAsJsonArray("headers")?.forEach { hEl ->
            if (!hEl.isJsonObject) return@forEach
            val hObj = hEl.asJsonObject
            val name = hObj.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.trim() ?: return@forEach
            val value = hObj.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: ""

            if (name.startsWith(":")) return@forEach
            val lowerName = name.lowercase()
            if (lowerName in TRANSPORT_NOISE_HEADERS) return@forEach
            if (options.stripBrowserSecHeaders &&
                (lowerName.startsWith("sec-ch-ua") || lowerName.startsWith("sec-fetch-"))
            ) {
                return@forEach
            }

            if (headers.containsKey(name) && lowerName == "cookie") {
                headers[name] = "${headers[name]}; $value"
            } else {
                headers[name] = value
            }
        }

        // Извлекаем тело запроса (postData)
        var bodyText: String? = null
        val postDataObj = reqObj.getAsJsonObject("postData")
        if (postDataObj != null) {
            val mimeType = postDataObj.get("mimeType")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase().orEmpty()
            val rawText = postDataObj.get("text")?.takeIf { it.isJsonPrimitive }?.asString
            val paramsArr = postDataObj.getAsJsonArray("params")

            if (!rawText.isNullOrBlank()) {
                val gqlConverted = tryExtractGraphQlFromJsonBody(rawText)
                if (gqlConverted != null && (formattedUrl.contains("graphql", ignoreCase = true) || mimeType.contains("json"))) {
                    method = "GRAPHQL"
                    headers.remove("Content-Type")
                    headers.remove("content-type")
                    bodyText = gqlConverted
                } else {
                    bodyText = HttpCodeFormatter.prettyPrintJsonWithPlaceholders(rawText) ?: rawText
                }
            } else if (paramsArr != null && paramsArr.size() > 0) {
                if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                    headers["Content-Type"] = "application/x-www-form-urlencoded"
                }
                val encodedPairs = mutableListOf<String>()
                for (pEl in paramsArr) {
                    if (!pEl.isJsonObject) continue
                    val pObj = pEl.asJsonObject
                    val k = pObj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                    val v = pObj.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                    encodedPairs.add(
                        "${URLEncoder.encode(k, StandardCharsets.UTF_8)}=${URLEncoder.encode(v, StandardCharsets.UTF_8)}"
                    )
                }
                bodyText = encodedPairs.joinToString("&")
            }
        }

        val pathLabel = rawUrl.substringAfter("://", rawUrl)
            .substringAfter('/', "/")
            .substringBefore('?')
            .let { if (it.startsWith("/")) it else "/$it" }

        val recordedStatus = entryObj.getAsJsonObject("response")
            ?.get("status")?.takeIf { it.isJsonPrimitive }?.asInt
            ?.takeIf { it in 100..599 }

        return buildString {
            appendLine("### #$index $method $pathLabel")
            appendLine("$method $formattedUrl")
            for ((k, v) in headers) {
                appendLine("$k: $v")
            }
            if (!bodyText.isNullOrBlank()) {
                appendLine()
                appendLine(bodyText)
            }
            if (options.generateStatusAssertions && recordedStatus != null) {
                appendLine()
                appendLine("> {%")
                appendLine("    client.assert(response.status === $recordedStatus);")
                appendLine("%}")
            }
        }.trimEnd()
    }

    /**
     * Если JSON-тело содержит структуру {"query": "...", "variables": {...}},
     * преобразует её в нативный формат блока GRAPHQL.
     */
    private fun tryExtractGraphQlFromJsonBody(rawJson: String): String? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{")) return null
        return try {
            val obj = JsonParser.parseString(trimmed).asJsonObject
            val queryEl: JsonElement = obj.get("query") ?: return null
            if (!queryEl.isJsonPrimitive) return null
            val queryStr = queryEl.asString.trim()
            if (queryStr.isEmpty()) return null

            val allowedKeys = setOf("query", "variables", "operationName")
            if (!obj.keySet().all { it in allowedKeys }) return null

            val varsEl = obj.get("variables")
            buildString {
                append(queryStr)
                if (varsEl != null && varsEl.isJsonObject && varsEl.asJsonObject.size() > 0) {
                    appendLine()
                    appendLine()
                    append(HttpCodeFormatter.prettyPrintJsonWithPlaceholders(varsEl.toString()) ?: varsEl.toString())
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
