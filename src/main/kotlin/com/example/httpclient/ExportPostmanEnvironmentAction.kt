package com.example.httpclient

import com.google.gson.JsonParser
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

class ExportPostmanEnvironmentAction : AnAction(
    "Export to Postman Environment (*.postman_environment.json)",
    "Export an environment from http-client.env.json / http-client.private.env.json to Postman Environment JSON",
    AllIcons.ToolbarDecorator.Export
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val vFile = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val fileName = vFile?.name?.lowercase()

        e.presentation.isEnabledAndVisible =
            project != null && vFile != null && !vFile.isDirectory &&
                (fileName == "http-client.env.json" || fileName == "http-client.private.env.json")
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val contextFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val parentDir = contextFile.parent ?: return

        val pubFile = parentDir.findChild("http-client.env.json")
        val privFile = parentDir.findChild("http-client.private.env.json")

        val pubText = pubFile?.let { runCatching { VfsUtil.loadText(it) }.getOrNull() }
        val privText = privFile?.let { runCatching { VfsUtil.loadText(it) }.getOrNull() }

        val envNames = linkedSetOf<String>()
        for (raw in listOfNotNull(pubText, privText)) {
            runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()?.keySet()?.forEach { key ->
                if (!key.startsWith("$")) envNames.add(key)
            }
        }

        if (envNames.isEmpty()) {
            Messages.showWarningDialog(
                project,
                "No environments found in http-client.env.json or http-client.private.env.json.",
                "Export Postman Environment"
            )
            return
        }

        val activeEnv = HttpEnvironmentService.getSelectedEnvironment(project)
        val chosenEnv = if (envNames.size == 1) {
            envNames.first()
        } else {
            val envArray = envNames.toTypedArray()
            val defaultChoice = if (activeEnv != null && activeEnv in envNames) activeEnv else envArray.first()
            val idx = Messages.showChooseDialog(
                project,
                "Select environment to export to Postman Environment JSON:",
                "Export Postman Environment",
                AllIcons.Nodes.Deploy,
                envArray,
                defaultChoice
            )
            if (idx < 0) return
            envArray[idx]
        }

        val descriptor = FileSaverDescriptor(
            "Export Postman Environment JSON",
            "Save '$chosenEnv' environment as *.postman_environment.json",
            "json"
        )
        val defaultFileName = "${chosenEnv.lowercase().replace(Regex("[^a-z0-9_-]"), "-")}.postman_environment.json"
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, project)
            .save(parentDir, defaultFileName) ?: return

        try {
            val exportedJson = PostmanEnvironmentConverter.exportToPostmanEnvironment(
                publicEnvJson = pubText,
                privateEnvJson = privText,
                environmentName = chosenEnv
            )
            val targetPath = wrapper.file.toPath()
            targetPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(targetPath, exportedJson, StandardCharsets.UTF_8)

            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)?.let { vFile ->
                FileEditorManager.getInstance(project).openFile(vFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Exported '$chosenEnv' environment to ${targetPath.fileName}",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to export Postman Environment: ${ex.message}",
                "Export Error"
            )
        }
    }
}
