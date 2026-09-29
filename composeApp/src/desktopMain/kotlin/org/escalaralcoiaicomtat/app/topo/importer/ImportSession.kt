package org.escalaralcoiaicomtat.app.topo.importer

import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import org.escalaralcoiaicomtat.common.topo.FontReplacements
import org.escalaralcoiaicomtat.common.topo.Topo

/**
 * The state of an import: what the importer suggested, as corrected by the admin.
 * Lines can be reassigned (change [LineCandidate.pathId]) or ignored ([LineCandidate.ignored]), and bolts moved to
 * another line. [toTopo] builds the result, and [exclusions] tells [BackgroundBaker] what not to paint.
 */
class ImportSession(
    val artboard: Artboard,
    /** The part of the artboard the topo covers, in page space. Usually the photo. */
    val region: Rectangle2D,
    val lines: List<LineCandidate>,
    val nodes: List<NodeCandidate>,
    val bolts: List<BoltCandidate>,
    val texts: Map<TextItem, TextRole>,
    /** Outlines and duplicates drawn under route lines. */
    private val outlines: List<VectorPath>,
    private val boltPathIds: Set<Int>,
    private val badgeIds: Set<Int>,
    private val symbolIds: Set<Int>,
    val routes: List<SectorRoute>
) {
    /** What must not be painted on the background, since the server draws it from the topo. */
    data class Exclusions(val pathIds: Set<Int>, val symbolIds: Set<Int>, val textBounds: List<Rectangle2D>)

    /**
     * The corner the copyright is drawn in. Starts where the drawing has it, or in the bottom right corner. Only its
     * position is kept: the server generates the text when rendering.
     */
    var copyrightCorner: Topo.Corner = drawnCopyrightCorner() ?: Topo.Corner.BOTTOM_RIGHT

    private val activeLines: List<LineCandidate> get() = lines.filter { !it.ignored && it.pathId != null }

    fun exclusions(): Exclusions {
        val lines = activeLines
        val linePaths = lines.flatMap { line -> line.pieces.map { it.path.id } }
        val lineOutlines = outlines.filter { outline ->
            outline.subPaths.any { sub ->
                lines.any { line -> line.pieces.any { it.touches(sub.start, region.width * 0.012) || it.touches(sub.end, region.width * 0.012) } }
            }
        }
        val textBounds = texts.filterValues { role ->
            when (role) {
                is TextRole.Number -> !role.line.ignored
                is TextRole.Grade -> !role.line.ignored
                TextRole.Unassigned -> false
                else -> true
            }
        }.keys.map { it.bounds }
        return Exclusions(
            pathIds = (linePaths + lineOutlines.map { it.id } + boltPathIds + badgeIds).toSet(),
            symbolIds = symbolIds,
            textBounds = textBounds
        )
    }

    /** Converts [point] to coordinates relative to the region. Lines running past its edges are clamped to them. */
    private fun normalize(point: Point2D) = Topo.Point(
        ((point.x - region.minX) / region.width).coerceIn(0.0, 1.0),
        ((region.maxY - point.y) / region.height).coerceIn(0.0, 1.0)
    )

    /** Problems the admin should look at before saving. */
    fun problems(): List<String> {
        val problems = mutableListOf<String>()
        val unassigned = lines.count { !it.ignored && it.pathId == null }
        if (unassigned > 0) problems += "$unassigned line(s) are not assigned to a route"
        val drawn = activeLines.mapNotNull { it.pathId }.toSet()
        routes.filter { it.pathId !in drawn }.forEach { problems += "Route ${it.sketchId} (${it.displayName}) has no line" }
        return problems
    }

    /** Where route numbers and grades are placed on the topo. */
    enum class LabelPositions {
        /** Where they are in the Illustrator drawing. */
        FROM_DRAWING,

        /**
         * Not stored in the topo, so the server places them: the grade at the middle of the route's line, and the number
         * below its start. They follow the lines if these change.
         */
        AUTOMATIC
    }

    /**
     * Builds the topo for a background of [imageWidth] × [imageHeight] pixels.
     * @param positions Where route numbers and grades go.
     */
    fun toTopo(imageWidth: Int, imageHeight: Int, positions: LabelPositions = LabelPositions.FROM_DRAWING): Topo {
        val fromDrawing = positions == LabelPositions.FROM_DRAWING
        val lines = activeLines.sortedWith(compareBy({ it.pathId }, { -it.start.y }))
        val usedNodes = lines.flatMap { listOfNotNull(it.startNode, it.endNode) }.distinct()
        val startNodes = lines.mapNotNull { it.startNode }.toSet()
        val endNodes = lines.mapNotNull { it.endNode }.toSet()

        val topoNodes = usedNodes.map { node ->
            val type = when {
                node.anchorSymbol != null -> Topo.NodeType.ANCHOR
                node.label != null -> Topo.NodeType.BELAY
                node in startNodes && node in endNodes -> Topo.NodeType.JUNCTION
                node in startNodes -> Topo.NodeType.START
                else -> Topo.NodeType.ANCHOR
            }
            val position = normalize(node.position)
            Topo.Node("n${node.id}", position.x, position.y, type, node.label)
        }.toMutableList()

        val edges = mutableListOf<Topo.Edge>()
        val edgesByLine = mutableMapOf<LineCandidate, List<String>>()
        for (line in lines) {
            // One edge per run of pieces with the same style, joined by invisible junctions
            val runs = mutableListOf<MutableList<Piece>>()
            for (piece in line.pieces) {
                val last = runs.lastOrNull()
                if (last != null && last.last().path.dashed == piece.path.dashed) last += piece else runs += mutableListOf(piece)
            }
            val ids = mutableListOf<String>()
            var from = "n${line.startNode!!.id}"
            runs.forEachIndexed { index, run ->
                val to = if (index == runs.lastIndex) {
                    "n${line.endNode!!.id}"
                } else {
                    val joint = normalize(run.last().end)
                    "j${line.id}_$index".also { topoNodes += Topo.Node(it, joint.x, joint.y, Topo.NodeType.JUNCTION) }
                }
                val id = "e${line.id}_$index"
                edges += Topo.Edge(
                    id = id,
                    from = from,
                    to = to,
                    curves = run.flatMap { piece -> curves(piece) },
                    style = if (run.first().path.dashed) Topo.EdgeStyle.DASHED else Topo.EdgeStyle.SOLID
                )
                ids += id
                from = to
            }
            edgesByLine[line] = ids
        }

        val routes = lines.groupBy { it.pathId!! }.map { (pathId, routeLines) ->
            Topo.Route(
                pathId = pathId,
                edges = routeLines.flatMap { edgesByLine.getValue(it) },
                numberAt = routeLines.firstNotNullOfOrNull { it.numberAt }?.takeIf { fromDrawing }?.let(::normalize),
                gradeAt = routeLines.firstNotNullOfOrNull { it.gradeAt }?.takeIf { fromDrawing }?.let(::normalize)
            )
        }

        val bolts = bolts.mapNotNull { bolt ->
            val line = bolt.line?.takeIf { it in lines } ?: return@mapNotNull null
            val position = normalize(bolt.position)
            Topo.Bolt(position.x, position.y, line.pathId)
        }

        val labels = texts.filterValues { it == TextRole.Label }.keys.map { text ->
            val position = normalize(Point2D.Double(text.bounds.centerX, text.bounds.centerY))
            Topo.Label(position.x, position.y, text.text, size = text.size / region.width, font = FontReplacements.replacementFor(text.font))
        }

        return Topo(
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            nodes = topoNodes,
            edges = edges,
            routes = routes,
            bolts = bolts,
            labels = labels,
            copyright = Topo.Copyright(copyrightCorner)
        )
    }

    /** The corner of the copyright in the drawing, if it has one. */
    private fun drawnCopyrightCorner(): Topo.Corner? {
        val parts = texts.filterValues { it == TextRole.Copyright }.keys
        if (parts.isEmpty()) return null
        val bounds = parts.map { it.bounds }.reduce { a, b -> a.createUnion(b) }
        val center = normalize(Point2D.Double(bounds.centerX, bounds.centerY))
        return when {
            center.y < 0.5 && center.x < 0.5 -> Topo.Corner.TOP_LEFT
            center.y < 0.5 -> Topo.Corner.TOP_RIGHT
            center.x < 0.5 -> Topo.Corner.BOTTOM_LEFT
            else -> Topo.Corner.BOTTOM_RIGHT
        }
    }

    private fun curves(piece: Piece): List<Topo.Cubic> {
        var previous = piece.start
        return piece.subPath.segments.map { segment ->
            val start = previous
            previous = segment.end
            when (segment) {
                is PathSegment.Cubic -> Topo.Cubic(normalize(segment.c1), normalize(segment.c2), normalize(segment.end))
                is PathSegment.Line -> {
                    val end = segment.end
                    Topo.Cubic(
                        normalize(Point2D.Double(start.x + (end.x - start.x) / 3, start.y + (end.y - start.y) / 3)),
                        normalize(Point2D.Double(start.x + (end.x - start.x) * 2 / 3, start.y + (end.y - start.y) * 2 / 3)),
                        normalize(end)
                    )
                }
            }
        }
    }
}
