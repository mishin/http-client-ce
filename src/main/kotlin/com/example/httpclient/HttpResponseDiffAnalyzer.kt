package com.example.httpclient

import com.google.gson.JsonElement
import com.google.gson.JsonParser

enum class JsonDiffChangeType(val label: String, val badgeText: String) {
    ADDED("Added", "+ ADDED"),
    REMOVED("Removed", "- REMOVED"),
    MODIFIED("Modified", "~ MODIFIED")
}

data class JsonFieldDiffEntry(
    val jsonPath: String,
    val changeType: JsonDiffChangeType,
    val oldValue: String?,
    val newValue: String?,
    val oldType: String?,
    val newType: String?
)

data class HeaderDiffEntry(
    val headerName: String,
    val changeType: JsonDiffChangeType,
    val oldValue: String?,
    val newValue: String?
)

data class ParsedResponseSnapshot(
    val label: String,
    val method: String,
    val url: String,
    val statusCode: Int?,
    val statusLine: String,
    val elapsedMs: Long,
    val sizeBytes: Long,
    val headers: Map<String, String>,
    val rawBody: String,
    val parsedJson: JsonElement?
)

data class HttpResponseDiffSummary(
    val baseline: ParsedResponseSnapshot,
    val candidate: ParsedResponseSnapshot,
    val headerDiffs: List<HeaderDiffEntry>,
    val jsonFieldDiffs: List<JsonFieldDiffEntry>,
    val isRawTextDifferent: Boolean
) {
    val addedCount: Int get() = jsonFieldDiffs.count { it.changeType == JsonDiffChangeType.ADDED }
    val removedCount: Int get() = jsonFieldDiffs.count { it.changeType == JsonDiffChangeType.REMOVED }
    val modifiedCount: Int get() = jsonFieldDiffs.count { it.changeType == JsonDiffChangeType.MODIFIED }
    val hasAnyDifference: Boolean
        get() = baseline.statusCode != candidate.statusCode ||
            headerDiffs.isNotEmpty() ||
            jsonFieldDiffs.isNotEmpty() ||
            isRawTextDifferent
}

object HttpResponseDiffAnalyzer {

    private val SENSITIVE_FIELD_KEYWORDS = listOf(
        "token", "secret", "password", "passwd", "apikey", "api_key", "authorization", "cookie", "set-cookie"
    )

    /**
     * Сравнивает два элемента истории HttpHistoryEntry (baseline и candidate).
     */
    fun compareEntries(
        baselineEntry: HttpHistoryEntry,
        candidateEntry: HttpHistoryEntry,
        baselineLabel: String = "Baseline (#1)",
        candidateLabel: String = "Candidate (#2)",
        maskSensitiveValues: Boolean = true
    ): HttpResponseDiffSummary {
        val baseSnap = parseHistoryEntry(baselineEntry, baselineLabel)
        val candSnap = parseHistoryEntry(candidateEntry, candidateLabel)
        return compareSnapshots(baseSnap, candSnap, maskSensitiveValues)
    }

    /**
     * Сравнивает два снимка ответов и строит полную модель различий по статусам, заголовкам и JSON-полям.
     */
    fun compareSnapshots(
        baseline: ParsedResponseSnapshot,
        candidate: ParsedResponseSnapshot,
        maskSensitiveValues: Boolean = true
    ): HttpResponseDiffSummary {
        val headerDiffs = computeHeaderDiffs(baseline.headers, candidate.headers, maskSensitiveValues)

        val jsonDiffs = mutableListOf<JsonFieldDiffEntry>()
        if (baseline.parsedJson != null && candidate.parsedJson != null) {
            diffJsonElements(
                path = "$",
                left = baseline.parsedJson,
                right = candidate.parsedJson,
                out = jsonDiffs,
                maskSensitiveValues = maskSensitiveValues
            )
        } else if (baseline.parsedJson == null && candidate.parsedJson != null) {
            jsonDiffs.add(
                JsonFieldDiffEntry(
                    jsonPath = "$",
                    changeType = JsonDiffChangeType.MODIFIED,
                    oldValue = summarizeRawText(baseline.rawBody),
                    newValue = summarizeJsonElement(candidate.parsedJson, "$", maskSensitiveValues),
                    oldType = "text",
                    newType = jsonElementTypeName(candidate.parsedJson)
                )
            )
        } else if (baseline.parsedJson != null && candidate.parsedJson == null) {
            jsonDiffs.add(
                JsonFieldDiffEntry(
                    jsonPath = "$",
                    changeType = JsonDiffChangeType.MODIFIED,
                    oldValue = summarizeJsonElement(baseline.parsedJson, "$", maskSensitiveValues),
                    newValue = summarizeRawText(candidate.rawBody),
                    oldType = jsonElementTypeName(baseline.parsedJson),
                    newType = "text"
                )
            )
        }

        val rawDiff = baseline.rawBody.trim() != candidate.rawBody.trim()

        return HttpResponseDiffSummary(
            baseline = baseline,
            candidate = candidate,
            headerDiffs = headerDiffs,
            jsonFieldDiffs = jsonDiffs,
            isRawTextDifferent = rawDiff
        )
    }

