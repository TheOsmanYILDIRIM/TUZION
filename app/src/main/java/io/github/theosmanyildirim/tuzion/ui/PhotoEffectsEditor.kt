package io.github.theosmanyildirim.tuzion.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.theosmanyildirim.tuzion.R
import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import io.github.theosmanyildirim.tuzion.graphics.PhotoScene
import io.github.theosmanyildirim.tuzion.graphics.coverCrop
import kotlin.math.roundToInt

private enum class EffectGroup(val label: Int) {
    COLOR(R.string.fx_group_color), WIND(R.string.fx_group_wind), DUST(R.string.fx_group_dust)
}
private enum class EffectParameter(val group: EffectGroup, val label: Int, val range: ClosedFloatingPointRange<Float>, val steps: Int = 0) {
    EXPOSURE(EffectGroup.COLOR, R.string.fx_exposure, -2f..2f),
    SATURATION(EffectGroup.COLOR, R.string.fx_saturation, 0f..2f),
    VIGNETTE(EffectGroup.COLOR, R.string.fx_vignette, 0f..1f),
    AMPLITUDE(EffectGroup.WIND, R.string.fx_wind_amplitude, 0f..0.02f),
    PERIOD(EffectGroup.WIND, R.string.fx_wind_period, 1f..16f, 14),
    COUNT(EffectGroup.DUST, R.string.fx_dust_count, 0f..256f),
    OPACITY(EffectGroup.DUST, R.string.fx_dust_opacity, 0f..1f),
    RADIUS(EffectGroup.DUST, R.string.fx_dust_radius, 1f..12f, 10);

    fun value(fx: PhotoEffects) = when (this) {
        EXPOSURE -> fx.exposure
        SATURATION -> fx.saturation
        VIGNETTE -> fx.vignette
        AMPLITUDE -> fx.windAmplitude
        PERIOD -> fx.windPeriod
        COUNT -> fx.dustCount.toFloat()
        OPACITY -> fx.dustOpacity
        RADIUS -> fx.dustRadius
    }
    fun update(fx: PhotoEffects, value: Float) = when (this) {
        EXPOSURE -> fx.copy(exposure = value)
        SATURATION -> fx.copy(saturation = value)
        VIGNETTE -> fx.copy(vignette = value)
        AMPLITUDE -> fx.copy(windAmplitude = value)
        PERIOD -> fx.copy(windPeriod = value)
        COUNT -> fx.copy(dustCount = value.roundToInt())
        OPACITY -> fx.copy(dustOpacity = value)
        RADIUS -> fx.copy(dustRadius = value)
    }
}

