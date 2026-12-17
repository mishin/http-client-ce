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

class ImportPostmanCollectionAction : AnAction(
    "Import Postman Collection v2.1 to .http",
    "Convert a Postman Collection v2.1 JSON file into a .http file with folders, variables, and test scripts",
    AllIcons.ToolbarDecorator.Import
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val vFile = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val isJson = project != null && vFile != null && !vFile.isDirectory &&
            vFile.extension.equals("json", ignoreCase = true)

        if (!isJson) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val textSample = runCatching { VfsUtil.loadText(vFile) }.getOrNull()
        e.presentation.isEnabledAndVisible =
            textSample != null && PostmanCollectionConverter.isPostmanCollectionJson(textSample)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val sourceFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val parentDir = sourceFile.parent ?: return

        val baseName = sourceFile.name
            .removeSuffix(".postman_collection.json")
            .removeSuffix(".json")
        val descriptor = FileSaverDescriptor(
            "Save Converted .http File",
            "Save converted HTTP Client CE requests file",
            "http"
        )
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, project)
            .save(parentDir, "$baseName.http") ?: return

        try {
            val rawJson = VfsUtil.loadText(sourceFile)
            val httpText = PostmanCollectionConverter.importCollectionToHttp(rawJson)

            val targetPath = wrapper.file.toPath()
            targetPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(targetPath, httpText, StandardCharsets.UTF_8)

            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)?.let { vFile ->
                FileEditorManager.getInstance(project).openFile(vFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Imported Postman Collection into ${targetPath.fileName}",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to import Postman Collection: ${ex.message}",
                "Import Error"
            )
        }
    }
}

class ExportHttpToPostmanCollectionAction : AnAction(
    "Export .http to Postman Collection v2.1",
    "Export requests, folder hierarchy, variables, and scripts to Postman Collection v2.1 JSON",
    AllIcons.ToolbarDecorator.Export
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
            "Export Postman Collection v2.1",
            "Save Postman Collection v2.1 JSON file",
            "json"
        )
        val defaultFileName = "${sourceFile.nameWithoutExtension}.postman_collection.json"
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, project)
            .save(parentDir, defaultFileName) ?: return

        try {
            val rawHttp = VfsUtil.loadText(sourceFile)
            val collectionName = sourceFile.nameWithoutExtension
                .replace(Regex("[-_]+"), " ")
                .replaceFirstChar { it.uppercaseChar() }

            val collectionJson = PostmanCollectionConverter.exportHttpToCollection(
                rawHttpText = rawHttp,
                collectionName = collectionName
            )

            val targetPath = wrapper.file.toPath()
            targetPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(targetPath, collectionJson, StandardCharsets.UTF_8)

            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)?.let { vFile ->
                FileEditorManager.getInstance(project).openFile(vFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Exported Postman Collection v2.1 to ${targetPath.fileName}",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to export Postman Collection: ${ex.message}",
                "Export Error"
            )
        }
    }
}
