package io.github.theosmanyildirim.tuzion.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.theosmanyildirim.tuzion.R
import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import io.github.theosmanyildirim.tuzion.regional.RegionProject
import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput
import io.github.theosmanyildirim.tuzion.regional.RegionType
import io.github.theosmanyildirim.tuzion.regional.RegionHistory
import io.github.theosmanyildirim.tuzion.regional.RegionalEditor
import kotlin.math.roundToInt

private enum class EditorTool(val label: Int) {
    FRAME(R.string.framing), COLOR(R.string.fx_group_color), MOTION(R.string.editor_motion),
    PARTICLES(R.string.editor_particles), SETTINGS(R.string.advanced_settings), LEGACY(R.string.editor_legacy)
}

@Composable
internal fun FullPhotoEditor(item: LocalItem, photo: Bitmap?, loading: Boolean,
    project: RegionProject?, regional: RegionRenderInput, regionError: Boolean, regionDirty: Boolean,
    active: Boolean, busy: Boolean, paintBusy: Boolean, onClose: () -> Unit,
    onEdit: (LocalItem) -> Unit, onCommit: () -> Unit,
    onRegionChange: (RegionProject) -> Unit, onPaintBusy: (Boolean) -> Unit, onRetryRegion: () -> Unit) {
    var tool by rememberSaveable { mutableStateOf(EditorTool.FRAME) }
    var panelOpen by rememberSaveable { mutableStateOf(false) }
    var cropMode by rememberSaveable { mutableStateOf(false) }
    var landscape by rememberSaveable { mutableStateOf(false) }
    var scrub by rememberSaveable { mutableFloatStateOf(0f) }
    val config = LocalConfiguration.current
    val ratio = minOf(config.screenWidthDp, config.screenHeightDp).toFloat() /
        maxOf(config.screenWidthDp, config.screenHeightDp).coerceAtLeast(1)
    val aspect = if (landscape) 1f / ratio.coerceAtLeast(.3f) else ratio.coerceAtLeast(.3f)
    var playback by rememberSaveable { mutableStateOf(false) }
    val history = remember(item.uri) { RegionHistory() }
    val region = item.kind == "photo" && (tool == EditorTool.MOTION || tool == EditorTool.PARTICLES)
    val painting = region && !playback
    val locked = busy || paintBusy
    val fit = !cropMode || painting
    val tools = if (item.kind == "photo") EditorTool.entries.filter { it != EditorTool.LEGACY ||
        item.effects.legacyPresent || tool == EditorTool.LEGACY } else listOf(EditorTool.FRAME, EditorTool.SETTINGS)
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose, enabled = !locked) { Text(stringResource(R.string.editor_back)) }
            Column(Modifier.weight(1f)) {
                Text(itemName(item), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(if (active && !regionDirty) R.string.active_matches else R.string.draft_only),
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    val modes: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (region) {
                FilterChip(selected = painting, enabled = !locked, onClick = { playback = false },
                    label = { Text(stringResource(R.string.region_paint_mode)) })
                FilterChip(selected = playback, enabled = !locked && project != null && !regionError,
                    onClick = { playback = true }, label = { Text(stringResource(R.string.region_playback_mode)) })
            }
            if (!painting) {
                FilterChip(selected = fit, enabled = !locked, onClick = { cropMode = false },
                    label = { Text(stringResource(R.string.editor_source_fit)) })
                FilterChip(selected = !fit, enabled = !locked, onClick = { cropMode = true },
                    label = { Text(stringResource(R.string.editor_wallpaper_crop)) })
                FilterChip(selected = !landscape, enabled = !locked, onClick = { landscape = false },
                    label = { Text(stringResource(R.string.portrait)) })
                FilterChip(selected = landscape, enabled = !locked, onClick = { landscape = true },
                    label = { Text(stringResource(R.string.landscape)) })
            }
        }
    }
    val notices: @Composable () -> Unit = {
        if (item.kind == "photo") {
            if (regionError) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (project == null) R.string.region_load_error else R.string.region_save_error),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = onRetryRegion, enabled = !locked) { Text(stringResource(R.string.region_retry)) }
            } else if (regionDirty) Text(stringResource(R.string.region_unsaved),
                style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp))
            if (regional.overflowIds.isNotEmpty()) Text(stringResource(R.string.region_apply_overflow),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 8.dp))
        }
    }
    val workspace: @Composable (Modifier) -> Unit = { modifier ->
        BoxWithConstraints(modifier) {
            val sidePanel = maxWidth > maxHeight * 1.5f
            val panelModifier = if (sidePanel) Modifier.widthIn(max = minOf(maxWidth * .42f, 340.dp)).fillMaxHeight()
                else Modifier.fillMaxWidth().heightIn(max = maxHeight * .43f)
            val body: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier) {
                    val image = photo
                    if (image != null) {
                        val scene = item.effects.scene(if (fit) PhotoCrop() else PhotoCrop(
                            item.start, item.end, item.y, item.start, scrub))
                        if (painting && project == null) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                if (!regionError) CircularProgressIndicator()
                                else Text(stringResource(R.string.region_load_error), Modifier.padding(12.dp))
                            }
                        } else if (painting && project != null) {
                            RegionalEditor(image, project, onRegionChange,
                                Modifier.weight(1f).fillMaxWidth(),
                                preferredType = if (tool == EditorTool.MOTION) RegionType.MOTION else RegionType.EMITTER,
                                history = history, enabled = !busy && regionMatches(project, item.uri, image.width, image.height),
                                onBusyChanged = onPaintBusy)
                        } else {
                            PhotoWorkspace(image, item, aspect, fit, scene, regional,
                                showHandles = fit && tool == EditorTool.FRAME && item.kind == "photo",
                                showEffects = item.kind == "photo" && !painting &&
                                    (!fit || tool == EditorTool.COLOR || tool == EditorTool.LEGACY || playback && region),
                                enabled = !locked && !painting, onEdit = onEdit, onCommit = onCommit,
                                modifier = Modifier.weight(1f).fillMaxWidth())
                        }
                    } else {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            if (loading) CircularProgressIndicator()
                            else Text(stringResource(R.string.preview_missing), modifier = Modifier.padding(16.dp))
                        }
                    }
                    if (item.kind == "video") Text(stringResource(R.string.video_crop_later),
                        style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 12.dp))
                    else if (fit && tool == EditorTool.FRAME) Text(stringResource(R.string.editor_fit_hint),
                        style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 12.dp))
                    if (!fit) EditorSlider(R.string.scrub, scrub, !locked, { scrub = it }, {})
                }
            }
            val panel: @Composable () -> Unit = {
                if (panelOpen && !region) Surface(panelModifier, color = MaterialTheme.colorScheme.surfaceVariant,
                    tonalElevation = 2.dp) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp)) {
                        val enabled = !locked && photo != null
                        when (tool) {
                            EditorTool.FRAME -> {
                                EditorSlider(R.string.left_page, item.start, enabled,
                                    { onEdit(item.copy(start = minOf(it, item.end))) }, onCommit)
                                EditorSlider(R.string.right_page, item.end, enabled,
                                    { onEdit(item.copy(end = maxOf(it, item.start))) }, onCommit)
                                EditorSlider(R.string.vertical_anchor, item.y, enabled,
                                    { onEdit(item.copy(y = it)) }, onCommit)
                                Row {
                                    TextButton(enabled = enabled, onClick = {
                                        onEdit(item.copy(start = 0f, end = 1f, y = .5f)); onCommit()
                                    }) { Text(stringResource(R.string.full_scroll)) }
                                    TextButton(enabled = enabled, onClick = {
                                        onEdit(item.copy(start = .5f, end = .5f, y = .5f)); onCommit()
                                    }) { Text(stringResource(R.string.reset_crop)) }
                                }
                            }
                            EditorTool.COLOR -> PhotoEffectsEditor(item.effects, enabled,
                                { onEdit(item.copy(effects = it)) }, onCommit)
                            EditorTool.LEGACY -> LegacyEffectsPanel(item.effects, enabled,
                                { onEdit(item.copy(effects = it)) }, onCommit)
                            EditorTool.SETTINGS -> {
                                Text(stringResource(R.string.fps_title), style = MaterialTheme.typography.labelLarge)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(15, 30, 60).forEach { fps ->
                                        FilterChip(selected = item.fps == fps, enabled = !busy,
                                            onClick = { onEdit(item.copy(fps = fps)); onCommit() },
                                            label = { Text(stringResource(R.string.fps_value, fps)) })
                                    }
                                }
                                Text(stringResource(R.string.fps_hint), style = MaterialTheme.typography.bodySmall)
                            }
                            EditorTool.MOTION, EditorTool.PARTICLES -> Unit
                        }
                    }
                }
            }
            if (sidePanel) Row(Modifier.fillMaxSize()) { body(Modifier.weight(1f).fillMaxHeight()); panel() }
            else Column(Modifier.fillMaxSize()) { body(Modifier.weight(1f).fillMaxWidth()); panel() }
        }
    }
    val toolbar: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            tools.forEach { candidate ->
                FilterChip(selected = tool == candidate && (panelOpen || region), enabled = !locked,
                    onClick = {
                        onCommit()
                        panelOpen = !panelOpen || tool != candidate
                        tool = candidate
                        if (candidate == EditorTool.MOTION || candidate == EditorTool.PARTICLES) {
                            cropMode = false
                            playback = false
                            panelOpen = false
                        }
                    }, label = { Text(stringResource(candidate.label)) })
            }
            if (panelOpen && !region) TextButton(onClick = { onCommit(); panelOpen = false }) {
                Text(stringResource(R.string.editor_tools_close))
            }
        }
    }
    // On a landscape phone, use otherwise empty horizontal space for controls.
    // Keep the portrait layout and editing state unchanged.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight * 1.5f && maxWidth >= 500.dp) {
            val railWidth = minOf(280.dp, maxWidth * .37f)
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(railWidth).fillMaxHeight()
                    .verticalScroll(rememberScrollState())) {
                    header()
                    modes()
                    notices()
                    toolbar()
                }
                workspace(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                header()
                modes()
                notices()
                workspace(Modifier.weight(1f).fillMaxWidth())
                toolbar()
            }
        }
    }
}