@Composable
internal fun PhotoEffectsEditor(
    item: LocalItem, photo: Bitmap?, aspect: Float, scrub: Float, busy: Boolean,
    onEdit: (PhotoEffects) -> Unit, onCommit: () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf(EffectGroup.COLOR) }
    var parameter by rememberSaveable { mutableStateOf(EffectParameter.EXPOSURE) }
    var menu by remember { mutableStateOf(false) }
    val fx = item.effects
    val scene = fx.scene(PhotoCrop(horizontalStart = item.start, horizontalEnd = item.end,
        verticalAnchor = item.y, fixedHorizontalAnchor = item.start, launcherOffset = LocalItem.anchor(scrub)))
    Card(shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.fx_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(if (scene.effectsIdentity) R.string.fx_off else R.string.fx_enabled),
                        style = MaterialTheme.typography.labelMedium)
                }
                TextButton(onClick = { expanded = !expanded; if (!expanded) onCommit() }) {
                    Text(stringResource(if (expanded) R.string.fx_close else R.string.fx_edit))
                }
            }
            if (expanded) {
                if (photo == null) {
                    Text(stringResource(R.string.fx_unavailable), style = MaterialTheme.typography.bodySmall)
                } else {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PhotoEffectPreviewSlot(photo, scene, item.fps,
                            Modifier.height(160.dp).aspectRatio(aspect, matchHeightConstraintsFirst = true)
                                .clip(RoundedCornerShape(12.dp)))
                    }
                }
                val enabled = !busy && photo != null
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    EffectGroup.entries.forEach { section ->
                        FilterChip(selected = group == section, enabled = enabled,
                            onClick = { onCommit(); group = section; parameter = EffectParameter.entries.first { it.group == section } },
                            label = { Text(stringResource(section.label)) })
                    }
                }
                if (group == EffectGroup.WIND) {
                    Text(stringResource(R.string.fx_wind_hint), style = MaterialTheme.typography.bodySmall)
                }
                if (group == EffectGroup.DUST && fx.dustCount == 0) {
                    Text(stringResource(R.string.fx_dust_off), style = MaterialTheme.typography.bodySmall)
                }
                val label = stringResource(parameter.label)
                Box {
                    OutlinedButton(onClick = { menu = true }, enabled = enabled,
                        modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.fx_choose_parameter, label)) }
                    DropdownMenu(expanded = menu && enabled, onDismissRequest = { menu = false }) {
                        EffectParameter.entries.filter { it.group == group }.forEach { option ->
                            DropdownMenuItem(text = { Text(stringResource(option.label)) },
                                onClick = { onCommit(); parameter = option; menu = false })
                        }
                    }
                }
                val value = parameter.value(fx)
                val valueText = when (parameter) {
                    EffectParameter.COUNT -> stringResource(R.string.fx_integer_value, value.roundToInt())
                    EffectParameter.PERIOD -> stringResource(R.string.fx_seconds_value, value)
                    EffectParameter.RADIUS -> stringResource(R.string.fx_radius_value, value)
                    EffectParameter.AMPLITUDE -> stringResource(R.string.fx_amplitude_value, value * 100f)
                    EffectParameter.EXPOSURE -> stringResource(R.string.fx_ev_value, value)
                    else -> stringResource(R.string.fx_decimal_value, value)
                }
                Text(stringResource(R.string.fx_value, label, valueText), style = MaterialTheme.typography.labelLarge)
                Slider(value = value, onValueChange = { onEdit(parameter.update(fx, it)) },
                    onValueChangeFinished = onCommit, enabled = enabled, valueRange = parameter.range,
                    steps = parameter.steps, modifier = Modifier.fillMaxWidth().semantics { contentDescription = label })
                if (group == EffectGroup.DUST) {
                    Text(stringResource(R.string.fx_seed_value, fx.dustSeed), style = MaterialTheme.typography.labelMedium)
                    TextButton(enabled = enabled && fx.dustCount > 0, onClick = {
                        onEdit(fx.copy(dustSeed = if (fx.dustSeed == Int.MAX_VALUE) Int.MIN_VALUE else fx.dustSeed + 1))
                        onCommit()
                    }) { Text(stringResource(R.string.fx_next_seed)) }
                }
                TextButton(enabled = enabled && fx != PhotoEffects(), onClick = {
                    onEdit(PhotoEffects()); onCommit()
                }) { Text(stringResource(R.string.fx_reset)) }
            }
        }
    }
}

/** Integration seam. Replace this body with graphics.LivePhotoPreview(photo, scene, fps, modifier).
 * This branch deliberately displays the unprocessed crop, not simulated or claimed GPU effects. */
@Composable
internal fun PhotoEffectPreviewSlot(photo: Bitmap, scene: PhotoScene, fps: Int, modifier: Modifier = Modifier) {
    val image = remember(photo) { photo.asImageBitmap() }
    val description = stringResource(R.string.fx_unprocessed_preview)
    Box(modifier.background(MaterialTheme.colorScheme.surface).semantics { contentDescription = description }) {
        Canvas(Modifier.fillMaxSize()) {
            val dw = size.width.roundToInt()
            val dh = size.height.roundToInt()
            if (dw <= 0 || dh <= 0) return@Canvas
            val rect = coverCrop(image.width, image.height, dw, dh, scene.crop)
            val sw = (rect.width * image.width).roundToInt().coerceIn(1, image.width)
            val sh = (rect.height * image.height).roundToInt().coerceIn(1, image.height)
            val x = (rect.x * image.width).roundToInt().coerceIn(0, image.width - sw)
            val y = (rect.y * image.height).roundToInt().coerceIn(0, image.height - sh)
            drawImage(image, srcOffset = IntOffset(x, y), srcSize = IntSize(sw, sh), dstSize = IntSize(dw, dh))
        }
        Text(description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.align(Alignment.BottomCenter).background(MaterialTheme.colorScheme.surface).padding(4.dp))
    }
}
