package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

object ProtoToHttpConverter {

    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    private data class ProtoRpcMethod(
        val name: String,
        val inputType: String,
        val outputType: String,
        val clientStreaming: Boolean,
        val serverStreaming: Boolean
    )

    private data class ProtoServiceDef(
        val name: String,
        val methods: List<ProtoRpcMethod>
    )

    private data class ProtoFieldDef(
        val name: String,
        val typeName: String,
        val isRepeated: Boolean,
        val isMap: Boolean,
        val mapValueType: String? = null
    )

    private data class ProtoMessageDef(
        val name: String,
        val fullName: String,
        val fields: List<ProtoFieldDef>
    )

    private data class ProtoEnumDef(
        val name: String,
        val fullName: String,
        val values: List<String>
    )

    private data class ParsedProtoSchema(
        val packageName: String?,
        val services: List<ProtoServiceDef>,
        val messagesByFullName: Map<String, ProtoMessageDef>,
        val messagesByShortName: Map<String, ProtoMessageDef>,
        val enumsByFullName: Map<String, ProtoEnumDef>,
        val enumsByShortName: Map<String, ProtoEnumDef>
    )

    /**
     * Проверяет, содержит ли текст объявление Protobuf service/rpc
     */
    fun hasGrpcServices(rawProto: String): Boolean {
        val cleaned = stripComments(rawProto)
        return Regex("""\bservice\s+[A-Za-z_][A-Za-z0-9_]*\s*\{""").containsMatchIn(cleaned) &&
            Regex("""\brpc\s+[A-Za-z_][A-Za-z0-9_]*\s*\(""").containsMatchIn(cleaned)
    }

    /**
     * Конвертирует содержимое .proto файла в готовый набор gRPC запросов для .http файла
     */
    fun convert(rawProto: String, protoFileName: String = "service.proto"): String {
        val cleaned = stripComments(rawProto)
        val schema = parseSchema(cleaned)

        val pkgPrefix = schema.packageName?.takeIf { it.isNotBlank() }?.let { "$it." }.orEmpty()

        return buildString {
            appendLine("# Generated from Protobuf specification: $protoFileName")
            appendLine("@grpc_host = localhost:9090")
            appendLine("@proto_file = ./$protoFileName")
            appendLine()

            if (schema.services.isEmpty()) {
                appendLine("# No gRPC 'service' definitions found in $protoFileName.")
                return@buildString
            }

            for (service in schema.services) {
                val fullServiceName = "$pkgPrefix${service.name}"

                for (rpc in service.methods) {
                    val streamingTag = when {
                        rpc.clientStreaming && rpc.serverStreaming -> " [Bidi Stream]"
                        rpc.clientStreaming -> " [Client Stream]"
                        rpc.serverStreaming -> " [Server Stream]"
                        else -> ""
                    }

                    appendLine("### ${service.name}.${rpc.name}$streamingTag (${rpc.inputType} -> ${rpc.outputType})")
                    appendLine("GRPC {{grpc_host}}/$fullServiceName/${rpc.name}")
                    appendLine("X-Proto-File: {{proto_file}}")
                    appendLine("Authorization: Bearer {{auth_token}}")
                    appendLine()

                    val sampleJson = buildSampleMessageJson(
                        typeName = rpc.inputType,
                        schema = schema,
                        visitedTypes = mutableSetOf(),
                        depth = 0
                    )
                    val formattedJson = prettyGson.toJson(sampleJson)
                    appendLine(formattedJson)

                    if (rpc.clientStreaming) {
                        appendLine("===")
                        appendLine(formattedJson)
                    }
                    appendLine()
                }
            }
        }.trimEnd() + "\n"
    }

    // =========================================================================
    // Парсинг .proto (package, service, rpc, message, enum)
    // =========================================================================

    private fun stripComments(source: String): String {
        val withoutBlockComments = source.replace(Regex("/\\*[\\s\\S]*?\\*/"), " ")
        return withoutBlockComments.lines().joinToString("\n") { line ->
            val idx = line.indexOf("//")
            if (idx == -1) line else line.substring(0, idx)
        }
    }

