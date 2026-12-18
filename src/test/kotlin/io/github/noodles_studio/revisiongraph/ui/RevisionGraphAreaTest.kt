package io.github.noodles_studio.revisiongraph.ui

import com.intellij.ui.components.JBViewport
import com.intellij.util.ui.JBUI
import java.awt.Container
import java.awt.Point
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import javax.swing.JComponent
import javax.swing.JLayer
import javax.swing.JLayeredPane
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RevisionGraphAreaTest {
    @Test fun `watermark remains visible above the canvas and passes pointer input through`() = SwingUtilities.invokeAndWait {
        val controller = RevisionGraphViewportController(RevisionGraphCanvas())
        val area = RevisionGraphArea(controller.scrollPane)
        val view = JLayer<JComponent>(area).apply { setSize(640, 360) }
        val mark = area.getComponentsInLayer(JLayeredPane.PALETTE_LAYER).single()
        assertFalse(area.isOptimizedDrawingEnabled, "The viewport must account for the overlapping watermark during scrolling")
        val (snapshot, layout) = graphFixture(Rectangle2D.Double(0.0, 0.0, 1200.0, 900.0))
        controller.showGraph(snapshot, layout)
        layoutTree(view)

        fun checkOverlay() {
            layoutTree(view)
            val r = mark.bounds
            assertEquals(view.width - JBUI.scale(12), r.x + r.width)
            assertEquals(view.height - JBUI.scale(10), r.y + r.height)
            assertEquals(mark.preferredSize, r.size)
            assertFalse(mark.contains(r.width / 2, r.height / 2))
            val visible = render(view)
            mark.isVisible = false
            val hidden = render(view)
            mark.isVisible = true
            assertTrue((r.y until r.y + r.height).any { y ->
                (r.x until r.x + r.width).any { x -> visible.getRGB(x, y) != hidden.getRGB(x, y) }
            }, "The canvas covered the watermark at ${controller.zoomPercent()}%")
        }

        for (percent in listOf(25, 100, 200, 300, 100)) {
            controller.setZoomPercent(percent.toDouble())
            assertEquals(percent, controller.zoomPercent())
            checkOverlay()
        }
        val viewport = controller.scrollPane.viewport as JBViewport
        val before = viewport.viewPosition
        controller.beginPan(Point(120, 90))
        controller.continuePan(Point(60, 30))
        controller.endPan()
        assertNotEquals(before, viewport.viewPosition)
        checkOverlay()
        viewport.magnificationStarted(Point(150, 80))
        viewport.magnify(.5)
        assertEquals(150, controller.zoomPercent())
        checkOverlay()
        viewport.magnificationFinished(.5)
        view.setSize(780, 420)
        checkOverlay()
    }

    private fun layoutTree(container: Container) {
        container.doLayout()
        container.components.filterIsInstance<Container>().forEach(::layoutTree)
    }

    private fun render(view: JComponent): BufferedImage {
        val image = BufferedImage(view.width, view.height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            view.paint(graphics)
        } finally {
            graphics.dispose()
        }
        return image
    }
}
