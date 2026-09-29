package org.escalaralcoiaicomtat.app.topo.importer

import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList
import org.apache.pdfbox.pdmodel.graphics.color.PDColor
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import org.apache.pdfbox.pdmodel.graphics.image.PDImage
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentGroup
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Keeps track of hidden optional content (Illustrator layers that are turned off), so their content can be skipped.
 * Shared by the extractor and the background renderer, so both number the painted objects the same way.
 */
internal class HiddenContentTracker(private val document: PDDocument) {
    private val stack = ArrayDeque<Boolean>()

    val isHidden: Boolean get() = stack.any { it }

    fun begin(tag: COSName?, properties: COSDictionary?) {
        val hidden = if (tag == COSName.OC && properties != null) {
            val group = PDPropertyList.create(properties) as? PDOptionalContentGroup
            val ocProperties = document.documentCatalog.ocProperties
            group != null && ocProperties != null && !ocProperties.isGroupEnabled(group)
        } else {
            false
        }
        stack.addLast(hidden)
    }

    fun end() {
        stack.removeLastOrNull()
    }
}

/**
 * Collects the vector paths, images and symbols painted on a page, in drawing order.
 * Every painting operation of visible content gets a sequential [PdfObject.id], which [BackgroundBaker] reproduces.
 */
internal class ContentExtractor(document: PDDocument, page: PDPage) : PDFGraphicsStreamEngine(page) {
    private val hidden = HiddenContentTracker(document)

    val paths = mutableListOf<VectorPath>()
    val images = mutableListOf<ImageItem>()
    val symbols = mutableListOf<SymbolItem>()

    private var pathCounter = 0
    private var imageCounter = 0
    private var symbolCounter = 0
    private val symbolStack = ArrayDeque<Int>()

    private val subPaths = mutableListOf<SubPath>()
    private var currentStart: Point2D? = null
    private var currentSegments = mutableListOf<PathSegment>()
    private var currentPoint: Point2D = Point2D.Double()

    private fun finishSubPath(closed: Boolean) {
        val start = currentStart ?: return
        if (currentSegments.isNotEmpty()) subPaths += SubPath(start, currentSegments.toList(), closed)
        currentStart = null
        currentSegments = mutableListOf()
    }

    override fun moveTo(x: Float, y: Float) {
        finishSubPath(false)
        currentPoint = Point2D.Double(x.toDouble(), y.toDouble())
        currentStart = currentPoint
    }

    override fun lineTo(x: Float, y: Float) {
        if (currentStart == null) currentStart = currentPoint
        currentPoint = Point2D.Double(x.toDouble(), y.toDouble())
        currentSegments += PathSegment.Line(currentPoint)
    }

