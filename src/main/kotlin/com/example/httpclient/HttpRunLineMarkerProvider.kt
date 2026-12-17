package com.example.httpclient

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPlainText
import com.intellij.psi.util.PsiTreeUtil

class HttpRunLineMarkerProvider : LineMarkerProvider {

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? {
        // Для PlainTextLanguage весь текст файла представлен одним узлом PsiPlainText
        if (element !is PsiPlainText) return null
        return null
    }

    override fun collectSlowLineMarkers(
        elements: MutableList<out PsiElement>,
        result: MutableCollection<in LineMarkerInfo<*>>
    ) {
        val plainText = elements.filterIsInstance<PsiPlainText>().firstOrNull() ?: return
        val file = plainText.containingFile ?: return
        val extension = file.virtualFile?.extension?.lowercase() ?: return
        if (extension != "http" && extension != "rest") return

        val document = file.viewProvider.document ?: return
        val text = document.text

        for (lineIndex in 0 until document.lineCount) {
            val startOffset = document.getLineStartOffset(lineIndex)
            val endOffset = document.getLineEndOffset(lineIndex)
            val lineText = text.substring(startOffset, endOffset)

            if (HttpParser.isRequestStartLine(lineText)) {
                val anchorElement = PsiTreeUtil.getDeepestFirst(plainText)
                val marker = LineMarkerInfo(
                    anchorElement,
                    com.intellij.openapi.util.TextRange(startOffset, endOffset),
                    AllIcons.RunConfigurations.TestState.Run,
                    { "Execute HTTP Request" },
                    { _, _ ->
                        val parsed = HttpParser.parseAtLine(document.text, lineIndex)
                        if (parsed != null) {
                            HttpRequestRunner.execute(file.project, parsed)
                        }
                    },
                    GutterIconRenderer.Alignment.LEFT,
                    { "Run HTTP Request" }
                )
                result.add(marker)
            }
        }
    }
}
