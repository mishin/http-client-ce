package com.example.httpclient

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject

object HttpScriptEngine {

    fun executePreRequestScript(
        script: String,
        requestVariables: MutableMap<String, String>,
        globalVariables: MutableMap<String, String>
    ) {
        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1
            val scope = cx.initStandardObjects()

            val clientObj = cx.newObject(scope)
            val globalObj = cx.newObject(scope)
            ScriptableObject.putProperty(globalObj, "set", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                    val k = args.getOrNull(0)?.toString() ?: return Context.getUndefinedValue()
                    globalVariables[k] = args.getOrNull(1)?.toString().orEmpty()
                    return Context.getUndefinedValue()
                }
            })
            ScriptableObject.putProperty(globalObj, "get", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val k = args.getOrNull(0)?.toString() ?: return null
                    return globalVariables[k]
                }
            })
            ScriptableObject.putProperty(clientObj, "global", globalObj)
            ScriptableObject.putProperty(clientObj, "log", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any =
                    Context.getUndefinedValue()
            })

            val requestObj = cx.newObject(scope)
            val reqVarsObj = cx.newObject(scope)
            ScriptableObject.putProperty(reqVarsObj, "set", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                    val k = args.getOrNull(0)?.toString() ?: return Context.getUndefinedValue()
                    requestVariables[k] = args.getOrNull(1)?.toString().orEmpty()
                    return Context.getUndefinedValue()
                }
            })
            ScriptableObject.putProperty(reqVarsObj, "get", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val k = args.getOrNull(0)?.toString() ?: return null
                    return requestVariables[k] ?: globalVariables[k]
                }
            })
            ScriptableObject.putProperty(requestObj, "variables", reqVarsObj)

            bindBuiltInGlobals(cx, scope, clientObj, requestObj, null)
            cx.evaluateString(scope, script, "pre-request-preview.js", 1, null)
        } finally {
            Context.exit()
        }
    }

    private fun bindBuiltInGlobals(
        cx: Context,
        scope: Scriptable,
        clientBridge: Any,
        requestBridge: Any?,
        responseBridge: Any?
    ) {
        ScriptableObject.putProperty(scope, "client", Context.javaToJS(clientBridge, scope))
        ScriptableObject.putProperty(scope, "crypto", Context.javaToJS(HttpScriptCryptoBridge(), scope))
        if (requestBridge != null) {
            ScriptableObject.putProperty(scope, "request", Context.javaToJS(requestBridge, scope))
        }
        if (responseBridge != null) {
            ScriptableObject.putProperty(scope, "response", Context.javaToJS(responseBridge, scope))
        }
    }
}