    private fun parseSchema(cleaned: String): ParsedProtoSchema {
        val packageMatch = Regex("""\bpackage\s+([A-Za-z0-9_.]+)\s*;""").find(cleaned)
        val packageName = packageMatch?.groupValues?.get(1)

        val services = mutableListOf<ProtoServiceDef>()
        val messagesByFull = linkedMapOf<String, ProtoMessageDef>()
        val messagesByShort = linkedMapOf<String, ProtoMessageDef>()
        val enumsByFull = linkedMapOf<String, ProtoEnumDef>()
        val enumsByShort = linkedMapOf<String, ProtoEnumDef>()

        // Обходим верхнеуровневые блоки service / message / enum
        val topBlockRegex = Regex("""\b(service|message|enum)\s+([A-Za-z_][A-Za-z0-9_]*)\s*\{""")
        var searchPos = 0
        while (searchPos < cleaned.length) {
            val match = topBlockRegex.find(cleaned, searchPos) ?: break
            val kind = match.groupValues[1]
            val name = match.groupValues[2]
            val openBraceIdx = match.range.last
            val closeBraceIdx = findMatchingClosingBrace(cleaned, openBraceIdx)
            if (closeBraceIdx == -1) break

            val blockBody = cleaned.substring(openBraceIdx + 1, closeBraceIdx)
            when (kind) {
                "service" -> {
                    val methods = parseServiceMethods(blockBody)
                    services.add(ProtoServiceDef(name = name, methods = methods))
                }
                "message" -> {
                    parseMessageRecursive(
                        name = name,
                        parentPrefix = packageName,
                        body = blockBody,
                        messagesByFull = messagesByFull,
                        messagesByShort = messagesByShort,
                        enumsByFull = enumsByFull,
                        enumsByShort = enumsByShort
                    )
                }
                "enum" -> {
                    val enumDef = parseEnum(name, packageName, blockBody)
                    enumsByFull[enumDef.fullName] = enumDef
                    enumsByShort.putIfAbsent(enumDef.name, enumDef)
                }
            }
            searchPos = closeBraceIdx + 1
        }

        return ParsedProtoSchema(
            packageName = packageName,
            services = services,
            messagesByFullName = messagesByFull,
            messagesByShortName = messagesByShort,
            enumsByFullName = enumsByFull,
            enumsByShortName = enumsByShort
        )
    }

    private fun parseServiceMethods(serviceBody: String): List<ProtoRpcMethod> {
        val rpcRegex = Regex(
            """\brpc\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(\s*(stream\s+)?([.A-Za-z0-9_]+)\s*\)\s*returns\s*\(\s*(stream\s+)?([.A-Za-z0-9_]+)\s*\)"""
        )
        return rpcRegex.findAll(serviceBody).map { m ->
            ProtoRpcMethod(
                name = m.groupValues[1],
                clientStreaming = m.groupValues[2].isNotBlank(),
                inputType = m.groupValues[3].trimStart('.'),
                serverStreaming = m.groupValues[4].isNotBlank(),
                outputType = m.groupValues[5].trimStart('.')
            )
        }.toList()
    }

    private fun parseMessageRecursive(
        name: String,
        parentPrefix: String?,
        body: String,
        messagesByFull: MutableMap<String, ProtoMessageDef>,
        messagesByShort: MutableMap<String, ProtoMessageDef>,
        enumsByFull: MutableMap<String, ProtoEnumDef>,
        enumsByShort: MutableMap<String, ProtoEnumDef>
    ) {
        val fullName = if (parentPrefix.isNullOrBlank()) name else "$parentPrefix.$name"

        // Сначала извлекаем вложенные message и enum, удаляя их блоки из тела текущего сообщения
        val strippedForFields = StringBuilder()
        val nestedRegex = Regex("""\b(message|enum|oneof)\s+([A-Za-z_][A-Za-z0-9_]*)\s*\{""")
        var cursor = 0

        while (cursor < body.length) {
            val match = nestedRegex.find(body, cursor)
            if (match == null) {
                strippedForFields.append(body.substring(cursor))
                break
            }
            strippedForFields.append(body.substring(cursor, match.range.first))

            val nestedKind = match.groupValues[1]
            val nestedName = match.groupValues[2]
            val openIdx = match.range.last
            val closeIdx = findMatchingClosingBrace(body, openIdx)
            if (closeIdx == -1) {
                strippedForFields.append(body.substring(match.range.first))
                break
            }

            val nestedBody = body.substring(openIdx + 1, closeIdx)
            when (nestedKind) {
                "message" -> parseMessageRecursive(
                    name = nestedName,
                    parentPrefix = fullName,
                    body = nestedBody,
                    messagesByFull = messagesByFull,
                    messagesByShort = messagesByShort,
                    enumsByFull = enumsByFull,
                    enumsByShort = enumsByShort
                )
                "enum" -> {
                    val enumDef = parseEnum(nestedName, fullName, nestedBody)
                    enumsByFull[enumDef.fullName] = enumDef
                    enumsByShort.putIfAbsent(enumDef.name, enumDef)
                }
                "oneof" -> {
                    // Поля внутри oneof разворачиваем на уровень родительского message
                    strippedForFields.append('\n').append(nestedBody).append('\n')
                }
            }
            cursor = closeIdx + 1
        }

        val fields = parseMessageFields(strippedForFields.toString())
        val msgDef = ProtoMessageDef(name = name, fullName = fullName, fields = fields)
        messagesByFull[fullName] = msgDef
        messagesByShort.putIfAbsent(name, msgDef)
    }

