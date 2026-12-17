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
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VfsUtil

class GenerateTestsFromHttpAction : AnAction(
    "Generate Integration Tests (MockMvc / REST Assured)...",
    "Generate Java or Kotlin integration tests from requests in this .http file",
    AllIcons.Nodes.TestSourceFolder
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val virtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val ext = virtualFile?.extension?.lowercase()

        e.presentation.isEnabledAndVisible =
            project != null && virtualFile != null && !virtualFile.isDirectory && (ext == "http" || ext == "rest")
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val sourceFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val parentDir = sourceFile.parent ?: return

        val rawHttp = try {
            VfsUtil.loadText(sourceFile)
        } catch (ex: Exception) {
            Messages.showErrorDialog(project, "Failed to read file: ${ex.message}", "Read Error")
            return
        }

        val activeVars = HttpEnvironmentService.loadActiveVariables(project, sourceFile)
        val startLines = HttpParser.findAllRequestStartLines(rawHttp)
        val parsedRequests = startLines.mapNotNull { line ->
            HttpParser.parseAtLine(rawHttp, line, activeVars)
        }

        if (parsedRequests.isEmpty()) {
            Messages.showWarningDialog(
                project,
                "No valid HTTP requests found in ${sourceFile.name}.",
                "Generate Integration Tests"
            )
            return
        }

        val frameworks = GeneratedTestFramework.entries.toTypedArray()
        val chosenIdx = Messages.showChooseDialog(
            project,
            "Select target integration test framework:",
            "Generate Integration Tests from .http",
            AllIcons.Nodes.TestSourceFolder,
            frameworks.map { it.displayName }.toTypedArray(),
            GeneratedTestFramework.SPRING_MOCK_MVC_JAVA.displayName
        )
        if (chosenIdx < 0) return

        val selectedFramework = frameworks[chosenIdx]
        val className = "${sourceFile.nameWithoutExtension.replace(Regex("[^A-Za-z0-9]"), "_")}ApiTest"
        val generatedCode = HttpToTestGenerator.generateTests(
            requests = parsedRequests,
            framework = selectedFramework,
            className = className
        )
        val targetFileName = "$className.${selectedFramework.defaultFileExtension}"

        try {
            WriteCommandAction.runWriteCommandAction(project) {
                val targetFile = parentDir.findChild(targetFileName)
                    ?: parentDir.createChildData(this, targetFileName)
                VfsUtil.saveText(targetFile, generatedCode)
                FileEditorManager.getInstance(project).openFile(targetFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification("Generated integration tests in $targetFileName", NotificationType.INFORMATION)
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to save generated test file: ${ex.message}",
                "Export Error"
            )
        }
    }
}
