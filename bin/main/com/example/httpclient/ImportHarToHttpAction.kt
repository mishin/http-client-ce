package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class ImportHarToHttpAction : AnAction(
    "Import HAR Archive (*.har) to .http",
    "Convert browser HAR network log into a clean .http file, filtering out CSS, JS, fonts, and images",
    AllIcons.ToolbarDecorator.Import
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val vFile = e.getData(CommonDataKeys.VIRTUAL_FILE)
        if (project == null || vFile == null || vFile.isDirectory) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val ext = vFile.extension?.lowercase()
        if (ext == "har") {
            e.presentation.isEnabledAndVisible = true
            return
        }

        if (ext == "json") {
            val sample = runCatching { VfsUtil.loadText(vFile) }.getOrNull()
            e.presentation.isEnabledAndVisible = sample != null && HarToHttpConverter.isHarArchiveJson(sample)
        } else {
            e.presentation.isEnabledAndVisible = false
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val sourceFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val parentDir = sourceFile.parent ?: return

        val descriptor = FileSaverDescriptor(
            "Import HAR Network Log to .http",
            "Save converted .http file",
            "http"
        )
        val defaultFileName = "${sourceFile.nameWithoutExtension}.http"
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, project)
            .save(parentDir, defaultFileName) ?: return

        try {
            val rawHar = VfsUtil.loadText(sourceFile)
            val result = HarToHttpConverter.convertHarToHttp(rawHar)

            val targetPath = wrapper.file.toPath()
            targetPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(targetPath, result.httpText, StandardCharsets.UTF_8)

            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)?.let { vFile ->
                FileEditorManager.getInstance(project).openFile(vFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Imported ${result.importedRequestsCount} API request(s) from HAR (${result.skippedEntriesCount} static/noise entries skipped)",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to import HAR archive: ${ex.message}",
                "HAR Import Error"
            )
        }
    }
}
