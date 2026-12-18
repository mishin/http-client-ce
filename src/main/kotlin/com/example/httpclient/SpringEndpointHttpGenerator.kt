package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypes
import com.intellij.psi.util.PsiUtil
import org.jetbrains.uast.UAnnotation
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UParameter
import org.jetbrains.uast.getParentOfType
import org.jetbrains.uast.toUElementOfType

object SpringEndpointHttpGenerator {

    private val MAPPING_ANNOTATIONS = mapOf(
        "org.springframework.web.bind.annotation.GetMapping" to "GET",
        "org.springframework.web.bind.annotation.PostMapping" to "POST",
        "org.springframework.web.bind.annotation.PutMapping" to "PUT",
        "org.springframework.web.bind.annotation.DeleteMapping" to "DELETE",
        "org.springframework.web.bind.annotation.PatchMapping" to "PATCH",
        "org.springframework.web.bind.annotation.RequestMapping" to null
    )

    private const val REQUEST_PARAM_FQN = "org.springframework.web.bind.annotation.RequestParam"
    private const val REQUEST_HEADER_FQN = "org.springframework.web.bind.annotation.RequestHeader"
    private const val REQUEST_BODY_FQN = "org.springframework.web.bind.annotation.RequestBody"

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    fun findMappingMethod(element: PsiElement?): UMethod? {
        if (element == null) return null
        val uElement = org.jetbrains.uast.toUElement(element) ?: return null
        val uMethod = (uElement as? UMethod) ?: uElement.getParentOfType<UMethod>(strict = false) ?: return null
        return if (hasMappingAnnotation(uMethod)) uMethod else null
    }

    fun findControllerClass(element: PsiElement?): UClass? {
        if (element == null) return null
        val uElement = org.jetbrains.uast.toUElement(element) ?: return null
        val uClass = (uElement as? UClass) ?: uElement.getParentOfType<UClass>(strict = false) ?: return null
        return if (SpringControllerEndpointExtractor.isSpringControllerClass(uClass)) uClass else null
    }

    fun getMappingMethods(uClass: UClass): List<UMethod> {
        return uClass.methods.filter { !it.isConstructor && hasMappingAnnotation(it) }
    }

    fun hasMappingAnnotation(method: UMethod): Boolean {
        return method.uAnnotations.any { ann ->
            val fqn = ann.qualifiedName ?: return@any false
            fqn in MAPPING_ANNOTATIONS
        }
    }

    fun generateHttpSnippet(method: UMethod): String? {
        val mappingAnn = method.uAnnotations.firstOrNull { ann ->
            ann.qualifiedName in MAPPING_ANNOTATIONS
        } ?: return null

        val fqn = mappingAnn.qualifiedName ?: return null
        val httpMethod = MAPPING_ANNOTATIONS[fqn] ?: extractHttpMethodFromRequestMapping(mappingAnn)

        val containingClass = method.getParentOfType<UClass>()
        val classMappingAnn = containingClass?.uAnnotations?.firstOrNull {
            it.qualifiedName == "org.springframework.web.bind.annotation.RequestMapping"
        }

        val classBasePath = classMappingAnn?.let { extractFirstPath(it) }.orEmpty()
        val methodPath = extractFirstPath(mappingAnn)

        val fullPath = combinePaths(classBasePath, methodPath)
            .replace(Regex("\\{([^}:]+)(?::[^}]+)?}")) { match ->
                "{{${match.groupValues[1].trim()}}}"
            }

        val queryParams = mutableListOf<String>()
        val headers = linkedMapOf<String, String>()
        var requestBodyType: PsiType? = null

        for (param in method.uastParameters) {
            processParameter(param, queryParams, headers) { bodyType ->
                requestBodyType = bodyType
            }
        }

        val consumesMediaType = extractFirstStringArrayAttr(mappingAnn, "consumes")
            ?: classMappingAnn?.let { extractFirstStringArrayAttr(it, "consumes") }
        val producesMediaType = extractFirstStringArrayAttr(mappingAnn, "produces")
            ?: classMappingAnn?.let { extractFirstStringArrayAttr(it, "produces") }

        if (requestBodyType != null && !headers.keys.any { it.equals("Content-Type", ignoreCase = true) }) {
            headers["Content-Type"] = consumesMediaType ?: "application/json"
        }
        if (!headers.keys.any { it.equals("Accept", ignoreCase = true) }) {
            headers["Accept"] = producesMediaType ?: "application/json"
        }

        val querySuffix = if (queryParams.isNotEmpty()) "?${queryParams.joinToString("&")}" else ""
        val controllerName = containingClass?.name ?: "Controller"

        return buildString {
            appendLine("### $controllerName#${method.name}")
            appendLine("$httpMethod {{host}}$fullPath$querySuffix")
            headers.forEach { (k, v) ->
                appendLine("$k: $v")
            }
            if (requestBodyType != null) {
                appendLine()
                val sampleElement = buildSampleJsonForType(requestBodyType!!, mutableSetOf(), depth = 0)
                appendLine(gson.toJson(sampleElement))
            }
        }.trimEnd() + "\n"
    }

