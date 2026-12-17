package com.example.httpclient

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.extapi.psi.PsiFileBase
import com.intellij.lang.ASTNode
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiBuilder
import com.intellij.lang.PsiParser
import com.intellij.lexer.Lexer
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.TokenSet

class HttpPsiFile(viewProvider: FileViewProvider) : PsiFileBase(viewProvider, HttpLanguage) {
    override fun getFileType(): FileType = HttpFileType.INSTANCE
}

class HttpParserDefinition : ParserDefinition {
    override fun createLexer(project: Project?): Lexer = HttpLexer()

    override fun createParser(project: Project?): PsiParser = PsiParser { root, builder ->
        val rootMarker = builder.mark()
        var inRequestBlock = false
        var afterHeadersEmptyLine = false
        var bodyMarker: PsiBuilder.Marker? = null

        while (!builder.eof()) {
            val tokenType = builder.tokenType
            val tokenText = builder.tokenText ?: ""

            when {
                tokenType == HttpTokenTypes.SEPARATOR -> {
                    bodyMarker?.done(HttpElementTypes.REQUEST_BODY)
                    bodyMarker = null
                    inRequestBlock = false
                    afterHeadersEmptyLine = false
                    builder.advanceLexer()
                }
                tokenType == HttpTokenTypes.METHOD -> {
                    bodyMarker?.done(HttpElementTypes.REQUEST_BODY)
                    bodyMarker = null
                    inRequestBlock = true
                    afterHeadersEmptyLine = false
                    builder.advanceLexer()
                }
                tokenType == HttpTokenTypes.SCRIPT_BLOCK -> {
                    bodyMarker?.done(HttpElementTypes.REQUEST_BODY)
                    bodyMarker = null
                    afterHeadersEmptyLine = false
                    builder.advanceLexer()
                }
                inRequestBlock && !afterHeadersEmptyLine && isBlankLineToken(builder) -> {
                    // Пустая строка после заголовков открывает зону тела запроса
                    afterHeadersEmptyLine = true
                    builder.advanceLexer()
                }
                inRequestBlock && afterHeadersEmptyLine -> {
                    if (bodyMarker == null && tokenText.isNotBlank()) {
                        bodyMarker = builder.mark()
                    }
                    builder.advanceLexer()
                }
                else -> {
                    builder.advanceLexer()
                }
            }
        }

        bodyMarker?.done(HttpElementTypes.REQUEST_BODY)
        rootMarker.done(root)
        builder.treeBuilt
    }

    private fun isBlankLineToken(builder: PsiBuilder): Boolean {
        val text = builder.tokenText ?: return false
        if (text != "\n" && text != "\r\n") return false
        val prev = builder.rawLookup(-1)
        return prev != null && (builder.rawTokenTypeStart(0) - builder.rawTokenTypeStart(-1) <= 2) &&
            (prev == HttpTokenTypes.TEXT)
    }

    override fun getFileNodeType(): IFileElementType = FILE_NODE_TYPE
    override fun getCommentTokens(): TokenSet = TokenSet.create(HttpTokenTypes.COMMENT)
    override fun getStringLiteralElements(): TokenSet = TokenSet.EMPTY

    override fun createElement(node: ASTNode): PsiElement {
        return if (node.elementType == HttpElementTypes.REQUEST_BODY) {
            HttpBodyElement(node)
        } else {
            ASTWrapperPsiElement(node)
        }
    }

    override fun createFile(viewProvider: FileViewProvider): PsiFile = HttpPsiFile(viewProvider)

    companion object {
        val FILE_NODE_TYPE = IFileElementType(HttpLanguage)
    }
}
