package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.EditorTextField
import com.intellij.ui.components.JBTextField
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.datatransfer.StringSelection
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

class GenerateModelsFromResponseAction(
    private val project: Project,
    private val entrySupplier: () -> HttpHistoryEntry?
) : AnAction(
    "Generate Kotlin / TypeScript Models from JSON",
    "Generate Kotlin data classes or TypeScript interfaces from the selected JSON response",
    AllIcons.Nodes.Class
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val entry = entrySupplier()
        val hasJson = entry != null &&
            JsonToModelGenerator.extractJsonBodyFromFormattedResponse(entry.formattedOutput) != null
        e.presentation.isEnabled = hasJson
    }

    override fun actionPerformed(e: AnActionEvent) {
        val entry = entrySupplier() ?: return
        val jsonBody = JsonToModelGenerator.extractJsonBodyFromFormattedResponse(entry.formattedOutput)
        if (jsonBody == null) {
            Messages.showWarningDialog(
                project,
                "The selected response does not contain a valid JSON object or array.",
                "Generate Models from JSON"
            )
            return
        }

        val defaultRootName = inferRootClassNameFromUrl(entry.request.url)
        GeneratedModelsDialog(project, jsonBody, defaultRootName).show()
    }

    private fun inferRootClassNameFromUrl(rawUrl: String): String {
        val lastSegment = rawUrl.substringBefore('?')
            .trimEnd('/')
            .substringAfterLast('/', "")
            .replace(Regex("""\{\{[^}]+}}"""), "")
        val base = JsonToModelGenerator.toPascalCase(lastSegment)
        return if (base.isNotEmpty()) "${base}Response" else "ApiResponse"
    }

    private class GeneratedModelsDialog(
        private val project: Project,
        private val rawJsonBody: String,
        initialRootName: String
    ) : DialogWrapper(project, true) {

        private val languageCombo = ComboBox(TargetModelLanguage.entries.toTypedArray())
        private val rootNameField = JBTextField(initialRootName, 20)
        private val codePreviewField: EditorTextField

        init {
            title = "Generate Data Classes / TypeScript Interfaces"
            val initialCode = JsonToModelGenerator.generateFromJson(
                rawJson = rawJsonBody,
                rootTypeName = initialRootName,
                language = TargetModelLanguage.KOTLIN
            )
            val ktFileType = FileTypeManager.getInstance().getFileTypeByExtension("kt")
            val doc = EditorFactory.getInstance().createDocument(initialCode)
            codePreviewField = EditorTextField(doc, project, ktFileType, true, false).apply {
                preferredSize = Dimension(760, 460)
            }

            languageCombo.addActionListener { regenerateCode() }
            rootNameField.document.addDocumentListener(object : javax.swing.event.DocumentListener {
                override fun insertUpdate(e: javax.swing.event.DocumentEvent?) = regenerateCode()
                override fun removeUpdate(e: javax.swing.event.DocumentEvent?) = regenerateCode()
                override fun changedUpdate(e: javax.swing.event.DocumentEvent?) = regenerateCode()
            })

            init()
        }

        private fun regenerateCode() {
            val selectedLang = languageCombo.selectedItem as? TargetModelLanguage ?: TargetModelLanguage.KOTLIN
            val rootName = rootNameField.text.trim().ifEmpty { "ApiResponse" }
            val generated = runCatching {
                JsonToModelGenerator.generateFromJson(
                    rawJson = rawJsonBody,
                    rootTypeName = rootName,
                    language = selectedLang
                )
            }.getOrElse { "// Generation error: ${it.message}" }

            val targetFileType = FileTypeManager.getInstance().getFileTypeByExtension(selectedLang.fileExtension)
            codePreviewField.fileType = targetFileType
            codePreviewField.text = generated
        }

        override fun createCenterPanel(): JComponent {
            val root = JPanel(BorderLayout(0, 8))

            val controlsRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 2)).apply {
                add(JLabel("Language:"))
                add(languageCombo)
                add(JLabel("Root Type:"))
                add(rootNameField)

                val copyBtn = JButton("Copy Code", AllIcons.Actions.Copy).apply {
                    addActionListener {
                        CopyPasteManager.getInstance().setContents(StringSelection(codePreviewField.text))
                    }
                }
                val saveBtn = JButton("Save to File...", AllIcons.Actions.MenuSaveall).apply {
                    addActionListener { saveGeneratedToFile() }
                }
                add(copyBtn)
                add(saveBtn)
            }

            root.add(controlsRow, BorderLayout.NORTH)
            root.add(codePreviewField, BorderLayout.CENTER)
            return root
        }

        private fun saveGeneratedToFile() {
            val selectedLang = languageCombo.selectedItem as? TargetModelLanguage ?: TargetModelLanguage.KOTLIN
            val rootName = rootNameField.text.trim().ifEmpty { "ApiResponse" }
            val descriptor = FileSaverDescriptor(
                "Save Generated Models",
                "Save generated ${selectedLang.displayName} file",
                selectedLang.fileExtension
            )
            val wrapper = FileChooserFactory.getInstance()
                .createSaveFileDialog(descriptor, project)
                .save(null as com.intellij.openapi.vfs.VirtualFile?, "$rootName.${selectedLang.fileExtension}") ?: return

            try {
                val path = wrapper.file.toPath()
                path.parent?.let { Files.createDirectories(it) }
                Files.writeString(path, codePreviewField.text, StandardCharsets.UTF_8)
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)?.let { vFile ->
                    FileEditorManager.getInstance(project).openFile(vFile, true)
                }
                NotificationGroupManager.getInstance()
                    .getNotificationGroup("HTTP Client CE Notifications")
                    .createNotification("Saved generated models to ${path.fileName}", NotificationType.INFORMATION)
                    .notify(project)
            } catch (ex: Exception) {
                Messages.showErrorDialog(project, "Failed to save file: ${ex.message}", "Save Error")
            }
        }
    }
}

