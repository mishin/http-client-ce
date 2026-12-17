package com.example.httpclient

import com.intellij.lang.ASTNode
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement

class HttpFoldingBuilder : FoldingBuilderEx(), DumbAware {

    override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean): Array<FoldingDescriptor> {
        val file = root.containingFile ?: return FoldingDescriptor.EMPTY_ARRAY
        val ext = file.virtualFile?.extension?.lowercase()
        if (ext != "http" && ext != "rest") return FoldingDescriptor.EMPTY_ARRAY

        val lineCount = document.lineCount
        if (lineCount == 0) return FoldingDescriptor.EMPTY_ARRAY

        val descriptors = mutableListOf<FoldingDescriptor>()
        val text = document.text

        // Разбиваем файл на логические секции запросов (границы по ###)
        val sectionStarts = mutableListOf<Int>()
        for (i in 0 until lineCount) {
            val line = getLineText(document, text, i).trim()
            if (line.startsWith("###")) {
                sectionStarts.add(i)
            }
        }

        // Если файл начинается без ###, но содержит запросы до первого ###
        if (sectionStarts.isEmpty() || sectionStarts.first() > 0) {
            val firstRequestLine = (0 until (sectionStarts.firstOrNull() ?: lineCount)).firstOrNull { lineIdx ->
                HttpParser.isRequestStartLine(getLineText(document, text, lineIdx))
            }
            if (firstRequestLine != null) {
                sectionStarts.add(0, firstRequestLine)
            }
        }

        for (idx in sectionStarts.indices) {
            val secStartLine = sectionStarts[idx]
            val secEndLimit = if (idx + 1 < sectionStarts.size) sectionStarts[idx + 1] - 1 else lineCount - 1

            // Находим последнюю непустую строку секции, чтобы не захватывать пустые отступы перед следующим ###
            var secEndLine = secEndLimit
            while (secEndLine > secStartLine && getLineText(document, text, secEndLine).isBlank()) {
                secEndLine--
            }

            // 1. Сворачивание всей секции запроса (если занимает >= 2 строк)
            if (secEndLine > secStartLine) {
                val startOffset = document.getLineStartOffset(secStartLine)
                val endOffset = document.getLineEndOffset(secEndLine)
                if (endOffset > startOffset) {
                    val headerLine = getLineText(document, text, secStartLine).trim()
                    val placeholder = buildSectionPlaceholder(document, text, secStartLine, secEndLine, headerLine)
                    descriptors.add(
                        FoldingDescriptor(
                            root.node,
                            TextRange(startOffset, endOffset),
                            null,
                            placeholder
                        )
                    )
                }
            }

            // 2. Внутри секции ищем тело запроса и многострочные блоки > {% ... %}
            collectInnerRegions(root, document, text, secStartLine, secEndLine, descriptors)
        }

        return descriptors.toTypedArray()
    }

    private fun collectInnerRegions(
        root: PsiElement,
        document: Document,
        text: String,
        secStartLine: Int,
        secEndLine: Int,
        descriptors: MutableList<FoldingDescriptor>
    ) {
        var requestLine = -1
        for (i in secStartLine..secEndLine) {
            if (HttpParser.isRequestStartLine(getLineText(document, text, i))) {
                requestLine = i
                break
            }
        }
        if (requestLine == -1) return

        // Ищем разделительную пустую строку после заголовков
        var bodyStartLine = -1
        for (i in (requestLine + 1)..secEndLine) {
            if (getLineText(document, text, i).isBlank()) {
                // Первая непустая строка после пустой строки — начало тела или скрипта
                for (j in (i + 1)..secEndLine) {
                    if (getLineText(document, text, j).isNotBlank()) {
                        bodyStartLine = j
                        break
                    }
                }
                break
            }
        }

        if (bodyStartLine == -1) return

        // Ищем начало пост-скрипта > {%
        var scriptStartLine = -1
        for (i in bodyStartLine..secEndLine) {
            if (getLineText(document, text, i).trim().startsWith("> {%")) {
                scriptStartLine = i
                break
            }
        }

        // 2a. Сворачивание тела запроса (от bodyStartLine до строки перед скриптом или конца секции)
        var bodyEndLine = if (scriptStartLine != -1) scriptStartLine - 1 else secEndLine
        while (bodyEndLine > bodyStartLine && getLineText(document, text, bodyEndLine).isBlank()) {
            bodyEndLine--
        }

        if (bodyEndLine > bodyStartLine) {
            val startOffset = document.getLineStartOffset(bodyStartLine)
            val endOffset = document.getLineEndOffset(bodyEndLine)
            val firstBodyLine = getLineText(document, text, bodyStartLine).trim()
            val placeholder = when {
                firstBodyLine.startsWith("{") -> "{ ... }"
                firstBodyLine.startsWith("[") -> "[ ... ]"
                firstBodyLine.startsWith("<") -> "<...>"
                else -> "... (${bodyEndLine - bodyStartLine + 1} lines)"
            }
            descriptors.add(
                FoldingDescriptor(
                    root.node,
                    TextRange(startOffset, endOffset),
                    null,
                    placeholder
                )
            )
        }

        // 2b. Сворачивание многострочного пост-скрипта > {% ... %}
        if (scriptStartLine != -1) {
            var scriptEndLine = secEndLine
            for (i in scriptStartLine..secEndLine) {
                if (getLineText(document, text, i).trim().endsWith("%}")) {
                    scriptEndLine = i
                    break
                }
            }
            if (scriptEndLine > scriptStartLine) {
                val startOffset = document.getLineStartOffset(scriptStartLine)
                val endOffset = document.getLineEndOffset(scriptEndLine)
                descriptors.add(
                    FoldingDescriptor(
                        root.node,
                        TextRange(startOffset, endOffset),
                        null,
                        "> {% ... %}"
                    )
                )
            }
        }
    }

    private fun buildSectionPlaceholder(
        document: Document,
        text: String,
        secStartLine: Int,
        secEndLine: Int,
        headerLine: String
    ): String {
        // Если секция начинается с пустого разделителя "###", подтягиваем первую строку запроса в заголовок
        if (headerLine == "###") {
            for (i in (secStartLine + 1)..secEndLine) {
                val line = getLineText(document, text, i).trim()
                if (HttpParser.isRequestStartLine(line)) {
                    return "### $line ..."
                }
            }
        }
        return "$headerLine ..."
    }

    private fun getLineText(document: Document, fullText: String, lineIndex: Int): String {
        return fullText.substring(
            document.getLineStartOffset(lineIndex),
            document.getLineEndOffset(lineIndex)
        )
    }

    override fun getPlaceholderText(node: ASTNode): String = "..."

    override fun isCollapsedByDefault(node: ASTNode): Boolean = false
}
