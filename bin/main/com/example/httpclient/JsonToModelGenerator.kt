package com.example.httpclient

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

enum class TargetModelLanguage(val displayName: String, val fileExtension: String) {
    KOTLIN("Kotlin Data Classes (Gson)", "kt"),
    TYPESCRIPT("TypeScript Interfaces", "ts")
}

object JsonToModelGenerator {

    private data class FieldSchema(
        val jsonKey: String,
        val propertyName: String,
        val typeSpec: InferredType,
        val isNullable: Boolean
    )

    private sealed interface InferredType {
        data object Str : InferredType
        data object IntNum : InferredType
        data object LongNum : InferredType
        data object DoubleNum : InferredType
        data object Bool : InferredType
        data object AnyType : InferredType
        data class ListOf(val elementType: InferredType) : InferredType
        data class ObjectRef(val typeName: String) : InferredType
    }

    private data class TypeDeclaration(
        val typeName: String,
        val fields: List<FieldSchema>
    )

    private val KOTLIN_KEYWORDS = setOf(
        "val", "var", "fun", "class", "object", "interface", "package", "import", "return",
        "if", "else", "when", "for", "while", "do", "try", "catch", "finally", "throw",
        "is", "in", "as", "null", "true", "false", "this", "super", "typealias", "typeof"
    )

    private val TS_KEYWORDS = setOf(
        "break", "case", "catch", "class", "const", "continue", "debugger", "default",
        "delete", "do", "else", "enum", "export", "extends", "false", "finally", "for",
        "function", "if", "import", "in", "instanceof", "new", "null", "return", "super",
        "switch", "this", "throw", "true", "try", "typeof", "var", "void", "while", "with",
        "interface", "type", "implements", "let", "private", "public", "protected", "readonly"
    )

    /**
     * Извлекает JSON-тело из полного отформатированного вывода ответа (статус + заголовки + пустая строка + тело).
     */
    fun extractJsonBodyFromFormattedResponse(formattedResponse: String): String? {
        val unified = formattedResponse.replace("\r\n", "\n").trim()
        if (unified.isEmpty()) return null

        val lines = unified.lines()
        val blankIdx = lines.indexOfFirst { it.isBlank() }
        val candidateBody = if (blankIdx >= 0 && blankIdx + 1 < lines.size) {
            lines.subList(blankIdx + 1, lines.size).joinToString("\n").trim()
        } else {
            unified
        }

        // Если это потоковый ответ с разделителем '===', берём первый JSON-чанк
        val firstChunk = candidateBody.substringBefore("\n===\n").trim()
        if (!firstChunk.startsWith("{") && !firstChunk.startsWith("[")) return null

        return runCatching {
            val el = JsonParser.parseString(firstChunk)
            if (el.isJsonObject || el.isJsonArray) firstChunk else null
        }.getOrNull()
    }

    /**
     * Генерирует Kotlin Data Classes или TypeScript Interfaces из валидной JSON-строки.
     */
    fun generateFromJson(
        rawJson: String,
        rootTypeName: String = "ApiResponse",
        language: TargetModelLanguage = TargetModelLanguage.KOTLIN,
        packageName: String? = null
    ): String {
        val parsed = JsonParser.parseString(rawJson.trim())
        val safeRootName = toPascalCase(rootTypeName).ifEmpty { "ApiResponse" }

        val declarations = mutableListOf<TypeDeclaration>()
        val usedNames = mutableSetOf<String>()

        val rootType = buildTypeForElement(
            element = parsed,
            suggestedName = safeRootName,
            declarations = declarations,
            usedNames = usedNames,
            language = language
        )

        return when (language) {
            TargetModelLanguage.KOTLIN -> renderKotlinFile(declarations, rootType, safeRootName, packageName)
            TargetModelLanguage.TYPESCRIPT -> renderTypeScriptFile(declarations, rootType, safeRootName)
        }
    }

