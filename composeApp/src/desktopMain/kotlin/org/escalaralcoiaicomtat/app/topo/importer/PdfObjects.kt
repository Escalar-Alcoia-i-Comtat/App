package org.escalaralcoiaicomtat.app.topo.importer

import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D

/**
 * Objects found on an Illustrator artboard. Coordinates are in PDF page space: points, with `y` going up.
 */
sealed interface PdfObject {
    /** Position of the object in drawing order, used to skip it when baking the background. */
    val id: Int
    val bounds: Rectangle2D
}

/** One piece of a path: a straight line or a cubic Bézier curve, from the end of the previous one. */
sealed interface PathSegment {
    val end: Point2D

    data class Line(override val end: Point2D) : PathSegment
    data class Cubic(val c1: Point2D, val c2: Point2D, override val end: Point2D) : PathSegment
}

/** A continuous run of segments starting at [start]. */
data class SubPath(val start: Point2D, val segments: List<PathSegment>, val closed: Boolean) {
    val end: Point2D get() = segments.lastOrNull()?.end ?: start
}

data class VectorPath(
    override val id: Int,
    val subPaths: List<SubPath>,
    /** Stroke colour as RGB, or null if the path isn't stroked. */
    val strokeColor: Int?,
    /** Stroke width in page points, after the current transformation. */
    val strokeWidth: Double,
    val dashed: Boolean,
    /** Fill colour as RGB, or null if the path isn't filled. */
    val fillColor: Int?,
    /** Index of the symbol (form XObject) this path is drawn inside, if any. */
    val symbolId: Int?,
    override val bounds: Rectangle2D
) : PdfObject

data class ImageItem(
    override val id: Int,
    val pixelWidth: Int,
    val pixelHeight: Int,
    /** Resolution of the image as placed on the artboard, in pixels per point. */
    val pixelsPerPoint: Double,
    /** Visible part of the image (after its clipping mask), in page space. */
    override val bounds: Rectangle2D
) : PdfObject

/** A placed symbol, like an anchor icon. */
data class SymbolItem(
    override val id: Int,
    override val bounds: Rectangle2D
) : PdfObject

/** A run of text, as grouped by PDFBox. [bounds] use PDF page space like the other objects. */
data class TextItem(
    override val id: Int,
    val text: String,
    /** Glyph height in points. */
    val size: Double,
    /** RGB colour of the text, if known. */
    val color: Int?,
    /** Name of the font, without the subset prefix (for example "Candara-Bold"), if known. */
    val font: String?,
    override val bounds: Rectangle2D
) : PdfObject

/** Everything drawn on one artboard. */
data class Artboard(
    val index: Int,
    val bounds: Rectangle2D,
    val paths: List<VectorPath>,
    val images: List<ImageItem>,
    val symbols: List<SymbolItem>,
    val texts: List<TextItem>
)
