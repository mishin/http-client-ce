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

class ExportHttpToOpenApiAction : AnAction(
    "Generate OpenAPI 3.0 Specification (YAML / JSON)",
    "Reverse-engineer an OpenAPI 3.0.3 YAML or JSON specification from requests in this .http file",
    AllIcons.Nodes.PpWeb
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

        val formats = OpenApiOutputFormat.entries.toTypedArray()
        val chosenIdx = Messages.showChooseDialog(
            project,
            "Choose target OpenAPI 3.0 output format:",
            "Generate OpenAPI 3.0 Specification",
            AllIcons.Nodes.PpWeb,
            formats.map { it.displayName }.toTypedArray(),
            OpenApiOutputFormat.YAML.displayName
        )
        if (chosenIdx < 0) return

        val selectedFormat = formats[chosenIdx]
        val descriptor = FileSaverDescriptor(
            "Save OpenAPI 3.0 Specification",
            "Save generated OpenAPI 3.0 (${selectedFormat.extension.uppercase()}) file",
            selectedFormat.extension
        )
        val defaultFileName = "${sourceFile.nameWithoutExtension}-openapi.${selectedFormat.extension}"
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, project)
            .save(parentDir, defaultFileName) ?: return

        try {
            val rawHttp = VfsUtil.loadText(sourceFile)
            val apiTitle = sourceFile.nameWithoutExtension
                .replace(Regex("[-_]+"), " ")
                .replaceFirstChar { it.uppercaseChar() } + " API"

            val outputSpec = HttpToOpenApiGenerator.generateFromHttpContent(
                rawHttpText = rawHttp,
                apiTitle = apiTitle,
                format = selectedFormat
            )

            val targetPath = wrapper.file.toPath()
            targetPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(targetPath, outputSpec, StandardCharsets.UTF_8)

            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)?.let { vFile ->
                FileEditorManager.getInstance(project).openFile(vFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Generated OpenAPI 3.0 spec: ${targetPath.fileName}",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to generate OpenAPI specification: ${ex.message}",
                "Export Error"
            )
        }
    }
}
