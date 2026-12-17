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

class GenerateHttpFromOpenApiAction : AnAction(
    "Generate .http Requests from OpenAPI/Swagger",
    "Generate an .http file with all endpoints and sample payloads from this OpenAPI/Swagger JSON",
    AllIcons.Nodes.PpWeb
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val virtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE)

        if (project == null || virtualFile == null || virtualFile.isDirectory ||
            !virtualFile.extension.equals("json", ignoreCase = true)
        ) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val isSpec = try {
            val text = VfsUtil.loadText(virtualFile)
            OpenApiToHttpConverter.isOpenApiJson(text)
        } catch (_: Exception) {
            false
        }

        e.presentation.isEnabledAndVisible = isSpec
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val sourceFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val parentDir = sourceFile.parent ?: return

        try {
            val rawJson = VfsUtil.loadText(sourceFile)
            val generatedHttp = OpenApiToHttpConverter.convert(rawJson)
            val targetFileName = "${sourceFile.nameWithoutExtension}.http"

            WriteCommandAction.runWriteCommandAction(project) {
                val targetFile = parentDir.findChild(targetFileName)
                    ?: parentDir.createChildData(this, targetFileName)
                VfsUtil.saveText(targetFile, generatedHttp)
                FileEditorManager.getInstance(project).openFile(targetFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification("Generated $targetFileName from ${sourceFile.name}", NotificationType.INFORMATION)
                .notify(project)
        } catch (ex: Exception) {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification("Failed to parse OpenAPI spec: ${ex.message}", NotificationType.ERROR)
                .notify(project)
        }
    }
}
