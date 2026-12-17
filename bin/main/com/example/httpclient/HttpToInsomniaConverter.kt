package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.UUID

object HttpToInsomniaConverter {

    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    private val VARIABLE_REF_REGEX = Regex("""\{\{\s*([A-Za-z_][A-Za-z0-9_.-]*)\s*}}""")

    /**
     * Конвертирует содержимое .http / .rest файла в формат Insomnia Export v4 JSON.
     */
    fun convertFromHttpContent(
        rawHttpText: String,
        workspaceName: String = "HTTP Client CE Export",
        additionalEnvVariables: Map<String, String> = emptyMap()
    ): String {
        val fileVars = HttpToMarkdownDocGenerator.extractFileLevelVariables(rawHttpText)
        val mergedEnv = LinkedHashMap<String, String>(additionalEnvVariables).apply {
            putAll(fileVars)
        }

        val startLines = HttpParser.findAllRequestStartLines(rawHttpText)
        val requests = startLines.mapNotNull { line ->
            // Парсим без подстановки переменных, чтобы сохранить {{var}} и перевести их в {{ _.var }}
            HttpParser.parseAtLine(rawHttpText, line, emptyMap())
        }

        return exportToInsomniaV4Json(
            requests = requests,
            environmentVariables = mergedEnv,
            workspaceName = workspaceName
        )
    }

    /**
     * Формирует JSON-структуру Insomnia v4 из списка запросов и карты переменных окружения.
     */
    fun exportToInsomniaV4Json(
        requests: List<ParsedHttpRequest>,
        environmentVariables: Map<String, String> = emptyMap(),
        workspaceName: String = "HTTP Client CE Export"
    ): String {
        val nowEpochMs = System.currentTimeMillis()
        val workspaceId = "wrk_${shortUuid()}"
        val baseEnvId = "env_${shortUuid()}"

        val resources = JsonArray()

        // 1. Workspace
        resources.add(JsonObject().apply {
            addProperty("_id", workspaceId)
            addProperty("parentId", null as String?)
            addProperty("modified", nowEpochMs)
            addProperty("created", nowEpochMs)
            addProperty("name", workspaceName)
            addProperty("description", "Exported from HTTP Client CE")
            addProperty("scope", "collection")
            addProperty("_type", "workspace")
        })

        // 2. Base Environment (переменные уровня файла @var и активного окружения)
        val envDataObj = JsonObject()
        for ((k, v) in environmentVariables) {
            envDataObj.addProperty(k, convertVariablesToInsomniaSyntax(v))
        }
        resources.add(JsonObject().apply {
            addProperty("_id", baseEnvId)
            addProperty("parentId", workspaceId)
            addProperty("modified", nowEpochMs)
            addProperty("created", nowEpochMs)
            addProperty("name", "Base Environment")
            add("data", envDataObj)
            addProperty("isPrivate", false)
            addProperty("metaSortKey", nowEpochMs)
            addProperty("_type", "environment")
        })

        // 3. Запросы (HTTP, GraphQL, WebSocket, gRPC)
        for ((index, req) in requests.withIndex()) {
            val sortKey = -(requests.size - index) * 100L
            val resourceObj = buildInsomniaRequestResource(
                req = req,
                parentId = workspaceId,
                timestampMs = nowEpochMs,
                metaSortKey = sortKey,
                index = index
            )
            resources.add(resourceObj)
        }

        val root = JsonObject().apply {
            addProperty("_type", "export")
            addProperty("__export_format", 4)
            addProperty("__export_date", Instant.now().toString())
            addProperty("__export_source", "http-client-ce.intellij:v1.0")
            add("resources", resources)
        }

        return prettyGson.toJson(root) + "\n"
    }