    override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        if (currentStart == null) currentStart = currentPoint
        currentPoint = Point2D.Double(x3.toDouble(), y3.toDouble())
        currentSegments += PathSegment.Cubic(
            Point2D.Double(x1.toDouble(), y1.toDouble()),
            Point2D.Double(x2.toDouble(), y2.toDouble()),
            currentPoint
        )
    }

    override fun appendRectangle(p0: Point2D, p1: Point2D, p2: Point2D, p3: Point2D) {
        finishSubPath(false)
        subPaths += SubPath(p0, listOf(PathSegment.Line(p1), PathSegment.Line(p2), PathSegment.Line(p3), PathSegment.Line(p0)), true)
        currentPoint = p0
    }

    override fun getCurrentPoint(): Point2D = currentPoint

    override fun closePath() {
        currentStart?.let { start ->
            if (currentSegments.isNotEmpty() && currentPoint.distance(start) > 1e-6) currentSegments += PathSegment.Line(start)
            currentPoint = start
        }
        finishSubPath(true)
    }

    override fun endPath() {
        finishSubPath(false)
        subPaths.clear()
    }

    override fun clip(windingRule: Int) {
        // The clipping path is the one about to be ended, nothing to record
    }

    private fun PDColor?.rgb(): Int? = try {
        this?.toRGB()
    } catch (_: Exception) {
        null
    }

    /** The current line width in page points, scaled by the current transformation. */
    private fun strokeWidth(): Double {
        val state = graphicsState
        val m = state.currentTransformationMatrix
        val scale = sqrt(abs(m.scaleX * m.scaleY - m.shearX * m.shearY).toDouble())
        return state.lineWidth * scale
    }

    private fun paint(stroke: Boolean, fill: Boolean) {
        finishSubPath(false)
        val painted = subPaths.toList()
        subPaths.clear()
        if (hidden.isHidden || painted.isEmpty()) return

        val state = graphicsState
        val id = pathCounter++
        val bounds = boundsOf(painted)
        paths += VectorPath(
            id = id,
            subPaths = painted,
            strokeColor = if (stroke) state.strokingColor.rgb() else null,
            strokeWidth = if (stroke) strokeWidth() else 0.0,
            dashed = stroke && state.lineDashPattern.dashArray.isNotEmpty(),
            fillColor = if (fill) state.nonStrokingColor.rgb() else null,
            symbolId = symbolStack.lastOrNull(),
            bounds = bounds
        )
    }

    override fun strokePath() = paint(stroke = true, fill = false)
    override fun fillPath(windingRule: Int) = paint(stroke = false, fill = true)
    override fun fillAndStrokePath(windingRule: Int) = paint(stroke = true, fill = true)

    override fun shadingFill(shadingName: COSName?) {
        // Gradients aren't route drawings
    }

    override fun drawImage(pdImage: PDImage) {
        if (hidden.isHidden) return
        val ctm = graphicsState.currentTransformationMatrix
        val corners = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f).map { (x, y) -> ctm.transformPoint(x, y) }
        val placed = rectangleOf(corners)
        var bounds: Rectangle2D = placed
        // Photos are often cropped with a clipping mask, only the visible part counts
        graphicsState.currentClippingPath?.bounds2D?.let { clip ->
            if (clip.width > 0 && clip.height > 0) bounds = bounds.createIntersection(clip)
        }
        val pixelsPerPoint = if (placed.width > 0) pdImage.width / placed.width else 1.0
        images += ImageItem(imageCounter++, pdImage.width, pdImage.height, pixelsPerPoint, bounds)
    }

    private fun recordSymbol(form: PDFormXObject, show: () -> Unit) {
        if (hidden.isHidden) return
        val bbox = form.bBox
        if (bbox == null) {
            show()
            return
        }
        val m = graphicsState.currentTransformationMatrix.clone().apply { concatenate(form.matrix) }
        val corners = listOf(
            bbox.lowerLeftX to bbox.lowerLeftY, bbox.upperRightX to bbox.lowerLeftY,
            bbox.lowerLeftX to bbox.upperRightY, bbox.upperRightX to bbox.upperRightY
        ).map { (x, y) -> m.transformPoint(x, y) }
        val id = symbolCounter++
        symbols += SymbolItem(id, rectangleOf(corners))
        symbolStack.addLast(id)
        try {
            show()
        } finally {
            symbolStack.removeLast()
        }
    }

    override fun showForm(form: PDFormXObject) = recordSymbol(form) { super.showForm(form) }

    override fun showTransparencyGroup(form: PDTransparencyGroup) = recordSymbol(form) { super.showTransparencyGroup(form) }

    override fun beginMarkedContentSequence(tag: COSName?, properties: COSDictionary?) {
        hidden.begin(tag, properties)
        super.beginMarkedContentSequence(tag, properties)
    }

    override fun endMarkedContentSequence() {
        hidden.end()
        super.endMarkedContentSequence()
    }

    companion object {
        fun rectangleOf(points: List<Point2D>): Rectangle2D {
            val minX = points.minOf { it.x }
            val minY = points.minOf { it.y }
            return Rectangle2D.Double(minX, minY, points.maxOf { it.x } - minX, points.maxOf { it.y } - minY)
        }

        fun boundsOf(subPaths: List<SubPath>): Rectangle2D {
            val points = subPaths.flatMap { sub ->
                listOf(sub.start) + sub.segments.flatMap { segment ->
                    when (segment) {
                        is PathSegment.Line -> listOf(segment.end)
                        is PathSegment.Cubic -> listOf(segment.c1, segment.c2, segment.end)
                    }
                }
            }
            return rectangleOf(points)
        }
    }
}

/**
 * Collects the text of a page, grouped into words by PDFBox (which also merges glyphs drawn one by one), with their
 * positions converted to PDF page space.
 */
internal class TextExtractor(private val page: PDPage) : PDFTextStripper() {
    val texts = mutableListOf<TextItem>()

    init {
        sortByPosition = true
    }

    override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
        // PDFBox may join separate labels that share a line ("R3 R2 R4"), so split wherever there's a space or a gap
        var group = mutableListOf<TextPosition>()
        for (position in textPositions) {
            val previous = group.lastOrNull()
            val gap = previous?.let { position.xDirAdj - (it.xDirAdj + it.widthDirAdj) } ?: 0f
            val isSpace = position.unicode.isNullOrBlank()
            if (isSpace || (previous != null && gap > previous.heightDir.coerceAtLeast(1f) * MAX_GAP)) {
                add(group)
                group = mutableListOf()
            }
            if (!isSpace) group += position
        }
        add(group)
    }

    private fun add(positions: List<TextPosition>) {
        val content = positions.joinToString("") { it.unicode.orEmpty() }.trim()
        if (content.isEmpty()) return
        val box = page.cropBox
        val left = positions.minOf { it.xDirAdj }.toDouble()
        val right = positions.maxOf { it.xDirAdj + it.widthDirAdj }.toDouble()
        val baseline = positions.maxOf { it.yDirAdj }.toDouble()
        val height = positions.maxOf { it.heightDir }.toDouble().coerceAtLeast(0.5)
        // Text positions go down from the top of the page, PDF page space goes up
        val bottom = box.upperRightY - baseline
        texts += TextItem(
            id = texts.size,
            text = content,
            size = height,
            color = null,
            font = positions.firstOrNull()?.font?.name?.substringAfter('+'),
            bounds = Rectangle2D.Double(box.lowerLeftX + left, bottom, right - left, height)
        )
    }

    private companion object {
        /** Maximum gap between two glyphs of the same text, relative to the glyph height. */
        const val MAX_GAP = 0.6f
    }
}
