package com.example.httpclient

import com.google.gson.JsonParser
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.intention.impl.BaseIntentionAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile

/**
 * QuickFix #1: Добавляет объявление `@variableName = ` в начало текущего .http / .rest файла
 * и переводит каретку в позицию ввода значения.
 */
class DefineVariableInFileQuickFix(
    private val variableName: String
) : BaseIntentionAction() {

    override fun getText(): String = "Define '@$variableName' in current file"

    override fun getFamilyName(): String = "HTTP Client Variables"

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean =
        editor != null && file != null && file.fileType == HttpFileType.INSTANCE

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        if (editor == null || file == null) return
        val doc = editor.document

        WriteCommandAction.runWriteCommandAction(project) {
            val insertOffset = findHeaderVariableInsertionOffset(doc.text)
            val prefix = if (insertOffset > 0 && doc.text[insertOffset - 1] != '\n') "\n" else ""
            val declarationLine = "$prefix@$variableName = \n"
            doc.insertString(insertOffset, declarationLine)

            // Ставим каретку сразу после "@variableName = "
            val valueCaretOffset = insertOffset + declarationLine.length - 1
            editor.caretModel.moveToOffset(valueCaretOffset)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        }

        DaemonCodeAnalyzer.getInstance(project).restart(file)
    }

    companion object {
        /**
         * Находит позицию после существующего блока `@var = ...` в начале файла
         * (или в самом начале документа, если переменных ещё нет).
         */
        internal fun findHeaderVariableInsertionOffset(documentText: String): Int {
            val lines = documentText.lines()
            var offset = 0
            var lastVarEndOffset = 0
            var seenAnyVar = false

            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("###") || HttpParser.isRequestStartLine(trimmed)) {
                    break
                }
                if (trimmed.startsWith("@")) {
                    seenAnyVar = true
                    lastVarEndOffset = offset + line.length + 1
                }
                offset += line.length + 1
            }

            return if (seenAnyVar) lastVarEndOffset.coerceAtMost(documentText.length) else 0
        }
    }
}

/**
 * QuickFix #2: Создаёт или обновляет переменную в `http-client.env.json`
 * для активного окружения (или `dev` по умолчанию) и открывает файл на редактирование.
 */
class DefineVariableInPublicEnvQuickFix(
    private val variableName: String
) : BaseIntentionAction() {

    override fun getText(): String = "Define '$variableName' in http-client.env.json"

    override fun getFamilyName(): String = "HTTP Client Variables"

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean =
        file != null && file.virtualFile?.parent != null

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val parentDir = file?.virtualFile?.parent ?: return
        upsertVariableInEnvFile(
            project = project,
            sourceFile = file,
            parentDir = parentDir,
            envFileName = "http-client.env.json",
            variableName = variableName
        )
    }
}

/**
 * QuickFix #3: Создаёт или обновляет секретную переменную в `http-client.private.env.json`
 * для активного окружения и добавляет файл в `.gitignore`.
 */
class DefineVariableInPrivateEnvQuickFix(
    private val variableName: String
) : BaseIntentionAction() {

    override fun getText(): String = "Define '$variableName' in http-client.private.env.json"

    override fun getFamilyName(): String = "HTTP Client Variables"

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean =
        file != null && file.virtualFile?.parent != null

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val parentDir = file?.virtualFile?.parent ?: return
        upsertVariableInEnvFile(
            project = project,
            sourceFile = file,
            parentDir = parentDir,
            envFileName = "http-client.private.env.json",
            variableName = variableName
        )
    }
}

internal fun upsertVariableInEnvFile(
    project: Project,
    sourceFile: PsiFile,
    parentDir: VirtualFile,
    envFileName: String,
    variableName: String
) {
    val targetEnv = HttpEnvironmentService.getSelectedEnvironment(project)
        ?.takeIf { it.isNotBlank() }
        ?: detectFirstEnvironmentName(parentDir)
        ?: "dev"

    var createdOrUpdatedFile: VirtualFile? = null
    var caretOffsetInTarget = 0

    WriteCommandAction.runWriteCommandAction(project) {
        val envFile = parentDir.findChild(envFileName)
            ?: parentDir.createChildData(sourceFile, envFileName)
        createdOrUpdatedFile = envFile

        val existingJson = runCatching { VfsUtil.loadText(envFile) }.getOrDefault("")
        val (_, updatedJson) = MoveSecretToPrivateEnvQuickFix.upsertSecretIntoPrivateEnvJson(
            existingPrivateJson = existingJson,
            environmentName = targetEnv,
            preferredVarName = variableName,
            secretValue = ""
        )
        VfsUtil.saveText(envFile, updatedJson)

        val keyPattern = "\"$variableName\": \""
        val keyPos = updatedJson.indexOf(keyPattern)
        caretOffsetInTarget = if (keyPos >= 0) keyPos + keyPattern.length else 0

        if (envFileName == "http-client.private.env.json") {
            addPrivateEnvToGitIgnoreIfPresent(parentDir)
        }
    }

    DaemonCodeAnalyzer.getInstance(project).restart(sourceFile)

    createdOrUpdatedFile?.let { vFile ->
        OpenFileDescriptor(project, vFile, caretOffsetInTarget).navigate(true)
    }

    NotificationGroupManager.getInstance()
        .getNotificationGroup("HTTP Client CE Notifications")
        .createNotification(
            "Added '$variableName' to $envFileName ($targetEnv)",
            NotificationType.INFORMATION
        )
        .notify(project)
}

private fun detectFirstEnvironmentName(parentDir: VirtualFile): String? {
    val pubFile = parentDir.findChild("http-client.env.json") ?: return null
    val raw = runCatching { VfsUtil.loadText(pubFile) }.getOrNull() ?: return null
    val obj = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return null
    return obj.keySet().firstOrNull { !it.startsWith("$") }
}

private fun addPrivateEnvToGitIgnoreIfPresent(startDir: VirtualFile) {
    var dir: VirtualFile? = startDir
    while (dir != null) {
        val gitIgnore = dir.findChild(".gitignore")
        if (gitIgnore != null && !gitIgnore.isDirectory) {
            val content = runCatching { VfsUtil.loadText(gitIgnore) }.getOrDefault("")
            if (!content.lines().any { it.trim() == "http-client.private.env.json" }) {
                val prefix = if (content.isEmpty() || content.endsWith("\n")) "" else "\n"
                VfsUtil.saveText(gitIgnore, "$content${prefix}http-client.private.env.json\n")
            }
            return
        }
        dir = dir.parent
    }
}
