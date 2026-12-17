package com.example.httpclient

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import java.util.concurrent.ConcurrentHashMap

data class CachedResponseSnapshot(
    val method: String,
    val url: String,
    val statusCode: Int?,
    val headers: Map<String, String>,
    val rawBody: String,
    val parsedJson: JsonElement?
)

object HttpLastResponseCache {

    private val CACHE_KEY = Key.create<CacheStore>("http.client.ce.last.response.cache")

    private class CacheStore {
        val byEndpoint = ConcurrentHashMap<String, CachedResponseSnapshot>()

        @Volatile
        var latestOverall: CachedResponseSnapshot? = null
    }

    private fun getStore(project: Project): CacheStore {
        var store = project.getUserData(CACHE_KEY)
        if (store == null) {
            store = CacheStore()
            project.putUserData(CACHE_KEY, store)
        }
        return store
    }

    /**
     * Сохраняет последний полученный ответ для конкретного запроса и как последний ответ в проекте.
     */
    fun recordResponse(
        project: Project,
        request: ParsedHttpRequest,
        statusCode: Int?,
        responseHeaders: Map<String, String>,
        rawResponseBody: String
    ) {
        val snapshot = createSnapshot(
            method = request.method,
            url = request.url,
            statusCode = statusCode,
            headers = responseHeaders,
            rawBody = rawResponseBody
        )
        val store = getStore(project)
        store.byEndpoint[buildEndpointKey(request.method, request.url)] = snapshot
        store.latestOverall = snapshot
    }

    /**
     * Возвращает снимок последнего ответа для указанного запроса или последний ответ в проекте.
     */
    fun getSnapshotForRequest(project: Project, request: ParsedHttpRequest?): CachedResponseSnapshot? {
        val store = getStore(project)
        if (request != null) {
            val exact = store.byEndpoint[buildEndpointKey(request.method, request.url)]
            if (exact != null) return exact
        }
        return store.latestOverall
    }

    /**
     * Создаёт снимок с распарсенным JsonElement (используется также в unit-тестах).
     */
    internal fun createSnapshot(
        method: String,
        url: String,
        statusCode: Int?,
        headers: Map<String, String>,
        rawBody: String
    ): CachedResponseSnapshot {
        val trimmed = rawBody.trim()
        val parsedJson = if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            runCatching { JsonParser.parseString(trimmed) }.getOrNull()
        } else {
            null
        }
        return CachedResponseSnapshot(
            method = method.uppercase(),
            url = url,
            statusCode = statusCode,
            headers = LinkedHashMap(headers),
            rawBody = rawBody,
            parsedJson = parsedJson
        )
    }

    internal fun buildEndpointKey(method: String, rawUrl: String): String {
        val normalizedUrl = rawUrl.trim().substringBefore('?').trimEnd('/').lowercase()
        return "${method.uppercase()} $normalizedUrl"
    }
}
