package com.example.httpclient

import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile

class HttpBraceTypedHandler : TypedHandlerDelegate() {

    override fun charTyped(c: Char, project: Project, editor: Editor, file: PsiFile): Result {
        if (c != '{') return Result.CONTINUE

        val ext = file.virtualFile?.extension?.lowercase()
        if (ext != "http" && ext != "rest") return Result.CONTINUE

        val offset = editor.caretModel.offset
        if (offset >= 2) {
            val prevTwoChars = editor.document.charsSequence.subSequence(offset - 2, offset).toString()
            if (prevTwoChars == "{{") {
                AutoPopupController.getInstance(project).scheduleAutoPopup(editor)
            }
        }

        return Result.CONTINUE
    }
}
