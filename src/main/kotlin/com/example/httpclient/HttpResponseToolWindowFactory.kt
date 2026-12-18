package com.example.httpclient

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.speedSearch.FilteringListModel
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent

data class HttpHistoryEntry(
    val request: ParsedHttpRequest,
    var statusCode: Int?,
    var elapsedMs: Long,
    var formattedOutput: String,
    var rawBody: String? = null,
    var responseSizeBytes: Long? = null,
    val junitReport: JUnitSuiteReport? = null,
    val webSocketSessionId: String? = null,
    val sseStreamId: String? = null
)

object HttpSizeFormatter {
    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "0 B"
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f KB", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }
}

class HttpResponseToolWindowFactory : ToolWindowFactory, DumbAware {

    class ToolWindowState {
        val listModel = DefaultListModel<HttpHistoryEntry>()
        var historyList: JBList<HttpHistoryEntry>? = null
        var responseViewer: ResponseEditorViewer? = null
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val state = getOrCreateState(project)

        val filteringModel = FilteringListModel.create(state.listModel)
        val searchField = SearchTextField(true).apply {
            textEditor.emptyText.text = "Filter by method, URL, status (e.g. POST 200)..."
        }
        filteringModel.setCondition { entry -> matchesHistoryQuery(entry, searchField.text) }

        val viewer = ResponseEditorViewer(project)
        state.responseViewer = viewer

        val wsMessageField = JBTextField().apply {
            emptyText.text = "Enter text or JSON message to send over WebSocket (Enter to send)..."
        }
        val wsSendButton = JButton("Send", AllIcons.Actions.Execute)
        val wsPingButton = JButton("Ping")
        val wsDisconnectButton = JButton("Disconnect", AllIcons.Actions.Suspend)

        val wsControlsBar = JPanel(BorderLayout(6, 0)).apply {
            border = JBUI.Borders.empty(4, 6)
            isVisible = false
            val buttonsBox = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                add(wsSendButton)
                add(wsPingButton)
                add(wsDisconnectButton)
            }
            add(wsMessageField, BorderLayout.CENTER)
            add(buttonsBox, BorderLayout.EAST)
        }

        val historyList = JBList(filteringModel).apply {
            selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
            cellRenderer = HttpHistoryCellRenderer()
        }
        state.historyList = historyList

        fun sendCurrentWsMessage() {
            val selected = historyList.selectedValue ?: return
            val session = HttpWebSocketSessionManager.getSession(selected.webSocketSessionId) ?: return
            val text = wsMessageField.text
            if (text.isNotEmpty()) {
                session.sendTextFrame(text)
                wsMessageField.text = ""
            }
        }

        wsSendButton.addActionListener { sendCurrentWsMessage() }
        wsMessageField.addActionListener { sendCurrentWsMessage() }
        wsPingButton.addActionListener {
            val selected = historyList.selectedValue ?: return@addActionListener
            HttpWebSocketSessionManager.getSession(selected.webSocketSessionId)?.sendPing()
        }
        wsDisconnectButton.addActionListener {
            val selected = historyList.selectedValue ?: return@addActionListener
            HttpWebSocketSessionManager.getSession(selected.webSocketSessionId)?.closeSession()
            wsControlsBar.isVisible = false
        }

