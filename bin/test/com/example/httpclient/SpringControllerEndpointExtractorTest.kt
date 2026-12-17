package com.example.httpclient

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.jetbrains.uast.UClass
import org.jetbrains.uast.toUElementOfType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class SpringControllerEndpointExtractorTest : BasePlatformTestCase() {

    @BeforeEach
    fun setUpFixture() {
        super.setUp()
        // Регистрируем минимальные стабы Spring Web аннотаций в тестовом проекте
        myFixture.addFileToProject(
            "org/springframework/web/bind/annotation/SpringWebStubs.java",
            """
            package org.springframework.web.bind.annotation;

            import java.lang.annotation.*;

            @Target(ElementType.TYPE)
            @Retention(RetentionPolicy.RUNTIME)
            public @interface RestController {
                String value() default "";
            }

            @Target({ElementType.TYPE, ElementType.METHOD})
            @Retention(RetentionPolicy.RUNTIME)
            public @interface RequestMapping {
                String[] value() default {};
                String[] path() default {};
                RequestMethod[] method() default {};
            }

            @Target(ElementType.METHOD)
            @Retention(RetentionPolicy.RUNTIME)
            public @interface GetMapping {
                String[] value() default {};
                String[] path() default {};
            }

            @Target(ElementType.METHOD)
            @Retention(RetentionPolicy.RUNTIME)
            public @interface PostMapping {
                String[] value() default {};
                String[] path() default {};
            }

            @Target(ElementType.METHOD)
            @Retention(RetentionPolicy.RUNTIME)
            public @interface PutMapping {
                String[] value() default {};
                String[] path() default {};
            }

            @Target(ElementType.METHOD)
            @Retention(RetentionPolicy.RUNTIME)
            public @interface DeleteMapping {
                String[] value() default {};
                String[] path() default {};
            }

            @Target(ElementType.METHOD)
            @Retention(RetentionPolicy.RUNTIME)
            public @interface PatchMapping {
                String[] value() default {};
                String[] path() default {};
            }

            @Target(ElementType.PARAMETER)
            @Retention(RetentionPolicy.RUNTIME)
            public @interface PathVariable {
                String value() default "";
                String name() default "";
            }

            @Target(ElementType.PARAMETER)
            @Retention(RetentionPolicy.RUNTIME)
            public @interface RequestParam {
                String value() default "";
                String name() default "";
                boolean required() default true;
                String defaultValue() default "\n\t\t\n\t\t\n\uE000\uE001\uE002\n\t\t\t\t\n";
            }

            @Target(ElementType.PARAMETER)
            @Retention(RetentionPolicy.RUNTIME)
            public @interface RequestHeader {
                String value() default "";
                String name() default "";
                boolean required() default true;
                String defaultValue() default "\n\t\t\n\t\t\n\uE000\uE001\uE002\n\t\t\t\t\n";
            }

            @Target(ElementType.PARAMETER)
            @Retention(RetentionPolicy.RUNTIME)
            public @interface RequestBody {
                boolean required() default true;
            }
            """.trimIndent()
        )
    }

    @AfterEach
    fun tearDownFixture() {
        super.tearDown()
    }

    @Test
    fun `should render complete http file from list of SpringEndpointSpec`() {
        val endpoints = listOf(
            SpringEndpointSpec(
                httpMethod = "GET",
                fullPathWithQuery = "/api/v1/orders/{{orderId}}",
                summary = "OrderController.getOrder",
                headers = linkedMapOf("Accept" to "application/json"),
                sampleJsonBody = null
            ),
            SpringEndpointSpec(
                httpMethod = "POST",
                fullPathWithQuery = "/api/v1/orders?dryRun=false",
                summary = "OrderController.createOrder",
                headers = linkedMapOf(
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                    "X-Tenant-Id" to "{{X-Tenant-Id}}"
                ),
                sampleJsonBody = """
                    {
                      "sku": "BOOK-42",
                      "quantity": 1
                    }
                """.trimIndent()
            )
        )

        val rendered = SpringControllerEndpointExtractor.renderControllerHttpFile(
            controllerName = "OrderController",
            endpoints = endpoints,
            defaultHost = "http://localhost:8085"
        )

        assertTrue(rendered.startsWith("# Generated from Spring Controller: OrderController"))
        assertTrue(rendered.contains("# Total endpoints: 2"))
        assertTrue(rendered.contains("@host = http://localhost:8085"))

        assertTrue(rendered.contains("### 1. OrderController.getOrder"))
        assertTrue(rendered.contains("GET {{host}}/api/v1/orders/{{orderId}}"))

        assertTrue(rendered.contains("### 2. OrderController.createOrder"))
        assertTrue(rendered.contains("POST {{host}}/api/v1/orders?dryRun=false"))
        assertTrue(rendered.contains("X-Tenant-Id: {{X-Tenant-Id}}"))
        assertTrue(rendered.contains("\"sku\": \"BOOK-42\""))
    }

    @Test
    fun `should render fallback comment when controller has no mapped endpoints`() {
        val rendered = SpringControllerEndpointExtractor.renderControllerHttpFile(
            controllerName = "EmptyController",
            endpoints = emptyList()
        )

        assertTrue(rendered.contains("# Total endpoints: 0"))
        assertTrue(rendered.contains("# No @RequestMapping / @GetMapping / @PostMapping endpoints found in EmptyController."))
    }

    @Test
    fun `should extract all endpoints from Java RestController with class RequestMapping and RequestBody`() {
        val psiFile = myFixture.configureByText(
            "ProductController.java",
            """
            package com.example.shop;

            import org.springframework.web.bind.annotation.*;

            class CreateProductDto {
                public String title;
                public int stock;
            }

            @RestController
            @RequestMapping("/api/v2/products")
            public class ProductController {

                @GetMapping("/{productId}")
                public String getById(@PathVariable("productId") String id) {
                    return id;
                }

                @GetMapping
                public String listProducts(
                    @RequestParam(name = "page", defaultValue = "0") int page,
                    @RequestHeader("X-Locale") String locale
                ) {
                    return "";
                }

                @PostMapping
                public String create(@RequestBody CreateProductDto dto) {
                    return "";
                }

                @DeleteMapping("/{productId}")
                public void delete(@PathVariable String productId) {
                }

                // Обычный вспомогательный метод без маппинга не должен попасть в выборку
                public String helperMethod() {
                    return "ignored";
                }
            }
            """.trimIndent()
        )

        val controllerPsiClass = myFixture.findClass("com.example.shop.ProductController")
        assertNotNull(controllerPsiClass)

        val uClass = controllerPsiClass.toUElementOfType<UClass>()
        assertNotNull(uClass)
        assertTrue(SpringControllerEndpointExtractor.isSpringControllerClass(uClass!!))

        val endpoints = SpringControllerEndpointExtractor.extractAllEndpointsFromClass(uClass)
        assertEquals(4, endpoints.size)

        assertEquals("GET", endpoints[0].httpMethod)
        assertEquals("/api/v2/products/{{productId}}", endpoints[0].fullPathWithQuery)

        assertEquals("GET", endpoints[1].httpMethod)
        assertTrue(endpoints[1].fullPathWithQuery.startsWith("/api/v2/products?page=0"))
        assertEquals("{{X-Locale}}", endpoints[1].headers["X-Locale"])

        assertEquals("POST", endpoints[2].httpMethod)
        assertEquals("/api/v2/products", endpoints[2].fullPathWithQuery)
        assertNotNull(endpoints[2].sampleJsonBody)
        assertTrue(endpoints[2].sampleJsonBody!!.contains("\"title\""))
        assertTrue(endpoints[2].sampleJsonBody!!.contains("\"stock\""))

        assertEquals("DELETE", endpoints[3].httpMethod)
        assertEquals("/api/v2/products/{{productId}}", endpoints[3].fullPathWithQuery)
        assertFalse(endpoints.any { it.summary.contains("helperMethod") })

        val fullHttpText = SpringControllerEndpointExtractor.renderControllerHttpFile("ProductController", endpoints)
        assertEquals(4, HttpParser.findAllRequestStartLines(fullHttpText).size)
    }

    @Test
    fun `should ignore plain service classes without RestController or Controller annotation`() {
        myFixture.configureByText(
            "PlainService.java",
            """
            package com.example.shop;

            import org.springframework.web.bind.annotation.GetMapping;

            public class PlainService {
                @GetMapping("/should-be-ignored")
                public String ping() {
                    return "pong";
                }
            }
            """.trimIndent()
        )

        val serviceClass = myFixture.findClass("com.example.shop.PlainService")
        val uClass = serviceClass.toUElementOfType<UClass>()!!

        assertFalse(SpringControllerEndpointExtractor.isSpringControllerClass(uClass))
        assertTrue(SpringControllerEndpointExtractor.extractAllEndpointsFromClass(uClass).isEmpty())
    }
}
