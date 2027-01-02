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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.StrokeCap
import io.github.theosmanyildirim.tuzion.ui.CanvasProjection
import io.github.theosmanyildirim.tuzion.ui.CompactParameter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.theosmanyildirim.tuzion.R
import io.github.theosmanyildirim.tuzion.graphics.RegionalMotionKind
import io.github.theosmanyildirim.tuzion.graphics.RegionalParticleKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.*

// At most one CPU overlay raster at a time, even when a slider cancels/restarts produceState.
private val overlayDispatcher = Dispatchers.Default.limitedParallelism(1)
private data class OverlayKey(val revision: String, val softness: Float, val spread: Float)
private data class MaskOverlay(val image: ImageBitmap, val center: UV, val key: OverlayKey)
private fun overlay(mask: RegionMask, key: OverlayKey): MaskOverlay {
    val weights = effectiveMaskWeights(mask,key.softness,key.spread)
    var sum = 0L; var sx = 0.0; var sy = 0.0
    val pixels = IntArray(weights.size) { i ->
        val a = weights[i].toInt() and 255
        sum += a; sx += (i % mask.width + .5) * a; sy += (i / mask.width + .5) * a
        ((a * 75 / 255) shl 24) or 0x0000dfff
    }
    val image = Bitmap.createBitmap(pixels,mask.width,mask.height,Bitmap.Config.ARGB_8888).asImageBitmap()
    val center = if (sum == 0L) UV(.5f,.5f) else UV((sx/sum/mask.width).toFloat().coerceIn(0f,1f),
        (sy/sum/mask.height).toFloat().coerceIn(0f,1f))
    return MaskOverlay(image,center,key)
}


/** Presentation state only. The canonical project is owned by Studio, and temporary
 * stroke previews never enter its persistence path. One raster worker per stroke.
 */
internal class RegionalEditorState {
    private var motionId by mutableStateOf<String?>(null)
    private var emitterId by mutableStateOf<String?>(null)
    var brush by mutableStateOf(RegionBrush())
    var showMask by mutableStateOf(false)
    var showArrow by mutableStateOf(true)
    var eyedrop by mutableStateOf(false)
    var advanced by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf(false)
        private set
    var transientProject by mutableStateOf<RegionProject?>(null)
        private set
    var previewPointCount by mutableIntStateOf(0)
        private set
    val history = RegionHistory()
    var historyTick by mutableIntStateOf(0)
        private set
    val path = mutableStateListOf<UV?>()
    var strokeBrush by mutableStateOf(RegionBrush())
        private set
    private enum class Phase { DRAWING, RELEASED, CANCELLED }
    private var phase = Phase.CANCELLED

