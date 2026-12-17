package com.example.httpclient

import com.google.gson.JsonParser
import com.google.protobuf.DescriptorProtos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpGrpcReflectionAndCompletionTest {

    @Test
    fun `should parse FileDescriptorProto and build GrpcMethodSpec with sample JSON body`() {
        val statusEnum = DescriptorProtos.EnumDescriptorProto.newBuilder()
            .setName("OrderPriority")
            .addValue(DescriptorProtos.EnumValueDescriptorProto.newBuilder().setName("NORMAL").setNumber(0))
            .addValue(DescriptorProtos.EnumValueDescriptorProto.newBuilder().setName("EXPRESS").setNumber(1))
            .build()

        val itemMessage = DescriptorProtos.DescriptorProto.newBuilder()
            .setName("OrderItem")
            .addField(
                DescriptorProtos.FieldDescriptorProto.newBuilder()
                    .setName("sku")
                    .setNumber(1)
                    .setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_STRING)
            )
            .addField(
                DescriptorProtos.FieldDescriptorProto.newBuilder()
                    .setName("quantity")
                    .setNumber(2)
                    .setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_INT32)
            )
            .build()

        val createOrderReq = DescriptorProtos.DescriptorProto.newBuilder()
            .setName("CreateOrderRequest")
            .addField(
                DescriptorProtos.FieldDescriptorProto.newBuilder()
                    .setName("customer_id")
                    .setJsonName("customerId")
                    .setNumber(1)
                    .setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_STRING)
            )
            .addField(
                DescriptorProtos.FieldDescriptorProto.newBuilder()
                    .setName("priority")
                    .setNumber(2)
                    .setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_ENUM)
                    .setTypeName(".com.example.orders.OrderPriority")
            )
            .addField(
                DescriptorProtos.FieldDescriptorProto.newBuilder()
                    .setName("items")
                    .setNumber(3)
                    .setLabel(DescriptorProtos.FieldDescriptorProto.Label.LABEL_REPEATED)
                    .setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_MESSAGE)
                    .setTypeName(".com.example.orders.OrderItem")
            )
            .build()

        val createOrderResp = DescriptorProtos.DescriptorProto.newBuilder()
            .setName("CreateOrderResponse")
            .addField(
                DescriptorProtos.FieldDescriptorProto.newBuilder()
                    .setName("order_id")
                    .setNumber(1)
                    .setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_STRING)
            )
            .build()

        val serviceProto = DescriptorProtos.ServiceDescriptorProto.newBuilder()
            .setName("OrderService")
            .addMethod(
                DescriptorProtos.MethodDescriptorProto.newBuilder()
                    .setName("CreateOrder")
                    .setInputType(".com.example.orders.CreateOrderRequest")
                    .setOutputType(".com.example.orders.CreateOrderResponse")
                    .setClientStreaming(false)
                    .setServerStreaming(false)
            )
            .addMethod(
                DescriptorProtos.MethodDescriptorProto.newBuilder()
                    .setName("StreamOrderEvents")
                    .setInputType(".com.example.orders.CreateOrderRequest")
                    .setOutputType(".com.example.orders.CreateOrderResponse")
                    .setClientStreaming(false)
                    .setServerStreaming(true)
            )
            .build()

        val fileProto = DescriptorProtos.FileDescriptorProto.newBuilder()
            .setName("orders.proto")
            .setPackage("com.example.orders")
            .addEnumType(statusEnum)
            .addMessageType(itemMessage)
            .addMessageType(createOrderReq)
            .addMessageType(createOrderResp)
            .addService(serviceProto)
            .build()

        val schema = HttpGrpcReflectionService.buildSchemaFromFileProtos(
            authority = "localhost:9090",
            fileProtos = listOf(fileProto)
        )

        assertEquals(2, schema.allMethods.size)

        val createMethod = schema.methodsByFullPath["com.example.orders.OrderService/CreateOrder"]
        assertNotNull(createMethod)
        assertEquals("Unary", createMethod!!.streamingBadge)
        assertEquals("com.example.orders.CreateOrderRequest", createMethod.inputTypeFullName)

        val sampleJsonObj = JsonParser.parseString(createMethod.sampleRequestJson).asJsonObject
        assertEquals("", sampleJsonObj.get("customerId").asString)
        assertEquals("NORMAL", sampleJsonObj.get("priority").asString)
        val firstItem = sampleJsonObj.getAsJsonArray("items")[0].asJsonObject
        assertEquals("", firstItem.get("sku").asString)
        assertEquals(0, firstItem.get("quantity").asInt)

        val streamMethod = schema.methodsByFullPath["com.example.orders.OrderService/StreamOrderEvents"]!!
        assertEquals("Server Stream", streamMethod.streamingBadge)
    }

    @Test
    fun `should parse GRPC line prefixes for method completion`() {
        val ctx1 = HttpGrpcCompletionContributor.parseGrpcLinePrefix(
            "GRPC localhost:9090/com.example.orders.OrderService/Cr",
            lineNumber = 4
        )
        assertNotNull(ctx1)
        assertEquals("localhost:9090", ctx1!!.authority)
        assertEquals("com.example.orders.OrderService/Cr", ctx1.methodPathPrefix)

        val ctx2 = HttpGrpcCompletionContributor.parseGrpcLinePrefix(
            "GRPC grpcs://grpc.prod.internal:443/",
            lineNumber = 10
        )
        assertNotNull(ctx2)
        assertEquals("grpc.prod.internal:443", ctx2!!.authority)
        assertEquals("", ctx2.methodPathPrefix)
        assertTrue(HttpGrpcReflectionService.isTlsTarget("grpcs://grpc.prod.internal:443/"))
        assertFalse(HttpGrpcReflectionService.isTlsTarget("localhost:9090"))

        // Пока не введён '/' после authority — автодополнение пути метода ещё не срабатывает
        assertNull(HttpGrpcCompletionContributor.parseGrpcLinePrefix("GRPC localhost:9090", lineNumber = 1))
    }
}
