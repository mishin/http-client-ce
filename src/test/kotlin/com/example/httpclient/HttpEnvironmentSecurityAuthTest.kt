package com.example.httpclient

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class HttpEnvironmentSecurityAuthTest {

    private val publicEnvJson = """
        {
          "dev": {
            "host": "https://api-dev.example.com",
            "Security": {
              "Auth": {
                "default": {
                  "Type": "Bearer"
                },
                "legacy-basic": {
                  "Type": "Basic",
                  "Username": "service-admin"
                }
              }
            }
          },
          "prod": {
            "host": "https://api.example.com",
            "Security": {
              "Auth": {
                "only-one-basic": {
                  "type": "basic",
                  "username": "prod-user"
                }
              }
            }
          }
        }
    """.trimIndent()

    private val privateEnvJson = """
        {
          "dev": {
            "Security": {
              "Auth": {
                "default": {
                  "Token": "jwt-dev-secret-999"
                },
                "legacy-basic": {
                  "Password": "p@ss:word!2026"
                }
              }
            }
          },
          "prod": {
            "Security": {
              "Auth": {
                "only-one-basic": {
                  "password": "prod-secret-password"
                }
              }
            }
          }
        }
    """.trimIndent()

    @Test
    fun `should merge public and private env Security Auth sections for Bearer and Basic`() {
        val devConfigs = HttpEnvironmentService.parseSecurityAuthFromJsonStrings(
            publicEnvJson = publicEnvJson,
            privateEnvJson = privateEnvJson,
            envName = "dev"
        )

        assertEquals(2, devConfigs.size)

        val defaultBearer = devConfigs["default"] as? EnvAuthConfig.Bearer
        assertNotNull(defaultBearer)
        assertEquals("jwt-dev-secret-999", defaultBearer!!.token)

        val legacyBasic = devConfigs["legacy-basic"] as? EnvAuthConfig.Basic
        assertNotNull(legacyBasic)
        assertEquals("service-admin", legacyBasic!!.username)
        assertEquals("p@ss:word!2026", legacyBasic.password)

        val expectedBase64 = Base64.getEncoder()
            .encodeToString("service-admin:p@ss:word!2026".toByteArray(StandardCharsets.UTF_8))
        assertEquals(expectedBase64, legacyBasic.toBase64Credentials())
    }

    @Test
    fun `should automatically apply default Bearer config when request has no Authorization header`() {
        val devConfigs = HttpEnvironmentService.parseSecurityAuthFromJsonStrings(
            publicEnvJson = publicEnvJson,
            privateEnvJson = privateEnvJson,
            envName = "dev"
        )

        val resolved = HttpEnvironmentService.resolveAuthorizationHeader(
            existingHeaders = mapOf("Accept" to "application/json"),
            authConfigs = devConfigs
        )

        assertEquals("Bearer jwt-dev-secret-999", resolved)
    }

    @Test
    fun `should automatically apply single Basic config when default key is absent`() {
        val prodConfigs = HttpEnvironmentService.parseSecurityAuthFromJsonStrings(
            publicEnvJson = publicEnvJson,
            privateEnvJson = privateEnvJson,
            envName = "prod"
        )

        val resolved = HttpEnvironmentService.resolveAuthorizationHeader(
            existingHeaders = emptyMap(),
            authConfigs = prodConfigs
        )

        val expectedBase64 = Base64.getEncoder()
            .encodeToString("prod-user:prod-secret-password".toByteArray(StandardCharsets.UTF_8))
        assertEquals("Basic $expectedBase64", resolved)
    }

    @Test
    fun `should resolve explicit $auth token and $auth basic macros in Authorization header`() {
        val devConfigs = HttpEnvironmentService.parseSecurityAuthFromJsonStrings(
            publicEnvJson = publicEnvJson,
            privateEnvJson = privateEnvJson,
            envName = "dev"
        )

        val resolvedBasic = HttpEnvironmentService.resolveAuthorizationHeader(
            existingHeaders = mapOf("Authorization" to """Basic {{${'$'}auth.basic("legacy-basic")}}"""),
            authConfigs = devConfigs
        )
        val expectedBase64 = Base64.getEncoder()
            .encodeToString("service-admin:p@ss:word!2026".toByteArray(StandardCharsets.UTF_8))
        assertEquals("Basic $expectedBase64", resolvedBasic)

        val resolvedBearer = HttpEnvironmentService.resolveAuthorizationHeader(
            existingHeaders = mapOf("authorization" to """Bearer {{ ${'$'}auth.token('default') }}"""),
            authConfigs = devConfigs
        )
        assertEquals("Bearer jwt-dev-secret-999", resolvedBearer)
    }

    @Test
    fun `should not override explicit custom Authorization header without $auth macro`() {
        val devConfigs = HttpEnvironmentService.parseSecurityAuthFromJsonStrings(
            publicEnvJson = publicEnvJson,
            privateEnvJson = privateEnvJson,
            envName = "dev"
        )

        val resolved = HttpEnvironmentService.resolveAuthorizationHeader(
            existingHeaders = mapOf("Authorization" to "Bearer manual-override-token"),
            authConfigs = devConfigs
        )

        assertNull(resolved)
    }

    @Test
    fun `should return null when multiple auth configs exist without default and header is omitted`() {
        val multiPublicJson = """
            {
              "stage": {
                "Security": {
                  "Auth": {
                    "service-a": { "Type": "Bearer", "Token": "tok-a" },
                    "service-b": { "Type": "Bearer", "Token": "tok-b" }
                  }
                }
              }
            }
        """.trimIndent()

        val stageConfigs = HttpEnvironmentService.parseSecurityAuthFromJsonStrings(
            publicEnvJson = multiPublicJson,
            privateEnvJson = null,
            envName = "stage"
        )

        assertEquals(2, stageConfigs.size)
        val resolved = HttpEnvironmentService.resolveAuthorizationHeader(
            existingHeaders = emptyMap(),
            authConfigs = stageConfigs
        )
        assertNull(resolved)
    }

    @Test
    fun `should skip incomplete auth entries missing required Token or credentials`() {
        val incompletePublic = """
            {
              "dev": {
                "Security": {
                  "Auth": {
                    "missing-token-bearer": { "Type": "Bearer" },
                    "empty-basic": { "Type": "Basic" }
                  }
                }
              }
            }
        """.trimIndent()

        val configs = HttpEnvironmentService.parseSecurityAuthFromJsonStrings(
            publicEnvJson = incompletePublic,
            privateEnvJson = null,
            envName = "dev"
        )

        assertTrue(configs.isEmpty())
    }
}
