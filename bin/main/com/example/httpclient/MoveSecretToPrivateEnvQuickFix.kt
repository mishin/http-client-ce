package com.example.httpclient

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.codeInsight.intention.impl.BaseIntentionAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile

class MoveSecretToPrivateEnvQuickFix(
    private val secretRange: TextRange,
    private val secretValue: String,
    private val suggestedVarName: String
) : BaseIntentionAction() {

    override fun getText(): String =
        "Move secret to http-client.private.env.json as '{{$suggestedVarName}}'"

    override fun getFamilyName(): String = "HTTP Client Security"

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean {
        if (editor == null || file == null || file.fileType != HttpFileType.INSTANCE) return false
        val docLen = editor.document.textLength
        return secretRange.startOffset >= 0 && secretRange.endOffset <= docLen
    }

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        if (editor == null || file == null) return
        val sourceVFile = file.virtualFile ?: return
        val parentDir = sourceVFile.parent ?: return

        val targetEnvName = HttpEnvironmentService.getSelectedEnvironment(project)
            ?.takeIf { it.isNotBlank() }
            ?: detectFirstAvailableEnvironment(parentDir)
            ?: "dev"

        WriteCommandAction.runWriteCommandAction(project) {
            val privateEnvFile = parentDir.findChild("http-client.private.env.json")
                ?: parentDir.createChildData(this, "http-client.private.env.json")

            val existingJson = runCatching { VfsUtil.loadText(privateEnvFile) }.getOrDefault("")
            val (finalVarName, updatedPrivateJson) = upsertSecretIntoPrivateEnvJson(
                existingPrivateJson = existingJson,
                environmentName = targetEnvName,
                preferredVarName = suggestedVarName,
                secretValue = secretValue
            )

            VfsUtil.saveText(privateEnvFile, updatedPrivateJson)

            // Заменяем открытый секрет в .http файле на {{finalVarName}}
            val doc = editor.document
            if (secretRange.endOffset <= doc.textLength) {
                doc.replaceString(secretRange.startOffset, secretRange.endOffset, "{{$finalVarName}}")
            }

            ensurePrivateEnvInGitIgnore(parentDir)
        }

        com.intellij.codeInsight.daemon.DaemonCodeAnalyzer.getInstance(project).restart(file)

        NotificationGroupManager.getInstance()
            .getNotificationGroup("HTTP Client CE Notifications")
            .createNotification(
                "Moved secret to http-client.private.env.json ($targetEnvName.{{$suggestedVarName}})",
                NotificationType.INFORMATION
            )
            .notify(project)
    }

    companion object {
        private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

        /**
         * Чистая функция добавления секрета в JSON-структуру http-client.private.env.json.
         * Если ключ с таким именем уже существует с другим значением — подбирает свободный суффикс (_2, _3...).
         */
        internal fun upsertSecretIntoPrivateEnvJson(
            existingPrivateJson: String,
            environmentName: String,
            preferredVarName: String,
            secretValue: String
        ): Pair<String, String> {
            val root = if (existingPrivateJson.isBlank()) {
                JsonObject()
            } else {
                runCatching { JsonParser.parseString(existingPrivateJson).asJsonObject }.getOrElse { JsonObject() }
            }

            val envObj = root.getAsJsonObject(environmentName)
                ?: JsonObject().also { root.add(environmentName, it) }

            var candidateName = preferredVarName
            var suffix = 2
            while (envObj.has(candidateName) &&
                envObj.get(candidateName).isJsonPrimitive &&
                envObj.get(candidateName).asString != secretValue
            ) {
                candidateName = "${preferredVarName}_$suffix"
                suffix++
            }

            envObj.addProperty(candidateName, secretValue)
            return candidateName to (prettyGson.toJson(root) + "\n")
        }

        private fun detectFirstAvailableEnvironment(parentDir: VirtualFile): String? {
            val pubFile = parentDir.findChild("http-client.env.json") ?: return null
            val raw = runCatching { VfsUtil.loadText(pubFile) }.getOrNull() ?: return null
            val obj = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return null
            return obj.keySet().firstOrNull { !it.startsWith("$") }
        }

        private fun ensurePrivateEnvInGitIgnore(startDir: VirtualFile) {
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
    }
}
