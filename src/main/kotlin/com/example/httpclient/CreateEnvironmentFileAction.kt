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
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotifications

class CreateEnvironmentFileAction : AnAction(
    "Create Environment File (http-client.env.json)",
    "Create a template http-client.env.json file with 'dev' and 'prod' environments next to the current file",
    AllIcons.FileTypes.Json
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val virtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE)

        if (project == null || virtualFile == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val targetDir = if (virtualFile.isDirectory) virtualFile else virtualFile.parent
        val ext = virtualFile.extension?.lowercase()
        val isApplicable = virtualFile.isDirectory || ext == "http" || ext == "rest"

        if (!isApplicable || targetDir == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val alreadyExists = targetDir.findChild(HttpEnvironmentService.PUBLIC_ENV_FILE) != null
        e.presentation.isVisible = true
        e.presentation.isEnabled = !alreadyExists
        e.presentation.text = if (alreadyExists) {
            "Environment File Already Exists (http-client.env.json)"
        } else {
            "Create Environment File (http-client.env.json)"
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val virtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val targetDir = if (virtualFile.isDirectory) virtualFile else virtualFile.parent ?: return

        createOrOpenEnvFile(project, targetDir)
    }

    companion object {
        private val DEFAULT_ENV_TEMPLATE = """
            {
              "dev": {
                "host": "http://localhost:8080",
                "api_version": "v1",
                "auth_token": "dev-token-placeholder"
              },
              "prod": {
                "host": "https://api.example.com",
                "api_version": "v1",
                "auth_token": "replace-with-prod-token"
              }
            }
            
        """.trimIndent()

        fun createOrOpenEnvFile(project: Project, targetDir: VirtualFile) {
            val existing = targetDir.findChild(HttpEnvironmentService.PUBLIC_ENV_FILE)
            if (existing != null) {
                FileEditorManager.getInstance(project).openFile(existing, true)
                return
            }

            WriteCommandAction.runWriteCommandAction(project) {
                val createdFile = targetDir.createChildData(this, HttpEnvironmentService.PUBLIC_ENV_FILE)
                VfsUtil.saveText(createdFile, DEFAULT_ENV_TEMPLATE)

                HttpEnvironmentService.setSelectedEnvironment(project, "dev")
                EditorNotifications.getInstance(project).updateAllNotifications()
                FileEditorManager.getInstance(project).openFile(createdFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Created ${HttpEnvironmentService.PUBLIC_ENV_FILE} and switched environment to 'dev'",
                    NotificationType.INFORMATION
                )
                .notify(project)
        }
    }
}
