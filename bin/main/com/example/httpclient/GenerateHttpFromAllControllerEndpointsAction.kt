package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.guessModuleDir
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.jetbrains.uast.UClass
import org.jetbrains.uast.toUElementOfType

class GenerateHttpFromAllControllerEndpointsAction : AnAction(
    "Generate .http Requests for All Controller Endpoints",
    "Generate a complete .http file containing requests and sample JSON bodies for every endpoint in this Spring controller",
    AllIcons.Nodes.PpWeb
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        val psiFile = e.getData(CommonDataKeys.PSI_FILE)

        if (project == null || editor == null || psiFile == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val targetClass = findEnclosingControllerClass(psiFile, editor.caretModel.offset)
        if (targetClass == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val className = targetClass.name ?: "Controller"
        e.presentation.isEnabledAndVisible = true
        e.presentation.text = "Generate .http Requests for All '$className' Endpoints"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return

        val controllerClass = findEnclosingControllerClass(psiFile, editor.caretModel.offset) ?: return
        val controllerName = controllerClass.name ?: "SpringController"

        val endpoints = SpringControllerEndpointExtractor.extractAllEndpointsFromClass(controllerClass)
        if (endpoints.isEmpty()) {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification(
                    "No mapped endpoints found in $controllerName",
                    NotificationType.WARNING
                )
                .notify(project)
            return
        }

        val generatedHttp = SpringControllerEndpointExtractor.renderControllerHttpFile(
            controllerName = controllerName,
            endpoints = endpoints
        )
        val targetFileName = "${toKebabCase(controllerName)}.http"

        WriteCommandAction.runWriteCommandAction(project) {
            val targetDir = resolveTargetDirectory(project, psiFile.virtualFile) ?: return@runWriteCommandAction
            val targetFile = targetDir.findChild(targetFileName)
                ?: targetDir.createChildData(this, targetFileName)
            VfsUtil.saveText(targetFile, generatedHttp)
            FileEditorManager.getInstance(project).openFile(targetFile, true)
        }

        NotificationGroupManager.getInstance()
            .getNotificationGroup("HTTP Client CE Notifications")
            .createNotification(
                "Generated ${endpoints.size} endpoint(s) from $controllerName into $targetFileName",
                NotificationType.INFORMATION
            )
            .notify(project)
    }

    private fun findEnclosingControllerClass(psiFile: com.intellij.psi.PsiFile, offset: Int): UClass? {
        val safeOffset = offset.coerceIn(0, (psiFile.textLength - 1).coerceAtLeast(0))
        var element = psiFile.findElementAt(safeOffset)
        while (element != null) {
            val uClass = element.toUElementOfType<UClass>()
            if (uClass != null && SpringControllerEndpointExtractor.isSpringControllerClass(uClass)) {
                return uClass
            }
            element = element.parent
        }
        return null
    }

    private fun resolveTargetDirectory(project: com.intellij.openapi.project.Project, sourceFile: VirtualFile?): VirtualFile? {
        if (sourceFile != null) {
            val module = ModuleUtilCore.findModuleForFile(sourceFile, project)
            if (module != null) {
                val testResourcesRoot = ModuleRootManager.getInstance(module)
                    .getSourceRoots(JavaResourceRootType.TEST_RESOURCE)
                    .firstOrNull()
                if (testResourcesRoot != null) {
                    return VfsUtil.createDirectoryIfMissing(testResourcesRoot, "http")
                }
                val moduleDir = module.guessModuleDir()
                if (moduleDir != null) {
                    return VfsUtil.createDirectoryIfMissing(moduleDir, "http")
                }
            }
        }
        val projectDir = project.guessProjectDir() ?: return sourceFile?.parent
        return VfsUtil.createDirectoryIfMissing(projectDir, "http")
    }

    private fun toKebabCase(camelCase: String): String {
        return camelCase
            .replace(Regex("([a-z0-9])([A-Z])"), "$1-$2")
            .lowercase()
    }
}
