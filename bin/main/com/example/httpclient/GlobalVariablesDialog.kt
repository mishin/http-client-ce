package com.example.httpclient

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.table.JBTable
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel

class GlobalVariablesDialog(
    private val project: Project
) : DialogWrapper(project, true) {

    private val tableModel = VariablesTableModel(HttpGlobalVariablesService.getAll(project))
    private val table = JBTable(tableModel).apply {
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        fillsViewportHeight = true
        rowHeight = 24
        putClientProperty("terminateEditOnFocusLost", true)
    }

    init {
        title = "Global Variables (client.global)"
        init()
    }

    override fun createCenterPanel(): JComponent {
        val decorator = ToolbarDecorator.createDecorator(table)
            .setAddAction {
                if (table.isEditing) {
                    table.cellEditor?.stopCellEditing()
                }
                val newRow = tableModel.addRow("new_var", "")
                table.setRowSelectionInterval(newRow, newRow)
                table.editCellAt(newRow, 0)
            }
            .setRemoveAction {
                if (table.isEditing) {
                    table.cellEditor?.stopCellEditing()
                }
                val selected = table.selectedRow
                if (selected >= 0) {
                    tableModel.removeRow(selected)
                }
            }
            .disableUpDownActions()
            .addExtraAction(object : AnAction("Clear All", "Remove all variables from memory", AllIcons.Actions.GC), DumbAware {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

                override fun update(e: AnActionEvent) {
                    e.presentation.isEnabled = tableModel.rowCount > 0
                }

                override fun actionPerformed(e: AnActionEvent) {
                    if (table.isEditing) {
                        table.cellEditor?.stopCellEditing()
                    }
                    tableModel.clearAll()
                }
            })

        val headerHint = JLabel(
            "In-memory variables shared across requests via client.global.set() / {{varName}}:"
        )

        return JPanel(BorderLayout(0, 8)).apply {
            preferredSize = Dimension(580, 340)
            add(headerHint, BorderLayout.NORTH)
            add(decorator.createPanel(), BorderLayout.CENTER)
        }
    }

    override fun doOKAction() {
        if (table.isEditing) {
            table.cellEditor?.stopCellEditing()
        }
        HttpGlobalVariablesService.replaceAll(project, tableModel.toMap())
        super.doOKAction()
    }

    private class VariablesTableModel(
        initialVars: Map<String, String>
    ) : AbstractTableModel() {

        private val rows: MutableList<Pair<String, String>> = initialVars
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .map { it.key to it.value }
            .toMutableList()

        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = 2

        override fun getColumnName(column: Int): String = when (column) {
            0 -> "Variable Name"
            1 -> "Value"
            else -> ""
        }

        override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = true

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val row = rows[rowIndex]
            return if (columnIndex == 0) row.first else row.second
        }

        override fun setValueAt(aValue: Any?, rowIndex: Int, columnIndex: Int) {
            val text = aValue?.toString().orEmpty()
            val current = rows[rowIndex]
            rows[rowIndex] = if (columnIndex == 0) {
                text to current.second
            } else {
                current.first to text
            }
            fireTableCellUpdated(rowIndex, columnIndex)
        }

        fun addRow(name: String, value: String): Int {
            rows.add(name to value)
            val idx = rows.lastIndex
            fireTableRowsInserted(idx, idx)
            return idx
        }

        fun removeRow(index: Int) {
            rows.removeAt(index)
            fireTableRowsDeleted(index, index)
        }

        fun clearAll() {
            val lastIdx = rows.lastIndex
            if (lastIdx >= 0) {
                rows.clear()
                fireTableRowsDeleted(0, lastIdx)
            }
        }

        fun toMap(): Map<String, String> {
            val result = linkedMapOf<String, String>()
            for ((k, v) in rows) {
                val trimmedKey = k.trim()
                if (trimmedKey.isNotEmpty()) {
                    result[trimmedKey] = v
                }
            }
            return result
        }
    }
}
