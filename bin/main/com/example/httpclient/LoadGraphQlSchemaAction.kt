package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.DumbAware

class LoadGraphQlSchemaAction : AnAction(
    "Load GraphQL Schema (Introspection)",
    "Fetch GraphQL schema via Introspection query to enable field and argument autocomplete",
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
        e.presentation.isEnabledAndVisible = parsed != null && isGraphQlRequest(parsed)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return

        val line = editor.document.getLineNumber(editor.caretModel.offset)
        val envVars = HttpEnvironmentService.loadActiveVariables(project, psiFile.virtualFile)
        val mergedVars = LinkedHashMap(envVars).apply {
            putAll(HttpGlobalVariablesService.getAll(project))
        }

        val parsed = HttpParser.parseAtLine(editor.document.text, line, mergedVars) ?: return
        if (!isGraphQlRequest(parsed)) return

        val withSecurity = HttpRequestRunner.applyEnvironmentSecurityAuth(project, psiFile.virtualFile, parsed)
        HttpGraphQlSchemaService.fetchIntrospectionSchema(project, withSecurity)
    }

    companion object {
        fun isGraphQlRequest(req: ParsedHttpRequest): Boolean {
            if (req.method.equals("GRAPHQL", ignoreCase = true)) return true
            val contentType = req.headers.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value?.lowercase().orEmpty()
            if (contentType.contains("graphql")) return true
            val bodyTrimmed = req.body?.trimStart().orEmpty()
            return bodyTrimmed.startsWith("query ") ||
                bodyTrimmed.startsWith("query{") ||
                bodyTrimmed.startsWith("mutation ") ||
                bodyTrimmed.startsWith("mutation{") ||
                bodyTrimmed.startsWith("subscription ") ||
                bodyTrimmed.startsWith("{") && req.url.contains("graphql", ignoreCase = true)
        }
    }
}
