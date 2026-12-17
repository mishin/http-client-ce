package com.example.httpclient

import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.isDirectory
import kotlin.io.path.isHidden
import kotlin.io.path.name

class HttpFilePathCompletionContributor : CompletionContributor() {

    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement(),
            HttpFilePathCompletionProvider()
        )
    }

    private class HttpFilePathCompletionProvider : CompletionProvider<CompletionParameters>() {

        // Матчим директивы в начале строки: "< ", "<@ ", ">> ", ">>! "
        private val directiveRegex = Regex("^\\s*(?:<@|<|>>!|>>)\\s+(.*)$")

        override fun addCompletions(
            parameters: CompletionParameters,
            context: ProcessingContext,
            result: CompletionResultSet
        ) {
            val file = parameters.originalFile
            val virtualFile = file.virtualFile ?: return
            val ext = virtualFile.extension?.lowercase() ?: return
            if (ext != "http" && ext != "rest") return

            val document = parameters.editor.document
            val offset = parameters.offset
            val lineNumber = document.getLineNumber(offset)
            val lineStartOffset = document.getLineStartOffset(lineNumber)
            val textBeforeCursor = document.text.substring(lineStartOffset, offset)

            val match = directiveRegex.matchEntire(textBeforeCursor) ?: return
            val typedPath = match.groupValues[1]

            // Не перебиваем автодополнение переменных, если курсор внутри {{...}}
            val lastOpenBrace = typedPath.lastIndexOf("{{")
            if (lastOpenBrace != -1 && typedPath.indexOf("}}", lastOpenBrace) == -1) {
                return
            }

            val baseDirPath = virtualFile.parent?.path ?: file.project.basePath ?: return
            val baseDir = Paths.get(baseDirPath)

            // Разделяем введённый путь на директорию поиска и префикс имени файла
            val lastSlashIdx = maxOf(typedPath.lastIndexOf('/'), typedPath.lastIndexOf('\\'))
            val dirPart = if (lastSlashIdx >= 0) typedPath.substring(0, lastSlashIdx + 1) else ""
            val namePrefix = if (lastSlashIdx >= 0) typedPath.substring(lastSlashIdx + 1) else typedPath

            val targetDir: Path = try {
                when {
                    dirPart.isEmpty() -> baseDir
                    Paths.get(dirPart).isAbsolute -> Paths.get(dirPart).normalize()
                    else -> baseDir.resolve(dirPart).normalize()
                }
            } catch (_: Exception) {
                return
            }

            if (!Files.exists(targetDir) || !Files.isDirectory(targetDir)) return

            val customResult = result.withPrefixMatcher(namePrefix)

            // Если пользователь только начал ввод (пусто или "."), подсказываем текущую и родительскую папки
            if (dirPart.isEmpty()) {
                customResult.addElement(
                    LookupElementBuilder.create("./")
                        .withIcon(AllIcons.Nodes.Folder)
                        .withTailText(" (current directory)", true)
                        .withInsertHandler(DirectoryInsertHandler)
                )
                customResult.addElement(
                    LookupElementBuilder.create("../")
                        .withIcon(AllIcons.Nodes.Folder)
                        .withTailText(" (parent directory)", true)
                        .withInsertHandler(DirectoryInsertHandler)
                )
            }

            try {
                Files.list(targetDir).use { stream ->
                    stream
                        .filter { !it.isHidden() && it.name != ".git" && it.name != ".idea" }
                        .sorted(compareBy<Path> { !it.isDirectory() }.thenBy { it.name.lowercase() })
                        .forEach { entry ->
                            val isDir = entry.isDirectory()
                            val entryName = if (isDir) "${entry.name}/" else entry.name
                            val icon = if (isDir) {
                                AllIcons.Nodes.Folder
                            } else {
                                FileTypeManager.getInstance().getFileTypeByFileName(entry.name).icon
                            }
                            val tailText = if (isDir) {
                                " directory"
                            } else {
                                " (${formatFileSize(entry)})"
                            }

                            var builder = LookupElementBuilder.create(entryName)
                                .withIcon(icon)
                                .withTailText(tailText, true)

                            if (isDir) {
                                builder = builder.withInsertHandler(DirectoryInsertHandler)
                            }

                            customResult.addElement(builder)
                        }
                }
            } catch (_: Exception) {
                // Игнорируем ошибки доступа к системным директориям
            }
        }

        private fun formatFileSize(path: Path): String {
            return try {
                val bytes = Files.size(path)
                when {
                    bytes < 1024 -> "$bytes B"
                    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
                    else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
                }
            } catch (_: Exception) {
                ""
            }
        }
    }

    /**
     * После выбора папки автоматически открывает следующий уровень автодополнения файлов внутри неё
     */
    private object DirectoryInsertHandler : InsertHandler<LookupElement> {
        override fun handleInsert(context: InsertionContext, item: LookupElement) {
            AutoPopupController.getInstance(context.project).scheduleAutoPopup(context.editor)
        }
    }
}
