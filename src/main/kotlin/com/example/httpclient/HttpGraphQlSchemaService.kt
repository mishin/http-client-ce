package com.example.httpclient

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

data class GraphQlArgDef(
    val name: String,
    val typeDisplay: String,
    val isRequired: Boolean,
    val defaultValue: String? = null
)

data class GraphQlFieldDef(
    val name: String,
    val returnTypeName: String,
    val returnTypeDisplay: String,
    val args: List<GraphQlArgDef> = emptyList(),
    val description: String? = null,
    val isDeprecated: Boolean = false
)

data class GraphQlTypeDef(
    val name: String,
    val kind: String, // OBJECT, INTERFACE, UNION, ENUM, INPUT_OBJECT, SCALAR
    val fields: Map<String, GraphQlFieldDef> = emptyMap(),
    val inputFields: Map<String, GraphQlArgDef> = emptyMap(),
    val enumValues: List<String> = emptyList(),
    val possibleTypes: List<String> = emptyList()
)

data class GraphQlSchemaModel(
    val endpointUrl: String,
    val queryTypeName: String?,
    val mutationTypeName: String?,
    val subscriptionTypeName: String?,
    val types: Map<String, GraphQlTypeDef>
) {
    fun getRootType(operationKind: String): GraphQlTypeDef? {
        val rootName = when (operationKind.lowercase()) {
            "mutation" -> mutationTypeName
            "subscription" -> subscriptionTypeName
            else -> queryTypeName
        } ?: return null
        return types[rootName]
    }

    /**
     * Проходит по цепочке вложенных полей от корневой операции (например, ["orders", "items"])
     * и возвращает целевой GraphQlTypeDef на текущем уровне вложенности.
     */
    fun resolveTypeAtPath(operationKind: String, fieldPath: List<String>): GraphQlTypeDef? {
        var currentType: GraphQlTypeDef = getRootType(operationKind) ?: return null
        for (segment in fieldPath) {
            val cleanSegment = segment.substringAfter(':').trim()
            if (cleanSegment.isEmpty()) continue

            val fieldDef = currentType.fields[cleanSegment] ?: return null
            currentType = types[fieldDef.returnTypeName] ?: return null
        }
        return currentType
    }
}

object HttpGraphQlSchemaService {

    private val SCHEMA_CACHE_KEY =
        Key.create<ConcurrentHashMap<String, GraphQlSchemaModel>>("http.client.ce.graphql.schema.cache")

    private val gson = Gson()

    const val STANDARD_INTROSPECTION_QUERY = """
        query IntrospectionQuery {
          __schema {
            queryType { name }
            mutationType { name }
            subscriptionType { name }
            types {
              kind
              name
              description
              fields(includeDeprecated: true) {
                name
                description
                isDeprecated
                args {
                  name
                  defaultValue
                  type { ...TypeRef }
                }
                type { ...TypeRef }
              }
              inputFields {
                name
                defaultValue
                type { ...TypeRef }
              }
              interfaces { name }
              enumValues(includeDeprecated: true) { name }
              possibleTypes { name }
            }
          }
        }

        fragment TypeRef on __Type {
          kind
          name
          ofType {
            kind
            name
            ofType {
              kind
              name
              ofType {
                kind
                name
                ofType {
                  kind
                  name
                  ofType {
                    kind
                    name
                  }
                }
              }
            }
          }
        }
    """

    private fun getCache(project: Project): ConcurrentHashMap<String, GraphQlSchemaModel> {
        var map = project.getUserData(SCHEMA_CACHE_KEY)
        if (map == null) {
            map = ConcurrentHashMap()
            project.putUserData(SCHEMA_CACHE_KEY, map)
        }
        return map
    }

    fun getSchema(project: Project, endpointUrl: String): GraphQlSchemaModel? {
        val key = normalizeEndpointKey(endpointUrl)
        return getCache(project)[key] ?: getCache(project).values.firstOrNull()
    }

    fun putSchema(project: Project, schema: GraphQlSchemaModel) {
        getCache(project)[normalizeEndpointKey(schema.endpointUrl)] = schema
    }

    internal fun normalizeEndpointKey(rawUrl: String): String =
        rawUrl.trim().substringBefore('?').trimEnd('/').lowercase()

