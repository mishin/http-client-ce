package com.example.httpclient

import com.intellij.openapi.project.Project
import org.mozilla.javascript.Context
import org.mozilla.javascript.Function
import org.mozilla.javascript.NativeJSON
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject

data class ScriptExecutionReport(
    val logs: List<String>,
    val testResults: List<Pair<String, Boolean>>,
    val error: String? = null
)

object HttpResponseScriptRunner {

    fun runScript(
        project: Project,
        script: String,
        statusCode: Int,
        headers: Map<String, List<String>>,
        rawBody: String
    ): ScriptExecutionReport {
        val logs = mutableListOf<String>()
        val testResults = mutableListOf<Pair<String, Boolean>>()

        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1 // Безопасный режим интерпретации для плагинов IDE
            val scope: Scriptable = cx.initStandardObjects()

            // 1. Объект client (client.global, client.test, client.assert, client.log)
            val clientObj = cx.newObject(scope)
            val globalObj = cx.newObject(scope)

            ScriptableObject.putProperty(globalObj, "set", object : BaseJsFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val key = Context.toString(args.getOrNull(0) ?: return null)
                    val value = Context.toString(args.getOrNull(1) ?: "")
                    HttpGlobalVariablesService.set(project, key, value)
                    return Context.getUndefinedValue()
                }
            })

            ScriptableObject.putProperty(globalObj, "get", object : BaseJsFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val key = Context.toString(args.getOrNull(0) ?: return null)
                    return HttpGlobalVariablesService.get(project, key)
                }
            })

            ScriptableObject.putProperty(globalObj, "clear", object : BaseJsFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val key = Context.toString(args.getOrNull(0) ?: return null)
                    HttpGlobalVariablesService.clear(project, key)
                    return Context.getUndefinedValue()
                }
            })

            ScriptableObject.putProperty(globalObj, "clearAll", object : BaseJsFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    HttpGlobalVariablesService.clearAll(project)
                    return Context.getUndefinedValue()
                }
            })

            ScriptableObject.putProperty(clientObj, "global", globalObj)

            ScriptableObject.putProperty(clientObj, "log", object : BaseJsFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    logs.add(args.joinToString(" ") { Context.toString(it) })
                    return Context.getUndefinedValue()
                }
            })

            ScriptableObject.putProperty(clientObj, "assert", object : BaseJsFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val condition = Context.toBoolean(args.getOrNull(0))
                    val message = args.getOrNull(1)?.let { Context.toString(it) } ?: "Assertion failed"
                    if (!condition) {
                        throw Context.reportRuntimeError(message)
                    }
                    return Context.getUndefinedValue()
                }
            })

            ScriptableObject.putProperty(clientObj, "test", object : BaseJsFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val testName = Context.toString(args.getOrNull(0) ?: "Unnamed test")
                    val fn = args.getOrNull(1) as? Function ?: return Context.getUndefinedValue()
                    try {
                        fn.call(cx, scope, thisObj, emptyArray())
                        testResults.add(testName to true)
                    } catch (e: Exception) {
                        testResults.add("$testName (${e.message})" to false)
                    }
                    return Context.getUndefinedValue()
                }
            })

            // 2. Объект response (response.status, response.body, response.headers)
            val responseObj = cx.newObject(scope)
            ScriptableObject.putProperty(responseObj, "status", statusCode)

            // Пробуем распарсить body как JSON-объект, иначе отдаём строкой
            val trimmedBody = rawBody.trim()
            val parsedBody: Any = if (trimmedBody.startsWith("{") || trimmedBody.startsWith("[")) {
                try {
                    NativeJSON.parse(cx, scope, trimmedBody, org.mozilla.javascript.Callable { _, _, _, args -> args.getOrNull(1) })
                } catch (_: Exception) {
                    rawBody
                }
            } else {
                rawBody
            }
            ScriptableObject.putProperty(responseObj, "body", parsedBody)

            val headersObj = cx.newObject(scope)
            ScriptableObject.putProperty(headersObj, "valueOf", object : BaseJsFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val targetHeader = Context.toString(args.getOrNull(0) ?: return null)
                    val matched = headers.entries.firstOrNull { it.key.equals(targetHeader, ignoreCase = true) }
                    return matched?.value?.firstOrNull()
                }
            })
            ScriptableObject.putProperty(responseObj, "headers", headersObj)

            ScriptableObject.putProperty(scope, "client", clientObj)
            ScriptableObject.putProperty(scope, "response", responseObj)

            // 3. Выполняем пользовательский скрипт
            cx.evaluateString(scope, script, "post-response-script.js", 1, null)

            return ScriptExecutionReport(logs, testResults, null)
        } catch (e: Exception) {
            return ScriptExecutionReport(logs, testResults, e.message ?: e.toString())
        } finally {
            Context.exit()
        }
    }

    private abstract class BaseJsFunction : org.mozilla.javascript.BaseFunction()
}

