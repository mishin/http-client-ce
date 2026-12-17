package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpGrpcReflectionServiceTest {

    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    @Test
    fun `should extract hostPort and plaintext flag even from incomplete GRPC URL`() {
        val (localHost, localPlaintext) = HttpGrpcReflectionService.extractEndpointConnection(
            rawUrl = "localhost:9090/",
            headers = emptyMap()
        )
        assertEquals("localhost:9090", localHost)
        assertTrue(localPlaintext)

        val (tlsHost, tlsPlaintext) = HttpGrpcReflectionService.extractEndpointConnection(
            rawUrl = "grpcs://api.grpc.example.com/",
            headers = emptyMap()
        )
        assertEquals("api.grpc.example.com:443", tlsHost)
        assertFalse(tlsPlaintext)

        val (overrideHost, overridePlaintext) = HttpGrpcReflectionService.extractEndpointConnection(
            rawUrl = "localhost:8443/pkg.Svc/Call",
            headers = mapOf("X-Grpc-Tls" to "true")
        )
        assertEquals("localhost:8443", overrideHost)
        assertFalse(overridePlaintext)

        assertThrows(IllegalArgumentException::class.java) {
            HttpGrpcReflectionService.extractEndpointConnection("   ", emptyMap())
        }
    }

    @Test
    fun `should parse grpcurl list output ignoring blank lines and comments`() {
        val stdout = """
            
            grpc.reflection.v1alpha.ServerReflection
            com.example.orders.OrderService
              com.example.billing.PaymentService  
            // diagnostic note
            
        """.trimIndent()

        val symbols = HttpGrpcReflectionService.parseListedSymbols(stdout)
        assertEquals(
            listOf(
                "grpc.reflection.v1alpha.ServerReflection",
                "com.example.orders.OrderService",
                "com.example.billing.PaymentService"
            ),
            symbols
        )
    }

    @Test
    fun `should parse unary and streaming method signatures from grpcurl describe output`() {
        val unaryDescribe = """
            com.example.orders.OrderService.CreateOrder is a method:
            rpc CreateOrder ( .com.example.orders.CreateOrderRequest ) returns ( .com.example.orders.CreateOrderResponse );
        """.trimIndent()

        val unaryMethod = HttpGrpcReflectionService.parseMethodDescribeOutput(
            dottedMethodName = "com.example.orders.OrderService.CreateOrder",
            describeOutput = unaryDescribe
        )
        assertNotNull(unaryMethod)
        assertEquals("com.example.orders.OrderService/CreateOrder", unaryMethod!!.fullMethodName)
        assertEquals("com.example.orders.CreateOrderRequest", unaryMethod.inputTypeName)
        assertEquals("com.example.orders.CreateOrderResponse", unaryMethod.outputTypeName)
        assertFalse(unaryMethod.clientStreaming)
        assertFalse(unaryMethod.serverStreaming)

        val bidiDescribe = """
            com.example.orders.OrderService.SyncStream is a method:
            rpc SyncStream ( stream .com.example.orders.SyncChunk ) returns ( stream .com.example.orders.SyncAck );
        """.trimIndent()

        val bidiMethod = HttpGrpcReflectionService.parseMethodDescribeOutput(
            dottedMethodName = "com.example.orders.OrderService.SyncStream",
            describeOutput = bidiDescribe
        )
        assertNotNull(bidiMethod)
        assertEquals("com.example.orders.OrderService/SyncStream", bidiMethod!!.fullMethodName)
        assertTrue(bidiMethod.clientStreaming)
        assertTrue(bidiMethod.serverStreaming)

        assertNull(
            HttpGrpcReflectionService.parseMethodDescribeOutput("invalid", "not a method description")
        )
    }

    @Test
    fun `should parse message and enum describe outputs and generate complete JSON payload`() {
        val requestDescribe = """
            com.example.orders.CreateOrderRequest is a message:
            message CreateOrderRequest {
              string customer_id = 1;
              string contact_email = 2;
              .com.example.orders.Priority priority = 3;
              repeated .com.example.orders.LineItem items = 4;
              map<string, int32> quotas = 5;
              .google.protobuf.Timestamp created_at = 6;
            }
        """.trimIndent()

        val lineItemDescribe = """
            com.example.orders.LineItem is a message:
            message LineItem {
              string sku = 1;
              int32 qty = 2;
              bool gift_wrap = 3;
            }
        """.trimIndent()

        val priorityEnumDescribe = """
            com.example.orders.Priority is an enum:
            enum Priority {
              PRIORITY_NORMAL = 0;
              PRIORITY_EXPRESS = 1;
            }
        """.trimIndent()

        val reqMsg = HttpGrpcReflectionService.parseMessageDescribeOutput(
            "com.example.orders.CreateOrderRequest",
            requestDescribe
        )
        val itemMsg = HttpGrpcReflectionService.parseMessageDescribeOutput(
            "com.example.orders.LineItem",
            lineItemDescribe
        )
        val enumValues = HttpGrpcReflectionService.parseEnumDescribeOutput(priorityEnumDescribe)

        assertNotNull(reqMsg)
        assertNotNull(itemMsg)
        assertEquals(6, reqMsg!!.fields.size)
        assertEquals(listOf("PRIORITY_NORMAL", "PRIORITY_EXPRESS"), enumValues)

        val messageCache = mapOf(
            reqMsg.fullName to reqMsg,
            itemMsg!!.fullName to itemMsg
        )
        val enumCache = mapOf(
            "com.example.orders.Priority" to enumValues
        )

        val jsonElement = HttpGrpcReflectionService.buildSampleJsonObject(
            typeName = ".com.example.orders.CreateOrderRequest",
            messageCache = messageCache,
            enumCache = enumCache,
            visited = mutableSetOf(),
            depth = 0
        )

        val formatted = prettyGson.toJson(jsonElement)
        val parsed = JsonParser.parseString(formatted).asJsonObject

        assertEquals("{{\$uuid}}", parsed.get("customer_id").asString)
        assertEquals("user@example.com", parsed.get("contact_email").asString)
        assertEquals("PRIORITY_NORMAL", parsed.get("priority").asString)
        assertEquals("{{\$isoTimestamp}}", parsed.get("created_at").asString)

        val itemsArray = parsed.getAsJsonArray("items")
        assertEquals(1, itemsArray.size())
        val firstItem = itemsArray[0].asJsonObject
        assertEquals("string", firstItem.get("sku").asString)
        assertEquals(0, firstItem.get("qty").asInt)
        assertTrue(firstItem.get("gift_wrap").asBoolean)

        val quotasMap = parsed.getAsJsonObject("quotas")
        assertEquals(0, quotasMap.get("key").asInt)
    }

    @Test
    fun `should safely terminate on cyclic reflected messages without StackOverflowError`() {
        val cyclicDescribe = """
            com.example.tree.Node is a message:
            message Node {
              string label = 1;
              .com.example.tree.Node parent = 2;
              repeated .com.example.tree.Node children = 3;
            }
        """.trimIndent()

        val nodeMsg = HttpGrpcReflectionService.parseMessageDescribeOutput(
            "com.example.tree.Node",
            cyclicDescribe
        )!!

        val jsonElement = HttpGrpcReflectionService.buildSampleJsonObject(
            typeName = "com.example.tree.Node",
            messageCache = mapOf(nodeMsg.fullName to nodeMsg),
            enumCache = emptyMap(),
            visited = mutableSetOf(),
            depth = 0
        )

        val obj = jsonElement.asJsonObject
        assertEquals("string", obj.get("label").asString)
        assertTrue(obj.get("parent").isJsonObject)
        assertEquals(0, obj.getAsJsonObject("parent").size())
        assertEquals(1, obj.getAsJsonArray("children").size())
    }
}
