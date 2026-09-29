package topo

import java.awt.Color
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.escalaralcoiaicomtat.common.topo.Topo
import org.escalaralcoiaicomtat.app.topo.importer.AiDocument
import org.escalaralcoiaicomtat.app.topo.importer.BackgroundBaker
import org.escalaralcoiaicomtat.app.topo.importer.ImportSession
import org.escalaralcoiaicomtat.app.topo.importer.ImportTopoCli
import org.escalaralcoiaicomtat.app.topo.importer.SectorRoute
import org.escalaralcoiaicomtat.app.topo.importer.TextRole
import org.escalaralcoiaicomtat.app.topo.importer.TopoSuggester

class TestTopoImporter {
    private fun fixture(): File = File(TestTopoImporter::class.java.getResource("/topos/uixola-albondiguilla.ai")!!.toURI())

    /** The routes of the Uixola Albondiguilla sector, as they would come from the database. */
    private val routes = listOf(
        SectorRoute(11, 1U, "Route 1", "G7B_PLUS"),
        SectorRoute(12, 2U, "Route 2", "G7B"),
        SectorRoute(13, 3U, "Route 3", "G6C_PLUS"),
        SectorRoute(14, 4U, "Route 4", "G6B_PLUS")
    )

    private fun <T> withSession(block: (AiDocument, ImportSession) -> T): T = AiDocument.open(fixture()).use { document ->
        val artboard = document.artboard(0)
        val photo = artboard.images.single()
        block(document, TopoSuggester(artboard, photo.bounds, routes).suggest())
    }

    @Test
    fun `test extraction`() {
        AiDocument.open(fixture()).use { document ->
            assertEquals(2, document.artboardCount)
            val artboard = document.artboard(0)
            val photo = artboard.images.single()
            assertEquals(1299, photo.pixelWidth)
            assertEquals(1535, photo.pixelHeight)
            // The two anchor symbols
            assertEquals(2, artboard.symbols.size)
            // Texts split into words, with the copyright's words separate
            val texts = artboard.texts.map { it.text }
            assertTrue(texts.containsAll(listOf("1", "2", "3", "4", "7b+", "7b", "6c+", "6b+", "EscalarAlcoiaiComtat")), texts.toString())
            assertTrue(artboard.texts.all { it.font != null })
        }
    }

    @Test
    fun `test suggestions`() = withSession { _, session ->
        // One line per route, each matched to its route by the number at its start
        assertEquals(listOf(11, 12, 13, 14), session.lines.mapNotNull { it.pathId }.sorted())
        assertTrue(session.lines.all { it.numberAt != null && it.gradeAt != null })
        // Routes 1-2 and 3-4 share an anchor
        assertEquals(2, session.nodes.count { it.anchorSymbol != null })
        assertEquals(2, session.lines.map { it.endNode }.distinct().size)
        // Every text found a role
        assertTrue(session.texts.values.none { it == TextRole.Unassigned }, session.texts.toString())
        assertTrue(session.problems().isEmpty(), session.problems().toString())
    }

    @Test
    fun `test topo`() = withSession { _, session ->
        val topo = session.toTopo(1299, 1535)
        assertTrue(topo.validate().isEmpty(), topo.validate().toString())
        assertEquals(setOf(11, 12, 13, 14), topo.routes.map { it.pathId }.toSet())
        assertEquals(4, topo.nodes.count { it.type == Topo.NodeType.START })
        assertEquals(2, topo.nodes.count { it.type == Topo.NodeType.ANCHOR })
        // Lines have dashed middles and solid ends
        assertTrue(topo.edges.any { it.style == Topo.EdgeStyle.DASHED })
        assertTrue(topo.edges.any { it.style == Topo.EdgeStyle.SOLID })

        // The copyright starts in the drawing's corner, and can be moved
        assertEquals(Topo.Copyright(Topo.Corner.BOTTOM_LEFT), topo.copyright)
        session.copyrightCorner = Topo.Corner.TOP_RIGHT
        assertEquals(Topo.Copyright(Topo.Corner.TOP_RIGHT), session.toTopo(1299, 1535).copyright)

        // Everything is within the image
        val points = topo.nodes.map { it.x to it.y } +
            topo.edges.flatMap { edge -> edge.curves.flatMap { listOf(it.c1, it.c2, it.end) } }.map { it.x to it.y }
        assertTrue(points.all { (x, y) -> x in 0.0..1.0 && y in 0.0..1.0 })
    }

