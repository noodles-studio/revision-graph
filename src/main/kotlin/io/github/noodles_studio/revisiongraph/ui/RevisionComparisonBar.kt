package io.github.noodles_studio.revisiongraph.ui

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.JBColor
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import io.github.noodles_studio.revisiongraph.RevisionGraphBundle.message
import io.github.noodles_studio.revisiongraph.git.Divergence
import io.github.noodles_studio.revisiongraph.git.PatchReport
import io.github.noodles_studio.revisiongraph.git.RevisionAnalysis
import io.github.noodles_studio.revisiongraph.layout.routePatchLinks
import io.github.noodles_studio.revisiongraph.model.CompareRevision
import java.awt.BorderLayout
import java.awt.GridLayout
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JPanel

/** Patch IDs belong to an ordered pair of commits. Link coordinates belong to a particular layout. */
internal class RevisionComparisonBar(
    private val project: Project,
    private val analysis: RevisionAnalysis,
    private val viewport: RevisionGraphViewportController,
    private val actions: RevisionGraphContextActions,
) : JPanel(BorderLayout(0, JBUI.scale(5))) {
    private val generation = AtomicLong()
    private val patchGeneration = AtomicLong()
    private val baseName = JBLabel().apply { foreground = RevisionGraphColors.baseSelection }
    private val targetName = JBLabel().apply { foreground = RevisionGraphColors.targetSelection }
    private val baseCount = JBLabel()
    private val targetCount = JBLabel()
    private val gitBase = ActionLink()
    private val graphAncestor = ActionLink()
    private val patches = ActionLink()
    private var current: RevisionPair? = null
    private var root: Path? = null
    private var bases = emptyList<String>()
    private var report: PatchReport? = null

    init {
        isVisible = false
        border = JBUI.Borders.compound(JBUI.Borders.customLine(JBColor.border(), 1, 0, 0, 0), JBUI.Borders.empty(7, 12))
        val details = JPanel(GridLayout(2, 2, JBUI.scale(18), JBUI.scale(3))).apply {
            add(endpoint(baseName, baseCount))
            add(endpoint(targetName, targetCount))
            add(gitBase)
            add(graphAncestor)
        }
        add(details, BorderLayout.CENTER)
        add(JPanel(GridLayout(1, 4, JBUI.scale(5), 0)).apply {
            add(ActionLink(message("toolbar.fit.selection")) { viewport.fitSelection() })
            add(ActionLink(message("comparison.diff")) { current?.let { actions.compareRevisions(it.base, it.target) } })
            add(ActionLink(message("comparison.range")) { current?.let { actions.showLogRange(it.base, it.target) } })
            add(patches)
        }, BorderLayout.SOUTH)
        graphAncestor.addActionListener { current?.visibleAncestor?.let(viewport::focusRevision) }
        gitBase.addActionListener {
            when (bases.size) {
                0 -> {
                    val repository = root ?: return@addActionListener
                    current?.let { queryDivergence(repository, it) }
                }
                1 -> openCommit(bases.single())
                else -> JBPopupFactory.getInstance().createPopupChooserBuilder(bases)
                    .setItemChosenCallback(::openCommit).createPopup().showUnderneathOf(gitBase)
            }
        }
        patches.addActionListener { analyzePatches() }
    }

    private fun endpoint(name: JBLabel, count: JBLabel) = JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
        add(name, BorderLayout.CENTER)
        add(count, BorderLayout.EAST)
    }

    fun updateSelection(repository: Path?, pair: RevisionPair?) {
        generation.incrementAndGet()
        val sameCommits = repository != null && repository == root && pair != null &&
            pair.base.hash == current?.base?.hash && pair.target.hash == current?.target?.hash
        current = pair
        root = repository
        if (!sameCommits) {
            patchGeneration.incrementAndGet()
            report = null
            viewport.canvas.showPatchMatches(emptyList())
            patches.text = message("patch.analyze")
            patches.isEnabled = true
        }
        bases = emptyList()
        isVisible = repository != null && pair != null
        revalidate()
        if (repository == null || pair == null) return

        baseName.text = message("comparison.base", pair.base.displayName)
        baseName.toolTipText = "${baseName.text} · ${pair.base.hash}"
        targetName.text = message("comparison.target", pair.target.displayName)
        targetName.toolTipText = "${targetName.text} · ${pair.target.hash}"
        queryDivergence(repository, pair)
        report?.let(::restoreLinks)
    }

    private fun queryDivergence(repository: Path, pair: RevisionPair) {
        baseCount.text = ""
        targetCount.text = ""
        graphAncestor.text = pair.visibleAncestor?.let { message("comparison.visible", it.take(8)) } ?: message("comparison.no.visible")
        graphAncestor.toolTipText = pair.visibleAncestor?.let { message("comparison.visible.tip") }
        graphAncestor.isEnabled = pair.visibleAncestor != null
        gitBase.text = message("comparison.loading")
        gitBase.toolTipText = null
        gitBase.isEnabled = false
        runQuery(message("comparison.loading"), message("comparison.failed"), query = { cancelled ->
            analysis.divergence(repository, pair.base.hash, pair.target.hash, cancelled)
        }) { result, error ->
            if (result == null) {
                gitBase.text = message("status.retry")
                gitBase.toolTipText = error
                gitBase.isEnabled = true
            } else {
                displayDivergence(result)
            }
        }
    }

    private fun displayDivergence(result: Divergence) {
        baseCount.text = message("comparison.only", result.baseOnly)
        targetCount.text = message("comparison.only", result.targetOnly)
        bases = result.mergeBases
        gitBase.text = when (bases.size) {
            0 -> message("comparison.unrelated")
            1 -> message("comparison.ancestor", bases.single().take(8))
            else -> message("comparison.multiple", bases.size)
        }
        gitBase.toolTipText = when (bases.size) {
            0 -> null
            1 -> message("comparison.ancestor.tip")
            else -> message("comparison.multiple.tip")
        }
        gitBase.isEnabled = bases.isNotEmpty()
    }

    private fun openCommit(hash: String) {
        viewport.focusRevision(hash)
        actions.showLog(CompareRevision(hash, hash))
    }

    private fun analyzePatches() {
        val pair = current ?: return
        val repository = root ?: return
        report?.let { return showReport(pair, it) }
        val layout = viewport.canvas.graphLayout ?: return
        patches.isEnabled = false
        patches.text = message("patch.running")
        runQuery(message("patch.running"), message("patch.failed"), patchGeneration, { cancelled ->
            val data = analysis.patches(repository, pair.base.hash, pair.target.hash, cancelled)
            data to layout.routePatchLinks(data.uniquePairs, cancelled).map(::PatchLink)
        }) { result, error ->
            patches.isEnabled = true
            patches.text = message(if (result == null) "patch.analyze" else "patch.results")
            if (result != null) {
                val (data, links) = result
                report = data
                if (layout === viewport.canvas.graphLayout) viewport.canvas.showPatchMatches(links) else restoreLinks(data)
                if (isShowing) current?.let { showReport(it, data) }
            } else if (error != null && isShowing) {
                Messages.showWarningDialog(project, error, message("patch.title"))
            }
        }
    }

    private fun restoreLinks(data: PatchReport) {
        val canvas = viewport.canvas
        val layout = canvas.graphLayout ?: return
        if (canvas.hasPatchLinks || data.uniquePairs.isEmpty()) return
        runQuery(message("patch.routing"), message("patch.routing.failed"), query = { cancelled ->
            layout.routePatchLinks(data.uniquePairs, cancelled).map(::PatchLink)
        }) { links, error ->
            if (links != null) canvas.showPatchMatches(links)
            else if (error != null && isShowing) Messages.showWarningDialog(project, error, message("patch.title"))
        }
    }

    private fun showReport(pair: RevisionPair, data: PatchReport) {
        val dialog = PatchReportDialog(project, pair, data)
        if (dialog.showAndGet() && pair == current && report === data) dialog.selectedHash()?.let(::openCommit)
    }

    fun invalidateQueries() {
        generation.incrementAndGet()
        patchGeneration.incrementAndGet()
    }

    private fun <T : Any> runQuery(
        title: String,
        failureMessage: String,
        epoch: AtomicLong = generation,
        query: (() -> Boolean) -> T,
        publish: (T?, String?) -> Unit,
    ) {
        val request = epoch.get()
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, title, true) {
            private var value: T? = null
            private var error: String? = null

            override fun run(indicator: ProgressIndicator) {
                try {
                    value = query { indicator.isCanceled || epoch.get() != request || project.isDisposed }
                } catch (_: InterruptedException) {
                    return
                } catch (e: ProcessCanceledException) {
                    throw e
                } catch (e: Exception) {
                    logger<RevisionComparisonBar>().warn(title, e)
                    error = failureMessage
                }
            }

            override fun onCancel() {
                value = null
                error = null
            }

            override fun onFinished() {
                if (!project.isDisposed && epoch.get() == request) publish(value, error)
            }
        })
    }
}
