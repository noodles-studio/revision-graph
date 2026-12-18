package io.github.noodles_studio.revisiongraph.layout

import java.awt.geom.Line2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.util.PriorityQueue
import kotlin.math.abs

/** Search obstacle boundaries only, in graph coordinates. Both endpoints can use any of their four sides. */
internal class PatchPathSearch(
    private val boxes: List<Rectangle2D.Double>,
    private val reserved: List<Line2D.Double>,
    private val ancestry: List<Line2D.Double>,
    private val cancelled: () -> Boolean,
) {
    private data class Port(val tip: Point2D.Double, val outside: Point2D.Double, val axis: Int)
    private data class Step(val state: Int, val cost: Double, val estimate: Double)

    private fun ports(b: Rectangle2D.Double) = listOf(
        Port(Point2D.Double(b.minX, b.centerY), Point2D.Double(b.minX - PATCH_MARGIN, b.centerY), HORIZONTAL),
        Port(Point2D.Double(b.maxX, b.centerY), Point2D.Double(b.maxX + PATCH_MARGIN, b.centerY), HORIZONTAL),
        Port(Point2D.Double(b.centerX, b.minY), Point2D.Double(b.centerX, b.minY - PATCH_MARGIN), VERTICAL),
        Port(Point2D.Double(b.centerX, b.maxY), Point2D.Double(b.centerX, b.maxY + PATCH_MARGIN), VERTICAL),
    )

    fun find(a: Rectangle2D.Double, b: Rectangle2D.Double): List<Point2D.Double>? {
        val turnCost = PATCH_TURN_COST + ((b.centerY - a.centerY) / 30).coerceIn(0.0, 100.0)
        val starts = ports(a)
        val ends = ports(b)
        val xs = sortedSetOf(a.centerX, b.centerX)
        val ys = sortedSetOf(a.centerY, b.centerY)
        for (box in boxes) {
            xs.add(box.minX - PATCH_MARGIN)
            xs.add(box.maxX + PATCH_MARGIN)
            ys.add(box.minY - PATCH_MARGIN)
            ys.add(box.maxY + PATCH_MARGIN)
        }
        for (line in reserved) {
            if (line.x1 == line.x2) {
                xs.add(line.x1 - PATCH_SPACING)
                xs.add(line.x1 + PATCH_SPACING)
            } else {
                ys.add(line.y1 - PATCH_SPACING)
                ys.add(line.y1 + PATCH_SPACING)
            }
        }
        // The linear-space rank-gap router remains available for very large graphs.
        if (xs.size.toLong() * ys.size > MAX_CELLS) return null
        val x = xs.toDoubleArray()
        val y = ys.toDoubleArray()
        val width = x.size
        val size = width * y.size
        fun cell(p: Point2D.Double) = y.binarySearch(p.y) * width + x.binarySearch(p.x)
        fun point(i: Int) = Point2D.Double(x[i % width], y[i / width])
        val goals = ends.associateBy { cell(it.outside) }
        val costs = DoubleArray(size * 2) { Double.POSITIVE_INFINITY }
        val previous = IntArray(size * 2) { -1 }
        // Two states per cell preserve the cost of turning, independent of which side we approached from.
        val queue = PriorityQueue(compareBy<Step>({ it.estimate }, { it.state }))
        fun offer(index: Int, axis: Int, cost: Double, parent: Int) {
            val state = 2 * index + axis
            if (cost >= costs[state]) return
            costs[state] = cost
            previous[state] = parent
            val dx = (abs(x[index % width] - b.centerX) - b.width / 2 - PATCH_MARGIN).coerceAtLeast(0.0)
            val dy = (abs(y[index / width] - b.centerY) - b.height / 2 - PATCH_MARGIN).coerceAtLeast(0.0)
            queue.add(Step(state, cost, cost + dx + dy))
        }
        for (port in starts) offer(cell(port.outside), port.axis, portCost(port), -1)

        // Perpendicular arrivals cost a bend too. Stopping at the first reachable port can select a worse side.
        val rows = bands(y, x, vertical = true)
        val columns = bands(x, y, vertical = false)
        var best = Double.POSITIVE_INFINITY
        var last = -1
        while (queue.isNotEmpty()) {
            if (cancelled()) throw InterruptedException("Patch routing cancelled")
            val step = queue.remove()
            if (step.estimate >= best) break
            if (step.cost > costs[step.state]) continue
            val index = step.state / 2
            val axis = step.state % 2
            val column = index % width
            val row = index / width
            goals[index]?.let { port ->
                val total = step.cost + portCost(port) + if (axis == port.axis) 0.0 else turnCost
                if (total < best) {
                    best = total
                    last = step.state
                }
            }
            fun visit(next: Int, direction: Int, band: Band, track: Int) {
                val bend = if (axis == direction) 0.0 else turnCost
                val cost = step.cost + bend + band.cost(track)
                if (cost < best) offer(next, direction, cost, step.state)
            }
            if (column > 0) visit(index - 1, HORIZONTAL, columns[column - 1], row)
            if (column < width - 1) visit(index + 1, HORIZONTAL, columns[column], row)
            if (row > 0) visit(index - width, VERTICAL, rows[row - 1], column)
            if (row < y.lastIndex) visit(index + width, VERTICAL, rows[row], column)
        }
        if (last < 0) return null
        val points = mutableListOf(goals.getValue(last / 2).tip)
        var direction = goals.getValue(last / 2).axis
        while (true) {
            if (direction != last % 2) points.add(point(last / 2))
            direction = last % 2
            if (previous[last] < 0) break
            last = previous[last]
        }
        points.add(starts.first { cell(it.outside) == last / 2 }.tip)
        return points.asReversed()
    }

    private fun portCost(port: Port): Double {
        val line = Line2D.Double(port.tip, port.outside)
        return ancestry.count { it.intersectsLine(line) } * 25.0 + reserved.count { it.intersectsLine(line) } * PATCH_CROSSING_COST
    }

    // Each interval between consecutive coordinates has a constant set of blocking rectangles.
    private fun bands(ticks: DoubleArray, tracks: DoubleArray, vertical: Boolean): List<Band> = List(ticks.lastIndex) { i ->
        if (cancelled()) throw InterruptedException("Patch routing cancelled")
        val low = ticks[i]
        val high = ticks[i + 1]
        val obstacles = boxes.filter {
            if (vertical) it.minY - PATCH_MARGIN < high && it.maxY + PATCH_MARGIN > low
            else it.minX - PATCH_MARGIN < high && it.maxX + PATCH_MARGIN > low
        }
        fun crossesBand(line: Line2D.Double): Boolean {
            val a = if (vertical) line.y1 else line.x1
            val b = if (vertical) line.y2 else line.x2
            return maxOf(a, b) >= low && minOf(a, b) < high
        }
        Band(low, high, vertical, obstacles, reserved.filter(::crossesBand), ancestry.filter(::crossesBand), tracks)
    }

    private class Band(
        val low: Double,
        val high: Double,
        val vertical: Boolean,
        val obstacles: List<Rectangle2D.Double>,
        val lines: List<Line2D.Double>,
        val parents: List<Line2D.Double>,
        val tracks: DoubleArray,
    ) {
        // A segment may be reached from both ends with either arrival direction.
        private val costs = DoubleArray(tracks.size) { -1.0 }

        fun cost(index: Int): Double {
            if (costs[index] < 0.0) costs[index] = evaluate(tracks[index])
            return costs[index]
        }

        private fun evaluate(track: Double): Double {
            var left = Double.POSITIVE_INFINITY
            var right = Double.POSITIVE_INFINITY
            for (box in obstacles) {
                val gap = if (vertical) maxOf(box.minX - track, track - box.maxX) else maxOf(box.minY - track, track - box.maxY)
                if (gap < PATCH_MARGIN - 1e-6) return Double.POSITIVE_INFINITY
                if (vertical) {
                    if (track > box.maxX) left = minOf(left, gap) else right = minOf(right, gap)
                }
            }
            val length = high - low
            // Discourage long empty rectangles without following every small change in label width.
            var cost = length
            if (vertical && obstacles.isNotEmpty()) {
                val distance = minOf(left, right)
                cost += length * ((distance - 100.0) / 850.0).coerceIn(0.0, 2.0)
                if (left.isFinite() && right.isFinite()) cost += length * 3
            }
            for (line in lines) {
                val a = if (vertical) line.x1 else line.y1
                val b = if (vertical) line.x2 else line.y2
                if (a == b) {
                    val end = if (vertical) maxOf(line.y1, line.y2) else maxOf(line.x1, line.x2)
                    if (abs(a - track) < PATCH_SPACING && end > low) {
                        cost += length * 100.0
                    }
                } else if (track in minOf(a, b)..maxOf(a, b)) {
                    cost += LINK_CROSSING
                }
            }
            for (edge in parents) {
                val crosses = if (vertical) edge.intersectsLine(track, low, track, high)
                else edge.intersectsLine(low, track, high, track)
                if (crosses) cost += PARENT_CROSSING
            }
            return cost
        }
    }

    private companion object {
        const val HORIZONTAL = 0
        const val VERTICAL = 1
        const val PARENT_CROSSING = 220.0
        const val LINK_CROSSING = 600.0
        const val MAX_CELLS = 180_000
    }
}
