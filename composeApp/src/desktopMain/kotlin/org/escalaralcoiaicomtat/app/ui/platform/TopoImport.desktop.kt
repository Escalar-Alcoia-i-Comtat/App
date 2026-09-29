package org.escalaralcoiaicomtat.app.ui.platform

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import escalaralcoiaicomtat.composeapp.generated.resources.*
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.dialogs.FileKitMode
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.openFilePicker
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.time.Year
import kotlin.math.min
import kotlinx.coroutines.launch
import org.escalaralcoiaicomtat.app.data.Sector
import org.escalaralcoiaicomtat.app.topo.importer.ImportSession
import org.escalaralcoiaicomtat.app.topo.importer.LineCandidate
import org.escalaralcoiaicomtat.app.topo.importer.SectorRoute
import org.escalaralcoiaicomtat.app.topo.ui.TopoImportModel
import org.escalaralcoiaicomtat.common.topo.Topo
import org.jetbrains.compose.resources.stringResource

@Composable
actual fun TopoImportButton(sector: Sector, enabled: Boolean, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = modifier) {
        Text(stringResource(Res.string.topo_import_button))
    }
    if (open) {
        TopoImportWindow(sector, onClose = { open = false })
    }
}

@Composable
private fun TopoImportWindow(sector: Sector, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val model = remember(sector.id) { TopoImportModel(sector, scope) }
    DisposableEffect(model) { onDispose { model.close() } }

    DialogWindow(
        onCloseRequest = onClose,
        state = rememberDialogState(size = DpSize(1400.dp, 900.dp)),
        title = "${stringResource(Res.string.topo_import_title)} · ${sector.displayName}"
    ) {
        TopoImportContent(model, onClose)
    }
}

/** The import screen: the drawing on the left, and the assignments on the right. */
@Composable
internal fun TopoImportContent(model: TopoImportModel, onClose: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Row(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).fillMaxHeight().padding(8.dp), contentAlignment = Alignment.Center) {
                TopoCanvas(model)
            }
            Column(
                modifier = Modifier.width(380.dp).fillMaxHeight().padding(12.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SidePanel(model, onClose)
            }
        }
    }
}

/** Converts page coordinates to the displayed image, which is fitted inside the available space. */
private class Projection(region: Rectangle2D, width: Float, height: Float) {
    private val scale = min(width / region.width.toFloat(), height / region.height.toFloat())
    private val left = (width - region.width.toFloat() * scale) / 2
    private val top = (height - region.height.toFloat() * scale) / 2
    private val minX = region.minX
    private val maxY = region.maxY

    /** Where the image is displayed. */
    val image = Rect(left, top, left + region.width.toFloat() * scale, top + region.height.toFloat() * scale)

    fun project(point: Point2D) = Offset(
        left + ((point.x - minX).toFloat() * scale),
        top + ((maxY - point.y).toFloat() * scale)
    )
}

private fun lineColor(line: LineCandidate) = Color(0xFF000000 or line.color.toLong())

// Sizes relative to the image width, as the server draws the copyright
private const val COPYRIGHT_SIZE = 0.016f
private const val COPYRIGHT_MARGIN = 0.015f
private const val TEXT_OUTLINE = 0.003f

/** Draws the copyright the server generates in [corner] of [image], with the year the preview is shown. */
private fun DrawScope.drawCopyright(textMeasurer: TextMeasurer, image: Rect, corner: Topo.Corner) {
    val layout = textMeasurer.measure(
        text = Topo.Copyright.text(Year.now().value),
        style = TextStyle(fontSize = (image.width * COPYRIGHT_SIZE).toDp().toSp(), fontWeight = FontWeight.Medium)
    )
    val margin = image.width * COPYRIGHT_MARGIN
    val left = corner == Topo.Corner.TOP_LEFT || corner == Topo.Corner.BOTTOM_LEFT
    val top = corner == Topo.Corner.TOP_LEFT || corner == Topo.Corner.TOP_RIGHT
    val position = Offset(
        x = if (left) image.left + margin else image.right - margin - layout.size.width,
        y = if (top) image.top + margin else image.bottom - margin - layout.size.height
    )
    val outline = Stroke(image.width * TEXT_OUTLINE * 2, join = StrokeJoin.Round)
    drawText(layout, color = Color(0xFF1E1C20), topLeft = position, drawStyle = outline)
    drawText(layout, color = Color.White, topLeft = position)
}