    private fun processParameter(
        param: UParameter,
        queryParams: MutableList<String>,
        headers: MutableMap<String, String>,
        onBodyFound: (PsiType) -> Unit
    ) {
        val paramName = param.name

        val reqParamAnn = param.uAnnotations.firstOrNull { it.qualifiedName == REQUEST_PARAM_FQN }
        if (reqParamAnn != null) {
            val explicitName = extractStringAttr(reqParamAnn, "name")
                ?: extractStringAttr(reqParamAnn, "value")
            val finalName = explicitName?.takeIf { it.isNotBlank() } ?: paramName
            val defaultVal = extractStringAttr(reqParamAnn, "defaultValue")
                ?.takeUnless { it.contains("\n\t\t") } // игнорируем ValueConstants.DEFAULT_NONE
            queryParams.add("$finalName=${defaultVal ?: "{{$finalName}}"}")
            return
        }

        val reqHeaderAnn = param.uAnnotations.firstOrNull { it.qualifiedName == REQUEST_HEADER_FQN }
        if (reqHeaderAnn != null) {
            val explicitName = extractStringAttr(reqHeaderAnn, "name")
                ?: extractStringAttr(reqHeaderAnn, "value")
            val headerName = explicitName?.takeIf { it.isNotBlank() } ?: paramName
            val defaultVal = extractStringAttr(reqHeaderAnn, "defaultValue")
                ?.takeUnless { it.contains("\n\t\t") }
            headers[headerName] = defaultVal ?: "{{$paramName}}"
            return
        }

        val reqBodyAnn = param.uAnnotations.firstOrNull { it.qualifiedName == REQUEST_BODY_FQN }
        if (reqBodyAnn != null) {
            onBodyFound(param.type)
        }
    }

    private fun extractHttpMethodFromRequestMapping(ann: UAnnotation): String {
        val raw = ann.findAttributeValue("method")?.asSourceString().orEmpty()
        return when {
            raw.contains("POST") -> "POST"
            raw.contains("PUT") -> "PUT"
            raw.contains("DELETE") -> "DELETE"
            raw.contains("PATCH") -> "PATCH"
            raw.contains("HEAD") -> "HEAD"
            raw.contains("OPTIONS") -> "OPTIONS"
            else -> "GET"
        }
    }

    private fun extractFirstPath(ann: UAnnotation): String {
        return extractFirstStringArrayAttr(ann, "path")
            ?: extractFirstStringArrayAttr(ann, "value")
            ?: ""
    }

    private fun extractFirstStringArrayAttr(ann: UAnnotation, attrName: String): String? {
        val expr = ann.findAttributeValue(attrName) ?: return null
        return extractFirstStringFromExpression(expr)
    }

    private fun extractStringAttr(ann: UAnnotation, attrName: String): String? {
        val expr = ann.findAttributeValue(attrName) ?: return null
        return extractFirstStringFromExpression(expr)
    }

