package com.example.httpclient

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProtoToHttpConverterTest {

    @Test
    fun `should convert proto3 service with enum, repeated, map, oneof and client streaming`() {
        val protoSpec = """
            syntax = "proto3";
            package com.example.orders;

            import "google/protobuf/timestamp.proto";

            /* Multi-line comment describing OrderStatus */
            enum OrderStatus {
              ORDER_STATUS_NEW = 0;
              ORDER_STATUS_CONFIRMED = 1;
            }

            message OrderItem {
              string sku = 1;
              int32 quantity = 2;
              double unit_price = 3;
            }

            message CreateOrderRequest {
              string customer_id = 1;
              string contact_email = 2;
              OrderStatus status = 3;
              repeated OrderItem items = 4;
              map<string, string> labels = 5;
              google.protobuf.Timestamp scheduled_at = 6;
              oneof delivery_target {
                string pickup_point_code = 7;
                string courier_address = 8;
              }
            }

            message CreateOrderResponse {
              string order_id = 1;
            }

            message StreamEvent {
              string event_type = 1;
              bool is_final = 2;
            }

            message StreamAck {
              int64 received_count = 1;
            }

            service OrderService {
              // Unary RPC
              rpc CreateOrder (CreateOrderRequest) returns (CreateOrderResponse);
              // Client-streaming RPC
              rpc UploadOrderEvents (stream StreamEvent) returns (StreamAck);
            }
        """.trimIndent()

        assertTrue(ProtoToHttpConverter.hasGrpcServices(protoSpec))

        val httpOutput = ProtoToHttpConverter.convert(protoSpec, "orders.proto")

        // 1. Шапка и переменные окружения
        assertTrue(httpOutput.contains("# Generated from Protobuf specification: orders.proto"))
        assertTrue(httpOutput.contains("@grpc_host = localhost:9090"))
        assertTrue(httpOutput.contains("@proto_file = ./orders.proto"))

        // 2. Unary запрос OrderService.CreateOrder
        assertTrue(httpOutput.contains("### OrderService.CreateOrder (CreateOrderRequest -> CreateOrderResponse)"))
        assertTrue(httpOutput.contains("GRPC {{grpc_host}}/com.example.orders.OrderService/CreateOrder"))
        assertTrue(httpOutput.contains("X-Proto-File: {{proto_file}}"))

        // Извлекаем JSON первого запроса и проверяем поля enum, repeated, map, oneof и Timestamp
        val firstSection = httpOutput.substringAfter("### OrderService.CreateOrder")
            .substringBefore("### OrderService.UploadOrderEvents")
        val firstJsonRaw = firstSection.substringAfter("\n\n").trim()
        val firstObj = JsonParser.parseString(firstJsonRaw).asJsonObject

        assertEquals("{{\$uuid}}", firstObj.get("customer_id").asString)
        assertEquals("user@example.com", firstObj.get("contact_email").asString)
        assertEquals("ORDER_STATUS_NEW", firstObj.get("status").asString)
        assertEquals("{{\$isoTimestamp}}", firstObj.get("scheduled_at").asString)

        val itemsArr = firstObj.getAsJsonArray("items")
        assertNotNull(itemsArr)
        assertEquals(1, itemsArr.size())
        val firstItem = itemsArr[0].asJsonObject
        assertEquals("string", firstItem.get("sku").asString)
        assertEquals(0, firstItem.get("quantity").asInt)
        assertEquals(0.0, firstItem.get("unit_price").asDouble, 0.001)

        val labelsObj = firstObj.getAsJsonObject("labels")
        assertNotNull(labelsObj)
        assertEquals("string", labelsObj.get("key").asString)

        // Поля внутри oneof развёрнуты в тело сообщения
        assertEquals("string", firstObj.get("pickup_point_code").asString)
        assertEquals("string", firstObj.get("courier_address").asString)

        // 3. Client-streaming запрос с разделителем '==='
        assertTrue(httpOutput.contains("### OrderService.UploadOrderEvents [Client Stream] (StreamEvent -> StreamAck)"))
        assertTrue(httpOutput.contains("GRPC {{grpc_host}}/com.example.orders.OrderService/UploadOrderEvents"))
        assertTrue(httpOutput.contains("\n===\n"))
    }

    @Test
    fun `should safely terminate on cyclic proto messages without StackOverflowError`() {
        val cyclicProto = """
            syntax = "proto3";
            package tree;

            message TreeNode {
              string title = 1;
              TreeNode parent = 2;
              repeated TreeNode children = 3;
            }

            service TreeService {
              rpc SaveTree (TreeNode) returns (TreeNode);
            }
        """.trimIndent()

        val httpOutput = ProtoToHttpConverter.convert(cyclicProto, "tree.proto")
        val jsonRaw = httpOutput.substringAfter("### TreeService.SaveTree")
            .substringAfter("\n\n")
            .trim()
        val parsed = JsonParser.parseString(jsonRaw).asJsonObject

        assertEquals("string", parsed.get("title").asString)
        assertTrue(parsed.get("parent").isJsonObject)
        assertEquals(0, parsed.getAsJsonObject("parent").size())
        assertEquals(1, parsed.getAsJsonArray("children").size())
    }

    @Test
    fun `should return false from hasGrpcServices for proto files with only messages`() {
        val modelsOnlyProto = """
            syntax = "proto3";
            package models;

            message User {
              string id = 1;
            }
        """.trimIndent()

        assertFalse(ProtoToHttpConverter.hasGrpcServices(modelsOnlyProto))
        val output = ProtoToHttpConverter.convert(modelsOnlyProto, "models.proto")
        assertTrue(output.contains("# No gRPC 'service' definitions found in models.proto."))
    }
}
