package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VfsUtil

class ImportPostmanGlobalsAction : AnAction(
    "Import Postman Globals to client.global",
    "Load variables from Postman Globals JSON (*.postman_globals.json) into in-memory client.global variables",
    AllIcons.ToolbarDecorator.Import
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val virtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val ext = virtualFile?.extension?.lowercase()

        if (project == null || virtualFile == null || virtualFile.isDirectory || ext != "json") {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val isGlobals = virtualFile.name.endsWith(".postman_globals.json", ignoreCase = true) || try {
            PostmanGlobalsConverter.isPostmanGlobalsJson(VfsUtil.loadText(virtualFile))
        } catch (_: Exception) {
            false
        }

        e.presentation.isEnabledAndVisible = isGlobals
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val sourceFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return

        try {
            val rawJson = VfsUtil.loadText(sourceFile)
            val parsed = PostmanGlobalsConverter.parseGlobals(rawJson)

            if (parsed.importedVariables.isEmpty()) {
                NotificationGroupManager.getInstance()
                    .getNotificationGroup("HTTP Client CE Notifications")
                    .createNotification(
                        "No enabled variables found in '${parsed.workspaceName}'",
                        NotificationType.WARNING
                    )
                    .notify(project)
                return
            }

            val existingCount = HttpGlobalVariablesService.size(project)
            if (existingCount > 0) {
                val choice = Messages.showDialog(
                    project,
                    "client.global currently contains $existingCount variable(s).\n" +
                        "How would you like to import ${parsed.importedVariables.size} variable(s) from '${parsed.workspaceName}'?",
                    "Import Postman Globals",
                    arrayOf("Merge (Overwrite Matching)", "Replace All", "Cancel"),
                    0,
                    Messages.getQuestionIcon()
                )
                when (choice) {
                    0 -> Unit // Merge: просто записываем поверх
                    1 -> HttpGlobalVariablesService.clear(project)
                    else -> return
                }
            }

            parsed.importedVariables.forEach { (k, v) ->
                HttpGlobalVariablesService.set(project, k, v)
            }

            val skippedNote = if (parsed.skippedDisabledCount > 0) {
                " (${parsed.skippedDisabledCount} disabled skipped)"
            } else {
                ""
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Imported ${parsed.importedVariables.size} variable(s) from '${parsed.workspaceName}' into client.global$skippedNote",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Failed to import Postman Globals: ${ex.message}",
                    NotificationType.ERROR
                )
                .notify(project)
        }
    }
}