@Composable
private fun TopoCanvas(model: TopoImportModel) {
    val region = model.region
    val image = if (model.showPreview) model.background else model.original
    val session = model.session
    when {
        model.status == TopoImportModel.Status.Loading -> CircularProgressIndicator()
        region == null || image == null || session == null -> Text(
            text = stringResource(Res.string.topo_import_hint),
            style = MaterialTheme.typography.bodyLarge
        )
        else -> BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
            // Read the revision so the overlay is redrawn when assignments change
            val revision = model.revision
            val textMeasurer = rememberTextMeasurer()
            Canvas(
                modifier = Modifier.fillMaxSize().pointerInput(session, revision) {
                    detectTapGestures { tap ->
                        val projection = Projection(region, size.width.toFloat(), size.height.toFloat())
                        model.selectedLine = session.lines.minByOrNull { line ->
                            line.pieces.flatMap { it.samples() }.minOf { (projection.project(it) - tap).getDistance() }
                        }?.takeIf { line ->
                            line.pieces.flatMap { it.samples() }.minOf { (projection.project(it) - tap).getDistance() } < 16.dp.toPx()
                        }
                    }
                }
            ) {
                check(revision >= 0)
                val projection = Projection(region, size.width, size.height)
                for (line in session.lines) {
                    // In the preview, only assigned lines are drawn, on top of the clean background
                    if (model.showPreview && (line.ignored || line.pathId == null)) continue
                    val path = Path()
                    line.pieces.flatMap { it.samples() }.forEachIndexed { index, point ->
                        val offset = projection.project(point)
                        if (index == 0) path.moveTo(offset.x, offset.y) else path.lineTo(offset.x, offset.y)
                    }
                    val selected = line == model.selectedLine
                    val (color, width, effect) = when {
                        line.ignored -> Triple(Color.Gray, 2.dp.toPx(), null)
                        line.pathId == null -> Triple(Color(0xFFFFB300), 3.dp.toPx(), PathEffect.dashPathEffect(floatArrayOf(12f, 8f)))
                        else -> Triple(lineColor(line), 4.dp.toPx(), null)
                    }
                    if (selected) drawPath(path, Color.White, style = Stroke(width + 6.dp.toPx(), cap = StrokeCap.Round))
                    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, pathEffect = effect))
                }
                for (bolt in session.bolts) {
                    if (bolt.line?.let { it.ignored || it.pathId == null } != false) continue
                    drawCircle(Color.White, radius = 3.dp.toPx(), center = projection.project(bolt.position))
                }
                for (node in session.nodes.filter { it.anchorSymbol != null }) {
                    drawCircle(Color.Black, radius = 6.dp.toPx(), center = projection.project(node.position), style = Stroke(2.dp.toPx()))
                }
                if (model.showPreview) drawCopyright(textMeasurer, projection.image, session.copyrightCorner)
            }
        }
    }
}

