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

class ExportHttpToK6Action : AnAction(
    "Generate Grafana k6 Load Test (script.k6.js)",
    "Generate a Grafana k6 JavaScript load test from this .http file with status checks and p(95) latency thresholds",
    AllIcons.RunConfigurations.TestState.Run
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val vFile = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val ext = vFile?.extension?.lowercase()

        e.presentation.isEnabledAndVisible =
            project != null && vFile != null && !vFile.isDirectory && (ext == "http" || ext == "rest")
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val sourceFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val parentDir = sourceFile.parent ?: return

        val descriptor = FileSaverDescriptor(
            "Save Grafana k6 Load Test Script",
            "Save k6 load test script (*.k6.js)",
            "js"
        )
        val defaultFileName = "${sourceFile.nameWithoutExtension}.k6.js"
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, project)
            .save(parentDir, defaultFileName) ?: return

        try {
            val rawHttp = VfsUtil.loadText(sourceFile)
            val envVars = HttpEnvironmentService.loadActiveVariables(project, sourceFile)
            val k6Script = HttpToK6Generator.generateFromHttpContent(
                rawHttpText = rawHttp,
                environmentVariables = envVars
            )

            val targetPath = wrapper.file.toPath()
            targetPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(targetPath, k6Script, StandardCharsets.UTF_8)

            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)?.let { vFile ->
                FileEditorManager.getInstance(project).openFile(vFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Generated Grafana k6 script: ${targetPath.fileName}",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to generate k6 script: ${ex.message}",
                "Export Error"
            )
        }
    }
}
