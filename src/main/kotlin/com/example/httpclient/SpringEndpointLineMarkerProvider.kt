package com.example.httpclient

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UMethod
import java.awt.datatransfer.StringSelection

class SpringEndpointLineMarkerProvider : LineMarkerProvider {

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? {
        // 1. Проверяем, не является ли элемент идентификатором класса контроллера
        val uClass = SpringEndpointHttpGenerator.findControllerClass(element)
        if (uClass != null && uClass.uastAnchor?.sourcePsi === element) {
            val count = SpringEndpointHttpGenerator.getMappingMethods(uClass).size
            return LineMarkerInfo(
                element,
                element.textRange,
                AllIcons.Actions.RunAll,
                { "Generate .http requests for all $count endpoint(s) in ${uClass.name}" },
                { _, elt ->
                    val targetClass = SpringEndpointHttpGenerator.findControllerClass(elt) ?: return@LineMarkerInfo
                    SpringHttpAppendHelper.generateForController(elt.project, targetClass)
                },
                GutterIconRenderer.Alignment.LEFT,
                { "Generate .http Requests for All Endpoints" }
            )
        }

        // 2. Проверяем, не является ли элемент идентификатором метода эндпоинта
        val uMethod = SpringEndpointHttpGenerator.findMappingMethod(element) ?: return null
        val methodAnchor = uMethod.uastAnchor?.sourcePsi ?: return null
        if (methodAnchor !== element) return null

        return LineMarkerInfo(
            methodAnchor,
            methodAnchor.textRange,
            AllIcons.Nodes.PpWeb,
            { "Generate .http request for ${uMethod.name}" },
            { _, elt ->
                val targetMethod = SpringEndpointHttpGenerator.findMappingMethod(elt) ?: return@LineMarkerInfo
                SpringHttpAppendHelper.generateForMethod(elt.project, targetMethod)
            },
            GutterIconRenderer.Alignment.LEFT,
            { "Generate .http Request" }
        )
    }
}

class GenerateHttpFromSpringControllerAction : AnAction(
    "Generate .http Request from Spring Endpoint",
    "Generate an .http request from the Spring @RequestMapping method at caret",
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

        val elementAtCaret = psiFile.findElementAt(editor.caretModel.offset)
        val mappingMethod = SpringEndpointHttpGenerator.findMappingMethod(elementAtCaret)
        e.presentation.isEnabledAndVisible = mappingMethod != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return

        val elementAtCaret = psiFile.findElementAt(editor.caretModel.offset)
        val mappingMethod = SpringEndpointHttpGenerator.findMappingMethod(elementAtCaret) ?: return
        SpringHttpAppendHelper.generateForMethod(project, mappingMethod)
    }
}

