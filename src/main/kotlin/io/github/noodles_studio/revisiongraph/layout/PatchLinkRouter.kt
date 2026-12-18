package io.github.noodles_studio.revisiongraph.layout

import java.awt.geom.Line2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import kotlin.math.abs

internal data class PatchRoute(val from: String, val to: String, val points: List<Point2D.Double>) {
    val segments = points.zipWithNext { a, b -> Line2D.Double(a, b) }
}

/** Route once in layout coordinates. Neither the viewport nor the order of Git's patch output affects the lanes. */
internal fun GraphLayout.routePatchLinks(
    pairs: List<Pair<String, String>>,
    cancelled: () -> Boolean = { false },
): List<PatchRoute> {
    val order = compareBy<NodeLayout>({ it.bounds.centerY }, { it.bounds.centerX }, { it.hash })
    val visible = pairs.mapNotNull { (from, to) ->
        val a = byHash[from] ?: return@mapNotNull null
        val b = byHash[to] ?: return@mapNotNull null
        if (a == b) return@mapNotNull null
        if (order.compare(a, b) < 0) a to b else b to a
    }.sortedWith(compareBy(order) { pair: Pair<NodeLayout, NodeLayout> -> pair.first }.thenBy(order) { it.second })
    if (visible.isEmpty()) return emptyList()
    val router = PatchLinkRouter(this, cancelled)
    return visible.mapNotNull { (a, b) -> router.route(a, b) }
}

private typealias Point = Point2D.Double
private typealias Box = Rectangle2D.Double

internal const val PATCH_MARGIN = 12.0
internal const val PATCH_SPACING = 20.0
internal const val PATCH_TURN_COST = 80.0
internal const val PATCH_CROSSING_COST = 55.0

private class PatchLinkRouter(private val graph: GraphLayout, private val cancelled: () -> Boolean) {
    private val reserved = mutableListOf<Line2D.Double>()
    private val ancestry = graph.edges.flatMap { edge -> edge.points.zipWithNext { a, b -> Line2D.Double(a, b) } }
    private val boxes = graph.nodes.map { it.bounds }
    // Separate trees are laid out independently. A gap between ranks in one tree may be occupied in another.
    private val columns by lazy {
        val groups = mutableListOf<MutableList<Box>>()
        var right = Double.NEGATIVE_INFINITY
        for (box in boxes.sortedBy { it.minX }) {
            if (box.minX - right >= 4 * PATCH_MARGIN) groups.add(mutableListOf())
            groups.last().add(box)
            right = maxOf(right, box.maxX)
        }
        groups
    }

    fun route(from: NodeLayout, to: NodeLayout): PatchRoute? {
        checkCancelled()
        val a = from.bounds
        val b = to.bounds
        var best: PatchRoute? = null
        var bestCost = Double.POSITIVE_INFINITY

        fun consider(points: List<Point>) {
            checkCancelled()
            val route = PatchRoute(from.hash, to.hash, points)
            val lines = route.segments
            var cost = (lines.size - 1) * PATCH_TURN_COST + lines.sumOf { it.p1.distance(it.p2) }
            if (cost >= bestCost) return
            for ((i, line) in lines.withIndex()) {
                if (line.p1.distance(line.p2) < PATCH_MARGIN) return
                val area = line.bounds2D
                val strip = Box(area.x - CLEARANCE, area.y - CLEARANCE, area.width + 2 * CLEARANCE, area.height + 2 * CLEARANCE)
                val obstacles = graph.index.query(strip)
                if (obstacles.any { !(i == 0 && it == from || i == lines.lastIndex && it == to) }) return
                for (other in reserved) {
                    if (tooClose(line, other)) cost += OVERLAP_COST
                    else if (line.intersectsLine(other)) cost += PATCH_CROSSING_COST
                }
                cost += ancestry.count { line.intersectsLine(it) } * 12.0
                if (cost >= bestCost) return
            }
            best = route
            bestCost = cost
        }

        // A diagonal pair may have a clear elbow. Keep aligned pairs on a single outside rail.
        val right = a.centerX < b.centerX
        if (abs(a.centerX - b.centerX) > (a.width + b.width) / 2 + PATCH_MARGIN && b.minY - a.maxY >= PATCH_MARGIN) {
            consider(listOf(Point(if (right) a.maxX else a.minX, a.centerY), Point(b.centerX, a.centerY), Point(b.centerX, b.minY)))
            consider(listOf(Point(a.centerX, a.maxY), Point(a.centerX, b.centerY), Point(if (right) b.minX else b.maxX, b.centerY)))
        }
        if (a.centerY != b.centerY) {
            for (x in lanes(a.centerX, b.centerX, a.centerY, b.centerY, vertical = true)) {
                consider(listOf(Point(if (x < a.centerX) a.minX else a.maxX, a.centerY), Point(x, a.centerY),
                    Point(x, b.centerY), Point(if (x < b.centerX) b.minX else b.maxX, b.centerY)))
            }
        }
        if (abs(a.centerX - b.centerX) >= PATCH_MARGIN && (a.centerY == b.centerY || abs(a.centerX - b.centerX) > (a.width + b.width) / 2)) {
            for (y in lanes(a.centerY, b.centerY, a.centerX, b.centerX, vertical = false)) {
                consider(listOf(Point(a.centerX, if (y < a.centerY) a.minY else a.maxY), Point(a.centerX, y),
                    Point(b.centerX, y), Point(b.centerX, if (y < b.centerY) b.minY else b.maxY)))
            }
        }
        val direct = abs(a.centerX - b.centerX) + abs(a.centerY - b.centerY)
        // Keep simple brackets and elbows cheap. Search all side combinations for blocked or costly detours.
        if (bestCost > direct + 2 * PATCH_TURN_COST + DETOUR_ALLOWANCE) {
            val nearby = boxes.filter { it.maxY >= a.minY - DETOUR_ALLOWANCE && it.minY <= b.maxY + DETOUR_ALLOWANCE }
            PatchPathSearch(nearby, reserved, ancestry, cancelled).find(a, b)?.let(::consider)
        }
        if (bestCost >= OVERLAP_COST) detours(a, b, ::consider)
        return best?.also { reserved.addAll(it.segments) }
    }

