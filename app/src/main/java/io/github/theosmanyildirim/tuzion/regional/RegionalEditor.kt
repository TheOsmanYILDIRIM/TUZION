package io.github.theosmanyildirim.tuzion.regional

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.theosmanyildirim.tuzion.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.*

private enum class ToolPanel { NONE, LAYERS, BRUSH, PARAMETERS }
private data class MaskOverlay(val image: ImageBitmap, val center: UV, val revision: String)
private fun overlay(mask: RegionMask): MaskOverlay {
    val weights = mask.copyWeights()
    var sum = 0L; var sx = 0.0; var sy = 0.0
    val pixels = IntArray(weights.size) { i ->
        val a = weights[i].toInt() and 255
        sum += a; sx += (i % mask.width + .5) * a; sy += (i / mask.width + .5) * a
        ((a * 145 / 255) shl 24) or 0x0000dfff
    }
    val image = Bitmap.createBitmap(pixels,mask.width,mask.height,Bitmap.Config.ARGB_8888).asImageBitmap()
    val center = if (sum == 0L) UV(.5f,.5f) else UV((sx/sum/mask.width).toFloat().coerceIn(0f,1f),
        (sy/sum/mask.height).toFloat().coerceIn(0f,1f))
    return MaskOverlay(image,center,mask.revision)
}

/** Caller provides EXIF-oriented software preview and owns all draft/active persistence. */
@Composable
fun RegionalEditor(photo: Bitmap, project: RegionProject, onChange: (RegionProject) -> Unit,
                   modifier: Modifier = Modifier) {
    val history = remember(project.sourceId) { RegionHistory() }
    RegionalEditor(photo, project, onChange, modifier, null, history, true, {})
}

/** Full bounded workspace, selected by the parent Motion/Particles tool. */
@Composable
internal fun RegionalEditor(photo: Bitmap, project: RegionProject, onChange: (RegionProject) -> Unit,
    modifier: Modifier, preferredType: RegionType?, history: RegionHistory,
    enabled: Boolean, onBusyChanged: (Boolean) -> Unit) {
    key(project.sourceId, project.sourceWidth, project.sourceHeight, preferredType) {
        RegionalWorkspace(photo, project, onChange, modifier, preferredType, history, enabled, onBusyChanged)
    }
}

