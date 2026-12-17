package com.example.httpclient

import com.intellij.formatting.Alignment
import com.intellij.formatting.Block
import com.intellij.formatting.ChildAttributes
import com.intellij.formatting.FormattingContext
import com.intellij.formatting.FormattingModel
import com.intellij.formatting.FormattingModelBuilder
import com.intellij.formatting.FormattingModelProvider
import com.intellij.formatting.Indent
import com.intellij.formatting.Spacing
import com.intellij.formatting.Wrap
import com.intellij.lang.ASTNode
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.impl.source.codeStyle.PostFormatProcessor

class HttpFormattingModelBuilder : FormattingModelBuilder {

    override fun createModel(formattingContext: FormattingContext): FormattingModel {
        val file = formattingContext.containingFile
        val rootBlock = HttpRootLeafBlock(file.node)
        return FormattingModelProvider.createFormattingModelForPsiFile(
            file,
            rootBlock,
            formattingContext.codeStyleSettings
        )
    }

    private class HttpRootLeafBlock(private val node: ASTNode) : Block {
        override fun getTextRange(): TextRange = node.textRange
        override fun getSubBlocks(): List<Block> = emptyList()
        override fun getWrap(): Wrap? = null
        override fun getIndent(): Indent = Indent.getNoneIndent()
        override fun getAlignment(): Alignment? = null
        override fun getSpacing(child1: Block?, child2: Block): Spacing? = null
        override fun getChildAttributes(newChildIndex: Int): ChildAttributes =
            ChildAttributes(Indent.getNoneIndent(), null)
        override fun isIncomplete(): Boolean = false
        override fun isLeaf(): Boolean = true
    }
}

/**
 * Выполняет структурное форматирование .http файла (выравнивание заголовков и JSON-тел)
 * при вызове Reformat Code (Ctrl+Alt+L / Cmd+Alt+L).
 */
class HttpPostFormatProcessor : PostFormatProcessor {

    override fun processElement(source: PsiElement, settings: CodeStyleSettings): PsiElement {
        val containingFile = source.containingFile ?: return source
        if (containingFile.fileType != HttpFileType.INSTANCE) return source
        processText(containingFile, source.textRange, settings)
        return source
    }

    override fun processText(source: PsiFile, rangeToReformat: TextRange, settings: CodeStyleSettings): TextRange {
        if (source.fileType != HttpFileType.INSTANCE) return rangeToReformat

        val project = source.project
        val docManager = PsiDocumentManager.getInstance(project)
        val document = docManager.getDocument(source) ?: return rangeToReformat
        docManager.doPostponedOperationsAndUnblockDocument(document)

        val indentSize = settings.getIndentOptions(HttpFileType.INSTANCE).INDENT_SIZE.coerceIn(1, 8)
        val originalFullText = document.text

        // Если выделен весь файл — форматируем весь документ целиком
        if (rangeToReformat.startOffset == 0 && rangeToReformat.endOffset >= originalFullText.length) {
            val formattedFull = HttpCodeFormatter.formatHttpDocument(originalFullText, indentSize)
            if (formattedFull != originalFullText) {
                document.setText(formattedFull)
                docManager.commitDocument(document)
            }
            return TextRange(0, document.textLength)
        }

        // Если выделен фрагмент — расширяем границы до полных строк и форматируем выбранный диапазон
        val startLine = document.getLineNumber(rangeToReformat.startOffset)
        val endLine = document.getLineNumber(rangeToReformat.endOffset.coerceAtMost((document.textLength - 1).coerceAtLeast(0)))
        val safeStart = document.getLineStartOffset(startLine)
        val safeEnd = document.getLineEndOffset(endLine)

        val selectedSlice = originalFullText.substring(safeStart, safeEnd)
        val formattedSlice = HttpCodeFormatter.formatHttpDocument(selectedSlice, indentSize).trimEnd('\n')

        if (formattedSlice != selectedSlice) {
            document.replaceString(safeStart, safeEnd, formattedSlice)
            docManager.commitDocument(document)
        }
        return TextRange(safeStart, (safeStart + formattedSlice.length).coerceAtMost(document.textLength))
    }
}
