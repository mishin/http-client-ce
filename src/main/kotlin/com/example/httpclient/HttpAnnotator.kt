package com.example.httpclient

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class HttpAnnotator : Annotator, DumbAware {

    private val variableRegex = Regex("\\{\\{([^{}]+)}}")
    private val inputFileDirectiveRegex = Regex("^\\s*(<@|<)\\s+(.+)$")
    private val dynamicVarNames = setOf("uuid", "guid", "timestamp", "isoTimestamp", "randomInt")

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is HttpPsiFile) return

        val virtualFile = element.virtualFile ?: return
        val project = element.project
        val document = PsiDocumentManager.getInstance(project).getDocument(element) ?: return
        val fullText = document.text

        // Собираем карту всех известных переменных для текущего контекста
        val knownVariables = mutableMapOf<String, String>()
        knownVariables.putAll(
            HttpEnvironmentService.getVariablesForSelectedEnvironment(project, virtualFile)
        )
        knownVariables.putAll(HttpGlobalVariablesService.getAll(project))
        knownVariables.putAll(HttpParser.extractFileVariables(fullText))

        val selectedEnv = HttpEnvironmentService.getSelectedEnvironment(project)
        val lines = fullText.lines()
        var currentOffset = 0
        var inPostScript = false

        for (line in lines) {
            val trimmed = line.trim()

            // Отслеживаем блоки > {% ... %}, чтобы не проверять JS-шаблоны как HTTP-переменные
            if (!inPostScript && trimmed.startsWith("> {%")) {
                if (!trimmed.endsWith("%}")) {
                    inPostScript = true
                }
                currentOffset += line.length + 1
                continue
            }
            if (inPostScript) {
                if (trimmed.endsWith("%}")) {
                    inPostScript = false
                }
                currentOffset += line.length + 1
                continue
            }

            // Пропускаем комментарии и объявления переменных
            if (trimmed.startsWith("#") || trimmed.startsWith("//") || trimmed.startsWith("@")) {
                currentOffset += line.length + 1
                continue
            }

            // 1. Проверка всех переменных {{...}} на текущей строке
            for (match in variableRegex.findAll(line)) {
                val rawExpr = match.groupValues[1].trim()
                val varStart = currentOffset + match.range.first
                val varEnd = currentOffset + match.range.last + 1
                val range = TextRange(varStart, varEnd)

                if (rawExpr.startsWith("$")) {
                    val dynName = rawExpr.substring(1).split(Regex("\\s+")).firstOrNull().orEmpty()
                    if (dynName !in dynamicVarNames) {
                        holder.newAnnotation(
                            HighlightSeverity.WARNING,
                            "Unknown dynamic variable '\$$dynName'. Supported: \$uuid, \$timestamp, \$isoTimestamp, \$randomInt"
                        )
                            .range(range)
                            .create()
                    }
                } else if (!knownVariables.containsKey(rawExpr)) {
                    val envHint = if (selectedEnv == HttpEnvironmentService.NO_ENV) {
                        " (No environment selected)"
                    } else {
                        " in environment '$selectedEnv'"
                    }
                    holder.newAnnotation(
                        HighlightSeverity.WARNING,
                        "Unresolved variable '$rawExpr'$envHint"
                    )
                        .range(range)
                        .withFix(CreateFileVariableQuickFix(rawExpr))
                        .create()
                }
            }

            // 2. Проверка URL на стартовой строке запроса (METHOD URL)
            if (HttpParser.isRequestStartLine(trimmed)) {
                validateRequestUrl(line, currentOffset, knownVariables, holder)
            }

            // 3. Проверка существования файла в директивах < ./path и <@ ./path
            val fileMatch = inputFileDirectiveRegex.matchEntire(line)
            if (fileMatch != null) {
                validateInputFileDirective(
                    project = project,
                    baseDirPath = virtualFile.parent?.path,
                    line = line,
                    lineOffset = currentOffset,
                    pathGroup = fileMatch.groups[2]!!,
                    knownVariables = knownVariables,
                    holder = holder
                )
            }

            currentOffset += line.length + 1
        }
    }

    private fun validateRequestUrl(
        line: String,
        lineOffset: Int,
        knownVariables: Map<String, String>,
        holder: AnnotationHolder
    ) {
        val methodMatch = Regex("^\\s*(${HttpParser.HTTP_METHODS.joinToString("|")})\\s+(\\S+)").find(line) ?: return
        val urlGroup = methodMatch.groups[2] ?: return
        val rawUrl = urlGroup.value
        val urlRange = TextRange(lineOffset + urlGroup.range.first, lineOffset + urlGroup.range.last + 1)

        val resolvedUrl = HttpParser.substituteVariables(rawUrl, knownVariables)

        // Если в URL осталась неразрешённая переменная {{...}}, не выдаём дублирующую ошибку про схему
        if (resolvedUrl.contains("{{") && resolvedUrl.contains("}}")) return

        if (!resolvedUrl.startsWith("http://", ignoreCase = true) &&
            !resolvedUrl.startsWith("https://", ignoreCase = true)
        ) {
            holder.newAnnotation(
                HighlightSeverity.ERROR,
                "Invalid URL '$resolvedUrl': URL must start with http:// or https://"
            )
                .range(urlRange)
                .create()
            return
        }

        try {
            val uri = URI.create(resolvedUrl)
            if (uri.host.isNullOrBlank()) {
                holder.newAnnotation(
                    HighlightSeverity.ERROR,
                    "Invalid URL '$resolvedUrl': missing host"
                )
                    .range(urlRange)
                    .create()
            }
        } catch (e: Exception) {
            holder.newAnnotation(
                HighlightSeverity.ERROR,
                "Malformed URL: ${e.message}"
            )
                .range(urlRange)
                .create()
        }
    }

    private fun validateInputFileDirective(
        project: Project,
        baseDirPath: String?,
        line: String,
        lineOffset: Int,
        pathGroup: MatchGroup,
        knownVariables: Map<String, String>,
        holder: AnnotationHolder
    ) {
        val rawPath = pathGroup.value.trim()
        val resolvedPathStr = HttpParser.substituteVariables(rawPath, knownVariables)

        // Если путь содержит неразрешённую переменную, проверку существования файла пропускаем
        if (resolvedPathStr.contains("{{") && resolvedPathStr.contains("}}")) return

        val baseDir = when {
            baseDirPath != null -> Paths.get(baseDirPath)
            project.guessProjectDir() != null -> Paths.get(project.guessProjectDir()!!.path)
            else -> return
        }

        val resolvedPath: Path = try {
            val p = Paths.get(resolvedPathStr)
            if (p.isAbsolute) p.normalize() else baseDir.resolve(p).normalize()
        } catch (_: Exception) {
            return
        }

        if (!Files.exists(resolvedPath) || Files.isDirectory(resolvedPath)) {
            val pathRange = TextRange(lineOffset + pathGroup.range.first, lineOffset + pathGroup.range.last + 1)
            holder.newAnnotation(
                HighlightSeverity.WARNING,
                "Referenced file not found: $resolvedPath"
            )
                .range(pathRange)
                .withFix(CreateMissingPayloadFileQuickFix(resolvedPath))
                .create()
        }
    }

    /**
     * QuickFix (Alt+Enter): добавляет объявление @varName = value в верхнюю часть текущего .http файла
     */
    private class CreateFileVariableQuickFix(
        private val varName: String
    ) : IntentionAction {

        override fun getText(): String = "Create file variable '@$varName'"
        override fun getFamilyName(): String = "HTTP Client CE"
        override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = file is HttpPsiFile
        override fun startInWriteAction(): Boolean = true

        override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
            val psiFile = file as? HttpPsiFile ?: return
            val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: return

            val insertion = "@$varName = \n"
            document.insertString(0, insertion)
            editor?.caretModel?.moveToOffset(insertion.length - 1)
        }
    }

    /**
     * QuickFix (Alt+Enter): создаёт отсутствующий файл (например, ./fixtures/payload.json) и открывает его
     */
    private class CreateMissingPayloadFileQuickFix(
        private val targetPath: Path
    ) : IntentionAction {

        override fun getText(): String = "Create file '${targetPath.fileName}'"
        override fun getFamilyName(): String = "HTTP Client CE"
        override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = true
        override fun startInWriteAction(): Boolean = false

        override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
            WriteCommandAction.runWriteCommandAction(project) {
                targetPath.parent?.let { Files.createDirectories(it) }
                val initialContent = if (targetPath.fileName.toString().endsWith(".json", ignoreCase = true)) {
                    "{\n  \n}\n"
                } else {
                    ""
                }
                Files.writeString(targetPath, initialContent, StandardCharsets.UTF_8)
                val vFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)
                if (vFile != null) {
                    FileEditorManager.getInstance(project).openFile(vFile, true)
                }
            }
        }
    }
}
