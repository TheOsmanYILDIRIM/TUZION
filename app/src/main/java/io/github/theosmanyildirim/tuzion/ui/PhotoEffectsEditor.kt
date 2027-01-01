package io.github.theosmanyildirim.tuzion.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.theosmanyildirim.tuzion.R
import io.github.theosmanyildirim.tuzion.graphics.PhotoScene
import io.github.theosmanyildirim.tuzion.graphics.LivePhotoPreview
import io.github.theosmanyildirim.tuzion.graphics.LivePhotoPreviewStatus
import io.github.theosmanyildirim.tuzion.graphics.RegionalLivePhotoPreview
import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class ColorParameter(val label: Int, val range: ClosedFloatingPointRange<Float>,
    val identity: Float) {
    EXPOSURE(R.string.fx_exposure, -2f..2f, 0f),
    SATURATION(R.string.fx_saturation, 0f..2f, 1f),
    VIGNETTE(R.string.fx_vignette, 0f..1f, 0f),
    CONTRAST(R.string.fx_contrast, 0f..2f, 1f),
    TEMPERATURE(R.string.fx_temperature, -1f..1f, 0f),
    SHADOWS(R.string.fx_shadows, -1f..1f, 0f),
    HIGHLIGHTS(R.string.fx_highlights, -1f..1f, 0f);

    fun value(fx: PhotoEffects) = when (this) {
        EXPOSURE -> fx.exposure
        SATURATION -> fx.saturation
        VIGNETTE -> fx.vignette
        CONTRAST -> fx.contrast
        TEMPERATURE -> fx.temperature
        SHADOWS -> fx.shadows
        HIGHLIGHTS -> fx.highlights
    }

    fun edit(fx: PhotoEffects, raw: Float): PhotoEffects {
        val value = snapIdentity(raw, identity, range)
        return when (this) {
            EXPOSURE -> fx.copy(exposure = value)
            SATURATION -> fx.copy(saturation = value)
            VIGNETTE -> fx.copy(vignette = value)
            CONTRAST -> fx.copy(contrast = value)
            TEMPERATURE -> fx.copy(temperature = value)
            SHADOWS -> fx.copy(shadows = value)
            HIGHLIGHTS -> fx.copy(highlights = value)
        }
    }
}

internal fun snapIdentity(value: Float, identity: Float, range: ClosedFloatingPointRange<Float>): Float =
    if (!value.isFinite() || abs(value - identity) <= (range.endInclusive - range.start) * .01f) identity
    else value.coerceIn(range.start, range.endInclusive)

@Composable
internal fun PhotoEffectsEditor(fx: PhotoEffects, enabled: Boolean,
    onEdit: (PhotoEffects) -> Unit, onCommit: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.fx_group_color), style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f))
        TextButton(onClick = { onEdit(fx.resetColor()); onCommit() }, enabled = enabled && fx != fx.resetColor()) {
            Text(stringResource(R.string.editor_color_reset))
        }
    }
    ColorParameter.entries.forEach { parameter ->
        val value = parameter.value(fx)
        val display = if (parameter == ColorParameter.EXPOSURE) stringResource(R.string.fx_ev_value, value)
            else stringResource(R.string.fx_decimal_value, value)
        EffectSlider(parameter.label, display, value, parameter.range, enabled,
            { onEdit(parameter.edit(fx, it)) }, onCommit)
    }
}

