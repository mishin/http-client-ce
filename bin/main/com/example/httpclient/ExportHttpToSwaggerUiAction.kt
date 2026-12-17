package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class ExportHttpToSwaggerUiAction : AnAction(
    "Export .http to Swagger UI Interactive Portal",
    "Generate a standalone Swagger UI HTML portal with live 'Try it out' browser execution from this .http file",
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

        val descriptor = FileSaverDescriptor(
            "Export Swagger UI Interactive Portal",
            "Save standalone Swagger UI HTML portal",
            "html"
        )
        val defaultFileName = "${sourceFile.nameWithoutExtension}-swagger-ui.html"
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, project)
            .save(parentDir, defaultFileName) ?: return

        try {
            val rawHttp = VfsUtil.loadText(sourceFile)
            val apiTitle = sourceFile.nameWithoutExtension
                .replace(Regex("[-_]+"), " ")
                .replaceFirstChar { it.uppercaseChar() } + " API"

            val swaggerHtml = HttpToSwaggerUiGenerator.generatePortalFromHttpContent(
                rawHttpText = rawHttp,
                apiTitle = apiTitle
            )

            val targetPath = wrapper.file.toPath()
            targetPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(targetPath, swaggerHtml, StandardCharsets.UTF_8)

            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)
            BrowserUtil.browse(targetPath.toUri())

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Generated Swagger UI portal: ${targetPath.fileName}",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to export Swagger UI HTML portal: ${ex.message}",
                "Export Error"
            )
        }
    }
}