@Composable
private fun EditorSlider(label: Int, value: Float, enabled: Boolean, onChange: (Float) -> Unit, onCommit: () -> Unit) {
    val name = stringResource(label)
    Text(stringResource(R.string.slider_value, name, (value * 100).roundToInt()),
        style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 6.dp))
    Slider(value = value, onValueChange = onChange, onValueChangeFinished = onCommit,
        enabled = enabled, modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
            .semantics { contentDescription = name })
}

/** Single source-sized viewport; fit and wallpaper crop never render duplicate photo surfaces. */
@Composable
private fun PhotoWorkspace(photo: Bitmap, item: LocalItem, aspect: Float, fit: Boolean,
    scene: io.github.theosmanyildirim.tuzion.graphics.PhotoScene, regional: RegionRenderInput,
    showHandles: Boolean, showEffects: Boolean, enabled: Boolean,
    onEdit: (LocalItem) -> Unit, onCommit: () -> Unit, modifier: Modifier = Modifier) {
    var zoom by remember(photo, fit) { mutableFloatStateOf(1f) }
    var pan by remember(photo, fit) { mutableStateOf(Offset.Zero) }
    val latest by rememberUpdatedState(item)
    val edit by rememberUpdatedState(onEdit)
    val commit by rememberUpdatedState(onCommit)
    val image = remember(photo) { photo.asImageBitmap() }
    val sourceLabel = stringResource(if (fit) R.string.editor_source_original else R.string.crop_preview_description)
    BoxWithConstraints(modifier.clipToBounds().background(Color(0xff16283a)), contentAlignment = Alignment.Center) {
        if (maxWidth <= 0.dp || maxHeight <= 0.dp) return@BoxWithConstraints
        val outerWidth = maxWidth
        val outerHeight = maxHeight
        val desired = if (fit) photo.width.toFloat() / photo.height else aspect
        val w = minOf(maxWidth, maxHeight * desired)
        val h = w / desired
        val display = Modifier.size(w, h).graphicsLayer {
            scaleX = zoom
            scaleY = zoom
            val dx = ((size.width * zoom - outerWidth.toPx()) / 2f).coerceAtLeast(0f)
            val dy = ((size.height * zoom - outerHeight.toPx()) / 2f).coerceAtLeast(0f)
            translationX = pan.x.coerceIn(-dx, dx)
            translationY = pan.y.coerceIn(-dy, dy)
        }
        // The child is fitted at source or device aspect, so GLES cover is identity in full-image mode.
        if (showEffects && (!scene.effectsIdentity || regional.animationActive || regional.overflowIds.isNotEmpty()))
            RegionalPreviewSlot(photo, scene, item.fps, regional, display)
        else if (fit) Image(image, contentDescription = sourceLabel, modifier = display, contentScale = ContentScale.FillBounds)
        else Canvas(display.semantics { contentDescription = sourceLabel }) {
            val c = io.github.theosmanyildirim.tuzion.graphics.coverCrop(photo.width, photo.height,
                size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1), scene.crop)
            val sw = (c.width * photo.width).roundToInt().coerceIn(1, photo.width)
            val sh = (c.height * photo.height).roundToInt().coerceIn(1, photo.height)
            drawImage(image, srcOffset = androidx.compose.ui.unit.IntOffset(
                (c.x * photo.width).roundToInt().coerceIn(0, photo.width - sw),
                (c.y * photo.height).roundToInt().coerceIn(0, photo.height - sh)),
                srcSize = androidx.compose.ui.unit.IntSize(sw, sh),
                dstSize = androidx.compose.ui.unit.IntSize(size.width.roundToInt().coerceAtLeast(1),
                    size.height.roundToInt().coerceAtLeast(1)))
        }
        if (fit) {
            Canvas(Modifier.fillMaxSize().pointerInput(photo, aspect, showHandles, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (size.width <= 0 || size.height <= 0) return@awaitEachGesture
                    val initial = latest
                    val view = fitViewport(photo.width.toFloat(), photo.height.toFloat(), size.width.toFloat(), size.height.toFloat(), zoom, pan.x, pan.y)
                    val left = frameOutline(photo.width, photo.height, aspect, view, initial.start, initial.y)
                    val right = frameOutline(photo.width, photo.height, aspect, view, initial.end, initial.y)
                    var handle = if (showHandles) nearestHandle(down.position.x, down.position.y, left, right, 34.dp.toPx()) else null
                    var multi = false
                    var changed = false
                    var dx = 0f
                    var pressedCount: Int
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        pressedCount = pressed
                        if (pressed > 1) {
                            if (!multi && changed) edit(latest.copy(start = initial.start, end = initial.end))
                            multi = true
                            handle = null
                            zoom = (zoom * event.calculateZoom()).coerceIn(1f, 4f)
                            pan += event.calculatePan()
                        } else if (!multi && pressed == 1) {
                            val change = event.changes.first { it.pressed }
                            val delta = change.position - change.previousPosition
                            if (handle != null) {
                                dx += delta.x
                                val next = dragAnchor(requireNotNull(handle), initial.start, initial.end, dx, view.w - left.w)
                                edit(if (handle == FrameHandle.START) latest.copy(start = next) else latest.copy(end = next))
                                changed = true
                            } else if (zoom > 1f) pan += delta
                        }
                        val bounded = fitViewport(photo.width.toFloat(), photo.height.toFloat(), size.width.toFloat(), size.height.toFloat(), zoom, pan.x, pan.y)
                        pan = Offset(bounded.x - (size.width - bounded.w) / 2f, bounded.y - (size.height - bounded.h) / 2f)
                        event.changes.forEach { it.consume() }
                    } while (pressedCount > 0)
                    if (changed) commit()
                }
            }) {
                if (showHandles && size.width > 0f && size.height > 0f) {
                    val v = fitViewport(photo.width.toFloat(), photo.height.toFloat(), size.width, size.height, zoom, pan.x, pan.y)
                    fun outline(rect: EditorRect, color: Color, start: Boolean) {
                        val pos = Offset(rect.x, rect.y)
                        val dims = Size(rect.w, rect.h)
                        drawRect(Color.Black, pos, dims, style = Stroke(3.dp.toPx()))
                        drawRect(color, pos, dims, style = Stroke(1.5.dp.toPx()))
                        val corner = if (start) pos else Offset(rect.x + rect.w, rect.y + rect.h)
                        val inset = 9.dp.toPx()
                        val point = Offset(corner.x.coerceIn(inset, maxOf(inset, size.width - inset)),
                            corner.y.coerceIn(inset, maxOf(inset, size.height - inset)))
                        drawCircle(Color.Black, 9.dp.toPx(), point)
                        drawCircle(color, 7.dp.toPx(), point)
                    }
                    outline(frameOutline(photo.width, photo.height, aspect, v, item.start, item.y), Color.White, true)
                    outline(frameOutline(photo.width, photo.height, aspect, v, item.end, item.y), Color(0xffffd583), false)
                }
            }
            if (zoom > 1f) TextButton(onClick = { zoom = 1f; pan = Offset.Zero },
                modifier = Modifier.align(Alignment.TopEnd).background(MaterialTheme.colorScheme.surface)) {
                Text(stringResource(R.string.editor_zoom_reset))
            }
        }
    }
}

