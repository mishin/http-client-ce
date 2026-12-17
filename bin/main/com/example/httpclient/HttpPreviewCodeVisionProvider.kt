package com.example.httpclient

import com.intellij.codeInsight.codeVision.CodeVisionAnchorKind
import com.intellij.codeInsight.codeVision.CodeVisionEntry
import com.intellij.codeInsight.codeVision.CodeVisionProvider
import com.intellij.codeInsight.codeVision.CodeVisionRelativeOrdering
import com.intellij.codeInsight.codeVision.CodeVisionState
import com.intellij.codeInsight.codeVision.ui.model.ClickableTextCodeVisionEntry
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import java.awt.event.MouseEvent

class HttpPreviewCodeVisionProvider : CodeVisionProvider<Unit>, DumbAware {

    companion object {
        const val ID = "http.client.ce.codevision.preview"
    }

    override val id: String = ID

    override val name: String = "Preview Rendered HTTP Request"

    override val defaultAnchor: CodeVisionAnchorKind = CodeVisionAnchorKind.Top

    override val relativeOrderings: List<CodeVisionRelativeOrdering> = listOf(
        CodeVisionRelativeOrdering.CodeVisionRelativeOrderingAfter(HttpRunCodeVisionProvider.ID)
    )

    override fun precomputeOnUiThread(editor: Editor) {
        // Не требуется
    }

    override fun computeCodeVision(editor: Editor, uiData: Unit): CodeVisionState {
        val project = editor.project ?: return CodeVisionState.READY_EMPTY
        val psiFile = ReadAction.compute<PsiFile?, Throwable> {
            PsiDocumentManager.getInstance(project).getPsiFile(editor.document)
        } ?: return CodeVisionState.READY_EMPTY

        if (psiFile.fileType != HttpFileType.INSTANCE) {
            return CodeVisionState.READY_EMPTY
        }

        val docText = editor.document.text
        val anchors = HttpCodeVisionAnchorScanner.scanRequestAnchors(docText)
        if (anchors.isEmpty()) {
            return CodeVisionState.READY_EMPTY
        }

        val lenses = ArrayList<Pair<TextRange, CodeVisionEntry>>(anchors.size)
        for (anchor in anchors) {
            val label = "Preview"
            val tooltip = "Preview rendered ${anchor.method} request with resolved variables and auth (without sending)"
            val entry = ClickableTextCodeVisionEntry(
                text = label,
                providerId = id,
                onClick = { _: MouseEvent?, targetEditor: Editor ->
                    openPreviewForLine(project, targetEditor, psiFile, anchor.lineNumber)
                },
                icon = AllIcons.Actions.Preview,
                longPresentation = label,
                tooltip = tooltip
            )
            lenses.add(anchor.lineRange to entry)
        }

        return CodeVisionState.Ready(lenses)
    }

    private fun openPreviewForLine(
        project: Project,
        editor: Editor,
        psiFile: PsiFile,
        lineNumber: Int
    ) {
        val preview = HttpRequestPreviewBuilder.buildPreviewForFileLine(
            project = project,
            virtualFile = psiFile.virtualFile,
            documentText = editor.document.text,
            caretLine = lineNumber
        ) ?: return

        PreviewRenderedRequestAction.showPreviewDialog(project, preview)
    }
}
