package io.github.theosmanyildirim.tuzion.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.theosmanyildirim.tuzion.R
import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import io.github.theosmanyildirim.tuzion.graphics.PhotoScene
import io.github.theosmanyildirim.tuzion.graphics.PreviewPlacement
import io.github.theosmanyildirim.tuzion.graphics.LivePhotoPreviewStatus
import io.github.theosmanyildirim.tuzion.regional.*
import kotlin.math.roundToInt

private enum class EditorTool(val label: Int, val short: Int) {
    FRAME(R.string.framing, R.string.framing), COLOR(R.string.fx_group_color, R.string.fx_group_color),
    MOTION(R.string.editor_motion, R.string.editor_motion), PARTICLES(R.string.editor_particles, R.string.editor_particles_short),
    SETTINGS(R.string.advanced_settings, R.string.editor_settings_short)
}

@Composable
internal fun FullPhotoEditor(item: LocalItem, photo: Bitmap?, loading: Boolean,
    project: RegionProject?, regional: RegionRenderInput, regionError: Boolean, regionDirty: Boolean,
    active: Boolean, busy: Boolean, paintBusy: Boolean, onClose: () -> Unit,
    onEdit: (LocalItem) -> Unit, onCommit: () -> Unit,
    onRegionChange: (RegionProject) -> Unit, onPaintBusy: (Boolean) -> Unit, onRetryRegion: () -> Unit) {
    var toolName by rememberSaveable(item.uri) { mutableStateOf(EditorTool.FRAME.name) }
    val tool = EditorTool.entries.firstOrNull { it.name == toolName } ?: EditorTool.FRAME
    var panelOpen by rememberSaveable(item.uri) { mutableStateOf(false) }
    var cropMode by rememberSaveable(item.uri) { mutableStateOf(false) }
    var landscape by rememberSaveable(item.uri) { mutableStateOf(false) }
    var scrub by rememberSaveable(item.uri) { mutableFloatStateOf(0f) }
    var playing by rememberSaveable(item.uri) { mutableStateOf(true) }
    var scale by rememberSaveable(item.uri) { mutableFloatStateOf(1f) }
    var focalU by rememberSaveable(item.uri) { mutableFloatStateOf(.5f) }
    var focalV by rememberSaveable(item.uri) { mutableFloatStateOf(.5f) }
    val focus = CanvasFocus(scale, focalU, focalV)
    val state = remember(item.uri) { RegionalEditorState() }
    val busyCallback by rememberUpdatedState(onPaintBusy)
    DisposableEffect(state) { onDispose { state.cancel(); busyCallback(false) } }
    val config = LocalConfiguration.current
    val ratio = minOf(config.screenWidthDp, config.screenHeightDp).toFloat() /
        maxOf(config.screenWidthDp, config.screenHeightDp).coerceAtLeast(1)
    val aspect = if (landscape) 1f / ratio.coerceAtLeast(.3f) else ratio.coerceAtLeast(.3f)
    val type = when (tool) {
        EditorTool.MOTION -> RegionType.MOTION
        EditorTool.PARTICLES -> RegionType.EMITTER
        else -> null
    }
    val selected = state.selected(project, type)
    val transient = state.transientProject
    val input = remember(regional, transient) { transient?.toRenderInput() ?: regional }
    val overlayLayer = transient?.layers?.firstOrNull { it.id == selected?.id } ?: selected
    val locked = busy || paintBusy || state.busy
    val fit = !cropMode
    val tools = if (item.kind == "photo") EditorTool.entries else listOf(EditorTool.FRAME, EditorTool.SETTINGS)
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val backLabel = stringResource(R.string.editor_back)
            IconButton(onClick = onClose, enabled = !locked, modifier = Modifier.semantics { contentDescription = backLabel }) {
                val color = MaterialTheme.colorScheme.onSurface
                Canvas(Modifier.size(20.dp)) {
                    val y = size.height*.5f; val x = size.width*.22f
                    drawLine(color, Offset(x,y),Offset(size.width*.85f,y),2.dp.toPx(),StrokeCap.Round)
                    drawLine(color, Offset(x,y),Offset(size.width*.52f,size.height*.19f),2.dp.toPx(),StrokeCap.Round)
                    drawLine(color, Offset(x,y),Offset(size.width*.52f,size.height*.81f),2.dp.toPx(),StrokeCap.Round)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(itemName(item), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(if (regionDirty) R.string.region_unsaved else if (active) R.string.active_matches else R.string.draft_only),
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (item.kind == "photo") {
                val label = stringResource(if (!PREVIEW_PLAYBACK_BOUND) R.string.editor_pause_pending
                    else if (playing) R.string.editor_pause else R.string.editor_play)
                IconButton(enabled = PREVIEW_PLAYBACK_BOUND && !busy && photo != null,
                    onClick = { playing = !playing },
                    modifier = Modifier.semantics { contentDescription = label }) {
                    val color = if (PREVIEW_PLAYBACK_BOUND) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
                    Canvas(Modifier.size(22.dp)) {
                        if (playing) {
                            drawRect(color, Offset(size.width * .2f, size.height * .12f), Size(size.width * .23f, size.height * .76f))
                            drawRect(color, Offset(size.width * .57f, size.height * .12f), Size(size.width * .23f, size.height * .76f))
                        } else {
                            val triangle = Path().apply {
                                moveTo(size.width*.25f,size.height*.08f)
                                lineTo(size.width*.85f,size.height*.5f)
                                lineTo(size.width*.25f,size.height*.92f)
                                close()
                            }
                            drawPath(triangle,color)
                        }
                    }
                }
            }
        }
    }
    val modes: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (item.kind == "photo") {
                    val zoomLabel = stringResource(R.string.editor_zoom_step)
                    TextButton(enabled = !locked, contentPadding = PaddingValues(horizontal = 6.dp), onClick = {
                        scale = when {
                            scale < 1.99f -> 2f
                            scale < 3.99f -> 4f
                            scale < 7.99f -> 8f
                            else -> 1f
                        }
                        if (scale == 1f) { focalU = .5f; focalV = .5f }
                    }, modifier = Modifier.widthIn(min=48.dp).semantics { contentDescription = zoomLabel }) {
                        Text(stringResource(R.string.editor_zoom_value, scale), style = MaterialTheme.typography.labelMedium)
                    }
                }
                EditorMode(Modifier.weight(1f), stringResource(R.string.editor_source_fit), stringResource(R.string.editor_source_fit),
                    fit, !locked) { cropMode = false }
                EditorMode(Modifier.weight(1f), stringResource(R.string.editor_crop_short), stringResource(R.string.editor_wallpaper_crop),
                    !fit, !locked) { cropMode = true }
                val resetLabel = stringResource(R.string.regional_fit)
                IconButton(enabled = !locked, onClick = { scale = 1f; focalU = .5f; focalV = .5f },
                    modifier = Modifier.semantics { contentDescription = resetLabel }) {
                    val color = MaterialTheme.colorScheme.onSurface
                    Canvas(Modifier.size(20.dp)) {
                        val t=2.dp.toPx(); val a=size.width*.18f; val b=size.width*.82f; val d=size.width*.22f
                        for (x in listOf(a,b)) for (y in listOf(a,b)) {
                            drawLine(color,Offset(x,y),Offset(x+(if(x==a)d else -d),y),t,StrokeCap.Round)
                            drawLine(color,Offset(x,y),Offset(x,y+(if(y==a)d else -d)),t,StrokeCap.Round)
                        }
                    }
                }
            }
            if (!fit) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                EditorMode(Modifier.weight(1f),stringResource(R.string.portrait),stringResource(R.string.portrait),!landscape,!locked) { landscape=false }
                EditorMode(Modifier.weight(1f),stringResource(R.string.landscape),stringResource(R.string.landscape),landscape,!locked) { landscape=true }
            }
            if (item.kind == "photo" && !PREVIEW_PLAYBACK_BOUND)
                Text(stringResource(R.string.editor_pause_pending), style = MaterialTheme.typography.labelSmall)
        }
    }
    val notices: @Composable () -> Unit = {
        if (item.kind == "photo") {
            if (regionError) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (project == null) R.string.region_load_error else R.string.region_save_error),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = onRetryRegion, enabled = !locked) { Text(stringResource(R.string.region_retry)) }
            }
            if (state.error) Text(stringResource(R.string.regional_edit_error),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
        }
    }
    val panel: @Composable (Modifier) -> Unit = { modifier ->
        if (panelOpen) Surface(modifier, color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)) {
            val scroll = key(tool) { rememberScrollState() }
            Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 12.dp, vertical = 6.dp)) {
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
                            TextButton(enabled = enabled, onClick = { onEdit(item.copy(start = 0f, end = 1f, y = .5f)); onCommit() }) {
                                Text(stringResource(R.string.full_scroll))
                            }
                            TextButton(enabled = enabled, onClick = { onEdit(item.copy(start = .5f, end = .5f, y = .5f)); onCommit() }) {
                                Text(stringResource(R.string.reset_crop))
                            }
                        }
                    }
                    EditorTool.COLOR -> PhotoEffectsEditor(item.effects, enabled, { onEdit(item.copy(effects = it)) }, onCommit)
                    EditorTool.SETTINGS -> {
                        Text(stringResource(R.string.fps_title), style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(15, 30, 60).forEach { fps ->
                                FilterChip(selected = item.fps == fps, enabled = enabled,
                                    onClick = { onEdit(item.copy(fps = fps)); onCommit() },
                                    label = { Text(stringResource(R.string.fps_value, fps)) })
                            }
                        }
                        Text(stringResource(R.string.fps_hint), style = MaterialTheme.typography.bodySmall)
                    }
                    EditorTool.MOTION, EditorTool.PARTICLES -> {
                        if (project != null && type != null) RegionalEditor(project, type, state,
                            enabled && regionMatches(project, item.uri, photo?.width ?: 0, photo?.height ?: 0), onRegionChange)
                        else if (!regionError) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
    val toolbar: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=4.dp)) {
            val rows = if (maxWidth < 328.dp && tools.size > 3) tools.chunked(3) else listOf(tools)
            Column {
                rows.forEachIndexed { index, rowTools ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        rowTools.forEach { candidate ->
                            val chosen = tool == candidate
                            val label = stringResource(candidate.label)
                            val ink = if (chosen) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                            Column(Modifier.weight(1f).heightIn(min=52.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (chosen) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .selectable(selected=chosen, enabled=!locked, role=Role.Tab, onClick = {
                                    onCommit()
                                    panelOpen = !panelOpen || tool != candidate
                                    if (tool != candidate) state.eyedrop = false
                                    toolName = candidate.name
                                }).semantics { contentDescription=label },
                                horizontalAlignment=Alignment.CenterHorizontally, verticalArrangement=Arrangement.Center) {
                                ToolGlyph(candidate,ink)
                                Text(stringResource(candidate.short), color=ink, style=MaterialTheme.typography.labelSmall,
                                    maxLines=1, overflow=TextOverflow.Ellipsis)
                            }
                        }
                        if (panelOpen && index == rows.lastIndex) {
                            val closeLabel = stringResource(R.string.editor_tools_close)
                            IconButton(onClick = { onCommit(); panelOpen=false },enabled=!locked,
                                modifier=Modifier.semantics { contentDescription=closeLabel }) {
                                val color=MaterialTheme.colorScheme.onSurface
                                Canvas(Modifier.size(18.dp)) {
                                    drawLine(color,Offset(size.width*.18f,size.height*.35f),Offset(size.width*.5f,size.height*.67f),2.dp.toPx(),StrokeCap.Round)
                                    drawLine(color,Offset(size.width*.5f,size.height*.67f),Offset(size.width*.82f,size.height*.35f),2.dp.toPx(),StrokeCap.Round)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    // The workspace stays at one composition location in both orientations and all tool modes.
    // Only constraints change; no branching between painter and GLES hosts.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight * 1.5f && maxWidth >= 500.dp
        val rail = minOf(280.dp, maxWidth * .35f)
        val panelHeight = maxHeight * .36f
        val sidePanelWidth = minOf(maxWidth * .30f, 280.dp)
        Row(Modifier.fillMaxSize()) {
            if (wide) Column(Modifier.width(rail).fillMaxHeight().verticalScroll(rememberScrollState())) {
                header(); modes(); notices(); toolbar()
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                if (!wide) { header(); modes(); notices() }
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        if (photo != null) {
                            val scene = item.effects.scene(if (fit) PhotoCrop() else PhotoCrop(item.start,item.end,item.y,item.start,scrub))
                            PersistentPhotoCanvas(photo, item, scene, input, aspect, fit, playing, focus,
                                onFocus = { scale = it.scale; focalU = it.u; focalV = it.v },
                                showHandles = fit && tool == EditorTool.FRAME && item.kind == "photo",
                                paintMode = type != null && project != null && regionMatches(project,item.uri,photo.width,photo.height),
                                project = project, layer = selected, overlayLayer = overlayLayer, state = state,
                                enabled = !busy, onEdit = onEdit, onCommit = onCommit,
                                onRegionChange = onRegionChange, onPaintBusy = onPaintBusy,
                                modifier = Modifier.weight(1f).fillMaxWidth())
                        } else Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            if (loading) CircularProgressIndicator()
                            else Text(stringResource(R.string.preview_missing), Modifier.padding(16.dp))
                        }
                        if (item.kind == "video") Text(stringResource(R.string.video_crop_later),
                            style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp))
                        if (!fit) EditorSlider(R.string.scrub, scrub, !locked, { scrub = it }, {})
                    }
                    if (wide && panelOpen) panel(Modifier.widthIn(max = sidePanelWidth).fillMaxHeight())
                }
                if (!wide) {
                    panel(Modifier.fillMaxWidth().heightIn(max = panelHeight))
                    toolbar()
                }
            }
        }
    }
}

@Composable
private fun EditorMode(modifier: Modifier, label: String, fullLabel: String, selected: Boolean, enabled: Boolean, onClick: ()->Unit) {
    Box(modifier.heightIn(min=48.dp).clip(RoundedCornerShape(10.dp))
        .background(if(selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
        .selectable(selected, enabled=enabled, role=Role.Tab, onClick=onClick)
        .semantics { contentDescription=fullLabel }.padding(horizontal=4.dp),
        contentAlignment=Alignment.Center) {
        Text(label, style=MaterialTheme.typography.labelSmall, maxLines=1, overflow=TextOverflow.Ellipsis,
            color=if(selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ToolGlyph(tool: EditorTool, ink: Color) {
    Canvas(Modifier.size(20.dp)) {
        val w=size.width; val h=size.height; val stroke=1.6.dp.toPx()
        fun line(x1:Float,y1:Float,x2:Float,y2:Float) =
            drawLine(ink,Offset(x1*w,y1*h),Offset(x2*w,y2*h),stroke,StrokeCap.Round)
        when(tool) {
            EditorTool.FRAME -> {
                line(.12f,.32f,.12f,.12f); line(.12f,.12f,.32f,.12f)
                line(.68f,.12f,.88f,.12f); line(.88f,.12f,.88f,.32f)
                line(.12f,.68f,.12f,.88f); line(.12f,.88f,.32f,.88f)
                line(.68f,.88f,.88f,.88f); line(.88f,.88f,.88f,.68f)
            }
            EditorTool.COLOR -> {
                drawCircle(ink,w*.37f,Offset(w*.5f,h*.5f),style=Stroke(stroke))
                drawArc(ink,90f,180f,true,Offset(w*.13f,h*.13f),Size(w*.74f,h*.74f))
            }
            EditorTool.MOTION -> {
                for (i in 0..2) {
                    val y=.20f+.29f*i
                    val path=Path().apply { moveTo(w*.10f,h*y); cubicTo(w*.35f,h*(y-.20f),w*.62f,h*(y+.20f),w*.90f,h*y) }
                    drawPath(path,ink,style=Stroke(stroke,cap=StrokeCap.Round))
                }
            }
            EditorTool.PARTICLES -> {
                drawCircle(ink,w*.10f,Offset(w*.23f,h*.28f))
                drawCircle(ink,w*.14f,Offset(w*.68f,h*.19f))
                drawCircle(ink,w*.08f,Offset(w*.48f,h*.57f))
                drawCircle(ink,w*.12f,Offset(w*.78f,h*.76f))
                drawCircle(ink,w*.065f,Offset(w*.19f,h*.83f))
            }
            EditorTool.SETTINGS -> for(i in 0..2) {
                val y=.20f+.30f*i; line(.12f,y,.88f,y)
                drawCircle(ink,w*.085f,Offset(w*(if(i==1).68f else .35f),h*y))
            }
        }
    }
}

@Composable
private fun EditorSlider(label: Int, value: Float, enabled: Boolean, onChange: (Float) -> Unit, onCommit: () -> Unit) {
    val name = stringResource(label)
    CompactParameter(name, "${(value * 100).roundToInt()}%", value, 0f..1f, enabled, onChange, onCommit)
}

@Composable
private fun PersistentPhotoCanvas(photo: Bitmap, item: LocalItem, scene: PhotoScene, regional: RegionRenderInput,
    aspect: Float, fit: Boolean, playing: Boolean, focus: CanvasFocus, onFocus: (CanvasFocus) -> Unit,
    showHandles: Boolean, paintMode: Boolean, project: RegionProject?, layer: RegionLayer?, overlayLayer: RegionLayer?,
    state: RegionalEditorState, enabled: Boolean, onEdit: (LocalItem) -> Unit, onCommit: () -> Unit,
    onRegionChange: (RegionProject) -> Unit, onPaintBusy: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val latest by rememberUpdatedState(item)
    val latestScene by rememberUpdatedState(scene)
    val latestFocus by rememberUpdatedState(focus)
    val latestProject by rememberUpdatedState(project)
    val latestLayer by rememberUpdatedState(layer)
    val edit by rememberUpdatedState(onEdit)
    val commit by rememberUpdatedState(onCommit)
    val focusChange by rememberUpdatedState(onFocus)
    val regionChange by rememberUpdatedState(onRegionChange)
    val busyChange by rememberUpdatedState(onPaintBusy)
    val scope = rememberCoroutineScope()
    val image = remember(photo) { photo.asImageBitmap() }
    var renderStatus by remember(photo) { mutableStateOf(LivePhotoPreviewStatus.PREPARING) }
    val liveDescription = stringResource(R.string.fx_live_preview)
    val description = stringResource(if (paintMode) R.string.regional_viewport
        else if (fit) R.string.editor_source_original else R.string.crop_preview_description)
    val density = LocalDensity.current
    BoxWithConstraints(modifier.clipToBounds().background(Color(0xff0d1320))) {
        val vw = constraints.maxWidth
        val vh = constraints.maxHeight
        if (vw <= 0 || vh <= 0) return@BoxWithConstraints
        val desired = if (fit) photo.width.toFloat() / photo.height else aspect
        val v = canvasProjection(photo.width,photo.height,vw,vh,desired,scene.crop,focus)
        val d = v.display
        val bw = v.baseWidth
        val bh = v.baseHeight
        // Top-left placement plus a center-pivot graphics layer produces exactly v.display.
        val ox = (vw-bw)/2
        val oy = (vh-bh)/2
        val display = Modifier.offset { IntOffset(ox,oy) }
            .size(with(density) { bw.toDp() }, with(density) { bh.toDp() })
            .graphicsLayer {
                scaleX = focus.scale
                scaleY = focus.scale
                translationX = d.x - ox - (bw-d.w)/2f
                translationY = d.y - oy - (bh-d.h)/2f
            }
        // The native GPU surface fills the workspace, without a Compose
        // graphicsLayer or offset that can cache/clip TextureView frames.
        // GPU vertices use exactly the same display rectangle as touch/overlay.
        if (item.kind == "photo") {
            val placement = PreviewPlacement(bw, bh, d.x / vw, d.y / vh, d.w / vw, d.h / vh)
            RegionalPreviewSlot(photo, scene, item.fps, regional, Modifier.fillMaxSize(),
                playing, placement) { renderStatus = it }
        }
        else Canvas(display.semantics { contentDescription = description }) {
            val c = v.crop
            val sw = (c.width*photo.width).roundToInt().coerceIn(1,photo.width)
            val sh = (c.height*photo.height).roundToInt().coerceIn(1,photo.height)
            drawImage(image,srcOffset=IntOffset((c.x*photo.width).roundToInt().coerceIn(0,photo.width-sw),
                (c.y*photo.height).roundToInt().coerceIn(0,photo.height-sh)),srcSize=IntSize(sw,sh),
                dstSize=IntSize(size.width.roundToInt().coerceAtLeast(1),size.height.roundToInt().coerceAtLeast(1)))
        }
        if (paintMode) RegionalPaintOverlay(v,overlayLayer,state,Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize().semantics {
            contentDescription = if (item.kind == "photo" && renderStatus == LivePhotoPreviewStatus.RENDERED)
                "$description · $liveDescription" else description
        }
            .pointerInput(photo,vw,vh,desired,fit,showHandles,paintMode,layer?.id,enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val initial = latest
                    var localFocus = latestFocus
                    fun projection() = canvasProjection(photo.width,photo.height,vw,vh,desired,latestScene.crop,localFocus)
                    val startView = projection()
                    val left = frameOutline(photo.width,photo.height,aspect,startView.image,initial.start,initial.y)
                    val right = frameOutline(photo.width,photo.height,aspect,startView.image,initial.end,initial.y)
                    val inset = 9.dp.toPx()
                    var handle = if (showHandles) nearestVisibleHandle(down.position.x,down.position.y,left,right,
                        vw.toFloat(),vh.toFloat(),inset,34.dp.toPx()) else null
                    val target = latestLayer
                    val painting = paintMode && target != null && !state.busy &&
                        state.begin(photo,target,startView.sourceAt(down.position.x,down.position.y),scope,
                            { latestProject }, { regionChange(it) }, { busyChange(it) })
                    var multiple = false
                    var changed = false
                    var cancelled = false
                    var dx = 0f
                    var prior = down.position
                    down.consume()
                    try {
                        do {
                            val event = awaitPointerEvent()
                            val active = event.changes.filter { it.pressed }
                            if (event.changes.any { it.isConsumed }) cancelled = true
                            if (active.size >= 2 || event.changes.count { it.previousPressed } >= 2) {
                                if (!multiple && changed) edit(latest.copy(start=initial.start,end=initial.end))
                                multiple = true
                                handle = null
                                if (painting) state.cancel()
                                if (active.size >= 2) {
                                    val old = event.calculateCentroid(useCurrent=false)
                                    val now = event.calculateCentroid(useCurrent=true)
                                    localFocus = moveCanvasFocus(localFocus,projection(),old.x,old.y,now.x,now.y,event.calculateZoom())
                                    focusChange(localFocus)
                                }
                            } else if (!multiple && !cancelled && active.size == 1) {
                                val pos = active[0].position
                                if (painting) state.addPoint(projection().sourceAt(pos.x,pos.y),photo.width,photo.height)
                                else if (handle != null) {
                                    dx += pos.x-prior.x
                                    val next = dragAnchor(requireNotNull(handle),initial.start,initial.end,dx,startView.image.w-left.w)
                                    edit(if (handle == FrameHandle.START) latest.copy(start=next) else latest.copy(end=next))
                                    changed = true
                                } else if (localFocus.scale > 1f && !paintMode) {
                                    localFocus = moveCanvasFocus(localFocus,projection(),prior.x,prior.y,pos.x,pos.y,1f)
                                    focusChange(localFocus)
                                }
                                prior = pos
                            }
                            if (painting && !multiple && !cancelled && active.isEmpty()) {
                                event.changes.firstOrNull { it.id == down.id }?.position?.let { pos ->
                                    state.addPoint(projection().sourceAt(pos.x,pos.y),photo.width,photo.height)
                                }
                            }
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        if (painting && !multiple && !cancelled) state.finish()
                        else if (painting) state.cancel()
                        if (changed) commit()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        if (painting) state.cancel()
                        throw e
                    }
                }
            }) {
            if (showHandles) {
                fun outline(rect: EditorRect, color: Color, start: Boolean) {
                    val pos=Offset(rect.x,rect.y)
                    val dims=Size(rect.w,rect.h)
                    drawRect(Color.Black,pos,dims,style=Stroke(3.dp.toPx()))
                    drawRect(color,pos,dims,style=Stroke(1.5.dp.toPx()))
                    val corner=if(start) pos else Offset(rect.x+rect.w,rect.y+rect.h)
                    val inset=9.dp.toPx()
                    val point=Offset(corner.x.coerceIn(inset,maxOf(inset,size.width-inset)),
                        corner.y.coerceIn(inset,maxOf(inset,size.height-inset)))
                    drawCircle(Color.Black,9.dp.toPx(),point)
                    drawCircle(color,7.dp.toPx(),point)
                }
                outline(frameOutline(photo.width,photo.height,aspect,v.image,item.start,item.y),Color.White,true)
                outline(frameOutline(photo.width,photo.height,aspect,v.image,item.end,item.y),Color(0xffffd583),false)
            }
        }
    }
}
