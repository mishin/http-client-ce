package com.example.httpclient

import com.intellij.lexer.Lexer
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.colors.TextAttributesKey.createTextAttributesKey
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.tree.IElementType

object HttpHighlighterColors {
    val SEPARATOR = createTextAttributesKey("HTTP_CE_SEPARATOR", DefaultLanguageHighlighterColors.DOC_COMMENT_TAG)
    val COMMENT = createTextAttributesKey("HTTP_CE_COMMENT", DefaultLanguageHighlighterColors.LINE_COMMENT)
    val METHOD = createTextAttributesKey("HTTP_CE_METHOD", DefaultLanguageHighlighterColors.KEYWORD)
    val URL = createTextAttributesKey("HTTP_CE_URL", DefaultLanguageHighlighterColors.STRING)
    val HEADER_KEY = createTextAttributesKey("HTTP_CE_HEADER_KEY", DefaultLanguageHighlighterColors.INSTANCE_FIELD)
    val COLON = createTextAttributesKey("HTTP_CE_COLON", DefaultLanguageHighlighterColors.OPERATION_SIGN)
    val HEADER_VALUE = createTextAttributesKey("HTTP_CE_HEADER_VALUE", DefaultLanguageHighlighterColors.STRING)
    val VAR_DECL = createTextAttributesKey("HTTP_CE_VAR_DECL", DefaultLanguageHighlighterColors.LOCAL_VARIABLE)
    val VARIABLE = createTextAttributesKey("HTTP_CE_VARIABLE", DefaultLanguageHighlighterColors.TEMPLATE_LANGUAGE_COLOR)
    val SCRIPT_BLOCK = createTextAttributesKey("HTTP_CE_SCRIPT_BLOCK", DefaultLanguageHighlighterColors.METADATA)
}

class HttpSyntaxHighlighter : SyntaxHighlighterBase() {
    override fun getHighlightingLexer(): Lexer = HttpLexer()

    override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> {
        return when (tokenType) {
            HttpTokenTypes.SEPARATOR -> pack(HttpHighlighterColors.SEPARATOR)
            HttpTokenTypes.COMMENT -> pack(HttpHighlighterColors.COMMENT)
            HttpTokenTypes.METHOD -> pack(HttpHighlighterColors.METHOD)
            HttpTokenTypes.URL -> pack(HttpHighlighterColors.URL)
            HttpTokenTypes.HEADER_KEY -> pack(HttpHighlighterColors.HEADER_KEY)
            HttpTokenTypes.COLON, HttpTokenTypes.EQUALS -> pack(HttpHighlighterColors.COLON)
            HttpTokenTypes.HEADER_VALUE -> pack(HttpHighlighterColors.HEADER_VALUE)
            HttpTokenTypes.VAR_DECL -> pack(HttpHighlighterColors.VAR_DECL)
            HttpTokenTypes.VARIABLE -> pack(HttpHighlighterColors.VARIABLE)
            HttpTokenTypes.SCRIPT_BLOCK -> pack(HttpHighlighterColors.SCRIPT_BLOCK)
            else -> EMPTY_KEYS
        }
    }

    companion object {
        private val EMPTY_KEYS = emptyArray<TextAttributesKey>()
    }
}

class HttpSyntaxHighlighterFactory : SyntaxHighlighterFactory() {
    override fun getSyntaxHighlighter(project: Project?, virtualFile: VirtualFile?): SyntaxHighlighter {
        return HttpSyntaxHighlighter()
    }
}
