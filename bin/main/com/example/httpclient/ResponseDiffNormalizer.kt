package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

object ResponseDiffNormalizer {

    private val prettyGson = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .serializeNulls()
        .create()

    /**
     * Нормализует полный текст вывода ответа (статус, заголовки, тело) для детерминированного Diff:
     * - переводы строк приводятся к '\n'
     * - HTTP-заголовки сортируются по имени
     * - JSON-тело рекурсивно форматируется с алфавитной сортировкой ключей объектов
     */
    fun normalizeForDiff(rawFormattedOutput: String): String {
        val unifiedNewlines = rawFormattedOutput.replace("\r\n", "\n").trimEnd()
        if (unifiedNewlines.isEmpty()) return ""

        val lines = unifiedNewlines.lines()
        val blankLineIndex = lines.indexOfFirst { it.isBlank() }

        // Если разделителя заголовков и тела нет — пробуем нормализовать весь текст как JSON
        if (blankLineIndex == -1) {
            return tryNormalizeJsonOrFallback(unifiedNewlines)
        }

        val headLines = lines.subList(0, blankLineIndex)
        val bodyLines = lines.subList(blankLineIndex + 1, lines.size)

        val normalizedHead = normalizeHeadLines(headLines)
        val rawBody = bodyLines.joinToString("\n").trim()
        val normalizedBody = if (rawBody.isEmpty()) "" else tryNormalizeJsonOrFallback(rawBody)

        return buildString {
            append(normalizedHead)
            if (normalizedBody.isNotEmpty()) {
                append("\n\n")
                append(normalizedBody)
            }
        }
    }

    /**
     * Сортирует ключи во всех JSON-объектах рекурсивно и форматирует JSON с отступами.
     * Возвращает null, если входная строка не является валидным JSON.
     */
    fun sortAndPrettyPrintJson(rawJson: String): String? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null

        return try {
            val parsed = JsonParser.parseString(trimmed)
            val sortedElement = sortJsonElementRecursively(parsed)
            prettyGson.toJson(sortedElement)
        } catch (_: Exception) {
            null
        }
    }

    private fun sortJsonElementRecursively(element: JsonElement): JsonElement {
        return when {
            element.isJsonObject -> {
                val srcObj = element.asJsonObject
                val sortedObj = JsonObject()
                val sortedEntries = srcObj.entrySet().sortedBy { it.key }
                for ((key, value) in sortedEntries) {
                    sortedObj.add(key, sortJsonElementRecursively(value))
                }
                sortedObj
            }
            element.isJsonArray -> {
                val srcArr = element.asJsonArray
                val sortedArr = JsonArray(srcArr.size())
                for (item in srcArr) {
                    sortedArr.add(sortJsonElementRecursively(item))
                }
                sortedArr
            }
            else -> element
        }
    }

    private fun normalizeHeadLines(headLines: List<String>): String {
        val metaAndStatus = mutableListOf<String>()
        val headers = mutableListOf<String>()

        for (line in headLines) {
            val trimmed = line.trimEnd()
            if (trimmed.startsWith("//") || trimmed.startsWith("HTTP/")) {
                metaAndStatus.add(trimmed)
            } else if (trimmed.contains(':')) {
                headers.add(trimmed)
            } else {
                metaAndStatus.add(trimmed)
            }
        }

        val sortedHeaders = headers.sortedBy { it.substringBefore(':').trim().lowercase() }
        return (metaAndStatus + sortedHeaders).joinToString("\n")
    }

    private fun tryNormalizeJsonOrFallback(rawBody: String): String {
        // Поддержка потоковых gRPC/NDJSON ответов, разделённых строкой '==='
        if (rawBody.contains("\n===\n")) {
            return rawBody.split("\n===\n").joinToString("\n===\n") { chunk ->
                sortAndPrettyPrintJson(chunk) ?: chunk.trimEnd()
            }
        }
        return sortAndPrettyPrintJson(rawBody) ?: rawBody.trimEnd()
    }
}
