package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileTypes.LanguageFileType
import javax.swing.Icon

class HttpFileType private constructor() : LanguageFileType(HttpLanguage.INSTANCE) {
    override fun getName(): String = "HTTP Request"
    override fun getDescription(): String = "HTTP request file"
    override fun getDefaultExtension(): String = "http"
    override fun getIcon(): Icon = AllIcons.Nodes.PpWeb

    companion object {
        @JvmField
        val INSTANCE = HttpFileType()
    }
}
