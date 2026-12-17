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

class ExportHttpToPostmanAction : AnAction(
    "Export to Postman Collection (v2.1)",
    "Export all HTTP requests from this .http file into a Postman Collection v2.1 JSON file",
    AllIcons.ToolbarDecorator.Export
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
            val httpText = VfsUtil.loadText(sourceFile)
            val collectionName = sourceFile.nameWithoutExtension
            val jsonOutput = PostmanCollectionConverter.exportHttpToCollection(httpText, collectionName)
            val targetFileName = "$collectionName.postman_collection.json"

            WriteCommandAction.runWriteCommandAction(project) {
                val targetFile = parentDir.findChild(targetFileName)
                    ?: parentDir.createChildData(this, targetFileName)
                VfsUtil.saveText(targetFile, jsonOutput)
                FileEditorManager.getInstance(project).openFile(targetFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification("Exported requests to $targetFileName", NotificationType.INFORMATION)
                .notify(project)
        } catch (ex: Exception) {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification("Failed to export Postman collection: ${ex.message}", NotificationType.ERROR)
                .notify(project)
        }
    }
}