    private fun parseEnum(name: String, parentPrefix: String?, body: String): ProtoEnumDef {
        val fullName = if (parentPrefix.isNullOrBlank()) name else "$parentPrefix.$name"
        val valueRegex = Regex("""\b([A-Za-z_][A-Za-z0-9_]*)\s*=\s*-?\d+""")
        val values = valueRegex.findAll(body)
            .map { it.groupValues[1] }
            .filterNot { it == "option" }
            .toList()
        return ProtoEnumDef(name = name, fullName = fullName, values = values)
    }

    private fun parseMessageFields(fieldsSection: String): List<ProtoFieldDef> {
        val fields = mutableListOf<ProtoFieldDef>()

        // Разбираем statement'ы, оканчивающиеся на ';'
        for (rawStmt in fieldsSection.split(';')) {
            val stmt = rawStmt.trim()
            if (stmt.isEmpty()) continue
            if (stmt.startsWith("option ") || stmt.startsWith("reserved ") || stmt.startsWith("extensions ")) {
                continue
            }

            // Формат map<KeyType, ValueType> field_name = N [options]
            val mapMatch = Regex("""^map\s*<\s*([^,>]+)\s*,\s*([^>]+)\s*>\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*\d+""").find(stmt)
            if (mapMatch != null) {
                val valType = mapMatch.groupValues[2].trim().trimStart('.')
                val fieldName = mapMatch.groupValues[3].trim()
                fields.add(
                    ProtoFieldDef(
                        name = fieldName,
                        typeName = "map",
                        isRepeated = false,
                        isMap = true,
                        mapValueType = valType
                    )
                )
                continue
            }

            // Обычное поле: [repeated|optional|required] TypeName field_name = N [options]
            val fieldMatch = Regex(
                """^(?:(repeated|optional|required)\s+)?([.A-Za-z0-9_]+)\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*\d+"""
            ).find(stmt)
            if (fieldMatch != null) {
                val label = fieldMatch.groupValues[1]
                val typeName = fieldMatch.groupValues[2].trimStart('.')
                val fieldName = fieldMatch.groupValues[3]
                fields.add(
                    ProtoFieldDef(
                        name = fieldName,
                        typeName = typeName,
                        isRepeated = label == "repeated",
                        isMap = false
                    )
                )
            }
        }
        return fields
    }