    fun selected(project: RegionProject?, type: RegionType?): RegionLayer? {
        if (type == null) return null
        val matching = project?.layers?.filter { it.type == type }.orEmpty()
        val id = if (type == RegionType.MOTION) motionId else emitterId
        return matching.firstOrNull { it.id == id } ?: matching.firstOrNull()
    }
    fun select(layer: RegionLayer) {
        if (layer.type == RegionType.MOTION) motionId = layer.id else emitterId = layer.id
        eyedrop = false
    }
    fun undo(project: RegionProject, change: (RegionProject) -> Unit) {
        if (!busy) { change(history.undo(project)); historyTick++ }
    }
    fun redo(project: RegionProject, change: (RegionProject) -> Unit) {
        if (!busy) { change(history.redo(project)); historyTick++ }
    }
    fun remove(project: RegionProject, layer: RegionLayer, change: (RegionProject) -> Unit) {
        if (!busy) { history.remove(layer.id); historyTick++; change(project.remove(layer.id)) }
    }
    fun commitMask(project: RegionProject, layer: RegionLayer, mask: RegionMask, change: (RegionProject) -> Unit) {
        val current = project.layers.firstOrNull { it.id == layer.id && it.mask.revision == layer.mask.revision } ?: return
        if (mask.revision == current.mask.revision) return
        history.record(layer.id, current.mask, mask)
        historyTick++
        change(project.replace(current.copy(mask = mask)))
    }
    fun addPoint(point: UV?, sourceWidth: Int, sourceHeight: Int) {
        if (phase != Phase.DRAWING || path.lastOrNull() == point && path.isNotEmpty()) return
        val prior = path.lastOrNull()
        if (point != null && prior != null &&
            hypot((point.x-prior.x)*sourceWidth,(point.y-prior.y)*sourceHeight) < .75f) return
        if (path.size >= MAX_STROKE_POINTS) {
            error = true
            cancel()
        } else path.add(point)
    }
    fun finish() { if (phase == Phase.DRAWING) phase = Phase.RELEASED }
    fun cancel() {
        phase = Phase.CANCELLED
        transientProject = null
        previewPointCount = 0
        path.clear()
    }
    fun begin(photo: Bitmap, layer: RegionLayer, first: UV?, scope: CoroutineScope,
        project: () -> RegionProject?, change: (RegionProject) -> Unit, onBusy: (Boolean) -> Unit): Boolean {
        if (busy) return false
        busy = true
        onBusy(true)
        error = false
        phase = Phase.DRAWING
        strokeBrush = brush
        val style = strokeBrush
        val sample = eyedrop
        path.clear()
        path.add(first)
        scope.launch {
            try {
                var lastPath: List<UV?> = emptyList()
                var lastMask = layer.mask
                var previews = 0
                // At most one worker in flight, at most 12 provisional rasters/stroke.
                // Every preview and final result rasterize the ORIGINAL mask, so overlapping
                // samples never accumulate opacity. A pinch cancels every provisional edit.
                while (phase != Phase.CANCELLED) {
                    if (phase == Phase.DRAWING) delay(100)
                    if (phase == Phase.CANCELLED) break
                    val released = phase == Phase.RELEASED
                    val points = path.toList()
                    if (sample) {
                        if (!released) continue
                        val uv = points.firstOrNull { it != null } ?: break
                        val color = withContext(Dispatchers.Default) {
                            val x = (uv.x * photo.width).toInt().coerceIn(0, photo.width - 1)
                            val y = (uv.y * photo.height).toInt().coerceIn(0, photo.height - 1)
                            if (photo.config == Bitmap.Config.HARDWARE) {
                                val copy = photo.copy(Bitmap.Config.ARGB_8888, false) ?: error("Photo unavailable")
                                try { copy.getPixel(x, y) } finally { copy.recycle() }
                            } else photo.getPixel(x, y)
                        }
                        if (phase != Phase.CANCELLED) project()?.let { current ->
                            current.layers.firstOrNull { it.id == layer.id }?.let {
                                change(current.replace(it.copy(params = it.params.copy(colorArgb = color))))
                            }
                        }
                        eyedrop = false
                        break
                    }
                    if (points != lastPath && points.any { it != null } && (released || previews < 12)) {
                        lastMask = withContext(Dispatchers.Default) { paintMask(layer.mask, points, style) }
                        lastPath = points
                        if (!released) previews++
                    }
                    if (phase == Phase.CANCELLED) break
                    val current = project() ?: break
                    val target = current.layers.firstOrNull { it.id == layer.id && it.mask.revision == layer.mask.revision } ?: break
                    if (released) {
                        commitMask(current, target, lastMask, change)
                        break
                    }
                    if (lastMask.revision != layer.mask.revision && transientProject?.layers
                            ?.firstOrNull { it.id == layer.id }?.mask?.revision != lastMask.revision) {
                        transientProject = current.replace(target.copy(mask = lastMask))
                        previewPointCount = lastPath.size
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally {
                cancel()
                busy = false
                onBusy(false)
            }
        }
        return true
    }
}

/** Transparent mask and provisional stroke overlay, sharing the exact GLES projection.
 * No second photo, no pointer handler, and no independent zoom or pan.
 */
@Composable
internal fun RegionalPaintOverlay(projection: CanvasProjection, layer: RegionLayer?,
    state: RegionalEditorState, modifier: Modifier = Modifier) {
    val mask = layer?.mask
    val key = layer?.let { OverlayKey(it.mask.revision,it.params.edgeSoftness,it.params.spread) }
    // Do not generate the overlay while hidden; discard stale derived images.
    val prepared by produceState<MaskOverlay?>(null, layer?.id, key, state.showMask) {
        value = null
        if (state.showMask && mask != null && key != null)
            value = withContext(overlayDispatcher) { overlay(mask,key) }
    }
    val maskImage = prepared?.takeIf { state.showMask && it.key == key }
    Canvas(modifier) {
        val v = projection
        val d = v.display
        clipRect(d.x, d.y, d.x + d.w, d.y + d.h) {
            if (state.showMask && maskImage != null) {
                withTransform({
                    translate(v.image.x, v.image.y)
                    scale(v.image.w / maskImage.image.width, v.image.h / maskImage.image.height, Offset.Zero)
                }) { drawImage(maskImage.image) }
            }
            if (state.showMask && state.showArrow && layer != null && layer.type == RegionType.MOTION &&
                layer.params.motionKind != RegionalMotionKind.WIND) {
                val p = v.point(layer.motionPivot())
                val point = Offset(p.x,p.y)
                val radius = 7.dp.toPx()
                drawCircle(Color.Black,radius + 2.dp.toPx(),point,style=Stroke(3.dp.toPx()))
                drawCircle(Color.White,radius,point,style=Stroke(2.dp.toPx()))
                drawLine(Color.White,point-Offset(radius*1.5f,0f),point+Offset(radius*1.5f,0f),2.dp.toPx())
                drawLine(Color.White,point-Offset(0f,radius*1.5f),point+Offset(0f,radius*1.5f),2.dp.toPx())
            }
            if (state.showMask && state.showArrow && layer != null && maskImage != null &&
                (layer.type == RegionType.EMITTER || layer.params.motionKind == RegionalMotionKind.WIND)) {
                val c = v.point(maskImage.center)
                val start = Offset(c.x,c.y)
                val direction = Offset(layer.params.directionX*v.image.w,layer.params.directionY*v.image.h)
                val length = direction.getDistance()
                if (length > .001f) {
                    val unit = direction/length
                    val tip = start + unit * (min(v.image.w,v.image.h)*.14f).coerceIn(20f,80f)
                    val normal = Offset(-unit.y,unit.x)
                    drawLine(Color.Black,start,tip,5f)
                    drawLine(Color.White,start,tip,2.5f)
                    drawLine(Color.White,tip,tip-unit*12f+normal*6f,2.5f)
                    drawLine(Color.White,tip,tip-unit*12f-normal*6f,2.5f)
                }
            }
            // A visible provisional stroke/cursor immediately follows touch, even while
            // the bounded worker or GPU upload is preparing the new immutable mask.
            val radius = state.strokeBrush.radius * min(v.image.w, v.image.h)
            val tint = if (state.strokeBrush.erase) Color(0xffffb85c) else Color(0xffb78cff)
            var previous: Offset? = null
            val processed = if (maskImage != null && state.transientProject != null)
                (state.previewPointCount - 1).coerceAtLeast(0) else 0
            state.path.forEachIndexed { index, uv ->
                if (uv == null) previous = null
                else {
                    val p = v.point(uv)
                    val pos = Offset(p.x, p.y)
                    if (!state.eyedrop && state.showMask && index >= processed) {
                        // Provisional raw gesture indicator, not effective falloff.
                        val before = previous
                        if (before == null || index == processed) drawCircle(tint.copy(alpha = .34f), radius, pos)
                        else drawLine(tint.copy(alpha = .34f), before, pos, radius * 2f, cap = StrokeCap.Round)
                    }
                    previous = pos
                }
            }
            previous?.let {
                drawCircle(Color.Black,radius,it,style=Stroke(4f))
                drawCircle(Color.White,radius,it,style=Stroke(2f))
            }
        }
    }
}

/** Inline layer selection and direct brush/effect controls. Advanced settings collapse
 * independently, but routine painting never needs another tool sub-screen.
 */
@Composable
internal fun RegionalEditor(project: RegionProject, type: RegionType, state: RegionalEditorState,
    enabled: Boolean, onChange: (RegionProject) -> Unit) {
    val matching = project.layers.filter { it.type == type }
    val selected = state.selected(project, type)
    val allowed = enabled && !state.busy
    val motion = type == RegionType.MOTION
    val name = stringResource(if (motion) R.string.regional_motion else R.string.regional_emitter)
    var expanded by remember { mutableStateOf(false) }
    var effectExpanded by remember(selected?.id) { mutableStateOf(false) }
    val latest by rememberUpdatedState(project)
    val changed by rememberUpdatedState(onChange)
    fun update(transform: (RegionLayer) -> RegionLayer) {
        if (!allowed || selected == null) return
        latest.layers.firstOrNull { it.id == selected.id }?.let { changed(latest.replace(transform(it))) }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(enabled = allowed && matching.isNotEmpty(), onClick = { expanded = true },
                    modifier = Modifier.fillMaxWidth()) {
                    Text(selected?.name ?: name, maxLines = 1)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    matching.forEach { layer ->
                        DropdownMenuItem(text = { Text(layer.name) },
                            onClick = { state.select(layer); expanded = false })
                    }
                }
            }
            TextButton(enabled = allowed && project.layers.size < MAX_REGIONS, onClick = {
                val added = latest.add(name + " " + (latest.layers.size + 1), type)
                val fresh = added.layers.last().let { it.copy(params=it.params.copy(edgeSoftness=.02f)) }
                state.select(fresh)
                changed(added.replace(fresh))
            }) { Text(stringResource(if (motion) R.string.regional_add_motion else R.string.regional_add_emitter)) }
        }
        if (selected != null) {
            val selectedKindLabel = if (motion) motionKindLabel(selected.params.motionKind) else particleKindLabel(selected.params.particleKind)
            Box(Modifier.fillMaxWidth()) {
                OutlinedButton(enabled = allowed, onClick = { effectExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.regional_effect_selected, stringResource(selectedKindLabel)))
                }
                DropdownMenu(expanded = effectExpanded, onDismissRequest = { effectExpanded = false }) {
                    if (motion) RegionalMotionKind.entries.forEach { kind ->
                        DropdownMenuItem(text = { Text(stringResource(motionKindLabel(kind))) }, onClick = {
                            effectExpanded = false
                            if (kind != selected.params.motionKind) update { it.copy(params = it.params.motionPreset(kind)) }
                        })
                    } else RegionalParticleKind.entries.forEach { kind ->
                        DropdownMenuItem(text = { Text(stringResource(particleKindLabel(kind))) }, onClick = {
                            effectExpanded = false
                            if (kind != selected.params.particleKind) update { it.copy(params = it.params.particlePreset(kind)) }
                        })
                    }
                }
            }
            Text(stringResource(R.string.regional_effect_preset_hint), style = MaterialTheme.typography.labelSmall)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(state.brush.erase, { state.brush = state.brush.copy(erase = !state.brush.erase); state.eyedrop = false },
                    label = { Text(stringResource(R.string.regional_erase)) }, enabled = allowed)
                FilterChip(state.showMask, { state.showMask = !state.showMask },
                    label = { Text(stringResource(R.string.regional_mask_overlay)) }, enabled = allowed)
                val tick = state.historyTick
                TextButton(enabled = allowed && tick >= 0 && state.history.canUndo, onClick = { state.undo(latest, changed) }) {
                    Text(stringResource(R.string.regional_undo))
                }
                TextButton(enabled = allowed && tick >= 0 && state.history.canRedo, onClick = { state.redo(latest, changed) }) {
                    Text(stringResource(R.string.regional_redo))
                }
            }
            RegionSlider(R.string.regional_radius,state.brush.radius,.005f.. .2f,allowed) { state.brush=state.brush.copy(radius=it) }
            RegionSlider(R.string.regional_strength,state.brush.strength,.01f..1f,allowed) { state.brush=state.brush.copy(strength=it) }
            RegionSlider(R.string.regional_brush_softness,1f-state.brush.hardness,0f..1f,allowed,percent=true) {
                state.brush=state.brush.copy(hardness=1f-it)
            }
            val p = selected.params
            RegionSlider(R.string.regional_edge_softness,p.edgeSoftness,0f..MAX_REGION_FALLOFF,allowed,percent=true) {
                update { l -> l.copy(params=l.params.copy(edgeSoftness=it)) }
            }
            RegionSlider(R.string.regional_spread,p.spread,0f..MAX_REGION_FALLOFF,allowed,percent=true) {
                update { l -> l.copy(params=l.params.copy(spread=it)) }
            }
            if (!motion || p.motionKind == RegionalMotionKind.WIND) {
                val angle = atan2(p.directionY,p.directionX)*180f/PI.toFloat()
                RegionSlider(R.string.regional_direction,angle,-180f..180f,allowed) {
                    val rad=it*PI.toFloat()/180f
                    update { l -> l.copy(params=l.params.copy(directionX=cos(rad),directionY=sin(rad))) }
                }
            }
            if (motion) {
                RegionSlider(R.string.regional_amplitude,p.amplitude,0f.. .02f,allowed) { update { l -> l.copy(params=l.params.copy(amplitude=it)) } }
                RegionSlider(R.string.regional_period,p.periodSeconds,1f..16f,allowed) { update { l -> l.copy(params=l.params.copy(periodSeconds=it)) } }
                if (p.motionKind == RegionalMotionKind.BREATH)
                    RegionSlider(R.string.regional_breath_horizontal,p.breathHorizontal,0f..1f,allowed,percent=true) {
                        update { l -> l.copy(params=l.params.copy(breathHorizontal=it)) }
                    }
                if (p.motionKind == RegionalMotionKind.RIPPLE)
                    RegionSlider(R.string.regional_motion_frequency,p.motionFrequency,1f..12f,allowed) {
                        update { l -> l.copy(params=l.params.copy(motionFrequency=it)) }
                    }
                if (p.motionKind != RegionalMotionKind.WIND) {
                    val pivotLabel = stringResource(R.string.regional_auto_pivot)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Switch(p.pivotAuto,{ auto -> update { l ->
                            val pivot = l.motionPivot()
                            l.copy(params=l.params.copy(pivotAuto=auto,pivotX=if(auto) l.params.pivotX else pivot.x,
                                pivotY=if(auto) l.params.pivotY else pivot.y))
                        } },enabled=allowed,modifier=Modifier.semantics { contentDescription = pivotLabel })
                        Text(stringResource(R.string.regional_auto_pivot))
                    }
                    if (!p.pivotAuto) {
                        RegionSlider(R.string.regional_pivot_x,p.pivotX,0f..1f,allowed,percent=true) {
                            update { l -> l.copy(params=l.params.copy(pivotX=it)) }
                        }
                        RegionSlider(R.string.regional_pivot_y,p.pivotY,0f..1f,allowed,percent=true) {
                            update { l -> l.copy(params=l.params.copy(pivotY=it)) }
                        }
                    }
                }
            } else {
                RegionSlider(R.string.regional_count,p.count.toFloat(),0f..256f,allowed) { update { l -> l.copy(params=l.params.copy(count=it.roundToInt())) } }
                RegionSlider(R.string.regional_opacity,p.opacity,0f..1f,allowed,percent=true) { update { l -> l.copy(params=l.params.copy(opacity=it)) } }
                RegionSlider(R.string.regional_speed,p.speed,0f.. .2f,allowed) { update { l -> l.copy(params=l.params.copy(speed=it)) } }
                RegionSlider(R.string.regional_lifetime,p.lifetimeSeconds,.25f..16f,allowed) { update { l -> l.copy(params=l.params.copy(lifetimeSeconds=it)) } }
                RegionSlider(R.string.regional_particle_radius,p.radius,1f..12f,allowed) { update { l -> l.copy(params=l.params.copy(radius=it)) } }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(24.dp).background(Color(p.colorArgb)))
                    FilterChip(state.eyedrop,{state.eyedrop=!state.eyedrop},label={Text(stringResource(R.string.regional_eyedropper))},enabled=allowed)
                }
            }
            TextButton(enabled=allowed,onClick={state.advanced=!state.advanced}) {
                Text(stringResource(R.string.advanced_settings))
            }
            if (state.advanced) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Switch(state.showArrow,{state.showArrow=it},enabled=allowed)
                    Text(stringResource(if(motion && p.motionKind != RegionalMotionKind.WIND) R.string.regional_pivot_marker else R.string.regional_arrow))
                }
                if (!motion) {
                    RegionSlider(R.string.regional_particle_spread,p.particleSpread,0f..2f,allowed) { update { l -> l.copy(params=l.params.copy(particleSpread=it)) } }
                    RegionSlider(R.string.regional_particle_turbulence,p.particleTurbulence,0f..1f,allowed) { update { l -> l.copy(params=l.params.copy(particleTurbulence=it)) } }
                    RegionSlider(R.string.regional_particle_gravity,p.particleGravity,-.2f.. .2f,allowed) { update { l -> l.copy(params=l.params.copy(particleGravity=it)) } }
                    RegionSlider(R.string.regional_particle_stretch,p.particleStretch,1f..12f,allowed) { update { l -> l.copy(params=l.params.copy(particleStretch=it)) } }
                }
                val position = matching.indexOfFirst { it.id == selected.id }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    TextButton(enabled=allowed && position>0,onClick={changed(latest.moveWithinType(selected.id,-1))}) {
                        Text(stringResource(R.string.regional_move_up))
                    }
                    TextButton(enabled=allowed && position>=0 && position<matching.lastIndex,onClick={changed(latest.moveWithinType(selected.id,1))}) {
                        Text(stringResource(R.string.regional_move_down))
                    }
                }
                var rename by remember(selected.id,selected.name) { mutableStateOf(selected.name) }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    OutlinedTextField(rename,{rename=it.take(64).filterNot { ch -> ch.isISOControl() }},
                        Modifier.weight(1f),enabled=allowed,singleLine=true,label={Text(stringResource(R.string.regional_name))})
                    TextButton(enabled=allowed && rename.isNotBlank(),onClick={update { it.copy(name=rename.trim()) }}) {
                        Text(stringResource(R.string.regional_rename))
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Switch(selected.enabled,{value -> update { it.copy(enabled=value) }},enabled=allowed)
                    Text(stringResource(R.string.regional_enabled))
                    Spacer(Modifier.weight(1f))
                    TextButton(enabled=allowed,onClick={state.remove(latest,selected,changed)}) {Text(stringResource(R.string.regional_delete))}
                }
                TextButton(enabled=allowed && !selected.mask.isEmpty,onClick={
                    state.commitMask(latest,selected,RegionMask.empty(project.sourceWidth,project.sourceHeight),changed)
                }) {Text(stringResource(R.string.regional_clear))}
            }
        }
    }
}

