package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.Instant
import java.util.UUID

data class PostmanEnvironmentImportResult(
    val environmentName: String,
    val publicVariables: Map<String, String>,
    val privateSecretVariables: Map<String, String>,
    val skippedDisabledCount: Int
)

data class PostmanEnvMergeOutput(
    val envName: String,
    val publicEnvJson: String,
    val privateEnvJson: String?,
    val publicVarsCount: Int,
    val privateVarsCount: Int
)

object PostmanEnvironmentConverter {

    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    private val SECRET_KEY_HINTS = listOf(
        "token", "secret", "password", "passwd", "apikey", "api_key", "auth", "credential", "private"
    )

    /**
     * Проверяет, является ли JSON-документ файлом окружения Postman (*.postman_environment.json)
     */
    fun isPostmanEnvironmentJson(rawJson: String): Boolean {
        return try {
            val trimmed = rawJson.trimStart()
            if (!trimmed.startsWith("{")) return false
            val root = JsonParser.parseString(trimmed).asJsonObject
            if (!root.has("values") || !root.get("values").isJsonArray) return false

            val scope = root.get("_postman_variable_scope")?.takeIf { it.isJsonPrimitive }?.asString
            if (scope != null) {
                scope.equals("environment", ignoreCase = true)
            } else {
                // Если _postman_variable_scope отсутствует, отличаем от коллекции по отсутствию info/item
                !root.has("info") && !root.has("item")
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Разбирает Postman Environment JSON и разделяет переменные на публичные и секретные (private).
     */
    fun parsePostmanEnvironment(rawJson: String): PostmanEnvironmentImportResult {
        val root = JsonParser.parseString(rawJson).asJsonObject
        val valuesArray = root.getAsJsonArray("values")
            ?: throw IllegalArgumentException("Invalid Postman Environment JSON: missing 'values' array")

        val envName = root.get("name")?.takeIf { it.isJsonPrimitive }?.asString
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "imported-env"

        val publicVars = linkedMapOf<String, String>()
        val secretVars = linkedMapOf<String, String>()
        var skippedDisabled = 0

        for (el in valuesArray) {
            if (!el.isJsonObject) continue
            val item = el.asJsonObject

            val enabled = item.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true
            if (!enabled) {
                skippedDisabled++
                continue
            }

            val key = item.get("key")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
            if (key.isNullOrEmpty()) continue

            val valueEl = item.get("value")
            val valueStr = when {
                valueEl == null || valueEl.isJsonNull -> ""
                valueEl.isJsonPrimitive -> valueEl.asString
                else -> valueEl.toString()
            }

            val explicitType = item.get("type")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.lowercase()
            val isSecret = explicitType == "secret" || isSensitiveKeyName(key)

            if (isSecret) {
                secretVars[key] = valueStr
                // Если этот ключ ранее лежал в публичной карте в том же файле — удаляем дубликат
                publicVars.remove(key)
            } else {
                publicVars[key] = valueStr
            }
        }

        return PostmanEnvironmentImportResult(
            environmentName = envName,
            publicVariables = publicVars,
            privateSecretVariables = secretVars,
            skippedDisabledCount = skippedDisabled
        )
    }

    /**
     * Объединяет импортированные из Postman Environment переменные с существующими текстами
     * http-client.env.json и http-client.private.env.json, возвращая пару (updatedPublicJson, updatedPrivateJson).
     */
    fun mergeIntoHttpClientEnvFiles(
        importResult: PostmanEnvironmentImportResult,
        existingPublicEnvJson: String? = null,
        existingPrivateEnvJson: String? = null,
        targetEnvNameOverride: String? = null
    ): Pair<String, String?> {
        val envName = targetEnvNameOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: importResult.environmentName

        val pubRoot = parseRootObjectOrEmpty(existingPublicEnvJson)
        val pubEnvObj = pubRoot.getAsJsonObject(envName) ?: JsonObject().also { pubRoot.add(envName, it) }

        for ((k, v) in importResult.publicVariables) {
            pubEnvObj.addProperty(k, v)
        }
        // Удаляем из публичного файла ключи, которые были перенесены в секреты
        for (secretKey in importResult.privateSecretVariables.keys) {
            pubEnvObj.remove(secretKey)
        }

        val updatedPublicText = prettyGson.toJson(pubRoot) + "\n"

        val updatedPrivateText = if (importResult.privateSecretVariables.isNotEmpty() || !existingPrivateEnvJson.isNullOrBlank()) {
            val privRoot = parseRootObjectOrEmpty(existingPrivateEnvJson)
            val privEnvObj = privRoot.getAsJsonObject(envName) ?: JsonObject().also { privRoot.add(envName, it) }
            for ((k, v) in importResult.privateSecretVariables) {
                privEnvObj.addProperty(k, v)
            }
            if (privRoot.size() > 0) prettyGson.toJson(privRoot) + "\n" else null
        } else {
            null
        }

        return updatedPublicText to updatedPrivateText
    }

    /**
     * Экспортирует указанное окружение из http-client.env.json и http-client.private.env.json
     * в валидный Postman Environment JSON (*.postman_environment.json) с автоопределением secret-полей.
     */
    fun exportToPostmanEnvironment(
        publicEnvJson: String?,
        privateEnvJson: String?,
        environmentName: String
    ): String {
        val publicVars = if (!publicEnvJson.isNullOrBlank()) {
            HttpEnvironmentService.extractVariablesFromEnvJson(publicEnvJson, environmentName)
        } else {
            emptyMap()
        }

        val privateVars = if (!privateEnvJson.isNullOrBlank()) {
            HttpEnvironmentService.extractVariablesFromEnvJson(privateEnvJson, environmentName)
        } else {
            emptyMap()
        }

        val mergedVars = LinkedHashMap<String, String>(publicVars).apply {
            putAll(privateVars)
        }

        val valuesArray = JsonArray()
        for ((key, value) in mergedVars) {
            if (key.isBlank()) continue
            val isSecret = privateVars.containsKey(key) || isSensitiveKeyName(key)
            val varType = if (isSecret) "secret" else "default"

            val entryObj = JsonObject().apply {
                addProperty("key", key)
                addProperty("value", value)
                addProperty("type", varType)
                addProperty("enabled", true)
            }
            valuesArray.add(entryObj)
        }

        val root = JsonObject().apply {
            addProperty("id", UUID.randomUUID().toString())
            addProperty("name", environmentName)
            add("values", valuesArray)
            addProperty("_postman_variable_scope", "environment")
            addProperty("_postman_exported_at", Instant.now().toString())
            addProperty("_postman_exported_using", "HTTP Client CE")
        }

        return prettyGson.toJson(root) + "\n"
    }

    internal fun isSensitiveKeyName(key: String): Boolean {
        val lower = key.lowercase()
        return SECRET_KEY_HINTS.any { lower.contains(it) }
    }

    private fun parseRootObjectOrEmpty(rawJson: String?): JsonObject {
        if (rawJson.isNullOrBlank()) return JsonObject()
        return runCatching { JsonParser.parseString(rawJson).asJsonObject }.getOrElse { JsonObject() }
    }

    fun convertAndMerge(
        rawPostmanEnvJson: String,
        existingPublicEnvJson: String? = null,
        existingPrivateEnvJson: String? = null,
        fallbackEnvName: String? = null
    ): PostmanEnvMergeOutput {
        val parsed = parsePostmanEnvironment(rawPostmanEnvJson)
        val effectiveName = if (parsed.environmentName == "imported-env" && !fallbackEnvName.isNullOrBlank()) {
            fallbackEnvName.trim()
        } else {
            parsed.environmentName
        }
        val (pubJson, privJson) = mergeIntoHttpClientEnvFiles(
            importResult = parsed,
            existingPublicEnvJson = existingPublicEnvJson,
            existingPrivateEnvJson = existingPrivateEnvJson,
            targetEnvNameOverride = effectiveName
        )
        return PostmanEnvMergeOutput(
            envName = effectiveName,
            publicEnvJson = pubJson,
            privateEnvJson = privJson,
            publicVarsCount = parsed.publicVariables.size,
            privateVarsCount = parsed.privateSecretVariables.size
        )
    }
}
