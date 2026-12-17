package com.example.httpclient

import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindIntText
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.toNullableProperty
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer

class HttpClientConfigurable : BoundConfigurable("HTTP Client CE") {

    private val settings = HttpClientSettingsState.getInstance()

    override fun createPanel(): DialogPanel = panel {
        group("Network & Timeouts") {
            row("Connection timeout (seconds):") {
                intTextField(range = 1..300)
                    .bindIntText(settings::connectTimeoutSeconds)
            }
            row("Request timeout (seconds):") {
                intTextField(range = 1..3600)
                    .bindIntText(settings::requestTimeoutSeconds)
            }
            row("Redirect policy:") {
                comboBox(
                    items = RedirectPolicyOption.entries,
                    renderer = textListCellRenderer { it?.label ?: "" }
                ).bindItem(settings::redirectPolicy.toNullableProperty())
            }
            row {
                checkBox("Ignore SSL/TLS certificate validation errors (trust self-signed certificates)")
                    .bindSelected(settings::trustAllCertificates)
                    .comment("Useful for local development servers. Do not enable for untrusted networks.")
            }
        }

        group("Response View & History") {
            row {
                checkBox("Automatically pretty-print JSON responses")
                    .bindSelected(settings::prettyPrintJson)
            }
            row("Max history entries:") {
                intTextField(range = 5..500)
                    .bindIntText(settings::maxHistorySize)
            }
        }
    }
}