    private fun buildTypeForElement(
        element: JsonElement,
        suggestedName: String,
        declarations: MutableList<TypeDeclaration>,
        usedNames: MutableSet<String>,
        language: TargetModelLanguage
    ): InferredType {
        return when {
            element.isJsonNull -> InferredType.AnyType
            element.isJsonPrimitive -> {
                val p = element.asJsonPrimitive
                when {
                    p.isBoolean -> InferredType.Bool
                    p.isNumber -> {
                        val rawNum = p.asString
                        if (rawNum.contains('.') || rawNum.contains('e', ignoreCase = true)) {
                            InferredType.DoubleNum
                        } else {
                            val longVal = rawNum.toLongOrNull()
                            if (longVal != null && (longVal > Int.MAX_VALUE || longVal < Int.MIN_VALUE)) {
                                InferredType.LongNum
                            } else {
                                InferredType.IntNum
                            }
                        }
                    }
                    else -> InferredType.Str
                }
            }
            element.isJsonObject -> {
                val uniqueName = allocateUniqueTypeName(suggestedName, usedNames)
                val fields = buildFieldsForObject(
                    jsonObj = element.asJsonObject,
                    nullabilityOverrides = emptySet(),
                    declarations = declarations,
                    usedNames = usedNames,
                    language = language
                )
                declarations.add(TypeDeclaration(uniqueName, fields))
                InferredType.ObjectRef(uniqueName)
            }
            element.isJsonArray -> {
                val arr = element.asJsonArray
                if (arr.size() == 0) {
                    InferredType.ListOf(InferredType.AnyType)
                } else {
                    val itemSingularName = singularize(suggestedName)
                    val objectElements = arr.filter { it.isJsonObject }.map { it.asJsonObject }
                    if (objectElements.size == arr.size()) {
                        val (mergedObj, optionalKeys) = mergeArrayObjects(objectElements)
                        val uniqueItemName = allocateUniqueTypeName(itemSingularName, usedNames)
                        val fields = buildFieldsForObject(
                            jsonObj = mergedObj,
                            nullabilityOverrides = optionalKeys,
                            declarations = declarations,
                            usedNames = usedNames,
                            language = language
                        )
                        declarations.add(TypeDeclaration(uniqueItemName, fields))
                        InferredType.ListOf(InferredType.ObjectRef(uniqueItemName))
                    } else {
                        val firstNonNull = arr.firstOrNull { !it.isJsonNull }
                        val elemType = if (firstNonNull != null) {
                            buildTypeForElement(firstNonNull, itemSingularName, declarations, usedNames, language)
                        } else {
                            InferredType.AnyType
                        }
                        InferredType.ListOf(elemType)
                    }
                }
            }
            else -> InferredType.AnyType
        }
    }

    private fun buildFieldsForObject(
        jsonObj: JsonObject,
        nullabilityOverrides: Set<String>,
        declarations: MutableList<TypeDeclaration>,
        usedNames: MutableSet<String>,
        language: TargetModelLanguage
    ): List<FieldSchema> {
        val fields = mutableListOf<FieldSchema>()
        val usedPropsInObject = mutableSetOf<String>()

        for ((rawKey, valEl) in jsonObj.entrySet()) {
            val childSuggestedName = toPascalCase(rawKey).ifEmpty { "NestedItem" }
            val inferred = buildTypeForElement(
                element = valEl,
                suggestedName = childSuggestedName,
                declarations = declarations,
                usedNames = usedNames,
                language = language
            )
            val isNullable = valEl.isJsonNull || rawKey in nullabilityOverrides
            val safeProp = allocateUniquePropertyName(rawKey, usedPropsInObject, language)
            fields.add(
                FieldSchema(
                    jsonKey = rawKey,
                    propertyName = safeProp,
                    typeSpec = inferred,
                    isNullable = isNullable
                )
            )
        }
        return fields
    }