        historyList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                val selected = historyList.selectedValue
                if (selected != null) {
                    viewer.displayEntry(selected, scrollToBottom = false)
                    val activeWs = HttpWebSocketSessionManager.getSession(selected.webSocketSessionId)
                    wsControlsBar.isVisible = activeWs != null && activeWs.isConnected
                } else {
                    viewer.clear()
                    wsControlsBar.isVisible = false
                }
            }
        }

        searchField.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                filteringModel.refilter()
                if (filteringModel.size > 0 && historyList.selectedIndex == -1) {
                    historyList.selectedIndex = 0
                }
            }
        })

        val actionGroup = DefaultActionGroup().apply {
            add(RerunSelectedAction(project, historyList))
            add(StopSseStreamAction(historyList))
            add(SaveResponseToFileAction(project, historyList))
            add(ExportJUnitXmlAction(project, historyList, state))
            add(CompareResponsesAction(project, historyList))
            add(ManageGlobalVariablesAction(project))
            add(ClearCookiesAction(project))
            add(ClearHistoryAction(state))
        }

        val toolbar = ActionManager.getInstance()
            .createActionToolbar("HttpClientCE.ResponseToolbar", actionGroup, true)
            .apply {
                targetComponent = historyList
            }

        val topControlsPanel = JPanel(BorderLayout(0, 4)).apply {
            add(toolbar.component, BorderLayout.NORTH)
            add(searchField, BorderLayout.CENTER)
        }

        val leftPanel = JPanel(BorderLayout()).apply {
            add(topControlsPanel, BorderLayout.NORTH)
            add(JBScrollPane(historyList), BorderLayout.CENTER)
        }

        val rightPanel = JPanel(BorderLayout()).apply {
            add(viewer.component, BorderLayout.CENTER)
            add(wsControlsBar, BorderLayout.SOUTH)
        }

        val splitter = JBSplitter(false, 0.34f).apply {
            firstComponent = leftPanel
            secondComponent = rightPanel
        }

        val content = ContentFactory.getInstance().createContent(splitter, "", false)
        Disposer.register(content, viewer)
        toolWindow.contentManager.addContent(content)

        if (filteringModel.size > 0) {
            historyList.selectedIndex = 0
        }
    }

    /**
     * Обёртка над EditorEx с подсветкой синтаксиса (JSON / XML / HTML / PlainText)
     * и построением FoldRegion для JSON-объектов/массивов и XML/HTML-тегов.
     */
    class ResponseEditorViewer(private val project: Project) : Disposable {

        private val document = EditorFactory.getInstance().createDocument("")
        private val editor: EditorEx = (EditorFactory.getInstance().createViewer(document, project) as EditorEx).apply {
            settings.apply {
                isLineNumbersShown = true
                isFoldingOutlineShown = true
                isAutoCodeFoldingEnabled = true
                isRightMarginShown = false
                isUseSoftWraps = true
                isCaretRowShown = true
                additionalLinesCount = 2
                additionalColumnsCount = 2
            }
            colorsScheme = EditorColorsManager.getInstance().globalScheme
        }

        private var currentFileType: FileType = PlainTextFileType.INSTANCE

        val component = editor.component

        init {
            applyHighlighter(PlainTextFileType.INSTANCE)
        }

        fun displayEntry(entry: HttpHistoryEntry, scrollToBottom: Boolean) {
            val detectedType = detectResponseFileType(entry.formattedOutput, entry.rawBody)
            if (detectedType != currentFileType) {
                currentFileType = detectedType
                applyHighlighter(detectedType)
            }

            WriteCommandAction.runWriteCommandAction(project) {
                document.setText(entry.formattedOutput)
            }

            rebuildFoldRegions(entry.formattedOutput, detectedType)

            if (scrollToBottom) {
                editor.caretModel.moveToOffset(document.textLength)
                editor.scrollingModel.scrollToCaret(ScrollType.RELATIVE)
            } else {
                editor.caretModel.moveToOffset(0)
                editor.scrollingModel.scrollVertically(0)
            }
        }

        fun clear() {
            WriteCommandAction.runWriteCommandAction(project) {
                document.setText("")
            }
        }

        private fun applyHighlighter(fileType: FileType) {
            val highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(project, fileType)
            editor.highlighter = highlighter
        }

        /**
         * Строит сворачиваемые блоки (FoldRegion) для JSON ({...}, [...]) и XML/HTML (<tag>...</tag>)
         * прямо поверх read-only Document ответа.
         */
        private fun rebuildFoldRegions(text: String, fileType: FileType) {
            val foldingModel = editor.foldingModel
            foldingModel.runBatchFoldingOperation {
                for (region in foldingModel.allFoldRegions) {
                    foldingModel.removeFoldRegion(region)
                }

                if (text.isEmpty()) return@runBatchFoldingOperation

                val ext = fileType.defaultExtension.lowercase()
                val regions = when (ext) {
                    "json" -> computeJsonFoldRanges(text)
                    "xml", "html", "htm" -> computeXmlTagFoldRanges(text)
                    else -> emptyList()
                }

                for ((startOffset, endOffset, placeholder) in regions) {
                    if (endOffset > startOffset + 1 && endOffset <= document.textLength) {
                        val region = foldingModel.addFoldRegion(startOffset, endOffset, placeholder)
                        region?.isExpanded = true
                    }
                }
            }
        }

        private fun computeJsonFoldRanges(text: String): List<Triple<Int, Int, String>> {
            val result = mutableListOf<Triple<Int, Int, String>>()
            val stack = ArrayDeque<Pair<Char, Int>>()
            var inString = false
            var escaped = false

            // Пропускаем служебные строки заголовков '//' и HTTP-заголовки до пустой строки
            val bodyStartOffset = findBodyStartOffset(text)

            for (i in bodyStartOffset until text.length) {
                val ch = text[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inString = false
                    }
                    continue
                }

                when (ch) {
                    '"' -> inString = true
                    '{', '[' -> stack.addLast(ch to i)
                    '}', ']' -> {
                        val open = stack.removeLastOrNull() ?: continue
                        val expectedOpen = if (ch == '}') '{' else '['
                        if (open.first == expectedOpen) {
                            val start = open.second
                            val end = i + 1
                            // Сворачиваем только многострочные блоки
                            if (text.substring(start, end).contains('\n')) {
                                val placeholder = if (ch == '}') "{...}" else "[...]"
                                result.add(Triple(start, end, placeholder))
                            }
                        }
                    }
                }
            }
            return result
        }

        private fun computeXmlTagFoldRanges(text: String): List<Triple<Int, Int, String>> {
            val result = mutableListOf<Triple<Int, Int, String>>()
            val bodyStartOffset = findBodyStartOffset(text)
            val tagRegex = Regex("<(/?)([a-zA-Z0-9_.:-]+)(?:\\s[^<>]*?)?(/?)>")
            val stack = ArrayDeque<Pair<String, Int>>()

            for (match in tagRegex.findAll(text, bodyStartOffset)) {
                val isClosing = match.groupValues[1] == "/"
                val tagName = match.groupValues[2]
                val isSelfClosing = match.groupValues[3] == "/"

                if (isSelfClosing) continue

                if (!isClosing) {
                    stack.addLast(tagName to match.range.first)
                } else {
                    // Ищем парный открывающий тег сверху стека
                    while (stack.isNotEmpty()) {
                        val (openTag, openOffset) = stack.removeLast()
                        if (openTag.equals(tagName, ignoreCase = true)) {
                            val closeEnd = match.range.last + 1
                            if (text.substring(openOffset, closeEnd).contains('\n')) {
                                result.add(Triple(openOffset, closeEnd, "<$openTag>...</$tagName>"))
                            }
                            break
                        }
                    }
                }
            }
            return result
        }

        private fun findBodyStartOffset(text: String): Int {
            val doubleNewline = text.indexOf("\n\n")
            if (doubleNewline != -1) return doubleNewline + 2
            val crlfDouble = text.indexOf("\r\n\r\n")
            if (crlfDouble != -1) return crlfDouble + 4
            return 0
        }

        override fun dispose() {
            if (!editor.isDisposed) {
                EditorFactory.getInstance().releaseEditor(editor)
            }
        }
    }

    // --- Вспомогательные методы и экшены ---

    private fun matchesHistoryQuery(entry: HttpHistoryEntry, rawQuery: String): Boolean {
        val query = rawQuery.trim().lowercase()
        if (query.isEmpty()) return true

        val statusStr = when {
            entry.request.method == "SUMMARY" && entry.statusCode == 200 -> "summary ok"
            entry.request.method == "SUMMARY" -> "summary fail"
            entry.statusCode != null -> entry.statusCode.toString()
            else -> "err error failed"
        }

        val haystack = "${entry.request.method.lowercase()} ${entry.request.url.lowercase()} $statusStr"
        return query.split(Regex("\\s+")).filter { it.isNotEmpty() }.all { haystack.contains(it) }
    }

    private class HttpHistoryCellRenderer : ColoredListCellRenderer<HttpHistoryEntry>() {
        override fun customizeCellRenderer(
            list: JList<out HttpHistoryEntry>,
            value: HttpHistoryEntry?,
            index: Int,
            selected: Boolean,
            hasFocus: Boolean
        ) {
            if (value == null) return

            val statusText = when {
                value.request.method == "SUMMARY" && value.statusCode == 200 -> "[OK]"
                value.request.method == "SUMMARY" -> "[FAIL]"
                value.statusCode != null -> "[${value.statusCode}]"
                else -> "[ERR]"
            }

            val statusAttributes = when {
                value.statusCode in 200..299 || value.statusCode == 101 -> SimpleTextAttributes(
                    SimpleTextAttributes.STYLE_BOLD,
                    JBColor(0x2E7D32, 0x6AAB73)
                )
                value.statusCode in 400..599 || value.statusCode == null -> SimpleTextAttributes(
                    SimpleTextAttributes.STYLE_BOLD,
                    JBColor(0xC62828, 0xF75464)
                )
                else -> SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES
            }

            append("$statusText ", statusAttributes)
            append("${value.request.method} ", SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
            append(value.request.url, SimpleTextAttributes.REGULAR_ATTRIBUTES)

            val metaParts = buildList {
                add("${value.elapsedMs} ms")
                value.responseSizeBytes?.let { add(HttpSizeFormatter.formatBytes(it)) }
            }.joinToString(" • ")

            append(" ($metaParts)", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
    }

    private class RerunSelectedAction(
        private val project: Project,
        private val historyList: JBList<HttpHistoryEntry>
    ) : AnAction("Rerun Selected Request", "Re-execute the selected HTTP request", AllIcons.Actions.Rerun), DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            val selected = historyList.selectedValue
            e.presentation.isEnabled = selected != null && selected.request.method != "SUMMARY"
        }

        override fun actionPerformed(e: AnActionEvent) {
            val selected = historyList.selectedValue ?: return
            HttpRequestRunner.execute(project, selected.request)
        }
    }

    private class StopSseStreamAction(
        private val historyList: JBList<HttpHistoryEntry>
    ) : AnAction("Stop SSE Stream", "Close active Server-Sent Events stream", AllIcons.Actions.Suspend), DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            val stream = HttpSseStreamManager.getStream(historyList.selectedValue?.sseStreamId)
            e.presentation.isEnabledAndVisible = stream != null && stream.isRunning
        }

        override fun actionPerformed(e: AnActionEvent) {
            val selected = historyList.selectedValue ?: return
            HttpSseStreamManager.getStream(selected.sseStreamId)?.stop()
        }
    }

    private class SaveResponseToFileAction(
        private val project: Project,
        private val historyList: JBList<HttpHistoryEntry>
    ) : AnAction("Save Response to File...", "Save response body or full output to disk", AllIcons.Actions.MenuSaveall), DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = historyList.selectedValue != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            val entry = historyList.selectedValue ?: return
            val hasSeparateBody = !entry.rawBody.isNullOrEmpty() && entry.request.method != "SUMMARY"

            val saveBodyOnly = if (hasSeparateBody) {
                when (Messages.showDialog(
                    project,
                    "What part of the response would you like to save?",
                    "Save HTTP Response",
                    arrayOf("Response Body Only", "Full Output (Headers + Body)", "Cancel"),
                    0,
                    Messages.getQuestionIcon()
                )) {
                    0 -> true
                    1 -> false
                    else -> return
                }
            } else {
                false
            }

            val content = if (saveBodyOnly) entry.rawBody.orEmpty() else entry.formattedOutput
            val ext = if (saveBodyOnly) detectResponseFileType(entry.formattedOutput, entry.rawBody).defaultExtension.ifEmpty { "txt" } else "http"
            val defaultName = "response-${entry.statusCode ?: "err"}.$ext"

            val descriptor = FileSaverDescriptor("Save Response to File", "Save HTTP response", ext, "json", "xml", "html", "txt", "http")
            val wrapper = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project).save(project.guessProjectDir(), defaultName) ?: return

            val path = wrapper.file.toPath()
            path.parent?.let { Files.createDirectories(it) }
            Files.writeString(path, content, StandardCharsets.UTF_8)
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)?.let {
                FileEditorManager.getInstance(project).openFile(it, true)
            }
        }
    }

    private class ExportJUnitXmlAction(
        private val project: Project,
        private val historyList: JBList<HttpHistoryEntry>,
        private val state: ToolWindowState
    ) : AnAction("Export JUnit XML Report...", "Export batch test results as JUnit XML", AllIcons.Nodes.JunitTestMark), DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = findSummary() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            val suite = findSummary()?.junitReport ?: return
            val base = suite.suiteName.substringBeforeLast('.').ifEmpty { "http-client" }
            val descriptor = FileSaverDescriptor("Export JUnit XML Report", "Save JUnit XML report", "xml")
            val wrapper = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project).save(project.guessProjectDir(), "junit-report-$base.xml") ?: return

            val path = wrapper.file.toPath()
            path.parent?.let { Files.createDirectories(it) }
            Files.writeString(path, JUnitXmlReportGenerator.generateXml(suite), StandardCharsets.UTF_8)
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)?.let {
                FileEditorManager.getInstance(project).openFile(it, true)
            }
        }

        private fun findSummary(): HttpHistoryEntry? {
            historyList.selectedValue?.let { if (it.junitReport != null) return it }
            for (i in 0 until state.listModel.size()) {
                val el = state.listModel.getElementAt(i)
                if (el.junitReport != null) return el
            }
            return null
        }
    }

    private class CompareResponsesAction(
        private val project: Project,
        private val historyList: JBList<HttpHistoryEntry>
    ) : AnAction("Compare with Previous Response", "Compare two responses in IntelliJ Diff viewer", AllIcons.Actions.Diff), DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = resolvePair() != null
            e.presentation.text = if (historyList.selectedIndices.size == 2) "Compare Selected Responses (2)" else "Compare with Previous Response"
        }

        override fun actionPerformed(e: AnActionEvent) {
            val (older, newer) = resolvePair() ?: return
            val factory = DiffContentFactory.getInstance()
            val ft = detectResponseFileType(newer.formattedOutput, newer.rawBody)
            val req = SimpleDiffRequest(
                "HTTP Response Comparison: ${newer.request.method} ${newer.request.url}",
                factory.create(project, older.formattedOutput, ft),
                factory.create(project, newer.formattedOutput, ft),
                "Previous: [${older.statusCode ?: "ERR"}] ${older.request.method} ${older.request.url}",
                "Current: [${newer.statusCode ?: "ERR"}] ${newer.request.method} ${newer.request.url}"
            )
            DiffManager.getInstance().showDiff(project, req)
        }

        private fun resolvePair(): Pair<HttpHistoryEntry, HttpHistoryEntry>? {
            val model = historyList.model
            val indices = historyList.selectedIndices.filter { it in 0 until model.size && model.getElementAt(it).request.method != "SUMMARY" }.sorted()
            if (indices.size == 2) return model.getElementAt(indices[1]) to model.getElementAt(indices[0])
            if (indices.size == 1) {
                for (i in (indices[0] + 1) until model.size) {
                    val candidate = model.getElementAt(i)
                    if (candidate.request.method != "SUMMARY") return candidate to model.getElementAt(indices[0])
                }
            }
            return null
        }
    }

    private class ManageGlobalVariablesAction(private val project: Project) :
        AnAction("Global Variables", "Manage in-memory client.global variables", AllIcons.Debugger.Value), DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            val count = HttpGlobalVariablesService.size(project)
            e.presentation.text = if (count > 0) "Global Variables ($count)" else "Global Variables"
        }

        override fun actionPerformed(e: AnActionEvent) {
            GlobalVariablesDialog(project).show()
        }
    }

    private class ClearCookiesAction(private val project: Project) :
        AnAction("Clear Session Cookies", "Clear stored HTTP session cookies", AllIcons.Actions.Uninstall), DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            val count = HttpCookieJarService.getAllActiveCookies(project).size
            e.presentation.isEnabled = count > 0
            e.presentation.text = if (count > 0) "Clear Cookies ($count)" else "Clear Cookies"
        }

        override fun actionPerformed(e: AnActionEvent) {
            HttpCookieJarService.clearAll(project)
        }
    }

    private class ClearHistoryAction(private val state: ToolWindowState) :
        AnAction("Clear History", "Clear all HTTP response history", AllIcons.Actions.GC), DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        override fun actionPerformed(e: AnActionEvent) {
            state.listModel.clear()
            state.responseViewer?.clear()
        }
    }

    companion object {
        private val STATE_KEY = Key.create<ToolWindowState>("http.client.ce.toolwindow.state")

        fun getOrCreateState(project: Project): ToolWindowState {
            var state = project.getUserData(STATE_KEY)
            if (state == null) {
                state = ToolWindowState()
                project.putUserData(STATE_KEY, state)
            }
            return state
        }

        fun addHistoryEntry(project: Project, entry: HttpHistoryEntry) {
            ApplicationManager.getApplication().invokeLater {
                val state = getOrCreateState(project)
                val maxSize = HttpClientSettingsState.getInstance().maxHistorySize.coerceAtLeast(1)
                state.listModel.add(0, entry)
                while (state.listModel.size() > maxSize) {
                    state.listModel.remove(state.listModel.size() - 1)
                }

                val toolWindow = ToolWindowManager.getInstance(project).getToolWindow("HTTP Response")
                toolWindow?.show {
                    state.historyList?.selectedIndex = 0
                    state.responseViewer?.displayEntry(entry, scrollToBottom = false)
                }
            }
        }

        fun refreshSelectedEntryIfMatches(project: Project, entry: HttpHistoryEntry) {
            val state = getOrCreateState(project)
            state.historyList?.repaint()
            if (state.historyList?.selectedValue === entry) {
                state.responseViewer?.displayEntry(entry, scrollToBottom = true)
            }
        }

        fun detectResponseFileType(formattedOutput: String, rawBody: String? = null): FileType {
            val headersPart = formattedOutput.substringBefore("\n\n").lowercase()
            val bodySample = (rawBody ?: formattedOutput.substringAfter("\n\n", "")).trimStart()

            return when {
                headersPart.contains("application/json") ||
                    headersPart.contains("+json") ||
                    bodySample.startsWith("{") ||
                    bodySample.startsWith("[") ->
                    FileTypeManager.getInstance().getFileTypeByExtension("json")

                headersPart.contains("text/html") ||
                    bodySample.startsWith("<!doctype html", ignoreCase = true) ||
                    bodySample.startsWith("<html", ignoreCase = true) ->
                    FileTypeManager.getInstance().getFileTypeByExtension("html")

                headersPart.contains("application/xml") ||
                    headersPart.contains("text/xml") ||
                    headersPart.contains("+xml") ||
                    bodySample.startsWith("<?xml") ||
                    (bodySample.startsWith("<") && bodySample.contains("</")) ->
                    FileTypeManager.getInstance().getFileTypeByExtension("xml")

                else -> PlainTextFileType.INSTANCE
            }
        }
    }
}
