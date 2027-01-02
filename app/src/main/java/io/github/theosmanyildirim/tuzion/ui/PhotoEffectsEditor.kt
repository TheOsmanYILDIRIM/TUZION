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
import io.github.theosmanyildirim.tuzion.graphics.PreviewPlacement
import io.github.theosmanyildirim.tuzion.graphics.LivePhotoPreview
import io.github.theosmanyildirim.tuzion.graphics.LivePhotoPreviewStatus
import io.github.theosmanyildirim.tuzion.graphics.RegionalLivePhotoPreview
import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput
import kotlin.math.abs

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
    listOf(ColorParameter.EXPOSURE, ColorParameter.CONTRAST, ColorParameter.HIGHLIGHTS, ColorParameter.SHADOWS,
        ColorParameter.SATURATION, ColorParameter.TEMPERATURE, ColorParameter.VIGNETTE).forEach { parameter ->
        val group = when(parameter) {
            ColorParameter.EXPOSURE -> R.string.color_group_light
            ColorParameter.SATURATION -> R.string.color_group_tone
            ColorParameter.VIGNETTE -> R.string.color_group_finish
            else -> null
        }
        if(group != null) Text(stringResource(group),style=MaterialTheme.typography.labelMedium,
            color=MaterialTheme.colorScheme.primary,modifier=Modifier.padding(top=6.dp,bottom=2.dp))
        val value = parameter.value(fx)
        val display = if (parameter == ColorParameter.EXPOSURE) stringResource(R.string.fx_ev_value, value)
            else stringResource(R.string.fx_decimal_value, value)
        EffectSlider(parameter.label, display, value, parameter.range, enabled,
            { onEdit(parameter.edit(fx, it)) }, onCommit)
    }
}

@Composable
private fun EffectSlider(label: Int, display: String, value: Float, range: ClosedFloatingPointRange<Float>,
    enabled: Boolean, onChange: (Float) -> Unit, onCommit: () -> Unit) {
    val name = stringResource(label)
    CompactParameter(name, display, value, range, enabled, onChange, onCommit)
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

/** The persistent preview host supports a real frozen animation clock. */
internal const val PREVIEW_PLAYBACK_BOUND = true

/** Persistent source-anchored regional GLES playback, including truthful renderer status. */
@Composable
internal fun RegionalPreviewSlot(photo: Bitmap, scene: PhotoScene, fps: Int,
    regional: RegionRenderInput, modifier: Modifier = Modifier, playing: Boolean = true,
    placement: PreviewPlacement? = null,
    onStatus: (LivePhotoPreviewStatus) -> Unit = {}) {
    RegionalLivePhotoPreview(photo, scene, fps, regional, modifier, playing = playing,
        placement = placement, onStatus = onStatus)
}