    /**
     * Объединяет несколько объектов из JSON-массива, чтобы учесть все встречающиеся поля
     * и пометить как nullable те ключи, которые отсутствуют хотя бы в одном элементе.
     */
    private fun mergeArrayObjects(objects: List<JsonObject>): Pair<JsonObject, Set<String>> {
        val merged = JsonObject()
        val presenceCounts = linkedMapOf<String, Int>()
        val explicitNullKeys = mutableSetOf<String>()

        for (obj in objects) {
            for ((k, v) in obj.entrySet()) {
                presenceCounts[k] = (presenceCounts[k] ?: 0) + 1
                if (v.isJsonNull) {
                    explicitNullKeys.add(k)
                }
                if (!merged.has(k) || merged.get(k).isJsonNull) {
                    merged.add(k, v)
                }
            }
        }

        val optionalKeys = linkedSetOf<String>()
        optionalKeys.addAll(explicitNullKeys)
        for ((k, count) in presenceCounts) {
            if (count < objects.size) {
                optionalKeys.add(k)
            }
        }
        return merged to optionalKeys
    }

    // ==================== Рендеринг Kotlin Data Classes ====================

    private fun renderKotlinFile(
        declarations: List<TypeDeclaration>,
        rootType: InferredType,
        rootTypeName: String,
        packageName: String?
    ): String {
        val needsSerializedName = declarations.any { decl ->
            decl.fields.any { it.propertyName.removeSurrounding("`") != it.jsonKey }
        }

        return buildString {
            if (!packageName.isNullOrBlank()) {
                appendLine("package $packageName")
                appendLine()
            }
            if (needsSerializedName) {
                appendLine("import com.google.gson.annotations.SerializedName")
                appendLine()
            }

            // Если корень JSON был массивом (например, List<OrderItem>), добавляем удобный typealias
            if (rootType is InferredType.ListOf) {
                appendLine("typealias $rootTypeName = ${formatKotlinType(rootType, nullable = false)}")
                appendLine()
            }

            // Выводим сначала корневой класс, затем вложенные
            val ordered = orderDeclarationsRootFirst(declarations, rootTypeName)
            for ((idx, decl) in ordered.withIndex()) {
                if (decl.fields.isEmpty()) {
                    appendLine("class ${decl.typeName}")
                } else {
                    appendLine("data class ${decl.typeName}(")
                    decl.fields.forEachIndexed { fIdx, field ->
                        val rawProp = field.propertyName.removeSurrounding("`")
                        if (rawProp != field.jsonKey) {
                            appendLine("    @SerializedName(\"${escapeStringLiteral(field.jsonKey)}\")")
                        }
                        val ktType = formatKotlinType(field.typeSpec, field.isNullable)
                        val defaultSuffix = if (field.isNullable) " = null" else ""
                        val comma = if (fIdx < decl.fields.lastIndex) "," else ""
                        appendLine("    val ${field.propertyName}: $ktType$defaultSuffix$comma")
                    }
                    appendLine(")")
                }
                if (idx < ordered.lastIndex) {
                    appendLine()
                }
            }
        }.trimEnd() + "\n"
    }

    private fun formatKotlinType(type: InferredType, nullable: Boolean): String {
        val base = when (type) {
            InferredType.Str -> "String"
            InferredType.IntNum -> "Int"
            InferredType.LongNum -> "Long"
            InferredType.DoubleNum -> "Double"
            InferredType.Bool -> "Boolean"
            InferredType.AnyType -> "Any"
            is InferredType.ListOf -> "List<${formatKotlinType(type.elementType, nullable = false)}>"
            is InferredType.ObjectRef -> type.typeName
        }
        return if (nullable && base != "Any") "$base?" else if (nullable) "Any?" else base
    }

    // ==================== Рендеринг TypeScript Interfaces ====================

