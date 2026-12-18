package io.github.noodles_studio.revisiongraph.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import io.github.noodles_studio.revisiongraph.RevisionGraphBundle.message
import io.github.noodles_studio.revisiongraph.git.PatchCommit
import io.github.noodles_studio.revisiongraph.git.PatchReport
import java.awt.BorderLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.RowFilter
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.TableRowSorter

internal class PatchReportDialog(
    project: Project,
    private val pair: RevisionPair,
    private val report: PatchReport,
) : DialogWrapper(project) {
    private val tabs = JBTabbedPane()
    private val tables = mutableListOf<JBTable>()
    private val sorters = mutableListOf<TableRowSorter<PatchTableModel>>()
    private val search = SearchTextField(false)

    init {
        title = message("patch.title")
        init()
        setOKButtonText(message("patch.open"))
        setCancelButtonText(message("patch.close"))
        isOKActionEnabled = false
    }

    fun selectedHash(): String? {
        val table = tables.getOrNull(tabs.selectedIndex) ?: return null
        val row = table.selectedRow.takeIf { it >= 0 } ?: return null
        return (table.model as PatchTableModel).commits[table.convertRowIndexToModel(row)].hash
    }

    override fun createCenterPanel(): JComponent {
        addTab(message("patch.matched", report.matched.size), report.matched, message("patch.none.matched"))
        addTab(message("patch.base", report.baseOnly.size), report.baseOnly, message("patch.none.unique"), showSource = false)
        addTab(message("patch.target", report.targetOnly.size), report.targetOnly, message("patch.none.unique"), showSource = false)
        if (report.empty.isNotEmpty()) addTab(message("patch.empty", report.empty.size), report.empty, showPatchId = false)
        tabs.selectedIndex = tables.indexOfFirst { it.rowCount > 0 }.coerceAtLeast(0)
        tabs.addChangeListener { isOKActionEnabled = selectedHash() != null }
        search.textEditor.emptyText.text = message("patch.search")
        search.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = filter()
            override fun removeUpdate(e: DocumentEvent) = filter()
            override fun changedUpdate(e: DocumentEvent) = filter()
        })
        val heading = message("patch.heading", pair.base.displayName, pair.target.displayName)
        return JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            preferredSize = JBUI.size(800, 440)
            add(JPanel(BorderLayout(JBUI.scale(12), 0)).apply {
                add(JBLabel(heading).apply { toolTipText = heading }, BorderLayout.CENTER)
                add(search.apply { preferredSize = JBUI.size(245, 26) }, BorderLayout.EAST)
            }, BorderLayout.NORTH)
            add(tabs, BorderLayout.CENTER)
        }
    }

    private fun filter() {
        val query = search.text.trim()
        val filter = object : RowFilter<PatchTableModel, Int>() {
            override fun include(entry: Entry<out PatchTableModel, out Int>): Boolean {
                val commit = entry.model.commits[entry.identifier]
                return commit.hash.contains(query, true) || commit.patchId?.contains(query, true) == true ||
                    commit.subject.contains(query, true)
            }
        }
        sorters.forEach { it.rowFilter = filter.takeIf { query.isNotEmpty() } }
        isOKActionEnabled = selectedHash() != null
    }

    private fun addTab(
        title: String,
        rows: List<PatchCommit>,
        emptyMessage: String = message("patch.no.results"),
        showSource: Boolean = true,
        showPatchId: Boolean = true,
    ) {
        val data = PatchTableModel(rows)
        val table = JBTable(data).apply {
            setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
            rowSorter = TableRowSorter(data).also(sorters::add)
            emptyText.text = when {
                rows.isNotEmpty() -> message("patch.no.results")
                report.commits.size == report.empty.size -> message("patch.none")
                else -> emptyMessage
            }
            setDefaultRenderer(Any::class.java, DefaultTableCellRenderer().apply {
                putClientProperty("html.disable", true)
            })
            listOf(100, 95, 105, 470).forEachIndexed { index, width ->
                columnModel.getColumn(index).preferredWidth = JBUI.scale(width)
            }
            if (!showSource) removeColumn(columnModel.getColumn(1))
            if (!showPatchId) removeColumn(columnModel.getColumn(0))
            selectionModel.addListSelectionListener { isOKActionEnabled = selectedHash() != null }
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1 && rowAtPoint(e.point) >= 0 && selectedHash() != null) {
                        doOKAction()
                    }
                }
            })
        }
        tables += table
        tabs.addTab(title, JBScrollPane(table))
    }
}

private class PatchTableModel(val commits: List<PatchCommit>) : AbstractTableModel() {
    private val columns = listOf(message("patch.id"), message("patch.side"), message("patch.commit"), message("patch.subject"))
    private val base = message("legend.selection.base")
    private val target = message("legend.selection.target")

    override fun getColumnName(column: Int) = columns[column]
    override fun getColumnCount() = columns.size
    override fun getRowCount() = commits.size
    override fun getValueAt(rowIndex: Int, columnIndex: Int): String {
        val row = commits[rowIndex]
        return when (columnIndex) {
            0 -> row.patchId?.take(10) ?: "—"
            1 -> if (row.base) base else target
            2 -> row.hash.take(10)
            else -> row.subject
        }
    }
}
