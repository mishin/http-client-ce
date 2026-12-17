package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class ExportResponseDiffReportAction(
    private val project: Project,
    private val entriesProvider: () -> List<HttpHistoryEntry>
) : AnAction(
    "Export Response Diff Report (Markdown / HTML)",
    "Compare two responses (status, headers, and added/removed/modified JSON fields) and export as Markdown or HTML report",
    AllIcons.Actions.Diff
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = entriesProvider().size >= 2
    }

    override fun actionPerformed(e: AnActionEvent) {
        val entries = entriesProvider()
        if (entries.size < 2) {
            Messages.showInfoMessage(
                project,
                "Execute at least two requests (or select two items in the response history list) to export a diff report.",
                "Export Response Diff Report"
            )
            return
        }

        // entries[0] — более свежий ответ (Candidate), entries[1] — базовый ответ (Baseline)
        val candidate = entries[0]
        val baseline = entries[1]

        val formatChoice = Messages.showDialog(
            project,
            "Choose the export format for the response comparison report:",
            "Export Response Diff Report",
            arrayOf("HTML Interactive Report (.html)", "Markdown Report (.md)", "Cancel"),
            0,
            AllIcons.Actions.Diff
        )
        if (formatChoice != 0 && formatChoice != 1) return

        val isHtml = formatChoice == 0
        val ext = if (isHtml) "html" else "md"
        val descriptor = FileSaverDescriptor(
            "Save Response Diff Report",
            "Save structured response comparison report",
            ext
        )
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, project)
            .save(null as com.intellij.openapi.vfs.VirtualFile?, "response-diff-report.$ext") ?: return

        try {
            val diffSummary = HttpResponseDiffAnalyzer.compareEntries(
                baselineEntry = baseline,
                candidateEntry = candidate,
                baselineLabel = "Baseline (${baseline.request.method} ${baseline.statusCode ?: "ERR"})",
                candidateLabel = "Candidate (${candidate.request.method} ${candidate.statusCode ?: "ERR"})"
            )

            val content = if (isHtml) {
                HttpResponseDiffReportGenerator.generateHtmlReport(diffSummary)
            } else {
                HttpResponseDiffReportGenerator.generateMarkdownReport(diffSummary)
            }

            val targetPath = wrapper.file.toPath()
            targetPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(targetPath, content, StandardCharsets.UTF_8)

            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)?.let { vFile ->
                if (isHtml) {
                    BrowserUtil.browse(targetPath.toUri())
                } else {
                    FileEditorManager.getInstance(project).openFile(vFile, true)
                }
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Exported Response Diff Report: ${targetPath.fileName} (${diffSummary.jsonFieldDiffs.size} JSON field change(s))",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to export response diff report: ${ex.message}",
                "Export Error"
            )
        }
    }
}

