package com.example.httpclient

import com.intellij.lang.Language
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLanguageInjectionHost

class HttpScriptLanguageInjector : MultiHostInjector {

    override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
        if (context !is HttpScriptElement) return

        // Ищем доступный в IDE диалект JavaScript (если установлен JS-плагин или граал/сторонний движок)
        val jsLanguage = findJavaScriptLanguage() ?: return

        val fullText = context.text
        val openIdx = fullText.indexOf("{%")
        val closeIdx = fullText.lastIndexOf("%}")
        if (openIdx == -1 || closeIdx <= openIdx + 2) return

        val codeStart = openIdx + 2
        val codeEnd = closeIdx

        registrar.startInjecting(jsLanguage)
        registrar.addPlace(
            HTTP_CLIENT_JS_PRELUDE,
            "\n",
            context as PsiLanguageInjectionHost,
            TextRange(codeStart, codeEnd)
        )
        registrar.doneInjecting()
    }

    override fun elementsToInjectIn(): List<Class<out PsiElement>> {
        return listOf(HttpScriptElement::class.java)
    }

    private fun findJavaScriptLanguage(): Language? {
        val candidateIds = listOf("JavaScript", "ECMAScript 6", "Nashorn JS")
        for (id in candidateIds) {
            val lang = Language.findLanguageByID(id)
            if (lang != null) return lang
        }
        return null
    }

    companion object {
        // Виртуальный заголовок для анализатора JS: подавляет ошибки "Unresolved variable client/response"
        // и даёт автодополнение методов client.global.*, client.test, client.assert, response.*
        private const val HTTP_CLIENT_JS_PRELUDE = """
            var client = {
                global: {
                    set: function(name, value) {},
                    get: function(name) { return ""; },
                    clear: function(name) {},
                    clearAll: function() {}
                },
                test: function(name, func) {},
                assert: function(condition, message) {},
                log: function(text) {}
            };
            var response = {
                status: 200,
                body: {},
                headers: {
                    valueOf: function(headerName) { return ""; }
                }
            };
        """
    }
}
