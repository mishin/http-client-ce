package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class HttpScriptCryptoBridgeTest {

    @Test
    fun `should compute exact RFC test vectors for sha256, sha512, md5 and hmacSha256 in hex and base64`() {
        val crypto = HttpScriptCryptoBridge()

        // 1. SHA-256("hello")
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            crypto.sha256("hello").toHex()
        )
        assertEquals(
            "LPJNul+wow4m6DsqxbninhsWHlwfp0JecwQzYpOLmCQ=",
            crypto.sha256("hello").toBase64()
        )

        // 2. SHA-512("hello")
        assertEquals(
            "9b71d224bd62f3785d96d46ad3ea3d73319bfbc2890caadae2dff72519673ca72323c3d99ba5c11d7c7acc6e14b8c5da0c4663475c2e5c3adef46f73bcdec043",
            crypto.sha512("hello").toHex()
        )
        assertEquals(
            "m3HSJL1i83hdltRq0+o9czGb+8KJDKra4t/3JRlnPKcjI8PZm6XBHXx6zG4UuMXaDEZjR1wuXDre9G9zvN7AQw==",
            crypto.sha512("hello").toBase64()
        )

        // 3. MD5("hello")
        assertEquals("5d41402abc4b2a76b9719d911017c592", crypto.md5("hello").toHex())
        assertEquals("XUFAKrxLKna5cZ2REBfFkg==", crypto.md5("hello").toBase64())

        // 4. HMAC-SHA256 (RFC 4231 Test Case 2: key = "Jefe", data = "what do ya want for nothing?")
        val expectedHmacHex = "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843"
        val expectedHmacB64 = "W9zBRr9gdU5qBCQmCJV1x1oAPwidJzmDnexYuWTsOEM="

        assertEquals(
            expectedHmacHex,
            crypto.hmacSha256("Jefe", "what do ya want for nothing?").toHex()
        )
        assertEquals(
            expectedHmacB64,
            crypto.hmac.sha256()
                .withTextSecret("Jefe")
                .update("what do ya want ")
                .update("for nothing?")
                .digest()
                .toBase64()
        )
    }

    @Test
    fun `should execute crypto module inside HttpScriptEngine pre-request script`() {
        val reqVars = linkedMapOf<String, String>()
        val globalVars = linkedMapOf<String, String>()

        val script = """
            const dHex = crypto.sha256().update("partA").update("partB").digest().toHex();
            const dB64 = crypto.sha512("partApartB").toBase64();
            const mHex = crypto.md5("partApartB").toHex();
            const sigHex = crypto.hmacSha256("secret-key", dHex).toHex();
            const sigB64 = crypto.hmac.sha256().withTextSecret("secret-key").update(dHex).digest().toBase64();
            const rnd = crypto.randomBytes(16).toHex();

            request.variables.set("dHex", dHex);
            request.variables.set("dB64", dB64);
            request.variables.set("mHex", mHex);
            request.variables.set("sigHex", sigHex);
            request.variables.set("sigB64", sigB64);
            request.variables.set("rnd", rnd);
        """.trimIndent()

        HttpScriptEngine.executePreRequestScript(
            script = script,
            requestVariables = reqVars,
            globalVariables = globalVars
        )

        val expectedSha256 = HttpScriptCryptoBridge().sha256("partApartB").toHex()
        assertEquals(expectedSha256, reqVars["dHex"])
        assertEquals(HttpScriptCryptoBridge().sha512("partApartB").toBase64(), reqVars["dB64"])
        assertEquals(HttpScriptCryptoBridge().md5("partApartB").toHex(), reqVars["mHex"])
        assertEquals(HttpScriptCryptoBridge().hmacSha256("secret-key", expectedSha256).toHex(), reqVars["sigHex"])
        assertEquals(HttpScriptCryptoBridge().hmacSha256("secret-key", expectedSha256).toBase64(), reqVars["sigB64"])
        assertEquals(32, reqVars["rnd"]?.length)
        assertNotEquals("", reqVars["rnd"])
    }
}
