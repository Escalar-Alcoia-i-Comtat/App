package org.escalaralcoiaicomtat.app.topo.importer

import java.awt.Color
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A route of the sector, which drawn lines can be assigned to. */
data class SectorRoute(val pathId: Int, val sketchId: UInt, val displayName: String, val grade: String?)

/**
 * Guesses the structure of an Illustrator topo: which strokes are route lines, where their starts and anchors are,
 * which dots are bolts, and what each text means. The result is an [ImportSession] the admin reviews and corrects.
 *
 * Only objects inside [region] (usually the photo) are considered. Thresholds are relative to the region's width, and
 * were measured on the Illustrator topos of the project.
 */
class TopoSuggester(
    private val artboard: Artboard,
    private val region: Rectangle2D,
    private val routes: List<SectorRoute>
) {
    private val width = region.width

    /**
     * Distance under which two line ends are considered the same point. Illustrator leaves a gap of one dash between
     * the dashed middle of a line and its solid ends.
     */
    private val joinDistance = width * 0.01

    /** Distance under which line ends are merged into one node, like two routes sharing an anchor. */
    private val nodeDistance = width * 0.02

    private fun inside(bounds: Rectangle2D): Boolean {
        val margin = width * 0.01
        return bounds.centerX in (region.minX - margin)..(region.maxX + margin) &&
            bounds.centerY in (region.minY - margin)..(region.maxY + margin)
    }

    private fun hsb(rgb: Int): FloatArray = Color.RGBtoHSB((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF, null)

    private fun isSaturated(rgb: Int?): Boolean = rgb != null && hsb(rgb).let { it[1] > 0.4f && it[2] > 0.25f }

    private fun isWhite(rgb: Int?): Boolean =
        rgb != null && ((rgb shr 16) and 0xFF) > 225 && ((rgb shr 8) and 0xFF) > 225 && (rgb and 0xFF) > 225

    private fun isCircle(bounds: Rectangle2D, maxSize: Double): Boolean {
        val size = max(bounds.width, bounds.height)
        return size in 0.0..maxSize && size > 0 && min(bounds.width, bounds.height) / size > 0.7
    }

    private fun center(bounds: Rectangle2D) = Point2D.Double(bounds.centerX, bounds.centerY)

    fun suggest(): ImportSession {
        val paths = artboard.paths.filter { inside(it.bounds) }
        val symbols = artboard.symbols.filter { inside(it.bounds) }
        val texts = artboard.texts.filter { inside(it.bounds) }
        val symbolSize = symbols.associate { it.id to max(it.bounds.width, it.bounds.height) }

        // 1. Route strokes: saturated colour, not part of a small symbol. Short pieces are kept, since Illustrator
        // splits dashed lines into a dashed middle and short solid ends.
        val strokes = paths.filter { path ->
            isSaturated(path.strokeColor) && path.symbolId?.let { (symbolSize[it] ?: 0.0) > width * 0.05 } != false
        }
        val pieces = strokes.flatMap { path ->
            path.subPaths.filter { !it.closed && it.segments.isNotEmpty() }.map { Piece(path, it) }
        }

        // 2. Duplicates drawn under a line (white outlines, or thicker strokes of the same colour) aren't lines
        val (routePieces, duplicates) = splitDuplicates(pieces)
        val outlines = paths.filter { path ->
            isWhite(path.strokeColor) && path.fillColor == null && path.subPaths.any { sub ->
                routePieces.any { it.touches(sub.start, joinDistance * 2) || it.touches(sub.end, joinDistance * 2) }
            }
        }

        // 3. Chain touching pieces of the same colour into lines, ignoring tiny marks
        val lines = chain(routePieces).filter { line ->
            val bounds = line.pieces.map { ContentExtractor.boundsOf(listOf(it.subPath)) }.reduce { a, b -> a.createUnion(b) }
            max(bounds.width, bounds.height) > width * 0.02
        }.mapIndexed { index, line -> LineCandidate(index, line.pieces, line.color) }

        // 4. Nodes at line ends, shared between lines that end close to each other
        val nodes = mutableListOf<NodeCandidate>()
        fun nodeAt(point: Point2D): NodeCandidate =
            nodes.firstOrNull { it.position.distance(point) < nodeDistance }
                ?: NodeCandidate(nodes.size, point).also { nodes += it }
        for (line in lines) {
            line.startNode = nodeAt(line.start)
            line.endNode = nodeAt(line.end)
        }

        // 5. Anchor symbols near a line's top end
        val anchorSymbols = symbols.filter { symbol ->
            val size = max(symbol.bounds.width, symbol.bounds.height)
            size in (width * 0.012)..(width * 0.05) &&
                lines.any { center(symbol.bounds).distance(it.end) < nodeDistance * 1.5 }
        }
        for (symbol in anchorSymbols) {
            val node = nodes.minByOrNull { it.position.distance(center(symbol.bounds)) } ?: continue
            node.anchorSymbol = symbol.id
            node.position = center(symbol.bounds)
        }
        // Rings or dots drawn around anchor symbols belong to them
        val anchorPaths = paths.filter { path ->
            path !in strokes && anchorSymbols.any { symbol ->
                val b = symbol.bounds
                val around = Rectangle2D.Double(b.x - b.width / 2, b.y - b.height / 2, b.width * 2, b.height * 2)
                around.contains(center(path.bounds)) && max(path.bounds.width, path.bounds.height) <= max(around.width, around.height)
            }
        }

        // 6. Small dots or symbols along a line are bolts
        val boltMaxSize = width * 0.012
        val boltPaths = paths.filter { path ->
            path.fillColor != null && path !in strokes && path !in anchorPaths && isCircle(path.bounds, boltMaxSize) &&
                path.symbolId?.let { it !in anchorSymbols.map { s -> s.id } } != false
        }
        val boltSymbols = symbols.filter { it !in anchorSymbols && isCircle(it.bounds, boltMaxSize) }
        val bolts = mutableListOf<BoltCandidate>()
        val boltDistance = width * 0.015
        for ((position, objectIds) in boltPaths.map { center(it.bounds) to setOf<Int>() } +
            boltSymbols.map { center(it.bounds) to setOf(it.id) }) {
            val line = lines.minByOrNull { it.distanceTo(position) } ?: continue
            if (line.distanceTo(position) > boltDistance) continue
            if (nodes.any { it.position.distance(position) < boltDistance }) continue
            if (bolts.any { it.position.distance(position) < width * 0.002 }) continue
            bolts += BoltCandidate(position, line)
        }
        val usedBoltPaths = boltPaths.filter { path -> bolts.any { it.position.distance(center(path.bounds)) < width * 0.002 } }
        val usedBoltSymbols = boltSymbols.filter { symbol ->
            bolts.any { it.position.distance(center(symbol.bounds)) < width * 0.002 }
        }

        // 7. Texts
        val textRoles = mutableMapOf<TextItem, TextRole>()
        // The copyright is split into words; words next to a copyright word, on the same line, belong to it
        val copyright = texts.filter { COPYRIGHT.containsMatchIn(it.text) }.toMutableSet()
        var grown = true
        while (grown) {
            grown = false
            for (text in texts) {
                if (text in copyright) continue
                val neighbour = copyright.any { part ->
                    abs(part.bounds.centerY - text.bounds.centerY) < part.size * 0.6 &&
                        (abs(text.bounds.minX - part.bounds.maxX) < part.size * 1.5 || abs(part.bounds.minX - text.bounds.maxX) < part.size * 1.5)
                }
                if (neighbour) {
                    copyright += text
                    grown = true
                }
            }
        }
        copyright.forEach { textRoles[it] = TextRole.Copyright }

        val badges = paths.filter { path ->
            path.fillColor != null && path !in boltPaths && path !in strokes &&
                isCircle(path.bounds, width * 0.06) && max(path.bounds.width, path.bounds.height) > boltMaxSize
        }
        val usedBadges = mutableSetOf<VectorPath>()

        for (text in texts) {
            if (text in textRoles) continue
            val position = center(text.bounds)
            val badge = badges
                .filter { abs(it.bounds.centerX - position.x) < it.bounds.width * 0.75 }
                .filter { abs(it.bounds.centerY - position.y) < it.bounds.height * 0.75 }
                .minByOrNull { center(it.bounds).distance(position) }
            val content = text.text.trim()
            val nearStart = lines.minByOrNull { it.start.distance(position) }?.takeIf { it.start.distance(position) < width * 0.08 }
            textRoles[text] = when {
                // A lone number next to a line's start is the route's number, even if it could also be a grade
                NUMBER.matches(content) && nearStart != null -> {
                    badge?.let { usedBadges += it }
                    nearStart.numberAt = badge?.let { center(it.bounds) } ?: position
                    val sketchId = content.takeWhile(Char::isDigit).toUIntOrNull()
                    if (nearStart.pathId == null) nearStart.pathId = routes.firstOrNull { it.sketchId == sketchId }?.pathId
                    TextRole.Number(nearStart)
                }
                GRADE.matches(content) -> {
                    val line = lines.minByOrNull { it.distanceTo(position) }
                    if (line != null && line.distanceTo(position) < width * 0.08) {
                        badge?.let { usedBadges += it }
                        line.gradeAt = badge?.let { center(it.bounds) } ?: position
                        TextRole.Grade(line)
                    } else {
                        TextRole.Unassigned
                    }
                }
                NUMBER.matches(content) -> {
                    val line = lines.minByOrNull { it.start.distance(position) }
                    if (line != null && line.start.distance(position) < width * 0.08) {
                        badge?.let { usedBadges += it }
                        line.numberAt = badge?.let { center(it.bounds) } ?: position
                        val sketchId = content.takeWhile(Char::isDigit).toUIntOrNull()
                        if (line.pathId == null) line.pathId = routes.firstOrNull { it.sketchId == sketchId }?.pathId
                        TextRole.Number(line)
                    } else {
                        TextRole.Unassigned
                    }
                }
                BELAY.matches(content) -> {
                    val node = nodes.minByOrNull { it.position.distance(position) }
                    if (node != null && node.position.distance(position) < width * 0.05) {
                        node.label = content.replace(" ", "")
                        TextRole.Belay(node)
                    } else {
                        TextRole.Label
                    }
                }
                LENGTH.matches(content) -> TextRole.Label
                else -> TextRole.Unassigned
            }
        }

        return ImportSession(
            artboard = artboard,
            region = region,
            lines = lines,
            nodes = nodes,
            bolts = bolts,
            texts = textRoles,
            outlines = outlines + duplicates.map { it.path },
            boltPathIds = usedBoltPaths.map { it.id }.toSet(),
            badgeIds = (usedBadges + anchorPaths).map { it.id }.toSet(),
            symbolIds = (anchorSymbols + usedBoltSymbols).map { it.id }.toSet(),
            routes = routes
        )
    }

    /** Separates pieces drawn twice, keeping the thinnest one of each, which is the visible line. */
    private fun splitDuplicates(pieces: List<Piece>): Pair<List<Piece>, List<Piece>> {
        val duplicates = mutableSetOf<Piece>()
        for (piece in pieces) {
            if (piece in duplicates) continue
            val twins = pieces.filter { other ->
                other !== piece && other !in duplicates && other.path.strokeColor == piece.path.strokeColor &&
                    other.sameEndsAs(piece, joinDistance) && other.path.strokeWidth > piece.path.strokeWidth
            }
            duplicates += twins
        }
        return pieces.filter { it !in duplicates } to duplicates.toList()
    }

    /**
     * Joins pieces of the same colour into lines going from bottom to top. Pieces are only joined when one continues
     * the other in the same direction, as Illustrator does when splitting a dashed path. Two routes ending at the same
     * point meet head to head instead, so they stay separate.
     */
    private fun chain(pieces: List<Piece>): List<LineCandidate> {
        val remaining = pieces.toMutableList()
        val lines = mutableListOf<LineCandidate>()
        while (remaining.isNotEmpty()) {
            val chain = ArrayDeque<Piece>()
            chain += remaining.removeFirst()
            var extended = true
            while (extended) {
                extended = false
                val iterator = remaining.iterator()
                while (iterator.hasNext()) {
                    val piece = iterator.next()
                    if (piece.path.strokeColor != chain.first().path.strokeColor) continue
                    val first = chain.first()
                    val last = chain.last()
                    when {
                        last.end.distance(piece.start) < joinDistance -> chain.addLast(piece)
                        first.start.distance(piece.end) < joinDistance -> chain.addFirst(piece)
                        else -> continue
                    }
                    iterator.remove()
                    extended = true
                }
            }
            // Routes go up: start at the lowest end (PDF y goes up)
            val ordered = if (chain.first().start.y <= chain.last().end.y) chain.toList() else chain.reversed().map { it.reversed() }
            lines += LineCandidate(lines.size, ordered, ordered.first().path.strokeColor ?: 0)
        }
        return lines
    }

    companion object {
        val NUMBER = Regex("""^\d{1,3}[a-zA-Z']?$""")
        val GRADE = Regex("""^(IV|V|III|II|I|[3-9])(º|\+|[abcABC]\+?)?(/[3-9][abc]?\+?)?$|^A[0-5]\+?$|^Ae$|^¿\?$""")
        val BELAY = Regex("""^R\s?\d{1,2}$""")
        val LENGTH = Regex("""^\d+\s?m$""")
        val COPYRIGHT = Regex("""©|escalaralcoia|\bmora\b""", RegexOption.IGNORE_CASE)
    }
}

/** A run of segments of a route stroke. */
data class Piece(val path: VectorPath, val subPath: SubPath) {
    val start: Point2D get() = subPath.start
    val end: Point2D get() = subPath.end

    fun touches(point: Point2D, distance: Double) = start.distance(point) < distance || end.distance(point) < distance

    fun sameEndsAs(other: Piece, distance: Double) =
        (start.distance(other.start) < distance && end.distance(other.end) < distance) ||
            (start.distance(other.end) < distance && end.distance(other.start) < distance)

    /** The same piece, drawn in the opposite direction. */
    fun reversed(): Piece {
        val points = listOf(subPath.start) + subPath.segments.map { it.end }
        val segments = subPath.segments.indices.reversed().map { index ->
            val segment = subPath.segments[index]
            val end = points[index]
            when (segment) {
                is PathSegment.Line -> PathSegment.Line(end)
                is PathSegment.Cubic -> PathSegment.Cubic(segment.c2, segment.c1, end)
            }
        }
        return copy(subPath = SubPath(subPath.end, segments, subPath.closed))
    }

    /** Points along the piece, for measuring distances. */
    fun samples(): List<Point2D> {
        val points = mutableListOf(start)
        var previous = start
        for (segment in subPath.segments) {
            when (segment) {
                is PathSegment.Line -> points += segment.end
                is PathSegment.Cubic -> for (step in 1..8) {
                    val t = step / 8.0
                    val u = 1 - t
                    points += Point2D.Double(
                        u * u * u * previous.x + 3 * u * u * t * segment.c1.x + 3 * u * t * t * segment.c2.x + t * t * t * segment.end.x,
                        u * u * u * previous.y + 3 * u * u * t * segment.c1.y + 3 * u * t * t * segment.c2.y + t * t * t * segment.end.y
                    )
                }
            }
            previous = segment.end
        }
        return points
    }
}

/** A drawn route line, possibly made of several pieces (for example solid ends and a dashed middle). */
class LineCandidate(val id: Int, val pieces: List<Piece>, val color: Int) {
    val start: Point2D get() = pieces.first().start
    val end: Point2D get() = pieces.last().end

    /** The route this line belongs to, or null if unassigned. */
    var pathId: Int? = null
    var ignored = false

    var startNode: NodeCandidate? = null
    var endNode: NodeCandidate? = null
    var numberAt: Point2D? = null
    var gradeAt: Point2D? = null

    private val samples by lazy { pieces.flatMap { it.samples() } }

    fun distanceTo(point: Point2D): Double = samples.minOf { it.distance(point) }
}

class NodeCandidate(val id: Int, var position: Point2D) {
    var anchorSymbol: Int? = null
    var label: String? = null
}

class BoltCandidate(val position: Point2D, var line: LineCandidate?)

sealed interface TextRole {
    data object Copyright : TextRole
    data object Label : TextRole
    data object Unassigned : TextRole
    data class Number(val line: LineCandidate) : TextRole
    data class Grade(val line: LineCandidate) : TextRole
    data class Belay(val node: NodeCandidate) : TextRole
}