    private fun buildInsomniaRequestResource(
        req: ParsedHttpRequest,
        parentId: String,
        timestampMs: Long,
        metaSortKey: Long,
        index: Int
    ): JsonObject {
        val methodUpper = req.method.uppercase()
        val displayName = req.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${methodUpper} ${req.url.substringBefore('?')}"

        // WebSocket запрос
        if (methodUpper == "WS" || methodUpper == "WEBSOCKET") {
            return JsonObject().apply {
                addProperty("_id", "ws-req_${shortUuid()}")
                addProperty("parentId", parentId)
                addProperty("modified", timestampMs)
                addProperty("created", timestampMs)
                addProperty("name", displayName)
                addProperty("url", convertVariablesToInsomniaSyntax(req.url.substringBefore('?')))
                add("headers", buildHeadersArray(req.headers, skipAuthorization = false))
                add("parameters", buildQueryParamsArray(req.url))
                add("authentication", JsonObject())
                addProperty("metaSortKey", metaSortKey)
                addProperty("_type", "websocket_request")
            }
        }

        // gRPC запрос
        if (methodUpper == "GRPC") {
            val rawWithoutScheme = req.url.substringAfter("://", req.url)
            val authority = rawWithoutScheme.substringBefore('/').trim()
            val methodPath = rawWithoutScheme.substringAfter('/', "").let {
                if (it.isEmpty()) "" else "/${it.trimStart('/')}"
            }
            val bodyText = req.body?.let { convertVariablesToInsomniaSyntax(it) } ?: "{}"

            return JsonObject().apply {
                addProperty("_id", "greq_${shortUuid()}")
                addProperty("parentId", parentId)
                addProperty("modified", timestampMs)
                addProperty("created", timestampMs)
                addProperty("name", displayName)
                addProperty("url", convertVariablesToInsomniaSyntax(authority))
                addProperty("protoMethodName", methodPath)
                add("body", JsonObject().apply {
                    addProperty("text", bodyText)
                })
                add("metadata", buildHeadersArray(req.headers, skipAuthorization = false))
                addProperty("metaSortKey", metaSortKey)
                addProperty("_type", "grpc_request")
            }
        }

        // Обычный HTTP / GraphQL запрос
        val isGraphQl = methodUpper == "GRAPHQL" ||
            req.headers.any { it.key.equals("Content-Type", ignoreCase = true) && it.value.contains("graphql", ignoreCase = true) }

        val effectiveMethod = if (isGraphQl) "POST" else methodUpper
        val baseUrlWithoutQuery = convertVariablesToInsomniaSyntax(req.url.substringBefore('?'))
        val authBlock = extractInsomniaAuthentication(req.headers)
        val hasExtractedAuth = authBlock.size() > 0

        return JsonObject().apply {
            addProperty("_id", "req_${shortUuid()}_${index + 1}")
            addProperty("parentId", parentId)
            addProperty("modified", timestampMs)
            addProperty("created", timestampMs)
            addProperty("url", baseUrlWithoutQuery)
            addProperty("name", displayName)
            addProperty("description", "")
            addProperty("method", effectiveMethod)
            add("body", buildInsomniaBody(req, isGraphQl))
            add("parameters", buildQueryParamsArray(req.url))
            add("headers", buildHeadersArray(req.headers, skipAuthorization = hasExtractedAuth))
            add("authentication", authBlock)
            addProperty("metaSortKey", metaSortKey)
            addProperty("isPrivate", false)
            addProperty("settingStoreCookies", true)
            addProperty("settingSendCookies", true)
            addProperty("settingFollowRedirects", "global")
            addProperty("_type", "request")
        }
    }