    private fun findMatchingClosingBrace(text: String, openBraceIdx: Int): Int {
        var depth = 0
        for (i in openBraceIdx until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    // =========================================================================
    // Генерация примеров JSON для Protobuf-сообщений и типов
    // =========================================================================

    private fun buildSampleMessageJson(
        typeName: String,
        schema: ParsedProtoSchema,
        visitedTypes: MutableSet<String>,
        depth: Int
    ): JsonElement {
        if (depth > 6) return JsonObject()

        val msgDef = resolveMessage(typeName, schema)
        if (msgDef == null) {
            return buildSampleScalarOrWellKnown(typeName, fieldNameHint = "")
        }

        if (!visitedTypes.add(msgDef.fullName)) {
            return JsonObject()
        }

        val obj = JsonObject()
        for (field in msgDef.fields) {
            val sampleValue = when {
                field.isMap -> {
                    val mapObj = JsonObject()
                    val vType = field.mapValueType ?: "string"
                    mapObj.add("key", buildFieldValue(vType, field.name, schema, visitedTypes, depth + 1))
                    mapObj
                }
                field.isRepeated -> {
                    JsonArray().apply {
                        add(buildFieldValue(field.typeName, field.name, schema, visitedTypes, depth + 1))
                    }
                }
                else -> buildFieldValue(field.typeName, field.name, schema, visitedTypes, depth + 1)
            }
            obj.add(field.name, sampleValue)
        }

        visitedTypes.remove(msgDef.fullName)
        return obj
    }

    private fun buildFieldValue(
        typeName: String,
        fieldNameHint: String,
        schema: ParsedProtoSchema,
        visitedTypes: MutableSet<String>,
        depth: Int
    ): JsonElement {
        val enumDef = resolveEnum(typeName, schema)
        if (enumDef != null) {
            val firstVal = enumDef.values.firstOrNull() ?: "UNKNOWN"
            return JsonPrimitive(firstVal)
        }

        val nestedMsg = resolveMessage(typeName, schema)
        if (nestedMsg != null) {
            return buildSampleMessageJson(nestedMsg.fullName, schema, visitedTypes, depth)
        }

        return buildSampleScalarOrWellKnown(typeName, fieldNameHint)
    }

    private fun resolveMessage(typeName: String, schema: ParsedProtoSchema): ProtoMessageDef? {
        val clean = typeName.trimStart('.')
        schema.messagesByFullName[clean]?.let { return it }
        val pkg = schema.packageName
        if (!pkg.isNullOrBlank()) {
            schema.messagesByFullName["$pkg.$clean"]?.let { return it }
        }
        val shortName = clean.substringAfterLast('.')
        return schema.messagesByShortName[shortName]
    }

    private fun resolveEnum(typeName: String, schema: ParsedProtoSchema): ProtoEnumDef? {
        val clean = typeName.trimStart('.')
        schema.enumsByFullName[clean]?.let { return it }
        val pkg = schema.packageName
        if (!pkg.isNullOrBlank()) {
            schema.enumsByFullName["$pkg.$clean"]?.let { return it }
        }
        val shortName = clean.substringAfterLast('.')
        return schema.enumsByShortName[shortName]
    }

    private fun buildSampleScalarOrWellKnown(typeName: String, fieldNameHint: String): JsonElement {
        val lowerHint = fieldNameHint.lowercase()
        return when (typeName) {
            "google.protobuf.Empty" -> JsonObject()
            "google.protobuf.Timestamp" -> JsonPrimitive("{{\$isoTimestamp}}")
            "google.protobuf.Duration" -> JsonPrimitive("5.000s")
            "google.protobuf.BoolValue" -> JsonPrimitive(true)
            "google.protobuf.Int32Value", "google.protobuf.UInt32Value" -> JsonPrimitive(1)
            "google.protobuf.Int64Value", "google.protobuf.UInt64Value" -> JsonPrimitive("1")
            "google.protobuf.FloatValue", "google.protobuf.DoubleValue" -> JsonPrimitive(0.0)
            "google.protobuf.StringValue" -> JsonPrimitive("string")

            "bool" -> JsonPrimitive(true)
            "int32", "uint32", "sint32", "fixed32", "sfixed32" -> JsonPrimitive(0)
            "int64", "uint64", "sint64", "fixed64", "sfixed64" -> JsonPrimitive("0")
            "float", "double" -> JsonPrimitive(0.0)
            "bytes" -> JsonPrimitive("SGVsbG8=")
            "string" -> when {
                lowerHint == "id" || lowerHint.endsWith("_id") || lowerHint.endsWith("id") -> JsonPrimitive("{{\$uuid}}")
                lowerHint.contains("email") -> JsonPrimitive("user@example.com")
                lowerHint.contains("url") || lowerHint.contains("uri") -> JsonPrimitive("https://example.com")
                else -> JsonPrimitive("string")
            }
            else -> JsonObject()
        }
    }
}
