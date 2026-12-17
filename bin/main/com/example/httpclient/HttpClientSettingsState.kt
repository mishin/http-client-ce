package com.example.httpclient

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.util.xmlb.XmlSerializerUtil

enum class RedirectPolicyOption(val label: String) {
    NORMAL("Follow redirects (NORMAL)"),
    NEVER("Do not follow redirects (NEVER)")
}

@Service(Service.Level.APP)
@State(
    name = "com.example.httpclient.HttpClientSettingsState",
    storages = [Storage("http-client-ce.xml")]
)
class HttpClientSettingsState : PersistentStateComponent<HttpClientSettingsState> {

    var connectTimeoutSeconds: Int = 15
    var requestTimeoutSeconds: Int = 30
    var readTimeoutSeconds: Int = 30
    var redirectPolicy: RedirectPolicyOption = RedirectPolicyOption.NORMAL
    var trustAllCertificates: Boolean = false
    var prettyPrintJson: Boolean = true
    var maxHistorySize: Int = 50
    var defaultUserAgent: String = "HTTP-Client-CE/1.0"
    var grpcurlPath: String = "grpcurl"
    var wsDefaultFrameDelayMs: Long = 300L
    var wsListenAfterSendMs: Long = 1500L

    override fun getState(): HttpClientSettingsState = this

    override fun loadState(state: HttpClientSettingsState) {
        XmlSerializerUtil.copyBean(state, this)
    }

    companion object {
        fun getInstance(): HttpClientSettingsState {
            return ApplicationManager.getApplication().getService(HttpClientSettingsState::class.java)
        }
    }
}
