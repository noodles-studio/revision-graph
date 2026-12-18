package io.github.noodles_studio.revisiongraph.layout

import java.awt.geom.Rectangle2D
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PatchLinkRouterTest {
    @Test fun `horizontal links clear the tallest label and start at the borders`() {
        val graph = layout(node("a", 0, 100), node("wide", 120, 80, 150, 60), node("b", 300, 100))
        val route = graph.routePatchLinks(listOf("a" to "b")).single()
        assertEquals(listOf(100.0, 68.0, 68.0, 100.0), route.points.map { it.y })
        checkRoute(graph, route)
    }

    @Test fun `vertical links stay on independent rails when only the left side is open`() {
        val nodes = (0..17).map { node("n$it", 24, it * 60, if (it == 7) 600 else 180) }
        val graph = layout(*nodes.toTypedArray())
        val pairs = (0..2).map { "n$it" to "n${it + 15}" }
        val routes = graph.routePatchLinks(pairs)
        assertEquals(3, routes.size)
        routes.forEach {
            checkRoute(graph, it)
            assertEquals(4, it.points.size)
            assertTrue(it.points[1].x < 24.0)
        }
        assertTrue(routes.zipWithNext().all { (a, b) -> abs(a.points[1].x - b.points[1].x) >= 18 })
        assertEquals(routes, graph.routePatchLinks(pairs.reversed().map { it.second to it.first }))
        assertEquals(24.0, nodes.first().bounds.x)
    }

    @Test fun `a diagonal with a clear corner takes a single turn`() {
        val graph = layout(node("a", 0, 0), node("b", 200, 100))
        val route = graph.routePatchLinks(listOf("b" to "a")).single()
        assertEquals(3, route.points.size)
        checkRoute(graph, route)
    }

    @Test fun `boxed in endpoints can leave through the gaps between ranks`() {
        val nodes = (0..5).flatMap { row ->
            listOf(node("l$row", 0, row * 60), node("m$row", 125, row * 60), node("r$row", 250, row * 60))
        } + node("wall", 0, 360, 350) + node("goal", 125, 420)
        val graph = layout(*nodes.toTypedArray())
        val route = graph.routePatchLinks(listOf("m2" to "goal")).single()
        // The first endpoint needs a rank gap. The other one can receive the link directly on its side.
        assertEquals(5, route.points.size, route.points.toString())
        assertEquals(route.points[0].x, route.points[1].x)
        assertEquals(route.points[3].y, route.points[4].y)
        checkRoute(graph, route)
    }

    @Test fun `missing endpoints and self links are ignored and routing can be cancelled`() {
        val graph = layout(node("a", 0, 0), node("b", 0, 120))
        assertTrue(graph.routePatchLinks(listOf("a" to "a", "absent" to "a", "b" to "missing")).isEmpty())
        assertFailsWith<InterruptedException> { graph.routePatchLinks(listOf("a" to "b")) { true } }
    }

    @Test fun `dense layered graph has a safe route for every pair of visible nodes`() {
        val nodes = (0..5).flatMap { row ->
            (0..3).map { column ->
                val height = 20 * (1 + (row + column) % 3)
                node("$row-$column", column * 180 + row % 2 * 60, row * 90 + 30 - height / 2, 120, height)
            }
        }
        val graph = layout(*nodes.toTypedArray())
        for (i in nodes.indices) for (j in i + 1 until nodes.size) {
            val pair = nodes[i].hash to nodes[j].hash
            val routes = graph.routePatchLinks(listOf(pair))
            assertEquals(1, routes.size, pair.toString())
            checkRoute(graph, routes.single())
        }
    }

    @Test fun `links can cross a third tree with no shared rank gaps`() {
        val nodes = (0..5).flatMap { row ->
            listOf(0, 800).flatMap { offset ->
                (0..2).map { col -> node("$offset-$row-$col", offset + col * 125, row * 60) }
            }
        } + node("between", 450, 0, 240, 350)
        val graph = layout(*nodes.toTypedArray())
        val route = graph.routePatchLinks(listOf("0-2-1" to "800-3-1")).single()
        checkRoute(graph, route)
    }

    @Test fun `a free side is used even when the other endpoint has to use a rank gap`() {
        val graph = layout(node("a", 140, 0), node("wall", 0, 160, 320), node("l", 0, 320), node("b", 125, 320), node("r", 250, 320))
        val forward = graph.routePatchLinks(listOf("a" to "b")).single()
        assertEquals(forward, graph.routePatchLinks(listOf("b" to "a")).single())
        assertEquals(240.0, forward.points.first().x)
        assertEquals(10.0, forward.points.first().y)
        assertEquals(320.0, forward.points.last().y)
        checkRoute(graph, forward)
    }

    @Test fun `long links can follow a moving edge instead of enclosing the entire tree`() {
        val nodes = (0..45).map { row ->
            val (x, width) = when (row) {
                10 -> -350 to 610
                21 -> 100 to 1010
                31 -> 950 to 610
                in 0..20 -> 100 to 160
                else -> 950 to 160
            }
            node("n$row", x, row * 60, width)
        }
        val graph = layout(*nodes.toTypedArray())
        val route = graph.routePatchLinks(listOf("n0" to "n45")).single()
        checkRoute(graph, route)
        // A single outer rail would run at least 4500 units via the left or right extreme.
        assertTrue(route.segments.sumOf { it.p1.distance(it.p2) } < 4100.0, route.points.toString())
        assertTrue(route.segments.none { abs(it.y2 - it.y1) > 2100.0 }, route.points.toString())
    }

    @Test fun `the detour search cooperates with cancellation`() {
        val boxes = listOf(node("a", 0, 0).bounds, node("b", 120, 500).bounds)
        val search = PatchPathSearch(boxes, emptyList(), emptyList()) { true }
        assertFailsWith<InterruptedException> { search.find(boxes.first(), boxes.last()) }
    }

    private fun checkRoute(graph: GraphLayout, route: PatchRoute) {
        route.segments.forEachIndexed { index, line ->
            assertTrue(line.x1 == line.x2 || line.y1 == line.y2)
            for (node in graph.nodes) {
                if (index == 0 && node.hash == route.from || index == route.segments.lastIndex && node.hash == route.to) continue
                val b = node.bounds
                val padded = Rectangle2D.Double(b.x - 7, b.y - 7, b.width + 14, b.height + 14)
                assertTrue(!padded.intersectsLine(line), "$route crosses ${node.hash}")
            }
        }
    }

    private fun node(hash: String, x: Int, y: Int, width: Int = 100, height: Int = 20) =
        NodeLayout(hash, Rectangle2D.Double(x.toDouble(), y.toDouble(), width.toDouble(), height.toDouble()), 0, y)

    private fun layout(vararg nodes: NodeLayout) =
        GraphLayout(nodes.toList(), emptyList(), Rectangle2D.Double(0.0, 0.0, 700.0, 1200.0), SpatialIndex(128.0, nodes.toList()))
}
