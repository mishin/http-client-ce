package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import java.awt.FlowLayout
import java.util.function.Function
import javax.swing.DefaultComboBoxModel
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

class HttpEnvEditorNotificationProvider : EditorNotificationProvider, DumbAware {

    override fun collectNotificationData(
        project: Project,
        file: VirtualFile
    ): Function<in FileEditor, out JComponent?>? {
        val ext = file.extension?.lowercase()
        if (ext != "http" && ext != "rest") return null

        return Function { _ ->
            val environments = HttpEnvironmentService.getAvailableEnvironments(project, file)
            val currentEnv = HttpEnvironmentService.getSelectedEnvironment(project)

            val panel = EditorNotificationPanel(EditorNotificationPanel.Status.Info)
            panel.text = "HTTP Client Environment"
            panel.icon(AllIcons.Nodes.PpWeb)

            val selectorContainer = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
                isOpaque = false
            }

            val comboBox = ComboBox(DefaultComboBoxModel(environments.toTypedArray())).apply {
                selectedItem = if (environments.contains(currentEnv)) currentEnv else HttpEnvironmentService.NO_ENV
                addActionListener {
                    val chosen = selectedItem as? String ?: return@addActionListener
                    HttpEnvironmentService.setSelectedEnvironment(project, chosen)
                    // Обновляем панели во всех открытых вкладках .http
                    EditorNotifications.getInstance(project).updateAllNotifications()
                }
            }

            selectorContainer.add(JLabel("Environment:"))
            selectorContainer.add(comboBox)
            panel.add(selectorContainer)

            panel.createActionLabel("Reload envs") {
                EditorNotifications.getInstance(project).updateAllNotifications()
            }

            panel
        }
    }
}
