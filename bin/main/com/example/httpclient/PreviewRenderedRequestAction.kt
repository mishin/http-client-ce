package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.datatransfer.StringSelection
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

class PreviewRenderedRequestAction : AnAction(
    "Preview Rendered HTTP Request",
    "Resolve all variables, pre-request scripts, and Security.Auth headers and preview the final request without sending it",
    AllIcons.Actions.Preview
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
        e.presentation.isEnabledAndVisible = parsed != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return

        val line = editor.document.getLineNumber(editor.caretModel.offset)
        val preview = HttpRequestPreviewBuilder.buildPreviewForFileLine(
            project = project,
            virtualFile = psiFile.virtualFile,
            documentText = editor.document.text,
            caretLine = line
        )

        if (preview == null) {
            Messages.showWarningDialog(
                project,
                "Place the caret inside a valid HTTP, GraphQL, WebSocket, or gRPC request block.",
                "Preview Rendered Request"
            )
            return
        }

        RenderedRequestPreviewDialog(project, preview).show()
    }

    private class RenderedRequestPreviewDialog(
        project: Project,
        private val preview: RenderedRequestPreview
    ) : DialogWrapper(project, true) {

        private val showSecretsCheckBox = JCheckBox("Show secrets (unmask Authorization / API keys / Cookies)", false)
        private val previewField: EditorTextField

        init {
            title = "Rendered Request Preview (Dry-Run — Not Sent)"
            val doc = EditorFactory.getInstance().createDocument(preview.wireTextMasked)
            previewField = EditorTextField(doc, project, HttpFileType.INSTANCE, true, false).apply {
                preferredSize = Dimension(760, 440)
            }

            showSecretsCheckBox.addActionListener {
                val targetText = if (showSecretsCheckBox.isSelected) {
                    preview.wireTextUnmasked
                } else {
                    preview.wireTextMasked
                }
                previewField.text = targetText
            }

            init()
        }

        override fun createCenterPanel(): JComponent {
            val root = JPanel(BorderLayout(0, 8))

            // Верхняя информационная панель
            val statusBadges = mutableListOf<String>()
            if (preview.preScriptExecuted) statusBadges.add("Pre-request script executed")
            preview.appliedAuthSummary?.let { statusBadges.add(it) }

            val topPanel = JPanel(BorderLayout(8, 4))
            val infoText = if (statusBadges.isEmpty()) {
                "All variables and dynamic macros resolved."
            } else {
                statusBadges.joinToString(" • ")
            }
            topPanel.add(JLabel(infoText, AllIcons.General.Information, JLabel.LEFT), BorderLayout.WEST)

            val controlsPanel = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
            val copyBtn = JButton("Copy Request", AllIcons.Actions.Copy).apply {
                addActionListener {
                    CopyPasteManager.getInstance().setContents(StringSelection(previewField.text))
                }
            }
            controlsPanel.add(showSecretsCheckBox)
            controlsPanel.add(copyBtn)
            topPanel.add(controlsPanel, BorderLayout.EAST)

            root.add(topPanel, BorderLayout.NORTH)
            root.add(previewField, BorderLayout.CENTER)

            // Нижнее предупреждение, если остались неразрешённые {{var}}
            if (preview.unresolvedVariables.isNotEmpty()) {
                val warnLabel = JLabel(
                    "Unresolved variables: ${preview.unresolvedVariables.joinToString(", ") { "{{$it}}" }}",
                    AllIcons.General.Warning,
                    JLabel.LEFT
                ).apply {
                    foreground = JBColor.ORANGE
                    border = BorderFactory.createEmptyBorder(4, 2, 0, 2)
                }
                root.add(warnLabel, BorderLayout.SOUTH)
            }

            return root
        }
    }

    companion object {
        fun showPreviewDialog(project: Project, preview: RenderedRequestPreview) {
            RenderedRequestPreviewDialog(project, preview).show()
        }
    }
}
