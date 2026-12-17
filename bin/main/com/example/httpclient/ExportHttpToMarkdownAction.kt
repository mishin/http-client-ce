package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.vfs.VfsUtil

class ExportHttpToMarkdownAction : AnAction(
    "Export .http to Markdown Documentation (.md)",
    "Generate Markdown API documentation with Table of Contents, parameter/header tables, and request body examples",
    AllIcons.FileTypes.Text
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val virtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val ext = virtualFile?.extension?.lowercase()

        e.presentation.isEnabledAndVisible =
            project != null && virtualFile != null && !virtualFile.isDirectory && (ext == "http" || ext == "rest")
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val sourceFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val parentDir = sourceFile.parent ?: return

        try {
            val rawHttp = VfsUtil.loadText(sourceFile)
            val title = sourceFile.nameWithoutExtension
                .replace(Regex("[-_]+"), " ")
                .replaceFirstChar { it.uppercaseChar() } + " — API Documentation"

            val markdown = HttpToMarkdownDocGenerator.generateFromHttpContent(
                rawHttpText = rawHttp,
                documentTitle = title,
                includeCurlExamples = true
            )
            val targetFileName = "${sourceFile.nameWithoutExtension}.md"

            WriteCommandAction.runWriteCommandAction(project) {
                val targetFile = parentDir.findChild(targetFileName)
                    ?: parentDir.createChildData(this, targetFileName)
                VfsUtil.saveText(targetFile, markdown)
                FileEditorManager.getInstance(project).openFile(targetFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification("Generated API documentation in $targetFileName", NotificationType.INFORMATION)
                .notify(project)
        } catch (ex: Exception) {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification("Failed to generate Markdown docs: ${ex.message}", NotificationType.ERROR)
                .notify(project)
        }
    }
}
