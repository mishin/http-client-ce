package com.example.httpclient

import org.jetbrains.uast.UAnnotation
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UMethod

object SpringControllerEndpointExtractor {

    private val CONTROLLER_ANNOTATIONS = setOf(
        "org.springframework.web.bind.annotation.RestController",
        "org.springframework.stereotype.Controller"
    )

    private val MAPPING_ANNOTATIONS = setOf(
        "org.springframework.web.bind.annotation.RequestMapping",
        "org.springframework.web.bind.annotation.GetMapping",
        "org.springframework.web.bind.annotation.PostMapping",
        "org.springframework.web.bind.annotation.PutMapping",
        "org.springframework.web.bind.annotation.DeleteMapping",
        "org.springframework.web.bind.annotation.PatchMapping"
    )

    /**
     * Проверяет, является ли UClass Spring MVC / WebFlux контроллером
     */
    fun isSpringControllerClass(uClass: UClass): Boolean {
        val annotations = uClass.uAnnotations
        if (annotations.any { it.qualifiedName in CONTROLLER_ANNOTATIONS }) return true

        // Проверка мета-аннотаций (например, кастомных @ApiController, помеченных @RestController)
        return annotations.any { ann ->
            val resolvedClass = ann.resolve()
            resolvedClass?.annotations?.any { it.qualifiedName in CONTROLLER_ANNOTATIONS } == true
        }
    }

    /**
     * Извлекает спецификации всех HTTP-эндпоинтов из всех методов Spring-контроллера
     */
    fun extractAllEndpointsFromClass(uClass: UClass): List<SpringEndpointSpec> {
        if (!isSpringControllerClass(uClass)) return emptyList()

        val result = mutableListOf<SpringEndpointSpec>()
        for (uMethod in uClass.methods) {
            if (uMethod.isConstructor) continue
            if (!hasMappingAnnotation(uMethod)) continue

            val endpoint = extractEndpointFromMethod(uMethod)
            if (endpoint != null) {
                result.add(endpoint)
            }
        }
        return result
    }

    /**
     * Формирует полный .http файл со всеми эндпоинтами контроллера
     */
    fun renderControllerHttpFile(
        controllerName: String,
        endpoints: List<SpringEndpointSpec>,
        defaultHost: String = "http://localhost:8080"
    ): String {
        return buildString {
            appendLine("# Generated from Spring Controller: $controllerName")
            appendLine("# Total endpoints: ${endpoints.size}")
            appendLine("@host = $defaultHost")
            appendLine()

            if (endpoints.isEmpty()) {
                appendLine("# No @RequestMapping / @GetMapping / @PostMapping endpoints found in $controllerName.")
                return@buildString
            }

            for ((index, ep) in endpoints.withIndex()) {
                appendLine("### ${index + 1}. ${ep.summary}")
                appendLine("${ep.httpMethod} {{host}}${ep.fullPathWithQuery}")

                for ((headerName, headerValue) in ep.headers) {
                    appendLine("$headerName: $headerValue")
                }

                if (!ep.sampleJsonBody.isNullOrBlank()) {
                    appendLine()
                    appendLine(ep.sampleJsonBody)
                }
                appendLine()
            }
        }.trimEnd() + "\n"
    }

    private fun hasMappingAnnotation(uMethod: UMethod): Boolean {
        return uMethod.uAnnotations.any { ann: UAnnotation ->
            ann.qualifiedName in MAPPING_ANNOTATIONS
        }
    }

    // Существующий метод разбора отдельного метода контроллера
    fun extractEndpointFromMethod(uMethod: UMethod): SpringEndpointSpec? {
        // ... используется существующая реализация извлечения пути, параметров и @RequestBody ...
        TODO("Используйте существующую реализацию extractEndpointFromMethod(uMethod)")
    }
}
