package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpGrpcRunnerTest {

    @Test
    fun `should parse plaintext and TLS gRPC targets with default and explicit ports`() {
        // 1. Локальный адрес без схемы -> plaintext по умолчанию
        val localTarget = HttpGrpcRunner.parseGrpcTarget(
            rawUrl = "localhost:9090/com.example.Greeter/SayHello",
            headers = emptyMap()
        )
        assertEquals("localhost:9090", localTarget.hostPort)
        assertEquals("com.example.Greeter/SayHello", localTarget.fullMethodName)
        assertTrue(localTarget.usePlaintext)

        // 2. Схема grpcs:// без явного порта -> порт 443 и TLS
        val tlsTarget = HttpGrpcRunner.parseGrpcTarget(
            rawUrl = "grpcs://grpc.example.com/orders.OrderService/CreateOrder",
            headers = emptyMap()
        )
        assertEquals("grpc.example.com:443", tlsTarget.hostPort)
        assertEquals("orders.OrderService/CreateOrder", tlsTarget.fullMethodName)
        assertFalse(tlsTarget.usePlaintext)

        // 3. Переопределение через заголовок X-Grpc-Tls: true на локальном порту
        val forcedTlsTarget = HttpGrpcRunner.parseGrpcTarget(
            rawUrl = "localhost:8443/auth.AuthService/Login",
            headers = mapOf("X-Grpc-Tls" to "true")
        )
        assertEquals("localhost:8443", forcedTlsTarget.hostPort)
        assertFalse(forcedTlsTarget.usePlaintext)
    }

    @Test
    fun `should reject malformed gRPC target URLs`() {
        assertThrows(IllegalArgumentException::class.java) {
            HttpGrpcRunner.parseGrpcTarget("localhost:9090", emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            HttpGrpcRunner.parseGrpcTarget("localhost:9090/MissingMethodSegment", emptyMap())
        }
    }

    @Test
    fun `should build grpcurl command line with metadata, proto file, insecure flag and stdin`() {
        val settings = HttpClientSettingsState().apply {
            connectTimeoutSeconds = 5
            requestTimeoutSeconds = 15
            trustAllCertificates = true
        }
        val request = ParsedHttpRequest(
            method = "GRPC",
            url = "grpcs://staging-grpc.example.com:443/orders.OrderService/GetOrder",
            headers = linkedMapOf(
                "Authorization" to "Bearer jwt-token-123",
                "X-Proto-File" to "./proto/orders.proto",
                "Content-Type" to "application/json"
            ),
            body = """{"order_id": "42"}"""
        )

        val target = HttpGrpcRunner.parseGrpcTarget(request.url, request.headers)
        val cmd = HttpGrpcRunner.buildGrpcurlCommandLine(
            grpcurlExecutable = "/usr/local/bin/grpcurl",
            target = target,
            request = request,
            settings = settings,
            baseDirPath = null
        )

        val args = cmd.parametersList.list
        assertEquals("/usr/local/bin/grpcurl", cmd.exePath)
        assertFalse(args.contains("-plaintext"))
        assertTrue(args.contains("-insecure"))
        assertTrue(args.contains("-proto"))
        assertTrue(args.contains("./proto/orders.proto"))
        assertTrue(args.contains("-H"))
        assertTrue(args.contains("Authorization: Bearer jwt-token-123"))
        // Служебные заголовки X-Proto-File и Content-Type не утекают в gRPC metadata
        assertFalse(args.any { it.startsWith("X-Proto-File:") })
        assertFalse(args.any { it.startsWith("Content-Type:") })
        assertTrue(args.contains("-d"))
        assertTrue(args.contains("@"))
        assertEquals(listOf("staging-grpc.example.com:443", "orders.OrderService/GetOrder"), args.takeLast(2))
    }

    @Test
    fun `should strip client-streaming separator lines for grpcurl stdin`() {
        val rawBody = """
            {"seq": 1}
            ===
            {"seq": 2}
        """.trimIndent()

        val normalized = HttpGrpcRunner.normalizeGrpcStdinPayload(rawBody)
        assertEquals("{\"seq\": 1}\n{\"seq\": 2}", normalized)
    }
}
