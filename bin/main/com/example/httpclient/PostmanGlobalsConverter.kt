package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.Instant
import java.util.UUID

data class PostmanGlobalsImportResult(
    val workspaceName: String,
    val importedVariables: Map<String, String>,
    val skippedDisabledCount: Int
)

object PostmanGlobalsConverter {

    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    private val SECRET_KEY_HINTS = listOf(
        "token", "secret", "password", "passwd", "apikey", "api_key", "auth", "credential"
    )

    fun isPostmanGlobalsJson(rawJson: String): Boolean {
        return try {
            val trimmed = rawJson.trimStart()
            if (!trimmed.startsWith("{")) return false
            val root = JsonParser.parseString(trimmed).asJsonObject
            if (!root.has("values") || !root.get("values").isJsonArray) return false

            val scope = root.get("_postman_variable_scope")?.takeIf { it.isJsonPrimitive }?.asString
            if (scope != null) {
                scope.equals("globals", ignoreCase = true)
            } else {
                !root.has("info") && !root.has("item")
            }
        } catch (_: Exception) {
            false
        }
    }

    fun parseGlobals(rawJson: String): PostmanGlobalsImportResult {
        val root = JsonParser.parseString(rawJson).asJsonObject
        val valuesArray = root.getAsJsonArray("values")
            ?: throw IllegalArgumentException("Invalid Postman Globals JSON: missing 'values' array")

        val workspaceName = root.get("name")?.takeIf { it.isJsonPrimitive }?.asString
            ?.takeIf { it.isNotBlank() } ?: "Postman Globals"

        val result = linkedMapOf<String, String>()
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

            result[key] = valueStr
        }

        return PostmanGlobalsImportResult(
            workspaceName = workspaceName,
            importedVariables = result,
            skippedDisabledCount = skippedDisabled
        )
    }

    /**
     * Формирует валидный Postman Globals JSON (*.postman_globals.json) из набора переменных
     */
    fun exportGlobalsToJson(
        variables: Map<String, String>,
        workspaceName: String = "HTTP Client CE Globals"
    ): String {
        val valuesArray = JsonArray()
        for ((key, value) in variables) {
            if (key.isBlank()) continue
            val lowerKey = key.lowercase()
            val varType = if (SECRET_KEY_HINTS.any { lowerKey.contains(it) }) "secret" else "default"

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
            addProperty("name", workspaceName)
            add("values", valuesArray)
            addProperty("_postman_variable_scope", "globals")
            addProperty("_postman_exported_at", Instant.now().toString())
            addProperty("_postman_exported_using", "HTTP Client CE")
        }

        return prettyGson.toJson(root) + "\n"
    }
}
