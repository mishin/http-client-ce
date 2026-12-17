package com.example.httpclient

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

object HttpGraphQlBuilder {

    private val OPERATION_NAME_REGEX = Regex("^\\s*(?:query|mutation|subscription)\\s+([a-zA-Z0-9_]+)")

    /**
     * Проверяет, является ли запрос GraphQL-запросом:
     * - метод GRAPHQL
     * - заголовок Content-Type: application/graphql
     * - заголовок X-Request-Type: GraphQL
     */
    fun isGraphQlRequest(request: ParsedHttpRequest): Boolean {
        if (request.method.equals("GRAPHQL", ignoreCase = true)) return true

        val contentType = request.headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value
            ?.lowercase()
        if (contentType != null && contentType.contains("application/graphql")) return true

        val requestType = request.headers.entries
            .firstOrNull { it.key.equals("X-Request-Type", ignoreCase = true) }
            ?.value
            ?.lowercase()
        return requestType == "graphql"
    }

    /**
     * Преобразует GraphQL-запрос в стандартный POST-запрос с JSON-телом:
     * { "query": "...", "variables": { ... }, "operationName": "..." }
     */
    fun buildGraphQlPayload(
        request: ParsedHttpRequest,
        rawBodyOverride: String? = null
    ): Triple<String, Map<String, String>, String> {
        val effectiveMethod = if (request.method.equals("GRAPHQL", ignoreCase = true)) {
            "POST"
        } else {
            request.method
        }

        val updatedHeaders = LinkedHashMap<String, String>()
        for ((k, v) in request.headers) {
            // Удаляем служебный заголовок X-Request-Type и заменяем Content-Type на application/json
            if (k.equals("X-Request-Type", ignoreCase = true)) continue
            if (k.equals("Content-Type", ignoreCase = true)) continue
            updatedHeaders[k] = v
        }
        updatedHeaders["Content-Type"] = "application/json"

        val sourceBody = (rawBodyOverride ?: request.body).orEmpty().trim()
        val (queryPart, variablesJson) = splitQueryAndVariables(sourceBody)

        val payload = JsonObject()
        payload.addProperty("query", queryPart)

        extractOperationName(queryPart)?.let { opName ->
            payload.addProperty("operationName", opName)
        }

        if (variablesJson != null) {
            payload.add("variables", variablesJson)
        }

        return Triple(effectiveMethod, updatedHeaders, payload.toString())
    }

    /**
     * Разделяет тело на GraphQL-запрос и опциональный JSON-объект переменных в конце тела.
     * В GraphQL переменные всегда передаются в виде JSON-объекта с ключами в двойных кавычках,
     * тогда как в самом GraphQL-синтаксисе ключи полей пишутся без кавычек.
     */
    private fun splitQueryAndVariables(body: String): Pair<String, JsonElement?> {
        if (body.isEmpty()) return "" to null

        // Ищем последний сбалансированный блок { ... } в конце текста
        val lastCloseBrace = body.lastIndexOf('}')
        if (lastCloseBrace == -1) return body to null

        var depth = 0
        var inQuotes = false
        var escape = false
        var candidateStart = -1

        for (i in lastCloseBrace downTo 0) {
            val ch = body[i]
            if (escape) {
                escape = false
                continue
            }
            if (inQuotes) {
                if (ch == '"') {
                    // Проверяем, не экранирована ли кавычка слева
                    var backslashes = 0
                    var j = i - 1
                    while (j >= 0 && body[j] == '\\') {
                        backslashes++
                        j--
                    }
                    if (backslashes % 2 == 0) {
                        inQuotes = false
                    }
                }
                continue
            }

            when (ch) {
                '"' -> inQuotes = true
                '}' -> depth++
                '{' -> {
                    depth--
                    if (depth == 0) {
                        candidateStart = i
                        break
                    }
                }
            }
        }

        // Если блок охватывает весь запрос с самого начала (например, сокращённый query { users { id } }),
        // то это сам GraphQL-запрос, а не JSON-переменные
        if (candidateStart <= 0) return body to null

        val prefixText = body.substring(0, candidateStart).trim()
        val trailingJsonText = body.substring(candidateStart, lastCloseBrace + 1).trim()

        if (prefixText.isEmpty()) return body to null

        return try {
            val parsedElement = JsonParser.parseString(trailingJsonText)
            if (parsedElement.isJsonObject) {
                prefixText to parsedElement.asJsonObject
            } else {
                body to null
            }
        } catch (_: Exception) {
            // Если блок в конце не является валидным JSON (это часть GraphQL-запроса), оставляем тело целиком
            body to null
        }
    }

    private fun extractOperationName(query: String): String? {
        for (line in query.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val match = OPERATION_NAME_REGEX.find(trimmed)
            return match?.groupValues?.get(1)
        }
        return null
    }
}
