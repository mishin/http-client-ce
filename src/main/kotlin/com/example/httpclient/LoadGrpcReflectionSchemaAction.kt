package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.DumbAware

class LoadGrpcReflectionSchemaAction : AnAction(
    "Load gRPC Schema (Server Reflection)",
    "Query gRPC Server Reflection API to load available services, methods, and message templates",
    AllIcons.Actions.Refresh
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        val psiFile = e.getData(CommonDataKeys.PSI_FILE)

        if (project == null || editor == null || psiFile == null || psiFile.fileType != HttpFileType.INSTANCE) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val line = editor.document.getLineNumber(editor.caretModel.offset)
        val parsed = HttpParser.parseAtLine(editor.document.text, line, emptyMap())
        e.presentation.isEnabledAndVisible = parsed != null && parsed.method.equals("GRPC", ignoreCase = true)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return

        val line = editor.document.getLineNumber(editor.caretModel.offset)
        val envVars = HttpEnvironmentService.loadActiveVariables(project, psiFile.virtualFile)
        val mergedVars = LinkedHashMap<String, String>(envVars).apply {
            putAll(HttpGlobalVariablesService.getAll(project))
        }

        val parsed = HttpParser.parseAtLine(editor.document.text, line, mergedVars) ?: return
        if (!parsed.method.equals("GRPC", ignoreCase = true)) return

        val withSecurity = HttpRequestRunner.applyEnvironmentSecurityAuth(project, psiFile.virtualFile, parsed)
        HttpGrpcReflectionService.fetchReflectionSchema(project, withSecurity)
    }
}