    /** Project obstacles across the span. Each free interval supplies its closest usable track. */
    private fun lanes(start: Double, end: Double, from: Double, to: Double, vertical: Boolean): List<Double> {
        checkCancelled()
        val low = minOf(from, to)
        val high = maxOf(from, to)
        val blocks = mutableListOf<Pair<Double, Double>>()
        for (box in boxes) {
            if (vertical) {
                if (box.maxY + CLEARANCE > low && box.minY - CLEARANCE < high) blocks += box.minX - PATCH_MARGIN to box.maxX + PATCH_MARGIN
            } else {
                if (box.maxX + CLEARANCE > low && box.minX - CLEARANCE < high) blocks += box.minY - PATCH_MARGIN to box.maxY + PATCH_MARGIN
            }
        }
        val middle = (start + end) / 2
        fun gaps(): List<Double> {
            val tracks = mutableListOf<Double>()
            var last = Double.NEGATIVE_INFINITY
            for ((left, right) in blocks.sortedBy { it.first }) {
                if (left >= last) tracks += middle.coerceIn(last, left)
                last = maxOf(last, right)
            }
            tracks += maxOf(middle, last)
            return tracks.sortedBy { abs(it - middle) }
        }
        val unreserved = gaps()
        for (line in reserved) {
            if (vertical != (line.x1 == line.x2)) continue
            val span = line.bounds2D
            if (vertical && (span.maxY <= low || span.minY >= high)) continue
            if (!vertical && (span.maxX <= low || span.minX >= high)) continue
            val track = if (vertical) line.x1 else line.y1
            blocks += track - PATCH_SPACING to track + PATCH_SPACING
        }
        return if (reserved.isEmpty()) unreserved else (gaps() + unreserved).distinct()
    }

    // When both side exits are boxed in, reach a free vertical track through the gaps between ranks.
    private fun detours(a: Box, b: Box, consider: (List<Point>) -> Unit) {
        val left = columns.first { a in it }
        val right = columns.first { b in it }
        fun exits(box: Box, column: List<Box>): List<Double> {
            val row = column.filter { it.centerY == box.centerY }
            return listOf(row.minOf { it.minY } - PATCH_MARGIN, row.maxOf { it.maxY } + PATCH_MARGIN)
        }
        val first = exits(a, left)
        val second = exits(b, right)
        fun exit(box: Box, x: Double, y: Double): List<Point> {
            if (y == box.centerY) return listOf(Point(if (x < box.centerX) box.minX else box.maxX, y), Point(x, y))
            val edge = if (y < box.centerY) box.minY else box.maxY
            return listOf(Point(box.centerX, edge), Point(box.centerX, y), Point(x, y))
        }
        for (y1 in first + a.centerY) for (y2 in second + b.centerY) {
            if (abs(y1 - y2) < PATCH_MARGIN || (y1 == a.centerY && y2 == b.centerY)) continue
            for (x in lanes(a.centerX, b.centerX, y1, y2, vertical = true)) {
                consider(exit(a, x, y1) + exit(b, x, y2).asReversed())
            }
        }
        if (left === right) return

        // If an intervening tree blocks both gaps, pass above or below the entire forest.
        val east = a.centerX < b.centerX
        val x1 = if (east) left.maxOf { it.maxX } + PATCH_MARGIN else left.minOf { it.minX } - PATCH_MARGIN
        val x2 = if (east) right.minOf { it.minX } - PATCH_MARGIN else right.maxOf { it.maxX } + PATCH_MARGIN
        val outer = listOf(boxes.minOf { it.minY } - 2 * PATCH_MARGIN, boxes.maxOf { it.maxY } + 2 * PATCH_MARGIN)
        for ((i, y) in outer.withIndex()) {
            val start = Point(a.centerX, if (i == 0) a.minY else a.maxY)
            val end = Point(b.centerX, if (i == 0) b.minY else b.maxY)
            consider(listOf(
                start, Point(start.x, first[i]), Point(x1, first[i]), Point(x1, y),
                Point(x2, y), Point(x2, second[i]), Point(end.x, second[i]), end,
            ))
        }
    }

    private fun tooClose(a: Line2D.Double, b: Line2D.Double): Boolean {
        val vertical = a.x1 == a.x2
        if (vertical != (b.x1 == b.x2)) return false
        val left = a.bounds2D
        val right = b.bounds2D
        return if (vertical) {
            abs(a.x1 - b.x1) < PATCH_SPACING && left.minY < right.maxY && right.minY < left.maxY
        } else {
            abs(a.y1 - b.y1) < PATCH_SPACING && left.minX < right.maxX && right.minX < left.maxX
        }
    }

    private fun checkCancelled() {
        if (cancelled()) throw InterruptedException("Patch routing cancelled")
    }

    private companion object {
        const val DETOUR_ALLOWANCE = 160.0
        const val CLEARANCE = 8.0
        const val OVERLAP_COST = 100_000.0
    }
}
