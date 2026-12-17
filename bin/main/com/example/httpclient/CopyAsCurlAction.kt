package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import java.awt.datatransfer.StringSelection

class CopyAsCurlAction : AnAction(
    "Copy as cURL",
    "Convert the HTTP request at caret to a cURL command and copy to clipboard",
    AllIcons.Actions.Copy
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        val virtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE)

        val ext = virtualFile?.extension?.lowercase()
        val isHttpFile = project != null && editor != null && (ext == "http" || ext == "rest")
        if (!isHttpFile) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val currentLine = editor!!.caretModel.logicalPosition.line
        val parsed = HttpParser.parseAtLine(editor.document.text, currentLine)
        e.presentation.isVisible = true
        e.presentation.isEnabled = parsed != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val virtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return

        val currentLine = editor.caretModel.logicalPosition.line
        val combinedVars = mutableMapOf<String, String>()
        combinedVars.putAll(
            HttpEnvironmentService.getVariablesForSelectedEnvironment(project, virtualFile)
        )
        combinedVars.putAll(HttpGlobalVariablesService.getAll(project))

        val parsed = HttpParser.parseAtLine(editor.document.text, currentLine, combinedVars) ?: return
        val curlCommand = CurlConverter.toCurl(parsed)

        CopyPasteManager.getInstance().setContents(StringSelection(curlCommand))

        NotificationGroupManager.getInstance()
            .getNotificationGroup("HTTP Client CE Notifications")
            .createNotification("Copied '${parsed.method} ${parsed.url}' as cURL", NotificationType.INFORMATION)
            .notify(project)
    }
}
