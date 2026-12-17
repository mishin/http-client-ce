package com.example.httpclient

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.FakePsiElement
import java.nio.file.Files
import java.nio.file.Paths

class HttpGotoDeclarationHandler : GotoDeclarationHandler, DumbAware {

    private val fileDirectiveRegex = Regex("^\\s*(?:<@|<|>>!|>>)\\s+(.+)$")

    override fun getGotoDeclarationTargets(
        sourceElement: PsiElement?,
        offset: Int,
        editor: Editor?
    ): Array<PsiElement>? {
        val file = sourceElement?.containingFile ?: return null
        val virtualFile = file.virtualFile ?: return null
        val ext = virtualFile.extension?.lowercase() ?: return null
        if (ext != "http" && ext != "rest") return null

        val document = file.viewProvider.document ?: return null
        if (offset < 0 || offset > document.textLength) return null

        val lineNumber = document.getLineNumber(offset)
        val lineStart = document.getLineStartOffset(lineNumber)
        val lineEnd = document.getLineEndOffset(lineNumber)
        val lineText = document.charsSequence.subSequence(lineStart, lineEnd).toString()
        val column = offset - lineStart

        val project = file.project

        // 1. Проверяем, находится ли курсор внутри переменной {{varName}}
        val varName = extractVariableAtColumn(lineText, column)
        if (varName != null && !varName.startsWith("$")) {
            val targets = resolveVariableTargets(project, virtualFile, document.text, varName, sourceElement)
            if (targets.isNotEmpty()) {
                return targets.toTypedArray()
            }
        }

        // 2. Проверяем, стоит ли курсор на пути после директив <, <@, >>, >>!
        val directiveMatch = fileDirectiveRegex.matchEntire(lineText)
        if (directiveMatch != null) {
            val pathGroup = directiveMatch.groups[1] ?: return null
            if (column >= pathGroup.range.first) {
                val rawPath = pathGroup.value.trim()
                val fileTarget = resolveFileTarget(project, virtualFile, document.text, rawPath)
                if (fileTarget != null) {
                    return arrayOf(fileTarget)
                }
            }
        }

        return null
    }

    /**
     * Извлекает имя переменной {{varName}}, если курсор находится внутри скобок
     */
    private fun extractVariableAtColumn(lineText: String, column: Int): String? {
        var searchFrom = 0
        while (searchFrom < lineText.length) {
            val openIdx = lineText.indexOf("{{", searchFrom)
            if (openIdx == -1) return null
            val closeIdx = lineText.indexOf("}}", openIdx + 2)
            if (closeIdx == -1) return null

            if (column in openIdx..(closeIdx + 2)) {
                return lineText.substring(openIdx + 2, closeIdx).trim()
            }
            searchFrom = closeIdx + 2
        }
        return null
    }

    /**
     * Ищет объявление переменной:
     * 1) @varName = ... в текущем .http файле
     * 2) "varName": ... в http-client.private.env.json и http-client.env.json
     */
    private fun resolveVariableTargets(
        project: Project,
        currentVirtualFile: VirtualFile,
        fullText: String,
        varName: String,
        parentElement: PsiElement
    ): List<PsiElement> {
        val targets = mutableListOf<PsiElement>()
        val declRegex = Regex("^\\s*@${Regex.escape(varName)}\\s*=")

        // Поиск в текущем .http файле
        var currentOffset = 0
        for (line in fullText.lines()) {
            val match = declRegex.find(line)
            if (match != null) {
                val targetOffset = currentOffset + line.indexOf('@')
                targets.add(
                    OffsetNavigationElement(
                        parent = parentElement,
                        targetFile = currentVirtualFile,
                        targetOffset = targetOffset,
                        label = "@$varName (${currentVirtualFile.name})"
                    )
                )
            }
            currentOffset += line.length + 1
        }

        // Поиск в http-client.private.env.json и http-client.env.json
        val selectedEnv = HttpEnvironmentService.getSelectedEnvironment(project)
        val (publicEnvFile, privateEnvFile) = HttpEnvironmentService.findEnvFilesPair(project, currentVirtualFile)

        for (envFile in listOfNotNull(privateEnvFile, publicEnvFile)) {
            val offsetInJson = findKeyOffsetInEnvJson(envFile, selectedEnv, varName)
            if (offsetInJson != null) {
                targets.add(
                    OffsetNavigationElement(
                        parent = parentElement,
                        targetFile = envFile,
                        targetOffset = offsetInJson,
                        label = "\"$varName\" (${envFile.name})"
                    )
                )
            }
        }

        return targets
    }

    /**
     * Находит смещение ключа "varName" в JSON-файле окружения (сначала в выбранном окружении, затем по всему файлу)
     */
    private fun findKeyOffsetInEnvJson(envFile: VirtualFile, selectedEnv: String, varName: String): Int? {
        val text = try {
            VfsUtil.loadText(envFile)
        } catch (_: Exception) {
            return null
        }

        val keyPattern = Regex("\"${Regex.escape(varName)}\"\\s*:")

        // Если выбрано конкретное окружение, ищем сначала внутри его блока
        if (selectedEnv != HttpEnvironmentService.NO_ENV) {
            val envBlockIdx = text.indexOf("\"$selectedEnv\"")
            if (envBlockIdx != -1) {
                val matchInEnv = keyPattern.find(text, startIndex = envBlockIdx)
                if (matchInEnv != null) {
                    return matchInEnv.range.first + 1
                }
            }
        }

        // Запасной поиск по всему файлу
        return keyPattern.find(text)?.let { it.range.first + 1 }
    }

    /**
     * Разрешает путь из директивы < или >> в PsiFile целевого файла
     */
    private fun resolveFileTarget(
        project: Project,
        currentVirtualFile: VirtualFile,
        fullText: String,
        rawPath: String
    ): PsiElement? {
        val combinedVars = mutableMapOf<String, String>()
        combinedVars.putAll(
            HttpEnvironmentService.getVariablesForSelectedEnvironment(project, currentVirtualFile)
        )
        combinedVars.putAll(HttpGlobalVariablesService.getAll(project))
        combinedVars.putAll(HttpParser.extractFileVariables(fullText))

        val resolvedPathStr = HttpParser.substituteVariables(rawPath, combinedVars)
        val baseDirPath = currentVirtualFile.parent?.path ?: project.guessProjectDir()?.path ?: return null
        val baseDir = Paths.get(baseDirPath)

        val targetNioPath = try {
            val p = Paths.get(resolvedPathStr)
            if (p.isAbsolute) p.normalize() else baseDir.resolve(p).normalize()
        } catch (_: Exception) {
            return null
        }

        if (!Files.exists(targetNioPath) || Files.isDirectory(targetNioPath)) return null

        val targetVFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetNioPath) ?: return null
        return PsiManager.getInstance(project).findFile(targetVFile)
    }

    /**
     * Лёгкий PSI-элемент для перехода по точному смещению (offset) в текущем или внешнем файле
     */
    private class OffsetNavigationElement(
        private val parent: PsiElement,
        private val targetFile: VirtualFile,
        private val targetOffset: Int,
        private val label: String
    ) : FakePsiElement() {

        override fun getParent(): PsiElement = parent
        override fun getName(): String = label
        override fun canNavigate(): Boolean = true
        override fun canNavigateToSource(): Boolean = true

        override fun navigate(requestFocus: Boolean) {
            OpenFileDescriptor(parent.project, targetFile, targetOffset).navigate(requestFocus)
        }
    }
}
