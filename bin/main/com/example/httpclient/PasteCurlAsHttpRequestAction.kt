package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import java.awt.datatransfer.DataFlavor

class PasteCurlAsHttpRequestAction : AnAction(
    "Paste cURL as HTTP Request",
    "Convert a cURL command from the clipboard into an HTTP request and insert it into the current .http file",
    AllIcons.Actions.MenuPaste
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        val psiFile = e.getData(CommonDataKeys.PSI_FILE)

        val isHttpEditor = project != null && editor != null && psiFile != null &&
            psiFile.fileType == HttpFileType.INSTANCE

        e.presentation.isVisible = isHttpEditor
        if (!isHttpEditor) {
            e.presentation.isEnabled = false
            return
        }

        val clipboardText = readClipboardText()
        e.presentation.isEnabled = CurlToHttpConverter.looksLikeCurlCommand(clipboardText)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return

        val clipboardText = readClipboardText()
        if (!CurlToHttpConverter.looksLikeCurlCommand(clipboardText)) {
            Messages.showWarningDialog(
                project,
                "Clipboard does not contain a 'curl' command. Copy a curl command first and try again.",
                "Paste cURL as HTTP Request"
            )
            return
        }

        try {
            val formattedHttpBlock = CurlToHttpConverter.convertToHttpFormat(clipboardText!!)
            val doc = editor.document

            WriteCommandAction.runWriteCommandAction(project) {
                val caretOffset = editor.caretModel.offset
                val currentLine = doc.getLineNumber(caretOffset)
                val lineStart = doc.getLineStartOffset(currentLine)
                val lineEnd = doc.getLineEndOffset(currentLine)
                val currentLineText = doc.text.substring(lineStart, lineEnd)

                // Вставляем с новой строки, если текущая строка не пуста
                val insertOffset = if (currentLineText.isBlank()) lineStart else lineEnd
                val leadingNewlines = when {
                    insertOffset == 0 -> ""
                    currentLineText.isBlank() && insertOffset >= 2 &&
                        doc.text.substring(insertOffset - 2, insertOffset) == "\n\n" -> ""
                    currentLineText.isBlank() -> "\n"
                    else -> "\n\n"
                }

                val textToInsert = "$leadingNewlines$formattedHttpBlock\n"
                doc.insertString(insertOffset, textToInsert)

                val newBlockStart = insertOffset + leadingNewlines.length
                editor.caretModel.moveToOffset(newBlockStart)
                editor.scrollingModel.scrollToCaret(com.intellij.openapi.editor.ScrollType.CENTER)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "Inserted HTTP request from cURL into ${psiFile.name}",
                    NotificationType.INFORMATION
                )
                .notify(project)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                "Failed to parse cURL command: ${ex.message}",
                "Invalid cURL Command"
            )
        }
    }

    private fun readClipboardText(): String? {
        return runCatching {
            CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)
        }.getOrNull()
    }
}
