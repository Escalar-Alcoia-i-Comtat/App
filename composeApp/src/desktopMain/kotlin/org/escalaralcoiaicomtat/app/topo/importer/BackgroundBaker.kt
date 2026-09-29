package org.escalaralcoiaicomtat.app.topo.importer

import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import kotlin.math.min
import kotlin.math.roundToInt
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.rendering.PageDrawer
import org.apache.pdfbox.rendering.PageDrawerParameters
import org.apache.pdfbox.util.Matrix
import org.apache.pdfbox.util.Vector

/**
 * Renders the background of a topo: the region of the artboard, without the objects the topo draws itself (route
 * lines, bolts, badges, texts...). Everything else, like the photo or a sketched wall, is kept.
 *
 * Objects are skipped by their position in drawing order, numbered exactly like [ContentExtractor] does.
 */
class BackgroundBaker(
    private val document: AiDocument,
    private val artboardIndex: Int,
    private val exclusions: ImportSession.Exclusions
) {
    companion object {
        /** Width of backgrounds without a photo, in pixels. */
        const val DEFAULT_WIDTH = 2400

        /** Backgrounds are never wider than this, to keep them reasonably small. */
        const val MAX_WIDTH = 4000
    }

    /**
     * Renders [region] (in page space).
     * @param pixelsPerPoint Resolution to render at. Use the photo's resolution to keep all its detail.
     */
    fun render(region: Rectangle2D, pixelsPerPoint: Double?): BufferedImage {
        val scale = min(pixelsPerPoint ?: (DEFAULT_WIDTH / region.width), MAX_WIDTH / region.width)
        val width = (region.width * scale).roundToInt().coerceAtLeast(1)
        val height = (region.height * scale).roundToInt().coerceAtLeast(1)
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)

        val page = document.document.getPage(artboardIndex)
        val box = page.cropBox
        val graphics = image.createGraphics()
        try {
            graphics.color = Color.WHITE
            graphics.fillRect(0, 0, width, height)
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            // The renderer draws the page from its top left corner, move the region there
            graphics.translate(-(region.minX - box.lowerLeftX) * scale, -(box.upperRightY - region.maxY) * scale)
            Renderer(document.document, exclusions).renderPageToGraphics(artboardIndex, graphics, scale.toFloat())
        } finally {
            graphics.dispose()
        }
        return image
    }

    private class Renderer(document: PDDocument, private val exclusions: ImportSession.Exclusions) : PDFRenderer(document) {
        private val doc = document

        override fun createPageDrawer(parameters: PageDrawerParameters): PageDrawer = Drawer(parameters, doc, exclusions)
    }

    private class Drawer(
        parameters: PageDrawerParameters,
        document: PDDocument,
        private val exclusions: ImportSession.Exclusions
    ) : PageDrawer(parameters) {
        private val hidden = HiddenContentTracker(document)
        private var pathCounter = 0
        private var symbolCounter = 0

        /** Whether the painting operation about to happen must be skipped. Also numbers it, like the extractor. */
        private fun skipPath(): Boolean {
            if (hidden.isHidden) return false
            return pathCounter++ in exclusions.pathIds
        }

        private fun skip(paint: () -> Unit) {
            if (skipPath()) linePath.reset() else paint()
        }

        override fun strokePath() = skip { super.strokePath() }
        override fun fillPath(windingRule: Int) = skip { super.fillPath(windingRule) }
        override fun fillAndStrokePath(windingRule: Int) = skip { super.fillAndStrokePath(windingRule) }

        private fun skipSymbol(form: PDFormXObject): Boolean {
            if (hidden.isHidden || form.bBox == null) return false
            return symbolCounter++ in exclusions.symbolIds
        }

        override fun showForm(form: PDFormXObject) {
            if (!skipSymbol(form)) super.showForm(form)
        }

        override fun showTransparencyGroup(form: PDTransparencyGroup) {
            if (!skipSymbol(form)) super.showTransparencyGroup(form)
        }

        override fun showFontGlyph(textRenderingMatrix: Matrix, font: PDFont, code: Int, displacement: Vector) {
            val x = textRenderingMatrix.translateX.toDouble()
            val y = textRenderingMatrix.translateY.toDouble()
            val excluded = exclusions.textBounds.any { bounds ->
                val margin = bounds.height * 0.5
                x in (bounds.minX - margin)..(bounds.maxX + margin) && y in (bounds.minY - margin)..(bounds.maxY + margin)
            }
            if (!excluded) super.showFontGlyph(textRenderingMatrix, font, code, displacement)
        }

        override fun beginMarkedContentSequence(tag: COSName?, properties: COSDictionary?) {
            hidden.begin(tag, properties)
            super.beginMarkedContentSequence(tag, properties)
        }

        override fun endMarkedContentSequence() {
            hidden.end()
            super.endMarkedContentSequence()
        }
    }
}
