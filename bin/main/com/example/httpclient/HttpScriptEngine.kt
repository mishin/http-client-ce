    private fun bindBuiltInGlobals(
        cx: org.mozilla.javascript.Context,
        scope: org.mozilla.javascript.Scriptable,
        clientBridge: Any,
        requestBridge: Any?,
        responseBridge: Any?
    ) {
        org.mozilla.javascript.ScriptableObject.putProperty(
            scope,
            "client",
            org.mozilla.javascript.Context.javaToJS(clientBridge, scope)
        )
        org.mozilla.javascript.ScriptableObject.putProperty(
            scope,
            "crypto",
            org.mozilla.javascript.Context.javaToJS(HttpScriptCryptoBridge(), scope)
        )
        if (requestBridge != null) {
            org.mozilla.javascript.ScriptableObject.putProperty(
                scope,
                "request",
                org.mozilla.javascript.Context.javaToJS(requestBridge, scope)
            )
        }
        if (responseBridge != null) {
            org.mozilla.javascript.ScriptableObject.putProperty(
                scope,
                "response",
                org.mozilla.javascript.Context.javaToJS(responseBridge, scope)
            )
        }
    }