@Composable
private fun RegionSlider(label: Int,value: Float,range: ClosedFloatingPointRange<Float>,enabled: Boolean,
                         percent: Boolean = false, onChange: (Float)->Unit) {
    val name = stringResource(label)
    val locale = LocalConfiguration.current.locales[0]
    val display = if (percent) java.text.NumberFormat.getPercentInstance(locale).format(value.toDouble())
        else java.text.NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = when(label) {
                R.string.regional_direction, R.string.regional_count -> 0
                else -> if(range.endInclusive <= .2f) 3 else 2
            }
            minimumFractionDigits = 0
            isGroupingUsed = false
        }.format(value.toDouble())
    CompactParameter(name, display, value, range, enabled, { next ->
        onChange(if (percent) ((next*100).roundToInt()/100f).coerceIn(range.start,range.endInclusive) else next)
    })
}

private fun motionKindLabel(kind: RegionalMotionKind): Int = when (kind) {
    RegionalMotionKind.WIND -> R.string.regional_effect_wind
    RegionalMotionKind.BREATH -> R.string.regional_effect_breath
    RegionalMotionKind.SWAY -> R.string.regional_effect_sway
    RegionalMotionKind.RIPPLE -> R.string.regional_effect_ripple
}
private fun particleKindLabel(kind: RegionalParticleKind): Int = when (kind) {
    RegionalParticleKind.DUST -> R.string.regional_effect_dust
    RegionalParticleKind.POLLEN -> R.string.regional_effect_pollen
    RegionalParticleKind.FIREFLY -> R.string.regional_effect_firefly
    RegionalParticleKind.RAIN -> R.string.regional_effect_rain
    RegionalParticleKind.SNOW -> R.string.regional_effect_snow
}
