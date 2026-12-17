package com.example.httpclient

object HttpVariableResolver {
    fun resolveText(template: String, variables: Map<String, String>): String {
        return HttpParser.substituteVariables(template, variables)
    }
}
