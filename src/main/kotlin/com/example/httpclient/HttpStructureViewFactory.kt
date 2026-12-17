package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.structureView.StructureView
import com.intellij.ide.structureView.StructureViewBuilder
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewModelBase
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.Sorter
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.PsiStructureViewFactory
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import javax.swing.Icon

class HttpStructureViewFactory : PsiStructureViewFactory, DumbAware {

    override fun getStructureViewBuilder(psiFile: PsiFile): StructureViewBuilder? {
        if (psiFile !is HttpPsiFile) return null

        return object : TreeBasedStructureViewBuilder() {
            override fun createStructureViewModel(editor: Editor?): StructureViewModel {
                return HttpStructureViewModel(psiFile, editor)
            }
        }
    }
}

private class HttpStructureViewModel(
    psiFile: HttpPsiFile,
    editor: Editor?
) : StructureViewModelBase(psiFile, editor, HttpFileStructureElement(psiFile)),
    StructureViewModel.ElementInfoProvider {

    override fun getSorters(): Array<Sorter> = arrayOf(Sorter.ALPHA_SORTER)

    override fun isAlwaysShowsPlus(element: StructureViewTreeElement): Boolean = false

    override fun isAlwaysLeaf(element: StructureViewTreeElement): Boolean {
        return element is HttpRequestStructureElement
    }

    fun getCurrentEditorElement(editor: Editor, context: Any): Any? {
        val psiFile = psiFile as? HttpPsiFile ?: return null
        val document = PsiDocumentManager.getInstance(psiFile.project).getDocument(psiFile) ?: return null
        val caretOffset = editor.caretModel.offset

        val items = HttpStructureExtractor.extractRequests(psiFile, document.text)
        // Находим последний запрос, который начинается не позже текущей позиции курсора
        return items.lastOrNull { it.startOffset <= caretOffset }
    }
}

private data class HttpRequestOutlineItem(
    val title: String,
    val subtitle: String?,
    val method: String,
    val startOffset: Int,
    val endOffset: Int
)

private object HttpStructureExtractor {

    fun extractRequests(psiFile: HttpPsiFile, text: String): List<HttpRequestOutlineItem> {
        val lines = text.lines()
        if (lines.isEmpty()) return emptyList()

        // Предварительно вычисляем смещения начала каждой строки
        val lineStartOffsets = IntArray(lines.size)
        var acc = 0
        for (i in lines.indices) {
            lineStartOffsets[i] = acc
            acc += lines[i].length + 1
        }

        val items = mutableListOf<HttpRequestOutlineItem>()
        var sectionStartLine = 0

        for (i in 0..lines.size) {
            val isEnd = i == lines.size
            val isSeparator = !isEnd && lines[i].trim().startsWith("###")

            if ((isSeparator && i > sectionStartLine) || isEnd) {
                parseSectionItem(lines, lineStartOffsets, sectionStartLine, i - 1, text.length)?.let {
                    items.add(it)
                }
                sectionStartLine = i
            }
        }

        return items
    }

    private fun parseSectionItem(
        lines: List<String>,
        lineStartOffsets: IntArray,
        startLine: Int,
        endLine: Int,
        docLength: Int
    ): HttpRequestOutlineItem? {
        if (startLine > endLine) return null

        var sectionTitle: String? = null
        var method: String? = null
        var url: String? = null
        var requestLineIndex = -1

        for (i in startLine..endLine) {
            val trimmed = lines[i].trim()
            if (trimmed.startsWith("###")) {
                val titlePart = trimmed.removePrefix("###").trim()
                if (titlePart.isNotEmpty()) {
                    sectionTitle = titlePart
                }
                continue
            }
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//") || trimmed.startsWith("@")) {
                continue
            }
            if (HttpParser.isRequestStartLine(trimmed)) {
                val parts = trimmed.split(Regex("\\s+"), limit = 3)
                method = parts.getOrNull(0)
                url = parts.getOrNull(1)
                requestLineIndex = i
                break
            }
        }

        if (method == null || url == null || requestLineIndex == -1) return null

        val itemStartOffset = lineStartOffsets[startLine].coerceAtMost(docLength)
        val itemEndOffset = if (endLine + 1 < lineStartOffsets.size) {
            (lineStartOffsets[endLine + 1] - 1).coerceAtLeast(itemStartOffset)
        } else {
            docLength
        }

        val primaryText = sectionTitle ?: "$method $url"
        val secondaryText = if (sectionTitle != null) "$method $url" else null

        return HttpRequestOutlineItem(
            title = primaryText,
            subtitle = secondaryText,
            method = method,
            startOffset = itemStartOffset,
            endOffset = itemEndOffset
        )
    }
}

private class HttpFileStructureElement(
    private val psiFile: HttpPsiFile
) : StructureViewTreeElement {

    override fun getValue(): Any = psiFile

    override fun getPresentation(): ItemPresentation {
        return PresentationData(psiFile.name, null, AllIcons.Nodes.PpWeb, null)
    }

    override fun getChildren(): Array<TreeElement> {
        val document = PsiDocumentManager.getInstance(psiFile.project).getDocument(psiFile)
            ?: return TreeElement.EMPTY_ARRAY
        val items = HttpStructureExtractor.extractRequests(psiFile, document.text)
        return items.map { HttpRequestStructureElement(psiFile, it) }.toTypedArray()
    }

    override fun navigate(requestFocus: Boolean) {
        psiFile.navigate(requestFocus)
    }

    override fun canNavigate(): Boolean = psiFile.canNavigate()
    override fun canNavigateToSource(): Boolean = psiFile.canNavigateToSource()
}

private class HttpRequestStructureElement(
    private val psiFile: HttpPsiFile,
    private val item: HttpRequestOutlineItem
) : StructureViewTreeElement {

    override fun getValue(): Any = item

    override fun getPresentation(): ItemPresentation {
        val icon: Icon = when (item.method) {
            "GET" -> AllIcons.Nodes.Method
            "POST" -> AllIcons.Actions.Execute
            "PUT", "PATCH" -> AllIcons.Actions.Edit
            "DELETE" -> AllIcons.Actions.GC
            else -> AllIcons.Nodes.PpWeb
        }
        return PresentationData(item.title, item.subtitle, icon, null)
    }

    override fun getChildren(): Array<TreeElement> = TreeElement.EMPTY_ARRAY

    override fun navigate(requestFocus: Boolean) {
        val vFile = psiFile.virtualFile ?: return
        OpenFileDescriptor(psiFile.project, vFile, item.startOffset).navigate(requestFocus)
    }

    override fun canNavigate(): Boolean = psiFile.virtualFile != null
    override fun canNavigateToSource(): Boolean = psiFile.virtualFile != null

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HttpRequestStructureElement) return false
        return item == other.item
    }

    override fun hashCode(): Int = item.hashCode()
}


