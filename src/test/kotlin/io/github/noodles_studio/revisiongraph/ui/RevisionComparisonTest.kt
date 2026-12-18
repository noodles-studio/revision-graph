package io.github.noodles_studio.revisiongraph.ui

import io.github.noodles_studio.revisiongraph.layout.EdgeLayout
import io.github.noodles_studio.revisiongraph.layout.GraphLayout
import io.github.noodles_studio.revisiongraph.layout.NodeLayout
import io.github.noodles_studio.revisiongraph.layout.PatchRoute
import io.github.noodles_studio.revisiongraph.layout.SpatialIndex
import io.github.noodles_studio.revisiongraph.layout.routePatchLinks
import io.github.noodles_studio.revisiongraph.model.CommitNode
import io.github.noodles_studio.revisiongraph.model.GraphSnapshot
import io.github.noodles_studio.revisiongraph.model.HeadState
import io.github.noodles_studio.revisiongraph.model.RefKind
import io.github.noodles_studio.revisiongraph.model.RevisionRef
import java.awt.Dimension
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RevisionComparisonTest {
    private val nodes = listOf(
        node("left", 600, 400), node("right", 900, 400), node("ancestor", 700, 670), node("far", 2000, 1500),
    )
    private val from = Point2D.Double(640.0, 440.0)
    private val bend = Point2D.Double(490.0, 550.0)
    private val to = Point2D.Double(700.0, 670.0)
    private val graph = GraphLayout(
        nodes, listOf(EdgeLayout("left", "ancestor", listOf(from, bend, to))),
        Rectangle2D.Double(100.0, 100.0, 2000.0, 1500.0), SpatialIndex(64.0, nodes),
    )
    private val snapshot = GraphSnapshot(
        nodes.map { CommitNode(it.hash, if (it.hash in listOf("left", "right")) listOf("ancestor") else emptyList(), 0, "") },
        nodes.associate { it.hash to listOf(RevisionRef("refs/heads/${it.hash}", it.hash, RefKind.LOCAL_BRANCH)) },
        HeadState("left", "left", false),
    )

    @Test fun `search is a preview and first click opens log while subsequent searches preserve the base`() = SwingUtilities.invokeAndWait {
        val canvas = canvas()
        val logs = mutableListOf<String>()
        val changes = mutableListOf<RevisionPair?>()
        canvas.onRevisionSelected = { logs += it.hash }
        canvas.onComparisonChanged = { changes += it }
        canvas.previewMatch(findRevisionRefs(snapshot, "left").single())
        assertTrue(logs.isEmpty())
        canvas.click("left")
        assertEquals(listOf("left"), logs)
        canvas.previewMatch(findRevisionRefs(snapshot, "right").single())
        canvas.click("right", additive = true)
        val pair = changes.single()!!
        assertEquals("left", pair.base.hash)
        assertEquals("right", pair.target.hash)
        assertEquals("ancestor", pair.visibleAncestor)
        assertEquals(listOf("left", "right"), logs)
        canvas.clearSelection()
        assertNull(changes.last())
        assertNull(canvas.selectedPathBounds())
    }

    @Test fun `previewing the current base again does not cause the next click to deselect it`() = SwingUtilities.invokeAndWait {
        val canvas = canvas()
        val logs = mutableListOf<String>()
        canvas.onRevisionSelected = { logs += it.hash }
        canvas.click("left")
        canvas.previewMatch(findRevisionRefs(snapshot, "left").single())
        canvas.click("left")
        assertEquals(listOf("left", "left"), logs)
        canvas.click("right", additive = true)
        assertEquals("left", canvas.selectedPair()?.base?.hash)
        canvas.previewMatch(findRevisionRefs(snapshot, "far").single())
        canvas.previewMatch(null)
        assertEquals("right", canvas.selectedPair()?.target?.hash)
    }

    @Test fun `fit includes routed bends and both paths but excludes unrelated nodes`() = SwingUtilities.invokeAndWait {
        val canvas = canvas()
        val controller = RevisionGraphViewportController(canvas)
        controller.scrollPane.size = Dimension(380, 260)
        controller.scrollPane.doLayout()
        canvas.size = canvas.preferredSize
        canvas.click("left")
        canvas.click("right", additive = true)
        assertEquals(Rectangle2D.Double(490.0, 400.0, 490.0, 310.0), canvas.selectedPathBounds())
        controller.fitSelection()
        val viewport = controller.scrollPane.viewport
        assertTrue(canvas.dimUnrelated)
        assertTrue(canvas.graphScale > fitScale(graph.bounds, viewport.extentSize, FitMode.ALL))
        for (point in listOf(bend, Point2D.Double(980.0, 400.0), Point2D.Double(780.0, 710.0))) {
            assertTrue(viewport.viewRect.contains(canvas.worldToContent(point)))
        }
        controller.fitToView()
        assertFalse(canvas.dimUnrelated)
        controller.fitSelection()
        canvas.clearSelection()
        assertFalse(canvas.dimUnrelated)
    }

    @Test fun `locator obeys filters even when the current branch shares a name and commit with a tag`() {
        val refs = snapshot.refsByCommit
        val model = snapshot.copy(refsByCommit = refs + mapOf(
            "left" to refs.getValue("left") + RevisionRef("refs/tags/left", "left", RefKind.TAG),
            "right" to refs.getValue("right") + RevisionRef("refs/remotes/origin/other", "right", RefKind.REMOTE_BRANCH),
        ))
        assertTrue(findRevisionRefs(model, "origin/other", setOf(RefKind.LOCAL_BRANCH)).isEmpty())
        assertTrue(findRevisionRefs(model, "right", emptySet()).isEmpty())
        assertEquals("refs/heads/left", findRevisionRefs(model, "left", emptySet()).single().fullName)
        assertFalse(findRevisionRefs(model, "refs/tags/left").single().current)
        assertEquals("right", findRevisionRefs(model, "origin/other", setOf(RefKind.REMOTE_BRANCH)).single().hash)
    }

    @Test fun `zoom and equivalent reloads keep patch links but changed layouts discard stale coordinates`() = SwingUtilities.invokeAndWait {
        val canvas = canvas()
        canvas.click("left")
        canvas.click("right", additive = true)
        val original = canvas.selectedPair()!!
        canvas.showPatchMatches(listOf(PatchLink(graph.routePatchLinks(listOf("left" to "right")).single())))
        for (scale in listOf(0.51, 0.48)) {
            canvas.setGraphScale(scale)
            canvas.size = canvas.preferredSize
            assertEquals(388.0, canvas.selectedPathBounds()!!.minY)
        }
        canvas.showGraph(snapshot.copy(), graph.copy(index = SpatialIndex(64.0, nodes)))
        assertEquals(original, canvas.selectedPair())
        assertTrue(canvas.hasPatchLinks)
        assertEquals(388.0, canvas.selectedPathBounds()!!.minY)
        val moved = nodes.map { if (it.hash == "right") node("right", 960, 460) else it }
        canvas.showGraph(snapshot, graph.copy(nodes = moved, index = SpatialIndex(64.0, moved)))
        assertEquals(original, canvas.selectedPair())
        assertFalse(canvas.hasPatchLinks)
        assertEquals(400.0, canvas.selectedPathBounds()!!.minY)
    }

    @Test fun `hover traces either end of a rounded patch link without changing the comparison`() = SwingUtilities.invokeAndWait {
        val canvas = canvas()
        canvas.click("left")
        canvas.click("right", additive = true)
        javax.swing.ToolTipManager.sharedInstance().unregisterComponent(canvas)
        val selection = canvas.selectedPair()
        val link = PatchLink(graph.routePatchLinks(listOf("left" to "right")).single())
        canvas.showPatchMatches(listOf(link))
        assertEquals(388.0, canvas.selectedPathBounds()!!.minY)
        fun move(x: Double, y: Double) {
            val point = canvas.worldToContent(Point2D.Double(x, y))!!
            canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_MOVED, 0, 0, point.x.roundToInt(), point.y.roundToInt(), 0, false))
        }
        for (scale in listOf(0.5, 1.0, 3.0)) {
            canvas.setGraphScale(scale)
            canvas.size = canvas.preferredSize
            move(800.0, 388.0)
            assertEquals(link, canvas.hoveredLink)
            move(800.0, 460.0)
            assertNull(canvas.hoveredLink)
            move(640.0, 415.0)
            assertEquals(link, canvas.hoveredLink)
            move(940.0, 415.0)
            assertEquals(link, canvas.hoveredLink)
            assertEquals(selection, canvas.selectedPair())
            canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_EXITED, 0, 0, -1, -1, 0, false))
            assertNull(canvas.hoveredLink)
        }
        canvas.clearSelection()
        assertNull(canvas.hoveredLink)
        move(800.0, 388.0)
        assertNull(canvas.hoveredLink)
    }

    @Test fun `new outer lanes expand scrolling without moving the tree at high zoom`() = SwingUtilities.invokeAndWait {
        val canvas = canvas()
        val controller = RevisionGraphViewportController(canvas)
        controller.scrollPane.size = Dimension(380, 260)
        controller.scrollPane.doLayout()
        controller.setZoomPercent(300.0)
        controller.focusRevisionNow("left")
        val viewport = controller.scrollPane.viewport
        fun screenX() = canvas.worldToContent(from)!!.x - viewport.viewPosition.x
        val initial = screenX()
        val route = PatchRoute("left", "ancestor", listOf(
            Point2D.Double(600.0, 420.0), Point2D.Double(50.0, 420.0),
            Point2D.Double(50.0, 690.0), Point2D.Double(700.0, 690.0),
        ))
        canvas.showPatchMatches(listOf(PatchLink(route)))
        assertEquals(50.0, canvas.graphBounds!!.minX)
        assertEquals(initial, screenX(), 1.0)
        canvas.showPatchMatches(emptyList())
        assertEquals(graph.bounds, canvas.graphBounds)
        assertEquals(initial, screenX(), 1.0)
    }

    @Test fun `overview keeps gaps and strokes legible and preserves the normal zoom style`() {
        for (scale in listOf(MIN_GRAPH_SCALE, 0.17, 0.25, 0.5, 1.0, MAX_GRAPH_SCALE)) {
            val strokes = PatchLinkStrokes(scale)
            assertTrue(strokes.normal.lineWidth * scale >= 1.3)
            assertTrue(strokes.active.lineWidth > strokes.normal.lineWidth)
            assertTrue(strokes.halo.lineWidth > strokes.active.lineWidth)
            assertTrue(strokes.normal.dashArray.all { it * scale >= 2.49 })
        }
        val normal = PatchLinkStrokes(1.0).normal
        assertEquals(2f, normal.lineWidth)
        assertEquals(listOf(6f, 4f), normal.dashArray.toList())
    }

    private fun canvas() = RevisionGraphCanvas().apply {
        showGraph(snapshot, graph)
        size = preferredSize
    }

    private fun RevisionGraphCanvas.click(hash: String, additive: Boolean = false) {
        val bounds = nodeBounds(hash)!!
        val point = worldToContent(Point2D.Double(bounds.centerX, bounds.centerY))!!
        for (type in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
            dispatchEvent(MouseEvent(this, type, 0, if (additive) InputEvent.META_DOWN_MASK else 0,
                point.x.roundToInt(), point.y.roundToInt(), 1, false, MouseEvent.BUTTON1))
        }
    }

    private fun node(hash: String, x: Int, y: Int) = NodeLayout(hash, Rectangle2D.Double(x.toDouble(), y.toDouble(), 80.0, 40.0), 0, 0)
}
