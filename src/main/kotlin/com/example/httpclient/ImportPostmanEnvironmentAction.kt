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
import com.intellij.ui.EditorNotifications

class ImportPostmanEnvironmentAction : AnAction(
    "Import Postman Environment to http-client.env.json",
    "Convert Postman Environment JSON into http-client.env.json (and http-client.private.env.json for secrets)",
    AllIcons.ToolbarDecorator.Import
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

        val isEnvSpec = try {
            PostmanEnvironmentConverter.isPostmanEnvironmentJson(VfsUtil.loadText(virtualFile))
        } catch (_: Exception) {
            false
        }

        e.presentation.isEnabledAndVisible = isEnvSpec
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val sourceFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val parentDir = sourceFile.parent ?: return

        try {
            val rawPostmanJson = VfsUtil.loadText(sourceFile)
            val fallbackName = sourceFile.name
                .removeSuffix(".postman_environment.json")
                .substringBeforeLast('.')

            val existingPublicFile = parentDir.findChild(HttpEnvironmentService.PUBLIC_ENV_FILE)
            val existingPrivateFile = parentDir.findChild(HttpEnvironmentService.PRIVATE_ENV_FILE)

            val existingPublicText = existingPublicFile?.let { VfsUtil.loadText(it) }
            val existingPrivateText = existingPrivateFile?.let { VfsUtil.loadText(it) }

            val result = PostmanEnvironmentConverter.convertAndMerge(
                rawPostmanEnvJson = rawPostmanJson,
                existingPublicEnvJson = existingPublicText,
                existingPrivateEnvJson = existingPrivateText,
                fallbackEnvName = fallbackName
            )

            WriteCommandAction.runWriteCommandAction(project) {
                val publicTarget = existingPublicFile
                    ?: parentDir.createChildData(this, HttpEnvironmentService.PUBLIC_ENV_FILE)
                VfsUtil.saveText(publicTarget, result.publicEnvJson)

                if (result.privateEnvJson != null) {
                    val privateTarget = existingPrivateFile
                        ?: parentDir.createChildData(this, HttpEnvironmentService.PRIVATE_ENV_FILE)
                    VfsUtil.saveText(privateTarget, result.privateEnvJson)
                }

                HttpEnvironmentService.setSelectedEnvironment(project, result.envName)
                EditorNotifications.getInstance(project).updateAllNotifications()
                FileEditorManager.getInstance(project).openFile(publicTarget, true)
            }

            val secretNote = if (result.privateVarsCount > 0) {
                " (${result.privateVarsCount} secret variable(s) saved to ${HttpEnvironmentService.PRIVATE_ENV_FILE})"
            } else {
                ""
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Imported environment '${result.envName}' (${result.publicVarsCount} variable(s))$secretNote",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification("Failed to import Postman environment: ${ex.message}", NotificationType.ERROR)
                .notify(project)
        }
    }
}