@Composable
private fun RegionalWorkspace(photo: Bitmap, project: RegionProject, onChange: (RegionProject) -> Unit,
    modifier: Modifier, preferredType: RegionType?, history: RegionHistory, enabled: Boolean,
    onBusyChanged: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val latestProject by rememberUpdatedState(project)
    val changed by rememberUpdatedState(onChange)
    var historyTick by remember { mutableIntStateOf(0) }
    val matching = project.layers.filter { preferredType == null || it.type == preferredType }
    var selectedId by remember { mutableStateOf<String?>(matching.firstOrNull()?.id) }
    val selected = matching.firstOrNull { it.id == selectedId } ?: matching.firstOrNull()
    var panel by remember { mutableStateOf(if (selected == null) ToolPanel.LAYERS else ToolPanel.NONE) }
    var brush by remember { mutableStateOf(RegionBrush()) }
    var showMask by remember { mutableStateOf(true) }
    var showArrow by remember { mutableStateOf(true) }
    var eyedrop by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var viewport by remember { mutableStateOf<RegionViewport?>(null) }
    var cursor by remember { mutableStateOf<UV?>(null) }
    val currentBrush by rememberUpdatedState(brush)
    val currentSelected by rememberUpdatedState(selected)
    val currentEyedrop by rememberUpdatedState(eyedrop)
    val currentBusy by rememberUpdatedState(busy || !enabled)
    val busyCallback by rememberUpdatedState(onBusyChanged)
    DisposableEffect(Unit) { onDispose { busyCallback(false) } }
    val photoImage = remember(photo) { if (photo.isRecycled) null else photo.asImageBitmap() }
    val aspectError = photoImage == null || photo.isRecycled || photo.width <= 0 || photo.height <= 0 ||
        abs(photo.width.toDouble()/photo.height - project.sourceWidth.toDouble()/project.sourceHeight) >
            2.0 / minOf(photo.width,photo.height).coerceAtLeast(1)
    val selectedMask = selected?.mask
    val preparedOverlay by produceState<MaskOverlay?>(null, selected?.id, selectedMask?.revision) {
        value = null
        if (selectedMask != null) value = withContext(Dispatchers.Default) { overlay(selectedMask) }
    }
    val maskImage = preparedOverlay?.takeIf { it.revision == selectedMask?.revision }
    val motionName = stringResource(R.string.regional_motion)
    val emitterName = stringResource(R.string.regional_emitter)
    val description = stringResource(R.string.regional_viewport)
    val overflow = remember(project) { project.toRenderInput().overflowIds }
    fun update(layer: RegionLayer) {
        if (!busy && enabled) changed(latestProject.replace(layer))
    }
    fun commitMask(layer: RegionLayer, mask: RegionMask) {
        val latest = latestProject.layers.firstOrNull { it.id == layer.id && it.mask.revision == layer.mask.revision } ?: return
        if (mask.revision == latest.mask.revision) return
        history.record(layer.id,latest.mask,mask)
        historyTick++
        changed(latestProject.replace(latest.copy(mask=mask)))
    }
    fun stroke(layer: RegionLayer, points: List<UV?>, style: RegionBrush, sampleColor: Boolean) {
        if (busy || !enabled || points.none { it != null }) return
        busy = true
        busyCallback(true)
        error = false
        scope.launch {
            try {
                if (sampleColor) {
                    val point = points.firstNotNullOf { it }
                    val color = withContext(Dispatchers.Default) {
                        val x = (point.x * photo.width).toInt().coerceIn(0,photo.width-1)
                        val y = (point.y * photo.height).toInt().coerceIn(0,photo.height-1)
                        if (photo.config == Bitmap.Config.HARDWARE) {
                            val copy = photo.copy(Bitmap.Config.ARGB_8888,false) ?: throw IllegalStateException("Photo unavailable")
                            try { copy.getPixel(x,y) } finally { copy.recycle() }
                        } else photo.getPixel(x,y)
                    }
                    val latest = latestProject.layers.firstOrNull { it.id == layer.id } ?: return@launch
                    changed(latestProject.replace(latest.copy(params=latest.params.copy(colorArgb=color))))
                    eyedrop = false
                } else {
                    val mask = withContext(Dispatchers.Default) { paintMask(layer.mask,points,style) }
                    commitMask(layer,mask)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false; busyCallback(false) }
        }
    }

    BoxWithConstraints(modifier) {
    val panelHeight = minOf(220.dp, maxHeight * .40f)
    Column(Modifier.fillMaxSize()) {
        if (aspectError) {
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                Text(stringResource(R.string.regional_source_error))
            }
        } else {
            Canvas(Modifier.weight(1f).fillMaxWidth().background(Color.Black)
                .semantics { contentDescription = description }
                .onSizeChanged {
                    if (size != it) {
                        size = it
                        viewport = if (it.width > 0 && it.height > 0) RegionViewport(project.sourceWidth,
                            project.sourceHeight,it.width.toFloat(),it.height.toFloat()) else null
                    }
                }
                .pointerInput(photo,project.sourceId,selected?.id,size) {
                    awaitEachGesture {
                        val first = awaitFirstDown(requireUnconsumed = false)
                        val target = currentSelected
                        val style = currentBrush
                        val sampleColor = currentEyedrop
                        val accepted = !currentBusy && target != null && !aspectError
                        val path = ArrayList<UV?>()
                        var multiple = false
                        var cancelled = false
                        var overflowed = false
                        fun sourceAt(pos: Offset): UV? = viewport?.takeIf { pos.x in 0f..it.width && pos.y in 0f..it.height }
                            ?.toSource(pos.x,pos.y)
                        var prev = sourceAt(first.position)
                        if (accepted) { path.add(prev); cursor=prev }
                        first.consume()
                        try {
                            do {
                                val event = awaitPointerEvent()
                                val active = event.changes.filter { it.pressed }
                                if (event.changes.any { it.isConsumed }) cancelled = true
                                if (active.size >= 2 || event.changes.count { it.previousPressed } >= 2) {
                                    multiple = true
                                    path.clear(); cursor=null
                                    if (active.size >= 2) {
                                        val old = event.calculateCentroid(useCurrent=false)
                                        val now = event.calculateCentroid(useCurrent=true)
                                        viewport = viewport?.pinch(old.x,old.y,now.x,now.y,event.calculateZoom())
                                    }
                                } else if (!multiple && accepted && !cancelled && active.size == 1) {
                                    val pos = active[0].position
                                    val uv = sourceAt(pos)
                                    cursor = uv
                                    val last = prev
                                    if (uv == null || last == null ||
                                        hypot((uv.x-last.x)*project.sourceWidth,(uv.y-last.y)*project.sourceHeight) >= .75f) {
                                        if (path.size < MAX_STROKE_POINTS) path.add(uv) else overflowed = true
                                        prev = uv
                                    }
                                }
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                            if (!multiple && !cancelled && !overflowed && accepted) {
                                stroke(target,path,style,sampleColor)
                            } else if (overflowed && !multiple) error = true
                        } finally { cursor = null }
                    }
                }) {
                val v = viewport ?: return@Canvas
                withTransform({
                    translate(v.left,v.top)
                    scale(v.imageWidth/photo.width,v.imageHeight/photo.height,Offset.Zero)
                }) { photoImage?.let { drawImage(it) } }
                if (showMask && maskImage != null) {
                    withTransform({
                        translate(v.left,v.top)
                        scale(v.imageWidth/maskImage.image.width,v.imageHeight/maskImage.image.height,Offset.Zero)
                    }) { drawImage(maskImage.image) }
                }
                if (showMask && showArrow && selected != null && maskImage != null) {
                    val c = v.toView(maskImage.center)
                    val start = Offset(c.x,c.y)
                    val d = Offset(selected.params.directionX*v.imageWidth,selected.params.directionY*v.imageHeight)
                    val length = d.getDistance()
                    if (length > .001f) {
                        val unit = d/length
                        val tip = start + unit * (min(v.imageWidth,v.imageHeight)*.14f).coerceIn(20f,80f)
                        val normal = Offset(-unit.y,unit.x)
                        drawLine(Color.Black,start,tip,5f)
                        drawLine(Color.White,start,tip,2.5f)
                        drawLine(Color.White,tip,tip-unit*12f+normal*6f,2.5f)
                        drawLine(Color.White,tip,tip-unit*12f-normal*6f,2.5f)
                    }
                }
                cursor?.let {
                    val point = v.toView(it)
                    val radius = brush.radius * min(v.imageWidth,v.imageHeight)
                    drawCircle(Color.Black,radius,Offset(point.x,point.y),style=Stroke(4f))
                    drawCircle(Color.White,radius,Offset(point.x,point.y),style=Stroke(2f))
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error) Text(stringResource(R.string.regional_edit_error),color=MaterialTheme.colorScheme.error)
        if (overflow.isNotEmpty()) Text(stringResource(R.string.regional_overflow,overflow.size),
            style=MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
            for ((value,label) in listOf(ToolPanel.LAYERS to R.string.regional_layers,
                ToolPanel.BRUSH to R.string.regional_brush,ToolPanel.PARAMETERS to R.string.regional_parameters)) {
                FilterChip(panel == value,{ panel = if(panel==value) ToolPanel.NONE else value },
                    label={ Text(stringResource(label)) },enabled=!busy && enabled)
            }
            FilterChip(showMask,{ showMask=!showMask },label={ Text(stringResource(R.string.regional_mask_overlay)) },
                enabled = enabled && !busy)
            TextButton(enabled = enabled && !busy, onClick={
                viewport=if(size.width>0&&size.height>0) RegionViewport(project.sourceWidth,project.sourceHeight,
                    size.width.toFloat(),size.height.toFloat()) else null
            }) { Text(stringResource(R.string.regional_fit)) }
            // Read tick to invalidate button enabled state after edits/undo/redo.
            val tick = historyTick
            TextButton(enabled=!busy && enabled && tick>=0 && history.canUndo,onClick={
                changed(history.undo(latestProject)); historyTick++
            }) { Text(stringResource(R.string.regional_undo)) }
            TextButton(enabled=!busy && enabled && tick>=0 && history.canRedo,onClick={
                changed(history.redo(latestProject)); historyTick++
            }) { Text(stringResource(R.string.regional_redo)) }
        }
        if (panel != ToolPanel.NONE) {
            Column(Modifier.fillMaxWidth().heightIn(max=panelHeight).verticalScroll(rememberScrollState())
                .padding(horizontal=8.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                when(panel) {
                    ToolPanel.LAYERS -> {
                        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                            if (preferredType != RegionType.EMITTER) TextButton(enabled=!busy && enabled && project.layers.size<MAX_REGIONS,onClick={
                                val next=latestProject.add(motionName+" "+(latestProject.layers.size+1),RegionType.MOTION)
                                selectedId=next.layers.last().id; changed(next); showMask=true
                            }) { Text(stringResource(R.string.regional_add_motion)) }
                            if (preferredType != RegionType.MOTION) TextButton(enabled=!busy && enabled && project.layers.size<MAX_REGIONS,onClick={
                                val next=latestProject.add(emitterName+" "+(latestProject.layers.size+1),RegionType.EMITTER)
                                selectedId=next.layers.last().id; changed(next); showMask=true
                            }) { Text(stringResource(R.string.regional_add_emitter)) }
                        }
                        for (layer in matching) {
                            FilterChip(selected?.id==layer.id,{ selectedId=layer.id; eyedrop=false },
                                label={ Text(layer.name + " · " + (if(layer.type==RegionType.MOTION) motionName else emitterName) +
                                    (if (layer.id in overflow) " · " + stringResource(R.string.regional_not_rendered) else "")) },
                                enabled=!busy && enabled)
                        }
                        selected?.let { layer ->
                            var name by remember(layer.id,layer.name) { mutableStateOf(layer.name) }
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                OutlinedTextField(name,{ name=it.take(64).filterNot { ch -> ch.isISOControl() } },
                                    Modifier.weight(1f),enabled=!busy && enabled,singleLine=true,
                                    label={ Text(stringResource(R.string.regional_name)) })
                                TextButton(enabled=!busy && enabled && name.isNotBlank(),onClick={ update(layer.copy(name=name.trim())) }) {
                                    Text(stringResource(R.string.regional_rename))
                                }
                            }
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Switch(layer.enabled,{ update(layer.copy(enabled=it)) },enabled=!busy && enabled)
                                Text(stringResource(R.string.regional_enabled))
                                Spacer(Modifier.weight(1f))
                                if (preferredType == null) TextButton(enabled=!busy && enabled,onClick={
                                    update(layer.copy(type=if(layer.type==RegionType.MOTION) RegionType.EMITTER else RegionType.MOTION))
                                }) { Text(stringResource(R.string.regional_switch_type)) }
                                TextButton(enabled=!busy && enabled,onClick={
                                    history.remove(layer.id); historyTick++; changed(latestProject.remove(layer.id))
                                    selectedId=null; eyedrop=false
                                }) { Text(stringResource(R.string.regional_delete)) }
                            }
                        }
                    }
                    ToolPanel.BRUSH -> {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            FilterChip(!brush.erase,{ brush=brush.copy(erase=false); eyedrop=false; showMask=true },
                                label={ Text(stringResource(R.string.regional_paint)) },enabled=!busy && enabled)
                            FilterChip(brush.erase,{ brush=brush.copy(erase=true); eyedrop=false; showMask=true },
                                label={ Text(stringResource(R.string.regional_erase)) },enabled=!busy && enabled)
                            TextButton(enabled=!busy && enabled && selected!=null,onClick={
                                selected?.let { l ->
                                    if (!l.mask.isEmpty) commitMask(l,RegionMask.empty(project.sourceWidth,project.sourceHeight))
                                }
                            }) { Text(stringResource(R.string.regional_clear)) }
                        }
                        RegionSlider(R.string.regional_radius,brush.radius,.005f.. .2f,!busy && enabled) { brush=brush.copy(radius=it) }
                        RegionSlider(R.string.regional_strength,brush.strength,.01f..1f,!busy && enabled) { brush=brush.copy(strength=it) }
                        RegionSlider(R.string.regional_hardness,brush.hardness,0f..1f,!busy && enabled) { brush=brush.copy(hardness=it) }
                    }
                    ToolPanel.PARAMETERS -> selected?.let { layer ->
                        val p = layer.params
                        val angle = atan2(p.directionY,p.directionX)*180f/PI.toFloat()
                        RegionSlider(R.string.regional_direction,angle,-180f..180f,!busy && enabled) {
                            val rad=it*PI.toFloat()/180f
                            update(layer.copy(params=p.copy(directionX=cos(rad),directionY=sin(rad))))
                        }
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Switch(showArrow,{ showArrow=it }); Text(stringResource(R.string.regional_arrow))
                        }
                        if(layer.type==RegionType.MOTION) {
                            RegionSlider(R.string.regional_amplitude,p.amplitude,0f.. .02f,!busy && enabled) { update(layer.copy(params=p.copy(amplitude=it))) }
                            RegionSlider(R.string.regional_period,p.periodSeconds,1f..16f,!busy && enabled) { update(layer.copy(params=p.copy(periodSeconds=it))) }
                        } else {
                            RegionSlider(R.string.regional_count,p.count.toFloat(),0f..256f,!busy && enabled) { update(layer.copy(params=p.copy(count=it.roundToInt()))) }
                            RegionSlider(R.string.regional_opacity,p.opacity,0f..1f,!busy && enabled) { update(layer.copy(params=p.copy(opacity=it))) }
                            RegionSlider(R.string.regional_particle_radius,p.radius,1f..12f,!busy && enabled) { update(layer.copy(params=p.copy(radius=it))) }
                            RegionSlider(R.string.regional_speed,p.speed,0f.. .2f,!busy && enabled) { update(layer.copy(params=p.copy(speed=it))) }
                            RegionSlider(R.string.regional_lifetime,p.lifetimeSeconds,.25f..16f,!busy && enabled) { update(layer.copy(params=p.copy(lifetimeSeconds=it))) }
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Box(Modifier.size(24.dp).background(Color(p.colorArgb)))
                                FilterChip(eyedrop,{ eyedrop=!eyedrop },label={ Text(stringResource(R.string.regional_eyedropper)) },enabled=!busy && enabled)
                            }
                        }
                    }
                    ToolPanel.NONE -> Unit
                }
            }
        }
    }
    }
}

@Composable
private fun RegionSlider(label: Int,value: Float,range: ClosedFloatingPointRange<Float>,enabled: Boolean,
                         onChange: (Float)->Unit) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Text(stringResource(label),style=MaterialTheme.typography.labelSmall)
        Text(java.lang.String.format(LocalConfiguration.current.locales[0],"%.3f",value),style=MaterialTheme.typography.labelSmall)
    }
    Slider(value,onChange,valueRange=range,enabled=enabled)
}
