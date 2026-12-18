package io.github.noodles_studio.revisiongraph.ui

import io.github.noodles_studio.revisiongraph.layout.PatchRoute
import java.awt.BasicStroke
import java.awt.geom.Path2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D

/** Keep the same rounded path for every zoom level. Hit testing includes the gaps between dashes. */
internal class PatchLink(val route: PatchRoute) {
    val path = Path2D.Double().apply {
        val points = route.points
        moveTo(points.first().x, points.first().y)
        for (i in 1 until points.lastIndex) {
            val corner = points[i]
            val before = points[i - 1]
            val after = points[i + 1]
            val radius = minOf(6.0, corner.distance(before) / 2, corner.distance(after) / 2)
            fun toward(p: Point2D.Double): Point2D.Double {
                val factor = radius / corner.distance(p)
                return Point2D.Double(corner.x + (p.x - corner.x) * factor, corner.y + (p.y - corner.y) * factor)
            }
            val enter = toward(before)
            val leave = toward(after)
            lineTo(enter.x, enter.y)
            quadTo(corner.x, corner.y, leave.x, leave.y)
        }
        lineTo(points.last().x, points.last().y)
    }
    val bounds = path.bounds2D

    fun intersects(area: Rectangle2D): Boolean =
        if (bounds.isEmpty) area.intersectsLine(route.segments.first()) else area.intersects(bounds)

    fun connects(hash: String) = hash == route.from || hash == route.to
    fun distance(point: Point2D) = route.segments.minOf { it.ptSegDist(point) }
}

/** Graph-space strokes with minimum screen lengths for zoomed-out comparisons. */
internal class PatchLinkStrokes(scale: Double) {
    private val pixel = (1.0 / scale).toFloat()
    private fun dashed(width: Float, dash: Float) = BasicStroke(
        width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1f,
        floatArrayOf(maxOf(dash, 4f * pixel), maxOf(4f, 2.5f * pixel)), 0f,
    )

    val normal = dashed(maxOf(2f, 1.35f * pixel), 6f)
    val active = dashed(maxOf(3.5f, 2.25f * pixel), 7f)
    val halo = BasicStroke(maxOf(8f, 3.5f * pixel), BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND)
    val endpoint = BasicStroke(maxOf(2.5f, 1.5f * pixel))
}
