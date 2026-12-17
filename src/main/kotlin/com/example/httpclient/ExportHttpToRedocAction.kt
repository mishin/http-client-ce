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

class ExportHttpToRedocAction : AnAction(
    "Export .http to Redoc HTML Portal",
    "Generate a standalone OpenAPI 3.0 + Redoc HTML documentation portal from this .http file",
    AllIcons.FileTypes.Html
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
            "Export Redoc API Documentation Portal",
            "Save standalone OpenAPI 3.0 + Redoc HTML portal",
            "html"
        )
        val defaultFileName = "${sourceFile.nameWithoutExtension}-redoc-portal.html"
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, project)
            .save(parentDir, defaultFileName) ?: return

        try {
            val rawHttp = VfsUtil.loadText(sourceFile)
            val apiTitle = sourceFile.nameWithoutExtension
                .replace(Regex("[-_]+"), " ")
                .replaceFirstChar { it.uppercaseChar() } + " API"

            val portalHtml = HttpToRedocPortalGenerator.generatePortalFromHttpContent(
                rawHttpText = rawHttp,
                apiTitle = apiTitle
            )

            val targetPath = wrapper.file.toPath()
            targetPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(targetPath, portalHtml, StandardCharsets.UTF_8)

            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)
            BrowserUtil.browse(targetPath.toUri())

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Generated Redoc API portal: ${targetPath.fileName}",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to export Redoc HTML portal: ${ex.message}",
                "Export Error"
            )
        }
    }
}
