package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.DumbAware

class RunAllHttpRequestsAction : AnAction(
    "Run All HTTP Requests in File",
    "Sequentially execute all HTTP requests in the current file from top to bottom",
    AllIcons.Actions.RunAll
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

        val count = HttpParser.findAllRequestStartLines(editor!!.document.text).size
        e.presentation.isVisible = true
        e.presentation.isEnabled = count > 0
        e.presentation.text = if (count > 0) {
            "Run All HTTP Requests ($count)"
        } else {
            "Run All HTTP Requests"
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val virtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return

        HttpRequestRunner.executeAllInFile(project, editor.document.text, virtualFile)
    }
}