    internal fun parseHistoryEntry(entry: HttpHistoryEntry, label: String): ParsedResponseSnapshot {
        val lines = entry.formattedOutput.replace("\r\n", "\n").lines()
        val statusLine = lines.firstOrNull { it.isNotBlank() }?.trim().orEmpty()

        val headers = linkedMapOf<String, String>()
        var idx = 1
        while (idx < lines.size) {
            val line = lines[idx]
            if (line.isBlank()) {
                idx++
                break
            }
            val colonIdx = line.indexOf(':')
            if (colonIdx > 0) {
                val hName = line.substring(0, colonIdx).trim()
                val hVal = line.substring(colonIdx + 1).trim()
                headers[hName] = hVal
            }
            idx++
        }

        val bodyText = if (idx < lines.size) {
            lines.subList(idx, lines.size).joinToString("\n").trim()
        } else {
            ""
        }

        val parsedJson = if (bodyText.startsWith("{") || bodyText.startsWith("[")) {
            runCatching { JsonParser.parseString(bodyText) }.getOrNull()
        } else {
            null
        }

        return ParsedResponseSnapshot(
            label = label,
            method = entry.request.method.uppercase(),
            url = entry.request.url,
            statusCode = entry.statusCode,
            statusLine = statusLine,
            elapsedMs = entry.elapsedMs,
            sizeBytes = (entry.responseSizeBytes ?: 0L),
            headers = headers,
            rawBody = bodyText,
            parsedJson = parsedJson
        )
    }

    private fun computeHeaderDiffs(
        leftHeaders: Map<String, String>,
        rightHeaders: Map<String, String>,
        maskSensitiveValues: Boolean
    ): List<HeaderDiffEntry> {
        val leftByLower = leftHeaders.entries.associateBy({ it.key.lowercase() }, { it.key to it.value })
        val rightByLower = rightHeaders.entries.associateBy({ it.key.lowercase() }, { it.key to it.value })
        val allLowerKeys = linkedSetOf<String>().apply {
            addAll(leftByLower.keys)
            addAll(rightByLower.keys)
        }

        val diffs = mutableListOf<HeaderDiffEntry>()
        for (lowerKey in allLowerKeys) {
            val leftPair = leftByLower[lowerKey]
            val rightPair = rightByLower[lowerKey]
            val displayName = rightPair?.first ?: leftPair!!.first
            val isSensitive = maskSensitiveValues && SENSITIVE_FIELD_KEYWORDS.any { lowerKey.contains(it) }

            fun formatVal(v: String?): String? = when {
                v == null -> null
                isSensitive -> "••••••••"
                else -> v
            }

            when {
                leftPair == null && rightPair != null -> {
                    diffs.add(
                        HeaderDiffEntry(
                            headerName = displayName,
                            changeType = JsonDiffChangeType.ADDED,
                            oldValue = null,
                            newValue = formatVal(rightPair.second)
                        )
                    )
                }
                leftPair != null && rightPair == null -> {
                    diffs.add(
                        HeaderDiffEntry(
                            headerName = displayName,
                            changeType = JsonDiffChangeType.REMOVED,
                            oldValue = formatVal(leftPair.second),
                            newValue = null
                        )
                    )
                }
                leftPair != null && rightPair != null && leftPair.second != rightPair.second -> {
                    diffs.add(
                        HeaderDiffEntry(
                            headerName = displayName,
                            changeType = JsonDiffChangeType.MODIFIED,
                            oldValue = formatVal(leftPair.second),
                            newValue = formatVal(rightPair.second)
                        )
                    )
                }
            }
        }
        return diffs
    }

