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
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.vfs.VfsUtil

class GenerateHttpFromProtoAction : AnAction(
    "Generate .http gRPC Requests from Protobuf",
    "Generate GRPC .http requests with sample JSON payloads from service/rpc definitions in this .proto file",
    AllIcons.Nodes.PpWeb
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val virtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val ext = virtualFile?.extension?.lowercase()

        e.presentation.isEnabledAndVisible =
            project != null && virtualFile != null && !virtualFile.isDirectory && ext == "proto"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val sourceFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val parentDir = sourceFile.parent ?: return

        try {
            val rawProto = VfsUtil.loadText(sourceFile)
            val generatedHttp = ProtoToHttpConverter.convert(rawProto, sourceFile.name)
            val targetFileName = "${sourceFile.nameWithoutExtension}.http"

            WriteCommandAction.runWriteCommandAction(project) {
                val targetFile = parentDir.findChild(targetFileName)
                    ?: parentDir.createChildData(this, targetFileName)
                VfsUtil.saveText(targetFile, generatedHttp)
                FileEditorManager.getInstance(project).openFile(targetFile, true)
            }

            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification("Generated gRPC requests in $targetFileName", NotificationType.INFORMATION)
                .notify(project)
        } catch (ex: Exception) {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("HTTP Client CE Notifications")
                .createNotification("Failed to generate .http from .proto: ${ex.message}", NotificationType.ERROR)
                .notify(project)
        }
    }
}
