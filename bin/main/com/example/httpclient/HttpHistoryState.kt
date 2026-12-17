package com.example.httpclient

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.project.Project

@Service(Service.Level.PROJECT)
@State(
    name = "HttpClientCeHistoryState",
    storages = [Storage("httpClientHistory.xml")]
)
class HttpHistoryState : PersistentStateComponent<HttpHistoryState.State> {

    data class PersistedHistoryItem(
        var name: String? = null,
        var method: String = "GET",
        var url: String = "",
        var headers: MutableMap<String, String> = linkedMapOf(),
        var body: String? = null,
        var statusCode: Int? = null,
        var elapsedMs: Long = 0L,
        var formattedOutput: String = "",
        var responseSizeBytes: Long? = null,
        var timestampEpochMs: Long = System.currentTimeMillis()
    )

    class State {
        var items: MutableList<PersistedHistoryItem> = mutableListOf()
    }

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    /**
     * Добавляет запись в историю с автоматической маскировкой чувствительных заголовков
     * (Authorization, X-Api-Key, Cookie, Set-Cookie и др.) перед сохранением на диск.
     */
    fun addEntry(entry: HttpHistoryEntry, maxEntries: Int = 50) {
        val maskedHeaders = LinkedHashMap<String, String>()
        for ((key, value) in entry.request.headers) {
            maskedHeaders[key] = if (SensitiveHeaderMasker.isSensitiveHeaderName(key)) {
                maskSecretValue(value)
            } else {
                value
            }
        }

        val item = PersistedHistoryItem(
            name = entry.request.name,
            method = entry.request.method,
            url = entry.request.url,
            headers = maskedHeaders,
            body = entry.request.body,
            statusCode = entry.statusCode,
            elapsedMs = entry.elapsedMs,
            formattedOutput = maskSensitiveLinesInOutput(entry.formattedOutput),
            responseSizeBytes = entry.responseSizeBytes,
            timestampEpochMs = System.currentTimeMillis()
        )

        myState.items.add(0, item)
        val limit = maxEntries.coerceAtLeast(1)
        while (myState.items.size > limit) {
            myState.items.removeAt(myState.items.lastIndex)
        }
    }

    fun getEntries(): List<HttpHistoryEntry> {
        return myState.items.map { item ->
            HttpHistoryEntry(
                request = ParsedHttpRequest(
                    method = item.method,
                    url = item.url,
                    headers = LinkedHashMap(item.headers),
                    body = item.body,
                    name = item.name
                ),
                statusCode = item.statusCode,
                elapsedMs = item.elapsedMs,
                formattedOutput = item.formattedOutput,
                responseSizeBytes = item.responseSizeBytes ?: item.formattedOutput.toByteArray().size.toLong()
            )
        }
    }

    fun clear() {
        myState.items.clear()
    }

    private fun maskSecretValue(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val spaceIdx = trimmed.indexOf(' ')
        if (spaceIdx > 0) {
            val scheme = trimmed.substring(0, spaceIdx)
            val credential = trimmed.substring(spaceIdx + 1).trim()
            return "$scheme ${maskPlainToken(credential)}"
        }
        return maskPlainToken(trimmed)
    }

    private fun maskPlainToken(token: String): String {
        return when {
            token.length <= 4 -> "****"
            token.length <= 8 -> "${token.take(2)}****"
            else -> "${token.take(4)}****${token.takeLast(2)}"
        }
    }

    private fun maskSensitiveLinesInOutput(output: String): String {
        return output.lines().joinToString("\n") { line ->
            val colonIdx = line.indexOf(':')
            if (colonIdx > 0 && !line.trimStart().startsWith("//")) {
                val headerName = line.substring(0, colonIdx).trim()
                if (SensitiveHeaderMasker.isSensitiveHeaderName(headerName)) {
                    val rawVal = line.substring(colonIdx + 1).trim()
                    "$headerName: ${maskSecretValue(rawVal)}"
                } else {
                    line
                }
            } else {
                line
            }
        }
    }

    companion object {
        fun getInstance(project: Project): HttpHistoryState {
            return project.getService(HttpHistoryState::class.java)
        }
    }
}