    private fun diffJsonElements(
        path: String,
        left: JsonElement,
        right: JsonElement,
        out: MutableList<JsonFieldDiffEntry>,
        maskSensitiveValues: Boolean
    ) {
        if (left == right) return

        // 1. Оба элемента — JSON-объекты
        if (left.isJsonObject && right.isJsonObject) {
            val leftObj = left.asJsonObject
            val rightObj = right.asJsonObject
            val allKeys = linkedSetOf<String>().apply {
                addAll(leftObj.keySet())
                addAll(rightObj.keySet())
            }

            for (key in allKeys) {
                val childPath = appendObjectKeyPath(path, key)
                val hasLeft = leftObj.has(key)
                val hasRight = rightObj.has(key)

                when {
                    !hasLeft && hasRight -> {
                        val rEl = rightObj.get(key)
                        out.add(
                            JsonFieldDiffEntry(
                                jsonPath = childPath,
                                changeType = JsonDiffChangeType.ADDED,
                                oldValue = null,
                                newValue = summarizeJsonElement(rEl, childPath, maskSensitiveValues),
                                oldType = null,
                                newType = jsonElementTypeName(rEl)
                            )
                        )
                    }
                    hasLeft && !hasRight -> {
                        val lEl = leftObj.get(key)
                        out.add(
                            JsonFieldDiffEntry(
                                jsonPath = childPath,
                                changeType = JsonDiffChangeType.REMOVED,
                                oldValue = summarizeJsonElement(lEl, childPath, maskSensitiveValues),
                                newValue = null,
                                oldType = jsonElementTypeName(lEl),
                                newType = null
                            )
                        )
                    }
                    hasLeft && hasRight -> {
                        diffJsonElements(
                            path = childPath,
                            left = leftObj.get(key),
                            right = rightObj.get(key),
                            out = out,
                            maskSensitiveValues = maskSensitiveValues
                        )
                    }
                }
            }
            return
        }

        // 2. Оба элемента — JSON-массивы
        if (left.isJsonArray && right.isJsonArray) {
            val leftArr = left.asJsonArray
            val rightArr = right.asJsonArray
            val maxLen = maxOf(leftArr.size(), rightArr.size())

            for (i in 0 until maxLen) {
                val itemPath = "$path[$i]"
                when {
                    i >= leftArr.size() -> {
                        val rEl = rightArr[i]
                        out.add(
                            JsonFieldDiffEntry(
                                jsonPath = itemPath,
                                changeType = JsonDiffChangeType.ADDED,
                                oldValue = null,
                                newValue = summarizeJsonElement(rEl, itemPath, maskSensitiveValues),
                                oldType = null,
                                newType = jsonElementTypeName(rEl)
                            )
                        )
                    }
                    i >= rightArr.size() -> {
                        val lEl = leftArr[i]
                        out.add(
                            JsonFieldDiffEntry(
                                jsonPath = itemPath,
                                changeType = JsonDiffChangeType.REMOVED,
                                oldValue = summarizeJsonElement(lEl, itemPath, maskSensitiveValues),
                                newValue = null,
                                oldType = jsonElementTypeName(lEl),
                                newType = null
                            )
                        )
                    }
                    else -> {
                        diffJsonElements(
                            path = itemPath,
                            left = leftArr[i],
                            right = rightArr[i],
                            out = out,
                            maskSensitiveValues = maskSensitiveValues
                        )
                    }
                }
            }
            return
        }

        // 3. Примитивы, null или смена структурного типа (например, Object -> Null или Int -> String)
        out.add(
            JsonFieldDiffEntry(
                jsonPath = path,
                changeType = JsonDiffChangeType.MODIFIED,
                oldValue = summarizeJsonElement(left, path, maskSensitiveValues),
                newValue = summarizeJsonElement(right, path, maskSensitiveValues),
                oldType = jsonElementTypeName(left),
                newType = jsonElementTypeName(right)
            )
        )
    }

    private fun appendObjectKeyPath(parentPath: String, key: String): String {
        return if (key.matches(Regex("^[A-Za-z_$][A-Za-z0-9_$]*$"))) {
            "$parentPath.$key"
        } else {
            "$parentPath[\"${key.replace("\"", "\\\"")}\"]"
        }
    }

    private fun summarizeJsonElement(
        el: JsonElement,
        path: String,
        maskSensitiveValues: Boolean
    ): String {
        val lowerPath = path.lowercase()
        val isSensitive = maskSensitiveValues && SENSITIVE_FIELD_KEYWORDS.any { lowerPath.contains(it) }

        return when {
            el.isJsonNull -> "null"
            el.isJsonPrimitive -> {
                if (isSensitive) return "\"••••••••\""
                val p = el.asJsonPrimitive
                if (p.isString) {
                    val str = p.asString
                    val compact = if (str.length > 80) str.take(77) + "..." else str
                    "\"$compact\""
                } else {
                    p.asString
                }
            }
            el.isJsonObject -> "{... (${el.asJsonObject.size()} fields)}"
            el.isJsonArray -> "[... (${el.asJsonArray.size()} items)]"
            else -> el.toString()
        }
    }

    private fun summarizeRawText(raw: String): String {
        val clean = raw.replace("\n", " ").trim()
        return if (clean.length > 80) clean.take(77) + "..." else clean
    }

    private fun jsonElementTypeName(el: JsonElement): String = when {
        el.isJsonNull -> "null"
        el.isJsonObject -> "object"
        el.isJsonArray -> "array"
        el.isJsonPrimitive -> {
            val p = el.asJsonPrimitive
            when {
                p.isBoolean -> "boolean"
                p.isNumber -> "number"
                else -> "string"
            }
        }
        else -> "unknown"
    }
}