@Composable
internal fun LegacyEffectsPanel(fx: PhotoEffects, enabled: Boolean,
    onEdit: (PhotoEffects) -> Unit, onCommit: () -> Unit) {
    Text(stringResource(R.string.editor_legacy_hint), style = MaterialTheme.typography.bodySmall)
    if (fx.legacyWindPresent) {
        EffectSlider(R.string.fx_wind_amplitude, stringResource(R.string.fx_amplitude_value, fx.windAmplitude * 100f),
            fx.windAmplitude, 0f..0.02f, enabled, { onEdit(fx.copy(windAmplitude = it)) }, onCommit)
        EffectSlider(R.string.fx_wind_period, stringResource(R.string.fx_seconds_value, fx.windPeriod),
            fx.windPeriod, 1f..16f, enabled, { onEdit(fx.copy(windPeriod = it)) }, onCommit)
    }
    if (fx.legacyDustPresent) {
        EffectSlider(R.string.fx_dust_count, stringResource(R.string.fx_integer_value, fx.dustCount),
            fx.dustCount.toFloat(), 0f..256f, enabled, { onEdit(fx.copy(dustCount = it.roundToInt())) }, onCommit)
        EffectSlider(R.string.fx_dust_opacity, stringResource(R.string.fx_decimal_value, fx.dustOpacity),
            fx.dustOpacity, 0f..1f, enabled, { onEdit(fx.copy(dustOpacity = it)) }, onCommit)
        EffectSlider(R.string.fx_dust_radius, stringResource(R.string.fx_radius_value, fx.dustRadius),
            fx.dustRadius, 1f..12f, enabled, { onEdit(fx.copy(dustRadius = it)) }, onCommit)
        Text(stringResource(R.string.fx_seed_value, fx.dustSeed), style = MaterialTheme.typography.labelMedium)
        TextButton(enabled = enabled && fx.dustCount > 0, onClick = {
            onEdit(fx.copy(dustSeed = if (fx.dustSeed == Int.MAX_VALUE) Int.MIN_VALUE else fx.dustSeed + 1))
            onCommit()
        }) { Text(stringResource(R.string.fx_next_seed)) }
    }
    if (fx.legacyPresent) {
        TextButton(enabled = enabled, onClick = { onEdit(fx.resetLegacy()); onCommit() }) {
            Text(stringResource(R.string.editor_legacy_reset))
        }
    }
}

@Composable
private fun EffectSlider(label: Int, display: String, value: Float, range: ClosedFloatingPointRange<Float>,
    enabled: Boolean, onChange: (Float) -> Unit, onCommit: () -> Unit) {
    val name = stringResource(label)
    Text(stringResource(R.string.fx_value, name, display), style = MaterialTheme.typography.labelLarge)
    Slider(value = value, onValueChange = onChange, onValueChangeFinished = onCommit,
        enabled = enabled, valueRange = range,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = name })
}

/** Actual existing GLES preview with extended grading. */
@Composable
internal fun PhotoEffectPreviewSlot(photo: Bitmap, scene: PhotoScene, fps: Int, modifier: Modifier = Modifier) {
    var status by remember(photo) { mutableStateOf(LivePhotoPreviewStatus.PREPARING) }
    val description = stringResource(R.string.fx_live_preview)
    LivePhotoPreview(photo, scene, fps, modifier.then(
        if (status == LivePhotoPreviewStatus.RENDERED) Modifier.semantics { contentDescription = description }
        else Modifier
    )) { status = it }
}

/** Coordinator: after #42, set this flag true and pass playing = playing to RegionalLivePhotoPreview.
 * This isolated branch cannot claim pause until the host clock actually supports it.
 */
internal const val PREVIEW_PLAYBACK_BOUND = false

/** Persistent source-anchored regional GLES playback, including truthful renderer status. */
@Composable
internal fun RegionalPreviewSlot(photo: Bitmap, scene: PhotoScene, fps: Int,
    regional: RegionRenderInput, modifier: Modifier = Modifier, playing: Boolean = true) {
    var status by remember(photo) { mutableStateOf(LivePhotoPreviewStatus.PREPARING) }
    val description = stringResource(R.string.fx_live_preview)
    // A2 supplies actual pause; never pretend the legacy host has frozen animation.
    val playbackDescription = if (!playing && !PREVIEW_PLAYBACK_BOUND) stringResource(R.string.editor_pause_pending) else description
    RegionalLivePhotoPreview(photo, scene, fps, regional, modifier.then(
        if (status == LivePhotoPreviewStatus.RENDERED) Modifier.semantics { contentDescription = playbackDescription }
        else Modifier
    )) { status = it }
}
