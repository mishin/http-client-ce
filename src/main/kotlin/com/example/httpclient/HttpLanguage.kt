package com.example.httpclient

import com.intellij.lang.Language
import com.intellij.psi.tree.IElementType

object HttpLanguage : Language("HTTPRequestCE") {
    @JvmField
    val INSTANCE: HttpLanguage = this
}

class HttpTokenType(debugName: String) : IElementType(debugName, HttpLanguage)

class HttpElementType(debugName: String) : IElementType(debugName, HttpLanguage)

object HttpElementTypes {
    val REQUEST_BODY = HttpElementType("REQUEST_BODY")
    val POST_SCRIPT = HttpElementType("POST_SCRIPT")
}

object HttpTokenTypes {
    val SEPARATOR = HttpTokenType("SEPARATOR")
    val COMMENT = HttpTokenType("COMMENT")
    val METHOD = HttpTokenType("METHOD")
    val URL = HttpTokenType("URL")
    val HEADER_KEY = HttpTokenType("HEADER_KEY")
    val COLON = HttpTokenType("COLON")
    val HEADER_VALUE = HttpTokenType("HEADER_VALUE")
    val VAR_DECL = HttpTokenType("VAR_DECL")
    val EQUALS = HttpTokenType("EQUALS")
    val VARIABLE = HttpTokenType("VARIABLE")
    val SCRIPT_BLOCK = HttpTokenType("SCRIPT_BLOCK")
    val TEXT = HttpTokenType("TEXT")
}