@Composable
private fun SidePanel(model: TopoImportModel, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val status = model.status

    Text(stringResource(Res.string.topo_import_title), style = MaterialTheme.typography.titleLarge)
    Button(
        onClick = {
            scope.launch {
                val picked = FileKit.openFilePicker(FileKitType.File(listOf("ai")), mode = FileKitMode.Single) ?: return@launch
                model.open(picked.file)
            }
        },
        enabled = status !is TopoImportModel.Status.Saving,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(model.file?.name ?: stringResource(Res.string.topo_import_pick), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

    when (status) {
        TopoImportModel.Status.NotPdfCompatible -> ErrorCard(stringResource(Res.string.topo_import_not_pdf))
        is TopoImportModel.Status.Failed -> ErrorCard(stringResource(Res.string.topo_import_error, status.message))
        TopoImportModel.Status.Saved -> Card(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(Res.string.topo_import_saved), modifier = Modifier.padding(12.dp))
        }
        else -> {}
    }

    val artboard = model.artboard
    if (model.artboardCount > 1) {
        ChipRow((0 until model.artboardCount).map { stringResource(Res.string.topo_import_artboard, it + 1) }, model.artboardIndex) {
            model.selectArtboard(it)
        }
    }
    if (artboard != null && artboard.images.size > 1) {
        val labels = artboard.images.mapIndexed { index, image ->
            stringResource(Res.string.topo_import_photo, index + 1, image.pixelWidth, image.pixelHeight)
        } + stringResource(Res.string.topo_import_whole_artboard)
        val selected = if (model.photoIndex < 0) labels.lastIndex else model.photoIndex
        ChipRow(labels, selected) { model.selectPhoto(if (it == labels.lastIndex) -1 else it) }
    }

    val session = model.session ?: return
    // Read the revision so the panel is recomposed when assignments change
    val revision = model.revision
    check(revision >= 0)

    val problems = session.problems()
    if (problems.isNotEmpty()) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(stringResource(Res.string.topo_import_problems), style = MaterialTheme.typography.titleSmall)
                problems.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }

    Text(stringResource(Res.string.topo_import_hint), style = MaterialTheme.typography.bodySmall)

    Text(stringResource(Res.string.topo_import_lines), style = MaterialTheme.typography.titleMedium)
    for (line in session.lines) {
        LineRow(line, model.routes, selected = line == model.selectedLine, onSelect = { model.selectedLine = line }, model = model)
    }

    HorizontalDivider()
    Text(stringResource(Res.string.topo_import_routes), style = MaterialTheme.typography.titleMedium)
    for (route in model.routes) {
        val lines = session.lines.filter { it.pathId == route.pathId && !it.ignored }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("${route.sketchId}. ${route.displayName}", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = if (lines.isEmpty()) {
                    stringResource(Res.string.topo_import_route_missing)
                } else {
                    lines.joinToString { "L${it.id + 1}" }
                },
                color = if (lines.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    HorizontalDivider()
    Text(stringResource(Res.string.topo_import_positions), style = MaterialTheme.typography.titleMedium)
    ChipRow(
        listOf(stringResource(Res.string.topo_import_positions_drawing), stringResource(Res.string.topo_import_positions_automatic)),
        if (model.labelPositions == ImportSession.LabelPositions.AUTOMATIC) 1 else 0
    ) {
        model.labelPositions = if (it == 1) ImportSession.LabelPositions.AUTOMATIC else ImportSession.LabelPositions.FROM_DRAWING
    }
    Text(
        stringResource(
            if (model.labelPositions == ImportSession.LabelPositions.AUTOMATIC) {
                Res.string.topo_import_positions_automatic_hint
            } else {
                Res.string.topo_import_positions_drawing_hint
            }
        ),
        style = MaterialTheme.typography.bodySmall
    )

    HorizontalDivider()
    Text(stringResource(Res.string.topo_import_copyright), style = MaterialTheme.typography.titleMedium)
    val corners = listOf(
        Topo.Corner.TOP_LEFT to stringResource(Res.string.topo_import_copyright_top_left),
        Topo.Corner.TOP_RIGHT to stringResource(Res.string.topo_import_copyright_top_right),
        Topo.Corner.BOTTOM_LEFT to stringResource(Res.string.topo_import_copyright_bottom_left),
        Topo.Corner.BOTTOM_RIGHT to stringResource(Res.string.topo_import_copyright_bottom_right)
    )
    // Laid out like the corners they stand for
    for (row in corners.chunked(2)) {
        ChipRow(row.map { it.second }, row.indexOfFirst { it.first == session.copyrightCorner }) {
            model.selectCopyrightCorner(row[it].first)
        }
    }
    Text(stringResource(Res.string.topo_import_copyright_hint), style = MaterialTheme.typography.bodySmall)

    HorizontalDivider()
    ChipRow(
        listOf(stringResource(Res.string.topo_import_show_original), stringResource(Res.string.topo_import_show_preview)),
        if (model.showPreview) 1 else 0
    ) { model.togglePreview(it == 1) }

    if (status is TopoImportModel.Status.Saving) {
        Text(stringResource(Res.string.topo_import_saving))
        status.progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
            ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        TextButton(onClick = onClose) { Text(stringResource(Res.string.topo_import_cancel)) }
        Spacer(Modifier.weight(1f))
        Button(
            onClick = { model.save() },
            enabled = status == TopoImportModel.Status.Ready && session.lines.any { it.pathId != null && !it.ignored }
        ) {
            Text(stringResource(Res.string.topo_import_save))
        }
    }
}

@Composable
private fun LineRow(
    line: LineCandidate,
    routes: List<SectorRoute>,
    selected: Boolean,
    onSelect: () -> Unit,
    model: TopoImportModel
) {
    var expanded by remember { mutableStateOf(false) }
    val route = routes.find { it.pathId == line.pathId }
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant
        ),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
            Box(modifier = Modifier.size(14.dp).background(lineColor(line), CircleShape))
            Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(stringResource(Res.string.topo_import_line, line.id + 1), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(Res.string.topo_import_line_pieces, line.pieces.size),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Box {
                TextButton(onClick = { expanded = true; onSelect() }) {
                    Text(
                        text = when {
                            line.ignored -> stringResource(Res.string.topo_import_ignore)
                            route != null -> "${route.sketchId}. ${route.displayName}"
                            else -> stringResource(Res.string.topo_import_unassigned)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(150.dp)
                    )
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.topo_import_unassigned)) },
                        onClick = { model.assign(line, null); expanded = false }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.topo_import_ignore)) },
                        onClick = { model.ignore(line); expanded = false }
                    )
                    for (option in routes) {
                        DropdownMenuItem(
                            text = { Text("${option.sketchId}. ${option.displayName}" + (option.grade?.let { " ($it)" } ?: "")) },
                            onClick = { model.assign(line, option.pathId); expanded = false }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChipRow(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        labels.forEachIndexed { index, label ->
            FilterChip(selected = index == selected, onClick = { onSelect(index) }, label = { Text(label, maxLines = 1) })
        }
    }
}

@Composable
private fun ErrorCard(message: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
            Icon(Icons.Default.Warning, contentDescription = null)
            Text(message, modifier = Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