    @Test
    fun `test label positions`() = withSession { _, session ->
        // From the drawing, every route keeps the position of its number and grade
        val fromDrawing = session.toTopo(1299, 1535, ImportSession.LabelPositions.FROM_DRAWING)
        assertTrue(fromDrawing.routes.all { it.numberAt != null && it.gradeAt != null })
        // Automatic positions aren't stored, so the server places them
        val automatic = session.toTopo(1299, 1535, ImportSession.LabelPositions.AUTOMATIC)
        assertTrue(automatic.routes.all { it.numberAt == null && it.gradeAt == null })
        assertTrue(automatic.validate().isEmpty())
    }

    @Test
    fun `test background baking removes the drawing`() = withSession { document, session ->
        val artboard = document.artboard(0)
        val photo = artboard.images.single()
        val topo = session.toTopo(1299, 1535)

        val clean = BackgroundBaker(document, 0, session.exclusions()).render(photo.bounds, photo.pixelsPerPoint)
        val original = BackgroundBaker(document, 0, ImportSession.Exclusions(emptySet(), emptySet(), emptyList()))
            .render(photo.bounds, photo.pixelsPerPoint)
        assertEquals(1299, clean.width)
        assertEquals(1535, clean.height)

        // Points on the dashed middle of each route's line
        val samples = topo.edges.filter { it.style == Topo.EdgeStyle.DASHED }.flatMap { edge -> edge.curves.map { it.end } }
        // The red and blue of the lines in this file. Only colours close to them count, since the rock itself can be
        // bright orange.
        val lineColors = listOf(Color(0xD30B1D), Color(0x008FC8))
        fun isRouteColor(color: Color): Boolean = lineColors.any { line ->
            val dr = color.red - line.red
            val dg = color.green - line.green
            val db = color.blue - line.blue
            dr * dr + dg * dg + db * db < 60 * 60
        }
        fun routeColoredAround(image: java.awt.image.BufferedImage, point: Topo.Point): Boolean {
            val cx = (point.x * image.width).toInt()
            val cy = (point.y * image.height).toInt()
            return (-3..3).any { dx ->
                (-3..3).any { dy ->
                    val x = (cx + dx).coerceIn(0, image.width - 1)
                    val y = (cy + dy).coerceIn(0, image.height - 1)
                    isRouteColor(Color(image.getRGB(x, y)))
                }
            }
        }
        val drawnInOriginal = samples.count { routeColoredAround(original, it) }
        val drawnInClean = samples.count { routeColoredAround(clean, it) }
        assertTrue(drawnInOriginal >= samples.size / 2, "The original should show the lines ($drawnInOriginal/${samples.size})")
        assertEquals(0, drawnInClean, "The clean background still shows lines")
    }

    @Test
    fun `test grade names`() {
        assertEquals("G7B_PLUS", ImportTopoCli.gradeName("7b+"))
        assertEquals("G6A", ImportTopoCli.gradeName("6a"))
        assertEquals("G5", ImportTopoCli.gradeName("5º"))
        assertEquals("G4_PLUS", ImportTopoCli.gradeName("4+"))
        assertEquals("A2_PLUS", ImportTopoCli.gradeName("A2+"))
        assertEquals("A_EQUIPPED", ImportTopoCli.gradeName("Ae"))
        assertEquals("UNKNOWN", ImportTopoCli.gradeName("¿?"))
        assertEquals(null, ImportTopoCli.gradeName("IV+"))
    }
}
