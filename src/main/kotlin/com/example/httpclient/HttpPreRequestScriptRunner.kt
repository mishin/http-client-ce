package com.example.httpclient

import com.intellij.openapi.project.Project
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class PreRequestExecutionResult(
    val localVariables: Map<String, String>,
    val logs: List<String>,
    val error: String? = null
)

object HttpPreRequestScriptRunner {

    fun runScript(
        project: Project,
        script: String,
        request: ParsedHttpRequest
    ): PreRequestExecutionResult {
        val localVars = mutableMapOf<String, String>()
        val logs = mutableListOf<String>()

        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1
            val scope: Scriptable = cx.initStandardObjects()

            // 1. Объект client (global, log)
            val clientObj = cx.newObject(scope)
            val globalObj = cx.newObject(scope)

            ScriptableObject.putProperty(globalObj, "set", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                    val key = args.getOrNull(0)?.toString() ?: return Context.getUndefinedValue()
                    val value = args.getOrNull(1)?.toString() ?: ""
                    HttpGlobalVariablesService.set(project, key, value)
                    return Context.getUndefinedValue()
                }
            })

            ScriptableObject.putProperty(globalObj, "get", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val key = args.getOrNull(0)?.toString() ?: return null
                    return HttpGlobalVariablesService.get(project, key) ?: request.resolvedVariables[key]
                }
            })

            ScriptableObject.putProperty(globalObj, "clear", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                    val key = args.getOrNull(0)?.toString() ?: return Context.getUndefinedValue()
                    HttpGlobalVariablesService.remove(project, key)
                    return Context.getUndefinedValue()
                }
            })

            ScriptableObject.putProperty(globalObj, "clearAll", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                    HttpGlobalVariablesService.clear(project)
                    return Context.getUndefinedValue()
                }
            })

            ScriptableObject.putProperty(clientObj, "global", globalObj)

            ScriptableObject.putProperty(clientObj, "log", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                    logs.add(args.joinToString(" ") { Context.toString(it) })
                    return Context.getUndefinedValue()
                }
            })

            ScriptableObject.putProperty(scope, "client", clientObj)

            // 2. Объект request (variables.set / variables.get, method, url, body)
            val requestObj = cx.newObject(scope)
            ScriptableObject.putProperty(requestObj, "method", request.method)
            ScriptableObject.putProperty(requestObj, "url", request.url)
            ScriptableObject.putProperty(requestObj, "body", request.body ?: "")

            val reqVarsObj = cx.newObject(scope)
            ScriptableObject.putProperty(reqVarsObj, "set", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                    val key = args.getOrNull(0)?.toString() ?: return Context.getUndefinedValue()
                    val value = args.getOrNull(1)?.toString() ?: ""
                    localVars[key] = value
                    return Context.getUndefinedValue()
                }
            })
            ScriptableObject.putProperty(reqVarsObj, "get", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val key = args.getOrNull(0)?.toString() ?: return null
                    return localVars[key] ?: request.resolvedVariables[key]
                }
            })
            ScriptableObject.putProperty(requestObj, "variables", reqVarsObj)
            ScriptableObject.putProperty(scope, "request", requestObj)

            // 3. Встроенный модуль crypto (HMAC-SHA256, SHA-256, MD5, Base64)
            ScriptableObject.putProperty(scope, "crypto", buildCryptoScriptable(cx, scope))

            cx.evaluateString(scope, script, "pre-request.js", 1, null)

            return PreRequestExecutionResult(localVariables = localVars, logs = logs)
        } catch (e: Exception) {
            return PreRequestExecutionResult(
                localVariables = localVars,
                logs = logs,
                error = e.message ?: e.javaClass.simpleName
            )
        } finally {
            Context.exit()
        }
    }

    private fun buildCryptoScriptable(cx: Context, scope: Scriptable): Scriptable {
        val cryptoObj = cx.newObject(scope)

        ScriptableObject.putProperty(cryptoObj, "sha256Hex", object : BaseFunction() {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                val input = args.getOrNull(0)?.toString().orEmpty()
                val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(StandardCharsets.UTF_8))
                return digest.joinToString("") { "%02x".format(it) }
            }
        })

        ScriptableObject.putProperty(cryptoObj, "md5Hex", object : BaseFunction() {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                val input = args.getOrNull(0)?.toString().orEmpty()
                val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(StandardCharsets.UTF_8))
                return digest.joinToString("") { "%02x".format(it) }
            }
        })

        ScriptableObject.putProperty(cryptoObj, "hmacSha256Hex", object : BaseFunction() {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                val secret = args.getOrNull(0)?.toString().orEmpty()
                val message = args.getOrNull(1)?.toString().orEmpty()
                return computeHmacSha256(secret, message).joinToString("") { "%02x".format(it) }
            }
        })

        ScriptableObject.putProperty(cryptoObj, "hmacSha256Base64", object : BaseFunction() {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                val secret = args.getOrNull(0)?.toString().orEmpty()
                val message = args.getOrNull(1)?.toString().orEmpty()
                return Base64.getEncoder().encodeToString(computeHmacSha256(secret, message))
            }
        })

        ScriptableObject.putProperty(cryptoObj, "base64Encode", object : BaseFunction() {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                val input = args.getOrNull(0)?.toString().orEmpty()
                return Base64.getEncoder().encodeToString(input.toByteArray(StandardCharsets.UTF_8))
            }
        })

        ScriptableObject.putProperty(cryptoObj, "base64Decode", object : BaseFunction() {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                val input = args.getOrNull(0)?.toString().orEmpty()
                return String(Base64.getDecoder().decode(input), StandardCharsets.UTF_8)
            }
        })

        return cryptoObj
    }

    private fun computeHmacSha256(secret: String, message: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(StandardCharsets.UTF_8))
    }
}