    private fun buildInsomniaBody(req: ParsedHttpRequest, isGraphQl: Boolean): JsonObject {
        val rawBody = req.body
        if (rawBody.isNullOrBlank()) {
            return JsonObject()
        }

        val convertedBody = convertVariablesToInsomniaSyntax(rawBody)
        val contentType = req.headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value?.lowercase().orEmpty()

        return when {
            isGraphQl -> {
                val gqlWrapper = JsonObject().apply {
                    addProperty("query", convertedBody)
                }
                JsonObject().apply {
                    addProperty("mimeType", "application/graphql")
                    addProperty("text", prettyGson.toJson(gqlWrapper))
                }
            }
            contentType.contains("x-www-form-urlencoded") -> {
                val paramsArr = JsonArray()
                for (pair in convertedBody.split('&')) {
                    if (pair.isBlank()) continue
                    val eqIdx = pair.indexOf('=')
                    val k = if (eqIdx == -1) pair else pair.substring(0, eqIdx)
                    val v = if (eqIdx == -1) "" else pair.substring(eqIdx + 1)
                    paramsArr.add(JsonObject().apply {
                        addProperty("name", k)
                        addProperty("value", v)
                    })
                }
                JsonObject().apply {
                    addProperty("mimeType", "application/x-www-form-urlencoded")
                    add("params", paramsArr)
                }
            }
            contentType.contains("json") ||
                convertedBody.trimStart().startsWith("{") ||
                convertedBody.trimStart().startsWith("[") -> {
                JsonObject().apply {
                    addProperty("mimeType", "application/json")
                    addProperty("text", convertedBody)
                }
            }
            contentType.contains("xml") || convertedBody.trimStart().startsWith("<") -> {
                JsonObject().apply {
                    addProperty("mimeType", "application/xml")
                    addProperty("text", convertedBody)
                }
            }
            else -> {
                JsonObject().apply {
                    addProperty("mimeType", contentType.ifEmpty { "text/plain" })
                    addProperty("text", convertedBody)
                }
            }
        }
    }

    private fun buildHeadersArray(headers: Map<String, String>, skipAuthorization: Boolean): JsonArray {
        val arr = JsonArray()
        for ((k, v) in headers) {
            if (skipAuthorization && k.equals("Authorization", ignoreCase = true)) continue
            arr.add(JsonObject().apply {
                addProperty("name", k)
                addProperty("value", convertVariablesToInsomniaSyntax(v))
            })
        }
        return arr
    }

    private fun buildQueryParamsArray(rawUrl: String): JsonArray {
        val arr = JsonArray()
        val queryPart = rawUrl.substringAfter('?', "")
        if (queryPart.isEmpty()) return arr

        for (pair in queryPart.split('&')) {
            if (pair.isBlank()) continue
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx == -1) pair else pair.substring(0, eqIdx)
            val rawVal = if (eqIdx == -1) "" else pair.substring(eqIdx + 1)
            val decodedKey = runCatching { URLDecoder.decode(rawKey, StandardCharsets.UTF_8) }.getOrDefault(rawKey)
            val decodedVal = runCatching { URLDecoder.decode(rawVal, StandardCharsets.UTF_8) }.getOrDefault(rawVal)

            arr.add(JsonObject().apply {
                addProperty("name", convertVariablesToInsomniaSyntax(decodedKey))
                addProperty("value", convertVariablesToInsomniaSyntax(decodedVal))
            })
        }
        return arr
    }

    private fun extractInsomniaAuthentication(headers: Map<String, String>): JsonObject {
        val authVal = headers.entries
            .firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
            ?.value?.trim() ?: return JsonObject()

        return when {
            authVal.startsWith("Bearer ", ignoreCase = true) -> {
                val token = authVal.substring(7).trim()
                JsonObject().apply {
                    addProperty("type", "bearer")
                    addProperty("token", convertVariablesToInsomniaSyntax(token))
                }
            }
            else -> JsonObject()
        }
    }

    /**
     * Преобразует ссылки на переменные {{varName}} в формат Insomnia {{ _.varName }},
     * оставляя системные/динамические макросы ({{$uuid}}, {{$timestamp}}) нетронутыми.
     */
    internal fun convertVariablesToInsomniaSyntax(input: String): String {
        if (!input.contains("{{")) return input
        return VARIABLE_REF_REGEX.replace(input) { match ->
            val varName = match.groupValues[1]
            if (varName.startsWith("$")) {
                match.value
            } else {
                "{{ _.$varName }}"
            }
        }
    }

    private fun shortUuid(): String = UUID.randomUUID().toString().replace("-", "").take(24)
}
