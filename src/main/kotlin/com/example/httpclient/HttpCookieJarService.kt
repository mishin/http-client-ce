package com.example.httpclient

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class StoredHttpCookie(
    val name: String,
    val value: String,
    val domain: String,          // в нижнем регистре, без ведущей точки
    val hostOnly: Boolean,       // true, если атрибут Domain не был явно указан в Set-Cookie
    val path: String,            // начинается с '/'
    val expiresAtEpochMs: Long?, // null для session cookie
    val secure: Boolean,
    val httpOnly: Boolean,
    val sameSite: String?,
    val createdAtEpochMs: Long
) {
    fun isExpired(nowEpochMs: Long = System.currentTimeMillis()): Boolean =
        expiresAtEpochMs != null && nowEpochMs >= expiresAtEpochMs
}

object HttpCookieJarService {

    private val COOKIE_JAR_KEY = Key.create<CookieStore>("http.client.ce.cookie.jar")

    private val RFC1123_FORMATTERS = listOf(
        DateTimeFormatter.RFC_1123_DATE_TIME,
        DateTimeFormatter.ofPattern("EEE, dd-MMM-yyyy HH:mm:ss z", Locale.US),
        DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss z", Locale.US),
        DateTimeFormatter.ofPattern("EEEE, dd-MMM-yy HH:mm:ss z", Locale.US),
        DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss yyyy", Locale.US).withZone(ZoneOffset.UTC)
    )

    private class CookieStore {
        // Ключ: "$domain|$path|$name"
        val cookies = ConcurrentHashMap<String, StoredHttpCookie>()
    }

    private fun getStore(project: Project): CookieStore {
        var store = project.getUserData(COOKIE_JAR_KEY)
        if (store == null) {
            store = CookieStore()
            project.putUserData(COOKIE_JAR_KEY, store)
        }
        return store
    }

    /**
     * Извлекает все заголовки Set-Cookie из ответа сервера и сохраняет/обновляет их в Cookie Jar проекта.
     */
    fun storeResponseCookies(
        project: Project,
        requestUrl: String,
        responseHeaders: Map<String, List<String>>,
        nowEpochMs: Long = System.currentTimeMillis()
    ) {
        val setCookieValues = responseHeaders.entries
            .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
            .flatMap { it.value }

        if (setCookieValues.isEmpty()) return

        val store = getStore(project)
        for (rawHeader in setCookieValues) {
            val parsed = parseSetCookieHeader(rawHeader, requestUrl, nowEpochMs) ?: continue
            val storageKey = buildStorageKey(parsed.domain, parsed.path, parsed.name)
            if (parsed.isExpired(nowEpochMs)) {
                store.cookies.remove(storageKey)
            } else {
                store.cookies[storageKey] = parsed
            }
        }
    }

