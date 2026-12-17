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

class ExportHttpToRestAssuredAction : AnAction(
    "Generate JUnit 5 + REST Assured Tests...",
    "Generate a JUnit 5 + REST Assured test suite (Kotlin or Java) from requests and assertions in this .http file",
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

        val langChoice = Messages.showDialog(
            project,
            "Select target language for JUnit 5 + REST Assured test class:",
            "Generate JUnit 5 + REST Assured Tests",
            arrayOf("Kotlin (*.kt)", "Java (*.java)", "Cancel"),
            0,
            AllIcons.RunConfigurations.TestState.Run
        )
        if (langChoice != 0 && langChoice != 1) return

        val targetLang = if (langChoice == 0) {
            RestAssuredTargetLanguage.KOTLIN
        } else {
            RestAssuredTargetLanguage.JAVA
        }

        val className = JsonToModelGenerator.toPascalCase(sourceFile.nameWithoutExtension)
            .ifEmpty { "Generated" } + "ApiTest"

        val descriptor = FileSaverDescriptor(
            "Save JUnit 5 + REST Assured Test Class",
            "Save generated ${targetLang.label} file",
            targetLang.extension
        )
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, project)
            .save(parentDir, "$className.${targetLang.extension}") ?: return

        try {
            val rawHttp = VfsUtil.loadText(sourceFile)
            val generatedCode = HttpToRestAssuredGenerator.generateTestClassFromHttpContent(
                rawHttpText = rawHttp,
                className = className,
                language = targetLang
            )

            val targetPath = wrapper.file.toPath()
            targetPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(targetPath, generatedCode, StandardCharsets.UTF_8)

            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)?.let { vFile ->
                FileEditorManager.getInstance(project).openFile(vFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Generated JUnit 5 + REST Assured test class: ${targetPath.fileName}",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to generate REST Assured test suite: ${ex.message}",
                "Export Error"
            )
        }
    }
}
