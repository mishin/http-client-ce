package com.example.httpclient

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class HttpCookieJarServiceTest : BasePlatformTestCase() {

    @BeforeEach
    fun setUpFixture() {
        super.setUp()
        HttpCookieJarService.clearAll(project)
    }

    @AfterEach
    fun tearDownFixture() {
        HttpCookieJarService.clearAll(project)
        super.tearDown()
    }

    @Test
    fun `should store Set-Cookie headers, respect Domain, Path, Secure and Expires, and merge with manual Cookie header`() {
        val baseTimeMs = 1_765_843_200_000L // фиксированная метка времени для детерминированной проверки Max-Age

        val loginHeaders = mapOf(
            "Set-Cookie" to listOf(
                // 1. Доменная cookie для всех поддоменов .naukotheka.ru
                "session_id=abc-999; Domain=.naukotheka.ru; Path=/; Max-Age=3600; Secure; HttpOnly",
                // 2. Более специфичный путь /api/v1/admin (должна идти первой в заголовке Cookie)
                "admin_csrf=token-777; Path=/api/v1/admin; Max-Age=3600",
                // 3. Короткоживущая cookie на 10 секунд
                "temp_flash=hello; Path=/; Max-Age=10",
                // 4. Попытка установить cookie для чужого домена (должна быть отклонена)
                "evil_cookie=hack; Domain=evil.com; Path=/"
            )
        )

        HttpCookieJarService.storeResponseCookies(
            project = project,
            requestUrl = "https://auth.naukotheka.ru/api/v1/auth/login",
            responseHeaders = loginHeaders,
            nowEpochMs = baseTimeMs
        )

        // Запрос на поддомен api.naukotheka.ru по пути /api/v1/admin/users через 5 секунд (все 3 валидные cookie активны)
        val headers5sLater = HttpCookieJarService.applyCookiesToHeaders(
            project = project,
            requestUrl = "https://api.naukotheka.ru/api/v1/admin/users",
            existingHeaders = mapOf("Cookie" to "manual_flag=1"),
            nowEpochMs = baseTimeMs + 5_000L
        )
        assertEquals(
            "admin_csrf=token-777; session_id=abc-999; temp_flash=hello; manual_flag=1",
            headers5sLater["Cookie"]
        )

        // Запрос по незашифрованному http:// -> Secure cookie (session_id) не отправляется
        val insecureHeaders = HttpCookieJarService.applyCookiesToHeaders(
            project = project,
            requestUrl = "http://api.naukotheka.ru/api/v1/admin/users",
            existingHeaders = emptyMap(),
            nowEpochMs = baseTimeMs + 5_000L
        )
        assertFalse(insecureHeaders["Cookie"]!!.contains("session_id="))
        assertTrue(insecureHeaders["Cookie"]!!.contains("admin_csrf=token-777"))

        // Через 20 секунд temp_flash (Max-Age=10) истекает и удаляется
        val headers20sLater = HttpCookieJarService.applyCookiesToHeaders(
            project = project,
            requestUrl = "https://api.naukotheka.ru/api/v1/search",
            existingHeaders = emptyMap(),
            nowEpochMs = baseTimeMs + 20_000L
        )
        assertEquals("session_id=abc-999", headers20sLater["Cookie"])

        // Сервер присылает Max-Age=0 -> session_id удаляется из Jar
        HttpCookieJarService.storeResponseCookies(
            project = project,
            requestUrl = "https://auth.naukotheka.ru/logout",
            responseHeaders = mapOf("Set-Cookie" to listOf("session_id=deleted; Domain=.naukotheka.ru; Path=/; Max-Age=0")),
            nowEpochMs = baseTimeMs + 25_000L
        )
        val headersAfterLogout = HttpCookieJarService.applyCookiesToHeaders(
            project = project,
            requestUrl = "https://api.naukotheka.ru/api/v1/search",
            existingHeaders = emptyMap(),
            nowEpochMs = baseTimeMs + 26_000L
        )
        assertNull(headersAfterLogout["Cookie"])
    }
}