    /**
     * Подбирает актуальные cookie для [requestUrl] с учётом Domain, Path, Expires и Secure
     * и объединяет их с уже указанным в запросе заголовком Cookie (если он есть).
     */
    fun applyCookiesToHeaders(
        project: Project,
        requestUrl: String,
        existingHeaders: Map<String, String>,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Map<String, String> {
        val matchingCookies = getMatchingCookies(project, requestUrl, nowEpochMs)
        if (matchingCookies.isEmpty()) return existingHeaders

        val resultHeaders = LinkedHashMap(existingHeaders)
        val existingCookieKey = resultHeaders.keys.firstOrNull { it.equals("Cookie", ignoreCase = true) }
        val existingCookieRaw = existingCookieKey?.let { resultHeaders[it] }.orEmpty()

        // Разбираем ручные cookie из заголовка запроса, чтобы не перезаписать их значениями из Jar
        val manualPairs = linkedMapOf<String, String>()
        if (existingCookieRaw.isNotBlank()) {
            for (part in existingCookieRaw.split(';')) {
                val eqIdx = part.indexOf('=')
                if (eqIdx > 0) {
                    val k = part.substring(0, eqIdx).trim()
                    val v = part.substring(eqIdx + 1).trim()
                    if (k.isNotEmpty()) manualPairs[k] = v
                }
            }
        }

        val combinedPairs = linkedMapOf<String, String>()
        for (cookie in matchingCookies) {
            combinedPairs[cookie.name] = cookie.value
        }
        // Явные cookie из .http файла перекрывают одноимённые cookie из Jar
        for ((k, v) in manualPairs) {
            combinedPairs[k] = v
        }

        val serializedHeader = combinedPairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val targetHeaderName = existingCookieKey ?: "Cookie"
        resultHeaders[targetHeaderName] = serializedHeader
        return resultHeaders
    }

    /**
     * Возвращает отсортированный по спецификации RFC 6265 список активных cookie для [requestUrl].
     */
    fun getMatchingCookies(
        project: Project,
        requestUrl: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ): List<StoredHttpCookie> {
        val uri = runCatching { URI.create(requestUrl.trim()) }.getOrNull() ?: return emptyList()
        val reqHost = uri.host?.lowercase()?.trimEnd('.') ?: return emptyList()
        val reqPath = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val isHttps = uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("wss", ignoreCase = true)

        val store = getStore(project)
        val iterator = store.cookies.entries.iterator()
        val matched = mutableListOf<StoredHttpCookie>()

        while (iterator.hasNext()) {
            val entry = iterator.next()
            val cookie = entry.value
            if (cookie.isExpired(nowEpochMs)) {
                iterator.remove()
                continue
            }
            if (cookie.secure && !isHttps) continue
            if (!domainMatches(reqHost, cookie.domain, cookie.hostOnly)) continue
            if (!pathMatches(reqPath, cookie.path)) continue

            matched.add(cookie)
        }

        // RFC 6265 §5.4: более длинный Path идёт первым, при равной длине — более ранний createdAt
        return matched.sortedWith(
            compareByDescending<StoredHttpCookie> { it.path.length }
                .thenBy { it.createdAtEpochMs }
        )
    }

    fun getAllActiveCookies(
        project: Project,
        nowEpochMs: Long = System.currentTimeMillis()
    ): List<StoredHttpCookie> {
        val store = getStore(project)
        store.cookies.entries.removeIf { it.value.isExpired(nowEpochMs) }
        return store.cookies.values.sortedWith(compareBy({ it.domain }, { it.path }, { it.name }))
    }

    fun clearAll(project: Project): Int {
        val store = getStore(project)
        val count = store.cookies.size
        store.cookies.clear()
        return count
    }

    // ==================== Парсинг Set-Cookie и правила RFC 6265 ====================

    internal fun parseSetCookieHeader(
        rawSetCookie: String,
        requestUrl: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ): StoredHttpCookie? {
        val uri = runCatching { URI.create(requestUrl.trim()) }.getOrNull() ?: return null
        val requestHost = uri.host?.lowercase()?.trimEnd('.') ?: return null
        val defaultPath = computeDefaultCookiePath(uri.rawPath)

        val segments = rawSetCookie.split(';')
        val nameValuePart = segments.firstOrNull()?.trim() ?: return null
        val eqIdx = nameValuePart.indexOf('=')
        if (eqIdx <= 0) return null

        val cookieName = nameValuePart.substring(0, eqIdx).trim()
        val cookieValue = nameValuePart.substring(eqIdx + 1).trim()
        if (cookieName.isEmpty()) return null

        var domainAttr: String? = null
        var pathAttr: String? = null
        var maxAgeSeconds: Long? = null
        var expiresEpochMs: Long? = null
        var secure = false
        var httpOnly = false
        var sameSite: String? = null

        for (i in 1 until segments.size) {
            val attr = segments[i].trim()
            if (attr.isEmpty()) continue
            val attrEq = attr.indexOf('=')
            val attrName = (if (attrEq == -1) attr else attr.substring(0, attrEq)).trim().lowercase()
            val attrVal = if (attrEq == -1) "" else attr.substring(attrEq + 1).trim()

            when (attrName) {
                "domain" -> {
                    val cleanDomain = attrVal.trimStart('.').trimEnd('.').lowercase()
                    if (cleanDomain.isNotEmpty()) {
                        domainAttr = cleanDomain
                    }
                }
                "path" -> {
                    if (attrVal.startsWith("/")) {
                        pathAttr = attrVal
                    }
                }
                "max-age" -> {
                    attrVal.toLongOrNull()?.let { maxAgeSeconds = it }
                }
                "expires" -> {
                    parseCookieExpiresDate(attrVal)?.let { expiresEpochMs = it }
                }
                "secure" -> secure = true
                "httponly" -> httpOnly = true
                "samesite" -> sameSite = attrVal.ifEmpty { null }
            }
        }

        // Проверка безопасности Domain: сервер не может установить cookie для чужого домена
        val (effectiveDomain, hostOnly) = if (domainAttr != null) {
            if (!domainMatches(requestHost, domainAttr, hostOnly = false)) {
                return null
            }
            domainAttr to false
        } else {
            requestHost to true
        }

        // RFC 6265 §5.3: Max-Age имеет приоритет над Expires
        val finalExpiresMs: Long? = when {
            maxAgeSeconds != null -> {
                if (maxAgeSeconds!! <= 0L) nowEpochMs - 1000L
                else nowEpochMs + maxAgeSeconds!! * 1000L
            }
            expiresEpochMs != null -> expiresEpochMs
            else -> null
        }

        return StoredHttpCookie(
            name = cookieName,
            value = cookieValue,
            domain = effectiveDomain,
            hostOnly = hostOnly,
            path = pathAttr ?: defaultPath,
            expiresAtEpochMs = finalExpiresMs,
            secure = secure,
            httpOnly = httpOnly,
            sameSite = sameSite,
            createdAtEpochMs = nowEpochMs
        )
    }

    internal fun domainMatches(requestHost: String, cookieDomain: String, hostOnly: Boolean): Boolean {
        val req = requestHost.lowercase().trimEnd('.')
        val dom = cookieDomain.lowercase().trimStart('.').trimEnd('.')
        if (req == dom) return true
        if (hostOnly) return false
        // Доменное сопоставление поддоменов (не применяем к IPv4/IPv6 адресам)
        if (req.all { it.isDigit() || it == '.' } || req.contains(':')) return false
        return req.endsWith(".$dom")
    }

    internal fun pathMatches(requestPath: String, cookiePath: String): Boolean {
        val req = if (requestPath.isEmpty()) "/" else requestPath
        val cPath = if (cookiePath.isEmpty()) "/" else cookiePath
        if (req == cPath) return true
        if (!req.startsWith(cPath)) return false
        if (cPath.endsWith("/")) return true
        return req.getOrNull(cPath.length) == '/'
    }

    internal fun computeDefaultCookiePath(rawUriPath: String?): String {
        if (rawUriPath.isNullOrEmpty() || !rawUriPath.startsWith("/")) return "/"
        val lastSlash = rawUriPath.lastIndexOf('/')
        return if (lastSlash <= 0) "/" else rawUriPath.substring(0, lastSlash)
    }

    internal fun parseCookieExpiresDate(rawExpires: String): Long? {
        val cleaned = rawExpires.trim()
        if (cleaned.isEmpty()) return null
        for (formatter in RFC1123_FORMATTERS) {
            try {
                val zdt = ZonedDateTime.parse(cleaned, formatter)
                return zdt.toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                // пробуем следующий формат даты
            }
        }
        return runCatching { Instant.parse(cleaned).toEpochMilli() }.getOrNull()
    }

    private fun buildStorageKey(domain: String, path: String, name: String): String =
        "$domain|$path|$name"
}