    private fun extractFirstStringFromExpression(expr: UExpression): String? {
        val evaluated = expr.evaluate()
        if (evaluated is String) return evaluated

        val src = expr.asSourceString().trim()
        val match = Regex("\"([^\"]*)\"").find(src)
        return match?.groupValues?.get(1)
    }

    private fun combinePaths(classPath: String, methodPath: String): String {
        val p1 = classPath.trim().trim('/')
        val p2 = methodPath.trim().trim('/')
        return when {
            p1.isEmpty() && p2.isEmpty() -> "/"
            p1.isEmpty() -> "/$p2"
            p2.isEmpty() -> "/$p1"
            else -> "/$p1/$p2"
        }
    }

    private fun buildSampleJsonForType(
        psiType: PsiType,
        visitedClasses: MutableSet<String>,
        depth: Int
    ): JsonElement {
        if (depth > 4) return JsonObject()

        if (psiType is PsiPrimitiveType) {
            return when (psiType) {
                PsiTypes.booleanType() -> JsonPrimitive(true)
                PsiTypes.intType(), PsiTypes.longType(), PsiTypes.shortType(), PsiTypes.byteType() -> JsonPrimitive(0)
                PsiTypes.doubleType(), PsiTypes.floatType() -> JsonPrimitive(0.0)
                else -> JsonPrimitive("string")
            }
        }

        if (psiType is PsiArrayType) {
            return JsonArray().apply {
                add(buildSampleJsonForType(psiType.componentType, visitedClasses, depth + 1))
            }
        }

        val canonical = psiType.canonicalText.substringBefore('<')
        when (canonical) {
            "java.lang.String", "java.lang.CharSequence" -> return JsonPrimitive("string")
            "java.lang.Boolean" -> return JsonPrimitive(true)
            "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte", "java.math.BigInteger" ->
                return JsonPrimitive(0)
            "java.lang.Double", "java.lang.Float", "java.math.BigDecimal" ->
                return JsonPrimitive(0.0)
            "java.util.UUID" -> return JsonPrimitive("{{\$uuid}}")
            "java.time.Instant", "java.time.LocalDateTime", "java.time.OffsetDateTime", "java.time.ZonedDateTime" ->
                return JsonPrimitive("{{\$isoTimestamp}}")
            "java.time.LocalDate" -> return JsonPrimitive("2026-12-15")
        }

        // Коллекции (List, Set, Collection)
        if (psiType is PsiClassType) {
            val resolvedClass = psiType.resolve() ?: return JsonObject()
            val qName = resolvedClass.qualifiedName.orEmpty()

            if (qName in setOf("java.util.List", "java.util.Set", "java.util.Collection", "java.lang.Iterable")) {
                val itemType = psiType.parameters.firstOrNull()
                return JsonArray().apply {
                    if (itemType != null) {
                        add(buildSampleJsonForType(itemType, visitedClasses, depth + 1))
                    }
                }
            }

            if (qName in setOf("java.util.Map", "java.util.HashMap", "java.util.LinkedHashMap")) {
                return JsonObject().apply { addProperty("key", "value") }
            }

            if (resolvedClass.isEnum) {
                val firstConstant = resolvedClass.fields.firstOrNull()?.name ?: "ENUM_VALUE"
                return JsonPrimitive(firstConstant)
            }

            if (qName.isNotEmpty() && !visitedClasses.add(qName)) {
                return JsonObject()
            }

            val obj = JsonObject()
            for (field in resolvedClass.allFields) {
                if (field.hasModifierProperty(PsiModifier.STATIC)) continue
                val fieldClass = PsiUtil.resolveClassInClassTypeOnly(field.type)
                if (fieldClass?.qualifiedName?.startsWith("java.lang.Class") == true) continue
                obj.add(field.name, buildSampleJsonForType(field.type, visitedClasses, depth + 1))
            }

            if (qName.isNotEmpty()) {
                visitedClasses.remove(qName)
            }
            return obj
        }

        return JsonObject()
    }
}
