package org.escalaralcoiaicomtat.app.topo.importer

import java.io.File
import javax.imageio.ImageIO
import kotlin.system.exitProcess
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.escalaralcoiaicomtat.common.topo.Topo

/**
 * Imports Illustrator topos from the command line, without the app or the database. Used to try the importer, and the
 * server's renderer with its output (`./gradlew renderTopo` in the backend).
 *
 * Usage: `./gradlew :composeApp:importTopo -Pai=<file.ai or directory> -Pout=<output directory> [-Pimages=false]
 * [-Ppositions=automatic]`
 *
 * With `-Pimages=false`, backgrounds aren't rendered, which is much faster for checking many files.
 * With `-Ppositions=automatic`, route numbers and grades aren't placed where they are in the drawing, but by the
 * server (see [ImportSession.LabelPositions]).
 *
 * For each file, writes into `<out>/<file name>/`:
 * - `topo.json`: the suggested topo;
 * - `background.png`: the artboard without what the topo draws;
 * - `routes.json`: the route numbers and grades read from the drawing, standing in for the sector's routes;
 * - `report.txt`: what was found, and the problems to review.
 *
 * With a directory, it also writes `<out>/summary.csv` with one line per file.
 *
 * Without a database, each route's ID is its number in the drawing. Lines without a number get IDs from 1000.
 */
fun main(args: Array<String>) {
    if (args.size < 2) {
        System.err.println("Usage: importTopo <file.ai or directory> <output directory>")
        exitProcess(1)
    }
    val input = File(args[0])
    val output = File(args[1]).apply { mkdirs() }
    val images = args.getOrNull(2)?.toBooleanStrictOrNull() ?: true
    val positions = when (args.getOrNull(3)?.lowercase()) {
        null, "", "drawing" -> ImportSession.LabelPositions.FROM_DRAWING
        "automatic" -> ImportSession.LabelPositions.AUTOMATIC
        else -> {
            System.err.println("Unknown positions \"${args[3]}\", use \"drawing\" or \"automatic\"")
            exitProcess(1)
        }
    }
    val files = if (input.isDirectory) {
        input.listFiles { file -> file.extension.equals("ai", true) }.orEmpty().sortedBy { it.name }
    } else {
        listOf(input)
    }

    val summary = mutableListOf("file,status,artboards,photos,lines,numbered,bolts,anchors,problems")
    for ((index, file) in files.withIndex()) {
        print("[${index + 1}/${files.size}] ${file.name}... ")
        val line = try {
            val result = ImportTopoCli.import(file, File(output, file.nameWithoutExtension), images, positions)
            println(result.status)
            result.csv(file.name)
        } catch (e: Exception) {
            println("error: ${e.message}")
            "\"${file.name}\",error: ${e.message?.replace("\"", "'")},,,,,,,"
        }
        summary += line
    }
    if (input.isDirectory) File(output, "summary.csv").writeText(summary.joinToString("\n"))
}

object ImportTopoCli {
    /** Stand-in for a route of the sector, with the data the renderer needs. */
    @Serializable
    data class RouteData(val pathId: Int, val sketchId: Int, val grade: String?)

    class Result(
        val status: String,
        val artboards: Int = 0,
        val photos: Int = 0,
        val lines: Int = 0,
        val numbered: Int = 0,
        val bolts: Int = 0,
        val anchors: Int = 0,
        val problems: List<String> = emptyList()
    ) {
        fun csv(name: String) = listOf(
            "\"$name\"", status, artboards, photos, lines, numbered, bolts, anchors, "\"${problems.joinToString("; ")}\""
        ).joinToString(",")
    }

    private val json = Json { prettyPrint = true }

