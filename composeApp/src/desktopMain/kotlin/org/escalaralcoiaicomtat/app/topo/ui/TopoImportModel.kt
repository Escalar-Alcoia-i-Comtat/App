package org.escalaralcoiaicomtat.app.topo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import io.github.aakira.napier.Napier
import java.awt.geom.Rectangle2D
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.escalaralcoiaicomtat.app.data.Sector
import org.escalaralcoiaicomtat.app.database.DatabaseInterface
import org.escalaralcoiaicomtat.app.network.AdminBackend
import org.escalaralcoiaicomtat.app.topo.importer.AiDocument
import org.escalaralcoiaicomtat.app.topo.importer.Artboard
import org.escalaralcoiaicomtat.app.topo.importer.BackgroundBaker
import org.escalaralcoiaicomtat.app.topo.importer.ImportSession
import org.escalaralcoiaicomtat.app.topo.importer.LineCandidate
import org.escalaralcoiaicomtat.app.topo.importer.SectorRoute
import org.escalaralcoiaicomtat.app.topo.importer.TopoSuggester
import org.escalaralcoiaicomtat.common.topo.Topo

/**
 * State of the topo import screen: the opened file, the chosen artboard and photo, and the import session the admin
 * corrects before saving.
 */
class TopoImportModel(
    private val sector: Sector,
    private val scope: CoroutineScope,
    /** Loads the sector's routes. Uses the local database by default. */
    private val loadRoutes: suspend () -> List<SectorRoute> = {
        DatabaseInterface.paths().getByParentId(sector.id)
            .map { SectorRoute(it.id.toInt(), it.sketchId, it.displayName, it.grade?.name) }
    }
) {
    sealed interface Status {
        data object Idle : Status
        data object Loading : Status
        data object NotPdfCompatible : Status
        data class Failed(val message: String) : Status
        data object Ready : Status
        data class Saving(val progress: Float?) : Status
        data object Saved : Status
    }

    var status by mutableStateOf<Status>(Status.Idle)
        private set

    var file by mutableStateOf<File?>(null)
        private set
    var artboardCount by mutableIntStateOf(0)
        private set
    var artboardIndex by mutableIntStateOf(0)
        private set
    var artboard by mutableStateOf<Artboard?>(null)
        private set

    /** Index of the photo the topo covers, or -1 for the whole artboard. */
    var photoIndex by mutableIntStateOf(-1)
        private set
    var session by mutableStateOf<ImportSession?>(null)
        private set

    /** The artboard region as drawn in the file. */
    var original by mutableStateOf<ImageBitmap?>(null)
        private set

    /** The region without what the topo draws, rendered on demand. */
    var background by mutableStateOf<ImageBitmap?>(null)
        private set
    var showPreview by mutableStateOf(false)
        private set

    var selectedLine by mutableStateOf<LineCandidate?>(null)

    /** Where route numbers and grades go: where they are in the drawing, or placed by the server. */
    var labelPositions by mutableStateOf(ImportSession.LabelPositions.FROM_DRAWING)

    /** Bumped when the session's objects change, since they aren't observable themselves. */
    var revision by mutableIntStateOf(0)
        private set

    var routes by mutableStateOf<List<SectorRoute>>(emptyList())
        private set

    private var document: AiDocument? = null
    private var job: Job? = null

    val region: Rectangle2D?
        get() {
            val artboard = artboard ?: return null
            return artboard.images.getOrNull(photoIndex)?.bounds ?: artboard.bounds
        }

    private val pixelsPerPoint: Double? get() = artboard?.images?.getOrNull(photoIndex)?.pixelsPerPoint

    fun open(file: File) {
        close()
        this.file = file
        status = Status.Loading
        job = scope.launch {
            try {
                routes = loadRoutes().sortedBy { it.sketchId }
                val opened = withContext(Dispatchers.IO) { AiDocument.open(file) }
                document = opened
                artboardCount = opened.artboardCount
                loadArtboard(0)
            } catch (e: Exception) {
                Napier.e(e) { "Could not open $file" }
                status = Status.Failed(e.message ?: e.toString())
            }
        }
    }

    fun selectArtboard(index: Int) {
        job?.cancel()
        job = scope.launch { loadArtboard(index) }
    }

    fun selectPhoto(index: Int) {
        job?.cancel()
        photoIndex = index
        job = scope.launch { suggest() }
    }

    private suspend fun loadArtboard(index: Int) {
        val document = document ?: return
        status = Status.Loading
        artboardIndex = index
        val extracted = withContext(Dispatchers.IO) { document.artboard(index) }
        artboard = extracted
        if (extracted.paths.isEmpty() && extracted.images.isEmpty() && extracted.texts.isEmpty()) {
            status = Status.NotPdfCompatible
            return
        }
        // The biggest photo is the most likely topo
        photoIndex = extracted.images.indices.maxByOrNull { extracted.images[it].bounds.let { b -> b.width * b.height } } ?: -1
        suggest()
    }

    private suspend fun suggest() {
        val document = document ?: return
        val artboard = artboard ?: return
        val region = region ?: return
        status = Status.Loading
        showPreview = false
        background = null
        selectedLine = null
        val result = withContext(Dispatchers.IO) {
            val suggested = TopoSuggester(artboard, region, routes).suggest()
            val image = BackgroundBaker(document, artboardIndex, ImportSession.Exclusions(emptySet(), emptySet(), emptyList()))
                .render(region, pixelsPerPoint)
            suggested to image.toComposeImageBitmap()
        }
        session = result.first
        original = result.second
        revision++
        status = Status.Ready
    }

    /** Assigns [line] to the route with [pathId], or leaves it unassigned (null). Other lines keep their routes. */
    fun assign(line: LineCandidate, pathId: Int?) {
        line.pathId = pathId
        line.ignored = false
        changed()
    }

    fun ignore(line: LineCandidate) {
        line.pathId = null
        line.ignored = true
        changed()
    }

    /** Draws the copyright in [corner], and shows it in the preview. */
    fun selectCopyrightCorner(corner: Topo.Corner) {
        session?.copyrightCorner = corner
        revision++
        togglePreview(true)
    }

    private fun changed() {
        revision++
        background = null
        if (showPreview) togglePreview(true)
    }

    fun togglePreview(show: Boolean = !showPreview) {
        showPreview = show
        if (!show || background != null) return
        val document = document ?: return
        val session = session ?: return
        val region = region ?: return
        scope.launch {
            val rendered = withContext(Dispatchers.IO) {
                BackgroundBaker(document, artboardIndex, session.exclusions()).render(region, pixelsPerPoint)
            }
            background = rendered.toComposeImageBitmap()
        }
    }

    fun save() {
        val document = document ?: return
        val session = session ?: return
        val region = region ?: return
        status = Status.Saving(null)
        scope.launch {
            try {
                val (topo, png) = withContext(Dispatchers.IO) {
                    val image = BackgroundBaker(document, artboardIndex, session.exclusions()).render(region, pixelsPerPoint)
                    val bytes = ByteArrayOutputStream().use { output ->
                        ImageIO.write(image, "png", output)
                        output.toByteArray()
                    }
                    session.toTopo(image.width, image.height, labelPositions) to bytes
                }
                val problems = topo.validate()
                check(problems.isEmpty()) { problems.joinToString("; ") }
                AdminBackend.patchTopo(sector, topo, png) { current, total ->
                    status = Status.Saving(if (total > 0) current.toFloat() / total else null)
                }
                status = Status.Saved
            } catch (e: Exception) {
                Napier.e(e) { "Could not save the topo" }
                status = Status.Failed(e.message ?: e.toString())
            }
        }
    }

    fun close() {
        job?.cancel()
        document?.close()
        document = null
        session = null
        artboard = null
        original = null
        background = null
    }
}
