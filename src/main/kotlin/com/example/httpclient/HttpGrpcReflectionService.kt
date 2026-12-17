package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.protobuf.ByteString
import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import com.google.protobuf.DescriptorProtos
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientCall
import io.grpc.ClientInterceptor
import io.grpc.ClientInterceptors
import io.grpc.ForwardingClientCall
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import io.grpc.stub.ClientCalls
import io.grpc.stub.StreamObserver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class GrpcMethodSpec(
    val serviceFullName: String,
    val methodName: String,
    val fullPath: String, // e.g. "com.example.OrderService/CreateOrder"
    val inputTypeFullName: String,
    val outputTypeFullName: String,
    val clientStreaming: Boolean,
    val serverStreaming: Boolean,
    val sampleRequestJson: String
) {
    val streamingBadge: String
        get() = when {
            clientStreaming && serverStreaming -> "Bidi Stream"
            clientStreaming -> "Client Stream"
            serverStreaming -> "Server Stream"
            else -> "Unary"
        }
}

data class GrpcReflectionSchemaModel(
    val authority: String,
    val methodsByFullPath: Map<String, GrpcMethodSpec>
) {
    val allMethods: List<GrpcMethodSpec>
        get() = methodsByFullPath.values.toList()
}

object HttpGrpcReflectionService {

    private val REFLECTION_CACHE_KEY =
        Key.create<ConcurrentHashMap<String, GrpcReflectionSchemaModel>>("http.client.ce.grpc.reflection.cache")

    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    private fun getCache(project: Project): ConcurrentHashMap<String, GrpcReflectionSchemaModel> {
        var map = project.getUserData(REFLECTION_CACHE_KEY)
        if (map == null) {
            map = ConcurrentHashMap()
            project.putUserData(REFLECTION_CACHE_KEY, map)
        }
        return map
    }

    fun getSchema(project: Project, rawGrpcUrl: String): GrpcReflectionSchemaModel? {
        val authority = extractAuthority(rawGrpcUrl)
        return getCache(project)[authority.lowercase()] ?: getCache(project).values.firstOrNull()
    }

    fun putSchema(project: Project, schema: GrpcReflectionSchemaModel) {
        getCache(project)[schema.authority.lowercase()] = schema
    }

    internal fun extractAuthority(rawGrpcUrl: String): String {
        val withoutScheme = rawGrpcUrl.trim()
            .removePrefix("grpcs://")
            .removePrefix("grpc://")
            .removePrefix("https://")
            .removePrefix("http://")
        return withoutScheme.substringBefore('/').substringBefore('?').trim()
    }

    internal fun isTlsTarget(rawGrpcUrl: String): Boolean {
        val lower = rawGrpcUrl.trim().lowercase()
        return lower.startsWith("grpcs://") || lower.startsWith("https://") || lower.endsWith(":443")
    }

