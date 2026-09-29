package org.escalaralcoiaicomtat.app.topo.importer

import java.awt.geom.Rectangle2D
import java.io.Closeable
import java.io.File
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument

/**
 * An Adobe Illustrator file saved with PDF compatibility (the default), read through its PDF part.
 * Each page of the PDF is one artboard.
 */
class AiDocument private constructor(internal val document: PDDocument) : Closeable {
    companion object {
        fun open(file: File): AiDocument = AiDocument(Loader.loadPDF(file))
    }

    val artboardCount: Int get() = document.numberOfPages

    /** Extracts everything drawn on the artboard with the given [index] (0-based). */
    fun artboard(index: Int): Artboard {
        val page = document.getPage(index)
        val extractor = ContentExtractor(document, page).apply { processPage(page) }
        val text = TextExtractor(page).apply {
            startPage = index + 1
            endPage = index + 1
            getText(document)
        }
        val box = page.cropBox
        return Artboard(
            index = index,
            bounds = Rectangle2D.Double(
                box.lowerLeftX.toDouble(), box.lowerLeftY.toDouble(), box.width.toDouble(), box.height.toDouble()
            ),
            paths = extractor.paths,
            images = extractor.images,
            symbols = extractor.symbols,
            texts = text.texts
        )
    }

    override fun close() = document.close()
}