    private fun renderTypeScriptFile(
        declarations: List<TypeDeclaration>,
        rootType: InferredType,
        rootTypeName: String
    ): String {
        return buildString {
            if (rootType is InferredType.ListOf) {
                appendLine("export type $rootTypeName = ${formatTsType(rootType)};")
                appendLine()
            }

            val ordered = orderDeclarationsRootFirst(declarations, rootTypeName)
            for ((idx, decl) in ordered.withIndex()) {
                appendLine("export interface ${decl.typeName} {")
                for (field in decl.fields) {
                    val keyToken = if (isValidTsIdentifier(field.jsonKey)) {
                        field.jsonKey
                    } else {
                        "\"${escapeStringLiteral(field.jsonKey)}\""
                    }
                    val optMark = if (field.isNullable) "?" else ""
                    val tsType = formatTsType(field.typeSpec) + if (field.isNullable) " | null" else ""
                    appendLine("  $keyToken$optMark: $tsType;")
                }
                appendLine("}")
                if (idx < ordered.lastIndex) {
                    appendLine()
                }
            }
        }.trimEnd() + "\n"
    }

    private fun formatTsType(type: InferredType): String = when (type) {
        InferredType.Str -> "string"
        InferredType.IntNum, InferredType.LongNum, InferredType.DoubleNum -> "number"
        InferredType.Bool -> "boolean"
        InferredType.AnyType -> "unknown"
        is InferredType.ListOf -> {
            val inner = formatTsType(type.elementType)
            if (inner.contains('|')) "($inner)[]" else "$inner[]"
        }
        is InferredType.ObjectRef -> type.typeName
    }

    // ==================== Утилиты именования ====================

    private fun orderDeclarationsRootFirst(
        declarations: List<TypeDeclaration>,
        rootTypeName: String
    ): List<TypeDeclaration> {
        val rootDecl = declarations.firstOrNull { it.typeName == rootTypeName } ?: return declarations
        return listOf(rootDecl) + declarations.filterNot { it.typeName == rootTypeName }
    }

    private fun allocateUniqueTypeName(baseName: String, usedNames: MutableSet<String>): String {
        val clean = baseName.ifEmpty { "ModelItem" }
        var candidate = clean
        var suffix = 2
        while (!usedNames.add(candidate)) {
            candidate = "$clean$suffix"
            suffix++
        }
        return candidate
    }

    private fun allocateUniquePropertyName(
        rawJsonKey: String,
        usedProps: MutableSet<String>,
        language: TargetModelLanguage
    ): String {
        val parts = rawJsonKey.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
        var camel = if (parts.isEmpty()) {
            "field"
        } else {
            parts.mapIndexed { idx, part ->
                if (idx == 0) part.replaceFirstChar { it.lowercaseChar() }
                else part.replaceFirstChar { it.uppercaseChar() }
            }.joinToString("")
        }
        if (camel.first().isDigit()) {
            camel = "field_$camel"
        }

        var candidate = camel
        var suffix = 2
        while (!usedProps.add(candidate)) {
            candidate = "${camel}_$suffix"
            suffix++
        }

        return if (language == TargetModelLanguage.KOTLIN && candidate in KOTLIN_KEYWORDS) {
            "`$candidate`"
        } else if (language == TargetModelLanguage.TYPESCRIPT && candidate in TS_KEYWORDS) {
            "${candidate}_"
        } else {
            candidate
        }
    }

    internal fun toPascalCase(raw: String): String {
        val parts = raw.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ""
        val joined = parts.joinToString("") { it.replaceFirstChar { ch -> ch.uppercaseChar() } }
        return if (joined.first().isDigit()) "Model$joined" else joined
    }

    private fun singularize(pascalName: String): String {
        return when {
            pascalName.endsWith("ies") && pascalName.length > 4 -> pascalName.dropLast(3) + "y"
            pascalName.endsWith("s") && !pascalName.endsWith("ss") && pascalName.length > 3 -> pascalName.dropLast(1)
            else -> "${pascalName}Item"
        }
    }

    private fun isValidTsIdentifier(key: String): Boolean =
        key.matches(Regex("^[A-Za-z_$][A-Za-z0-9_$]*$"))

    private fun escapeStringLiteral(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