    /**
     * Асинхронно загружает GraphQL-схему по Introspection в фоновом потоке.
     */
    fun fetchIntrospectionSchema(
        project: Project,
        request: ParsedHttpRequest,
        onSuccess: ((GraphQlSchemaModel) -> Unit)? = null
    ) {
        object : Task.Backgroundable(project, "Loading GraphQL Schema: ${request.url}", true) {
            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    val settings = HttpClientSettingsState.getInstance()
                    val payloadObj = JsonObject().apply {
                        addProperty("query", STANDARD_INTROSPECTION_QUERY.trimIndent())
                        addProperty("operationName", "IntrospectionQuery")
                    }

                    val clientBuilder = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(settings.connectTimeoutSeconds.coerceAtLeast(1).toLong()))
                        .followRedirects(HttpClient.Redirect.NORMAL)

                    val reqBuilder = HttpRequest.newBuilder()
                        .uri(URI.create(request.url.trim()))
                        .timeout(Duration.ofSeconds(settings.readTimeoutSeconds.coerceAtLeast(1).toLong()))
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(payloadObj), StandardCharsets.UTF_8))

                    for ((k, v) in request.headers) {
                        if (k.equals("Content-Type", ignoreCase = true) || k.equals("Content-Length", ignoreCase = true)) {
                            continue
                        }
                        reqBuilder.header(k, v)
                    }

                    val response = clientBuilder.build().send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                    if (response.statusCode() !in 200..299) {
                        throw IllegalStateException("HTTP ${response.statusCode()}: ${response.body().take(300)}")
                    }

                    val model = parseIntrospectionResponse(request.url, response.body())
                    putSchema(project, model)

                    val userTypesCount = model.types.keys.count { !it.startsWith("__") }
                    NotificationGroupManager.getInstance()
                        .getNotificationGroup("HTTP Client CE Notifications")
                        .createNotification(
                            "Loaded GraphQL schema from ${request.url} ($userTypesCount types)",
                            NotificationType.INFORMATION
                        )
                        .notify(project)

                    if (onSuccess != null) {
                        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
                            if (!project.isDisposed) {
                                onSuccess(model)
                            }
                        }
                    }
                } catch (ex: Exception) {
                    NotificationGroupManager.getInstance()
                        .getNotificationGroup("HTTP Client CE Notifications")
                        .createNotification(
                            "GraphQL Introspection failed: ${ex.message}",
                            NotificationType.ERROR
                        )
                        .notify(project)
                }
            }
        }.queue()
    }

    /**
     * Разбирает JSON-ответ на IntrospectionQuery в структурированную модель GraphQlSchemaModel.
     */
    fun parseIntrospectionResponse(endpointUrl: String, rawJson: String): GraphQlSchemaModel {
        val root = JsonParser.parseString(rawJson).asJsonObject
        if (root.has("errors") && root.get("errors").isJsonArray && root.getAsJsonArray("errors").size() > 0) {
            val firstErr = root.getAsJsonArray("errors")[0].asJsonObject
            val msg = firstErr.get("message")?.asString ?: "Unknown GraphQL introspection error"
            throw IllegalStateException(msg)
        }

        val dataObj = root.getAsJsonObject("data")
            ?: throw IllegalStateException("Missing 'data' object in GraphQL introspection response")
        val schemaObj = dataObj.getAsJsonObject("__schema")
            ?: throw IllegalStateException("Missing '__schema' object in GraphQL introspection response")

        val queryTypeName = schemaObj.get("queryType")?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("name")?.takeIf { it.isJsonPrimitive }?.asString
        val mutationTypeName = schemaObj.get("mutationType")?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("name")?.takeIf { it.isJsonPrimitive }?.asString
        val subscriptionTypeName = schemaObj.get("subscriptionType")?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("name")?.takeIf { it.isJsonPrimitive }?.asString

        val typesMap = linkedMapOf<String, GraphQlTypeDef>()
        val typesArray = schemaObj.getAsJsonArray("types") ?: return GraphQlSchemaModel(
            endpointUrl = endpointUrl,
            queryTypeName = queryTypeName,
            mutationTypeName = mutationTypeName,
            subscriptionTypeName = subscriptionTypeName,
            types = emptyMap()
        )

        for (typeEl in typesArray) {
            if (!typeEl.isJsonObject) continue
            val tObj = typeEl.asJsonObject
            val typeName = tObj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            val kind = tObj.get("kind")?.takeIf { it.isJsonPrimitive }?.asString ?: "OBJECT"

            val fieldsMap = linkedMapOf<String, GraphQlFieldDef>()
            tObj.get("fields")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { fEl ->
                if (!fEl.isJsonObject) return@forEach
                val fObj = fEl.asJsonObject
                val fName = fObj.get("name")?.asString ?: return@forEach
                val typeRefObj = fObj.getAsJsonObject("type") ?: return@forEach
                val (unwrappedName, displayType, _) = unwrapTypeRef(typeRefObj)

                val argsList = mutableListOf<GraphQlArgDef>()
                fObj.get("args")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { aEl ->
                    if (!aEl.isJsonObject) return@forEach
                    val aObj = aEl.asJsonObject
                    val argName = aObj.get("name")?.asString ?: return@forEach
                    val argTypeObj = aObj.getAsJsonObject("type") ?: return@forEach
                    val (_, argDisplay, argRequired) = unwrapTypeRef(argTypeObj)
                    val defaultVal = aObj.get("defaultValue")?.takeIf { it.isJsonPrimitive }?.asString
                    argsList.add(
                        GraphQlArgDef(
                            name = argName,
                            typeDisplay = argDisplay,
                            isRequired = argRequired,
                            defaultValue = defaultVal
                        )
                    )
                }

                fieldsMap[fName] = GraphQlFieldDef(
                    name = fName,
                    returnTypeName = unwrappedName,
                    returnTypeDisplay = displayType,
                    args = argsList,
                    description = fObj.get("description")?.takeIf { it.isJsonPrimitive }?.asString,
                    isDeprecated = fObj.get("isDeprecated")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
                )
            }

            val inputFieldsMap = linkedMapOf<String, GraphQlArgDef>()
            tObj.get("inputFields")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { inEl ->
                if (!inEl.isJsonObject) return@forEach
                val inObj = inEl.asJsonObject
                val inName = inObj.get("name")?.asString ?: return@forEach
                val inTypeObj = inObj.getAsJsonObject("type") ?: return@forEach
                val (_, inDisplay, inReq) = unwrapTypeRef(inTypeObj)
                val defVal = inObj.get("defaultValue")?.takeIf { it.isJsonPrimitive }?.asString
                inputFieldsMap[inName] = GraphQlArgDef(
                    name = inName,
                    typeDisplay = inDisplay,
                    isRequired = inReq,
                    defaultValue = defVal
                )
            }

            val enumValues = mutableListOf<String>()
            tObj.get("enumValues")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { evEl ->
                if (evEl.isJsonObject) {
                    evEl.asJsonObject.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.let { enumValues.add(it) }
                }
            }

            val possibleTypes = mutableListOf<String>()
            tObj.get("possibleTypes")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { ptEl ->
                if (ptEl.isJsonObject) {
                    ptEl.asJsonObject.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.let { possibleTypes.add(it) }
                }
            }

            typesMap[typeName] = GraphQlTypeDef(
                name = typeName,
                kind = kind,
                fields = fieldsMap,
                inputFields = inputFieldsMap,
                enumValues = enumValues,
                possibleTypes = possibleTypes
            )
        }

        return GraphQlSchemaModel(
            endpointUrl = endpointUrl,
            queryTypeName = queryTypeName,
            mutationTypeName = mutationTypeName,
            subscriptionTypeName = subscriptionTypeName,
            types = typesMap
        )
    }

    /**
     * Разворачивает цепочку NON_NULL -> LIST -> NON_NULL -> OBJECT в:
     * Triple(namedTypeName, formattedTypeDisplay, isTopLevelNonNull)
     */
    internal fun unwrapTypeRef(typeObj: JsonObject): Triple<String, String, Boolean> {
        val kind = typeObj.get("kind")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        val name = typeObj.get("name")?.takeIf { it.isJsonPrimitive }?.asString
        val ofType = typeObj.get("ofType")?.takeIf { it.isJsonObject }?.asJsonObject

        return when (kind) {
            "NON_NULL" -> {
                if (ofType != null) {
                    val (innerNamed, innerDisplay, _) = unwrapTypeRef(ofType)
                    Triple(innerNamed, "$innerDisplay!", true)
                } else {
                    Triple(name ?: "Unknown", "${name ?: "Unknown"}!", true)
                }
            }
            "LIST" -> {
                if (ofType != null) {
                    val (innerNamed, innerDisplay, _) = unwrapTypeRef(ofType)
                    Triple(innerNamed, "[$innerDisplay]", false)
                } else {
                    Triple(name ?: "Unknown", "[${name ?: "Unknown"}]", false)
                }
            }
            else -> {
                val resolved = name ?: "Unknown"
                Triple(resolved, resolved, false)
            }
        }
    }
}
