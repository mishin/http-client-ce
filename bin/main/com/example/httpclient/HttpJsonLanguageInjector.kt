package com.example.httpclient

import com.intellij.lang.Language
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLanguageInjectionHost

class HttpJsonLanguageInjector : MultiHostInjector {

    private val unquotedVarRegex = Regex("(?<!\")\\{\\{[^{}]+}}(?!\")")

    override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
        if (context !is HttpBodyElement) return

        val jsonLanguage = Language.findLanguageByID("JSON") ?: return
        val fullText = context.text
        val trimmed = fullText.trim()

        // Внедряем JSON только если тело начинается с '{' или '[' и не является multipart-запросом
        if ((!trimmed.startsWith("{") && !trimmed.startsWith("[")) || trimmed.startsWith("--")) {
            return
        }

        val startOffset = fullText.indexOfFirst { !it.isWhitespace() }
        val endOffset = fullText.indexOfLast { !it.isWhitespace() } + 1
        if (startOffset < 0 || endOffset <= startOffset) return

        val bodySlice = fullText.substring(startOffset, endOffset)
        val unquotedMatches = unquotedVarRegex.findAll(bodySlice).toList()

        registrar.startInjecting(jsonLanguage)

        if (unquotedMatches.isEmpty()) {
            // Обычный JSON или JSON с переменными внутри кавычек ("{{$uuid}}")
            registrar.addPlace(null, null, context as PsiLanguageInjectionHost, TextRange(startOffset, endOffset))
        } else {
            // Разбиваем диапазон по некавыченным {{var}}, подставляя "0" для валидности JSON-AST
            var cursor = 0
            for (match in unquotedMatches) {
                val segStart = startOffset + cursor
                val segEnd = startOffset + match.range.first
                if (segEnd > segStart) {
                    registrar.addPlace(
                        if (cursor == 0) null else "0",
                        null,
                        context as PsiLanguageInjectionHost,
                        TextRange(segStart, segEnd)
                    )
                }
                cursor = match.range.last + 1
            }
            val tailStart = startOffset + cursor
            if (tailStart < endOffset) {
                registrar.addPlace("0", null, context as PsiLanguageInjectionHost, TextRange(tailStart, endOffset))
            }
        }

        registrar.doneInjecting()
    }

    override fun elementsToInjectIn(): List<Class<out PsiElement>> {
        return listOf(HttpBodyElement::class.java)
    }
}