    /**
     * Асинхронно запрашивает список gRPC-сервисов и методов через Server Reflection (v1 с фоллбэком на v1alpha).
     */
    fun fetchReflectionSchema(
        project: Project,
        request: ParsedHttpRequest,
        onSuccess: ((GrpcReflectionSchemaModel) -> Unit)? = null
    ) {
        val authority = extractAuthority(request.url)
        val useTls = isTlsTarget(request.url)

        object : Task.Backgroundable(project, "Loading gRPC Reflection Schema: $authority", true) {
            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                var channel: ManagedChannel? = null
                try {
                    val host = authority.substringBefore(':')
                    val port = authority.substringAfter(':', "").toIntOrNull() ?: if (useTls) 443 else 9090

                    val builder = NettyChannelBuilder.forAddress(host, port)
                    if (!useTls) {
                        builder.usePlaintext()
                    }
                    channel = builder.build()

                    val interceptedChannel = attachMetadataHeaders(channel, request.headers)

                    val descriptorBytesList = runCatching {
                        queryReflectionFileDescriptors(
                            interceptedChannel,
                            "grpc.reflection.v1.ServerReflection/ServerReflectionInfo"
                        )
                    }.getOrElse {
                        queryReflectionFileDescriptors(
                            interceptedChannel,
                            "grpc.reflection.v1alpha.ServerReflection/ServerReflectionInfo"
                        )
                    }

                    val model = buildSchemaFromFileDescriptorBytes(authority, descriptorBytesList)
                    putSchema(project, model)

                    NotificationGroupManager.getInstance()
                        .getNotificationGroup("HTTP Client CE Notifications")
                        .createNotification(
                            "Loaded gRPC reflection schema from $authority (${model.allMethods.size} methods)",
                            NotificationType.INFORMATION
                        )
                        .notify(project)

                    if (onSuccess != null) {
                        ApplicationManager.getApplication().invokeLater {
                            if (!project.isDisposed) {
                                onSuccess(model)
                            }
                        }
                    }
                } catch (ex: Exception) {
                    NotificationGroupManager.getInstance()
                        .getNotificationGroup("HTTP Client CE Notifications")
                        .createNotification(
                            "gRPC Server Reflection failed ($authority): ${ex.message}",
                            NotificationType.ERROR
                        )
                        .notify(project)
                } finally {
                    channel?.shutdownNow()
                }
            }
        }.queue()
    }

    /**
     * Выполняет двунаправленный вызов ServerReflectionInfo на уровне сырых Protobuf-сообщений
     * (совместим с grpc.reflection.v1 и grpc.reflection.v1alpha без внешних stub-зависимостей).
     */
    private fun queryReflectionFileDescriptors(
        channel: Channel,
        fullMethodName: String
    ): List<ByteArray> {
        val methodDesc = MethodDescriptor.newBuilder<ByteArray, ByteArray>()
            .setType(MethodDescriptor.MethodType.BIDI_STREAMING)
            .setFullMethodName(fullMethodName)
            .setRequestMarshaller(RAW_BYTES_MARSHALLER)
            .setResponseMarshaller(RAW_BYTES_MARSHALLER)
            .build()

        val responsesQueue = java.util.concurrent.LinkedBlockingQueue<Result<ByteArray>>()
        val completed = CompletableFuture<Unit>()

        val requestObserver = ClientCalls.asyncBidiStreamingCall(
            channel.newCall(methodDesc, CallOptions.DEFAULT.withDeadlineAfter(15, TimeUnit.SECONDS)),
            object : StreamObserver<ByteArray> {
                override fun onNext(value: ByteArray) {
                    responsesQueue.offer(Result.success(value))
                }

                override fun onError(t: Throwable) {
                    responsesQueue.offer(Result.failure(t))
                    completed.completeExceptionally(t)
                }

                override fun onCompleted() {
                    completed.complete(Unit)
                }
            }
        )

        // 1. Запрос list_services = "" (поле 7 в ServerReflectionRequest)
        requestObserver.onNext(encodeListServicesRequest())
        val listRespBytes = responsesQueue.poll(10, TimeUnit.SECONDS)?.getOrThrow()
            ?: throw IllegalStateException("Timed out waiting for list_services response")

        val serviceNames = parseListServicesResponse(listRespBytes)
            .filter { !it.startsWith("grpc.reflection.") }

        // 2. Для каждого сервиса запрашиваем file_containing_symbol = serviceName (поле 4)
        val collectedDescriptorBytes = LinkedHashMap<String, ByteArray>()
        for (serviceName in serviceNames) {
            requestObserver.onNext(encodeFileContainingSymbolRequest(serviceName))
            val fdRespBytes = responsesQueue.poll(10, TimeUnit.SECONDS)?.getOrThrow() ?: continue
            for (fdBytes in parseFileDescriptorResponse(fdRespBytes)) {
                val parsed = runCatching { DescriptorProtos.FileDescriptorProto.parseFrom(fdBytes) }.getOrNull()
                val key = parsed?.name?.takeIf { it.isNotEmpty() } ?: fdBytes.contentHashCode().toString()
                collectedDescriptorBytes.putIfAbsent(key, fdBytes)
            }
        }

        runCatching { requestObserver.onCompleted() }
        return collectedDescriptorBytes.values.toList()
    }

    /**
     * Строит модель сервисов, методов и JSON-заготовок тел из списка сериализованных FileDescriptorProto.
     */
    fun buildSchemaFromFileDescriptorBytes(
        authority: String,
        descriptorBytesList: List<ByteArray>
    ): GrpcReflectionSchemaModel {
        val fileProtos = descriptorBytesList.mapNotNull { bytes ->
            runCatching { DescriptorProtos.FileDescriptorProto.parseFrom(bytes) }.getOrNull()
        }
        return buildSchemaFromFileProtos(authority, fileProtos)
    }

    fun buildSchemaFromFileProtos(
        authority: String,
        fileProtos: List<DescriptorProtos.FileDescriptorProto>
    ): GrpcReflectionSchemaModel {
        val messageByFullName = linkedMapOf<String, DescriptorProtos.DescriptorProto>()
        val enumByFullName = linkedMapOf<String, DescriptorProtos.EnumDescriptorProto>()

        fun indexNestedTypes(
            prefix: String,
            msg: DescriptorProtos.DescriptorProto
        ) {
            val fullName = "$prefix.${msg.name}"
            messageByFullName[fullName] = msg
            for (nestedEnum in msg.enumTypeList) {
                enumByFullName["$fullName.${nestedEnum.name}"] = nestedEnum
            }
            for (nestedMsg in msg.nestedTypeList) {
                if (!nestedMsg.options.mapEntry) {
                    indexNestedTypes(fullName, nestedMsg)
                }
            }
        }

        for (file in fileProtos) {
            val pkgPrefix = if (file.hasPackage() && file.`package`.isNotEmpty()) ".${file.`package`}" else ""
            for (e in file.enumTypeList) {
                enumByFullName["$pkgPrefix.${e.name}"] = e
            }
            for (m in file.messageTypeList) {
                indexNestedTypes(pkgPrefix, m)
            }
        }

        val methodsMap = linkedMapOf<String, GrpcMethodSpec>()
        for (file in fileProtos) {
            val pkg = if (file.hasPackage() && file.`package`.isNotEmpty()) file.`package` else ""
            for (svc in file.serviceList) {
                val serviceFullName = if (pkg.isEmpty()) svc.name else "$pkg.${svc.name}"
                if (serviceFullName.startsWith("grpc.reflection.")) continue

                for (method in svc.methodList) {
                    val fullPath = "$serviceFullName/${method.name}"
                    val inType = method.inputType
                    val outType = method.outputType
                    val sampleJson = generateSampleJsonForMessage(
                        typeFullName = inType,
                        messageMap = messageByFullName,
                        enumMap = enumByFullName,
                        visitedTypes = mutableSetOf()
                    )

                    methodsMap[fullPath] = GrpcMethodSpec(
                        serviceFullName = serviceFullName,
                        methodName = method.name,
                        fullPath = fullPath,
                        inputTypeFullName = inType.removePrefix("."),
                        outputTypeFullName = outType.removePrefix("."),
                        clientStreaming = method.clientStreaming,
                        serverStreaming = method.serverStreaming,
                        sampleRequestJson = sampleJson
                    )
                }
            }
        }

        return GrpcReflectionSchemaModel(
            authority = authority,
            methodsByFullPath = methodsMap
        )
    }

    /**
     * Рекурсивно генерирует JSON-пример входного сообщения Protobuf по его DescriptorProto.
     */
    internal fun generateSampleJsonForMessage(
        typeFullName: String,
        messageMap: Map<String, DescriptorProtos.DescriptorProto>,
        enumMap: Map<String, DescriptorProtos.EnumDescriptorProto>,
        visitedTypes: MutableSet<String>
    ): String {
        val normalizedKey = if (typeFullName.startsWith(".")) typeFullName else ".$typeFullName"
        val msgProto = messageMap[normalizedKey] ?: return "{\n  \n}"
        val objMap = buildSampleMapForDescriptor(msgProto, normalizedKey, messageMap, enumMap, visitedTypes)
        return prettyGson.toJson(objMap)
    }

    private fun buildSampleMapForDescriptor(
        msgProto: DescriptorProtos.DescriptorProto,
        currentFullName: String,
        messageMap: Map<String, DescriptorProtos.DescriptorProto>,
        enumMap: Map<String, DescriptorProtos.EnumDescriptorProto>,
        visitedTypes: MutableSet<String>
    ): Map<String, Any?> {
        if (!visitedTypes.add(currentFullName)) {
            return emptyMap()
        }

        val mapEntries = msgProto.nestedTypeList
            .filter { it.options.mapEntry }
            .associateBy { "$currentFullName.${it.name}" }

        val result = linkedMapOf<String, Any?>()
        for (field in msgProto.fieldList) {
            val jsonFieldName = if (field.hasJsonName() && field.jsonName.isNotEmpty()) {
                field.jsonName
            } else {
                field.name
            }

            val isRepeated = field.label == DescriptorProtos.FieldDescriptorProto.Label.LABEL_REPEATED
            val mapEntryProto = mapEntries[field.typeName]
            if (isRepeated && mapEntryProto != null) {
                val valField = mapEntryProto.fieldList.firstOrNull { it.number == 2 }
                val sampleVal = if (valField != null) {
                    sampleValueForField(valField, messageMap, enumMap, visitedTypes)
                } else {
                    ""
                }
                result[jsonFieldName] = mapOf("key" to sampleVal)
                continue
            }

            val singleSample = sampleValueForField(field, messageMap, enumMap, visitedTypes)
            result[jsonFieldName] = if (isRepeated) listOf(singleSample) else singleSample
        }

        visitedTypes.remove(currentFullName)
        return result
    }

    private fun sampleValueForField(
        field: DescriptorProtos.FieldDescriptorProto,
        messageMap: Map<String, DescriptorProtos.DescriptorProto>,
        enumMap: Map<String, DescriptorProtos.EnumDescriptorProto>,
        visitedTypes: MutableSet<String>
    ): Any? {
        return when (field.type) {
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_BOOL -> false
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_INT32,
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_UINT32,
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_SINT32,
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_FIXED32,
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_SFIXED32,
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_INT64,
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_UINT64,
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_SINT64,
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_FIXED64,
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_SFIXED64 -> 0
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_FLOAT,
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_DOUBLE -> 0.0
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_BYTES -> ""
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_ENUM -> {
                val enumProto = enumMap[field.typeName]
                enumProto?.valueList?.firstOrNull()?.name ?: "UNSPECIFIED"
            }
            DescriptorProtos.FieldDescriptorProto.Type.TYPE_MESSAGE -> {
                when (field.typeName) {
                    ".google.protobuf.Timestamp" -> "2026-01-01T00:00:00Z"
                    ".google.protobuf.Duration" -> "1.0s"
                    ".google.protobuf.StringValue" -> ""
                    ".google.protobuf.Int32Value", ".google.protobuf.Int64Value" -> 0
                    ".google.protobuf.BoolValue" -> false
                    else -> {
                        val nestedProto = messageMap[field.typeName]
                        if (nestedProto != null) {
                            buildSampleMapForDescriptor(nestedProto, field.typeName, messageMap, enumMap, visitedTypes)
                        } else {
                            emptyMap<String, Any>()
                        }
                    }
                }
            }
            else -> ""
        }
    }

    // ==================== Кодирование/декодирование Protobuf ServerReflection ====================

    private fun encodeListServicesRequest(): ByteArray {
        val baos = ByteArrayOutputStream()
        val out = CodedOutputStream.newInstance(baos)
        // field 7: string list_services = 7;
        out.writeString(7, "")
        out.flush()
        return baos.toByteArray()
    }

    private fun encodeFileContainingSymbolRequest(symbol: String): ByteArray {
        val baos = ByteArrayOutputStream()
        val out = CodedOutputStream.newInstance(baos)
        // field 4: string file_containing_symbol = 4;
        out.writeString(4, symbol)
        out.flush()
        return baos.toByteArray()
    }

    private fun parseListServicesResponse(responseBytes: ByteArray): List<String> {
        val input = CodedInputStream.newInstance(responseBytes)
        val services = mutableListOf<String>()
        while (!input.isAtEnd) {
            val tag = input.readTag()
            val fieldNumber = tag ushr 3
            when (fieldNumber) {
                // field 6: ListServiceResponse list_services_response = 6;
                6 -> {
                    val subBytes = input.readByteArray()
                    val subIn = CodedInputStream.newInstance(subBytes)
                    while (!subIn.isAtEnd) {
                        val subTag = subIn.readTag()
                        if ((subTag ushr 3) == 1) {
                            val svcBytes = subIn.readByteArray()
                            val svcIn = CodedInputStream.newInstance(svcBytes)
                            while (!svcIn.isAtEnd) {
                                val svcTag = svcIn.readTag()
                                if ((svcTag ushr 3) == 1) {
                                    services.add(svcIn.readString())
                                } else {
                                    svcIn.skipField(svcTag)
                                }
                            }
                        } else {
                            subIn.skipField(subTag)
                        }
                    }
                }
                // field 7: ErrorResponse error_response = 7;
                7 -> {
                    val errMsg = extractErrorMessage(input.readByteArray())
                    throw IllegalStateException("ServerReflection error: $errMsg")
                }
                else -> input.skipField(tag)
            }
        }
        return services
    }

    private fun parseFileDescriptorResponse(responseBytes: ByteArray): List<ByteArray> {
        val input = CodedInputStream.newInstance(responseBytes)
        val result = mutableListOf<ByteArray>()
        while (!input.isAtEnd) {
            val tag = input.readTag()
            val fieldNumber = tag ushr 3
            when (fieldNumber) {
                // field 4: FileDescriptorResponse file_descriptor_response = 4;
                4 -> {
                    val subBytes = input.readByteArray()
                    val subIn = CodedInputStream.newInstance(subBytes)
                    while (!subIn.isAtEnd) {
                        val subTag = subIn.readTag()
                        if ((subTag ushr 3) == 1) {
                            result.add(subIn.readByteArray())
                        } else {
                            subIn.skipField(subTag)
                        }
                    }
                }
                else -> input.skipField(tag)
            }
        }
        return result
    }

    private fun extractErrorMessage(errBytes: ByteArray): String {
        val input = CodedInputStream.newInstance(errBytes)
        while (!input.isAtEnd) {
            val tag = input.readTag()
            if ((tag ushr 3) == 2) return input.readString()
            input.skipField(tag)
        }
        return "Unknown reflection error"
    }

    private fun attachMetadataHeaders(channel: Channel, headers: Map<String, String>): Channel {
        if (headers.isEmpty()) return channel
        val interceptor = object : ClientInterceptor {
            override fun <ReqT, RespT> interceptCall(
                method: MethodDescriptor<ReqT, RespT>,
                callOptions: CallOptions,
                next: Channel
            ): ClientCall<ReqT, RespT> {
                return object : ForwardingClientCall.SimpleForwardingClientCall<ReqT, RespT>(
                    next.newCall(method, callOptions)
                ) {
                    override fun start(responseListener: Listener<RespT>, headersMetadata: Metadata) {
                        for ((k, v) in headers) {
                            if (k.startsWith(":")) continue
                            val key = Metadata.Key.of(k, Metadata.ASCII_STRING_MARSHALLER)
                            headersMetadata.put(key, v)
                        }
                        super.start(responseListener, headersMetadata)
                    }
                }
            }
        }
        return ClientInterceptors.intercept(channel, interceptor)
    }

    private val RAW_BYTES_MARSHALLER = object : MethodDescriptor.Marshaller<ByteArray> {
        override fun stream(value: ByteArray): InputStream = ByteArrayInputStream(value)
        override fun parse(stream: InputStream): ByteArray = stream.readAllBytes()
    }
}