    /** Converts a grade as written on topos ("7b+", "5º", "A2", "¿?") to the name of the grade in the database. */
    fun gradeName(text: String): String? {
        val grade = text.trim().replace("º", "")
        if (grade == "¿?") return "UNKNOWN"
        if (grade.equals("Ae", true)) return "A_EQUIPPED"
        Regex("""^A([0-5])(\+?)$""").matchEntire(grade)?.let { match ->
            return "A${match.groupValues[1]}" + if (match.groupValues[2] == "+") "_PLUS" else ""
        }
        Regex("""^([1-9])([abcABC]?)(\+?)$""").matchEntire(grade)?.let { match ->
            val (number, letter, plus) = match.destructured
            return "G$number${letter.uppercase()}" + if (plus == "+") "_PLUS" else ""
        }
        return null
    }

    fun import(
        file: File,
        output: File,
        images: Boolean = true,
        positions: ImportSession.LabelPositions = ImportSession.LabelPositions.FROM_DRAWING
    ): Result {
        AiDocument.open(file).use { document ->
            val artboard = document.artboard(0)
            if (artboard.paths.isEmpty() && artboard.images.isEmpty() && artboard.texts.isEmpty()) {
                return Result("not PDF compatible", artboards = document.artboardCount)
            }

            // The biggest photo is the topo. Without photos, the whole artboard is.
            val photo = artboard.images.maxByOrNull { it.bounds.width * it.bounds.height }
            val region = photo?.bounds ?: artboard.bounds
            val routes = (1..999).map { SectorRoute(it, it.toUInt(), "$it", null) }
            val session = TopoSuggester(artboard, region, routes).suggest()

            // Lines without a number still get drawn, with their own IDs
            session.lines.filter { it.pathId == null }.forEach { it.pathId = 1000 + it.id }

            output.mkdirs()
            val (width, height) = if (images) {
                val background = BackgroundBaker(document, 0, session.exclusions()).render(region, photo?.pixelsPerPoint)
                ImageIO.write(background, "png", File(output, "background.png"))
                background.width to background.height
            } else {
                val scale = photo?.pixelsPerPoint ?: (BackgroundBaker.DEFAULT_WIDTH / region.width)
                (region.width * scale).toInt() to (region.height * scale).toInt()
            }
            val topo = session.toTopo(width, height, positions)
            File(output, "topo.json").writeText(json.encodeToString(Topo.serializer(), topo))

            val grades = session.texts.entries.mapNotNull { (text, role) ->
                (role as? TextRole.Grade)?.let { it.line.pathId to gradeName(text.text) }
            }.toMap()
            val routeData = topo.routes.map { route ->
                RouteData(route.pathId, route.pathId, grades[route.pathId])
            }
            File(output, "routes.json").writeText(json.encodeToString(ListSerializer(RouteData.serializer()), routeData))

            val problems = topo.validate() + session.problems().filter { "has no line" !in it }
            val report = buildString {
                appendLine("File: ${file.name}")
                appendLine("Artboards: ${document.artboardCount} (imported the first)")
                appendLine("Photos on the artboard: ${artboard.images.size}")
                appendLine("Background: ${width}x$height")
                appendLine("Lines: ${session.lines.size}, numbered: ${session.lines.count { (it.pathId ?: 0) < 1000 }}")
                for (line in session.lines) {
                    appendLine("  route ${line.pathId}: ${line.pieces.size} piece(s), grade ${grades[line.pathId] ?: "?"}")
                }
                appendLine("Anchors: ${session.nodes.count { it.anchorSymbol != null }}, bolts: ${session.bolts.size}")
                appendLine("Texts:")
                for ((text, role) in session.texts) appendLine("  \"${text.text}\": ${role::class.simpleName}")
                if (problems.isNotEmpty()) appendLine("Problems:\n" + problems.joinToString("\n") { "  $it" })
            }
            File(output, "report.txt").writeText(report)

            return Result(
                status = "ok",
                artboards = document.artboardCount,
                photos = artboard.images.size,
                lines = session.lines.size,
                numbered = session.lines.count { (it.pathId ?: 0) < 1000 },
                bolts = session.bolts.size,
                anchors = session.nodes.count { it.anchorSymbol != null },
                problems = problems
            )
        }
    }
}
