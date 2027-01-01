package io.github.theosmanyildirim.tuzion.ui

import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import org.junit.Assert.*
import org.junit.Test

class PhotoEffectsTest {
    @Test fun legacyRecordsAreIdentity() {
        val legacy = mapOf("uri" to "content://example/photo", "start" to .2)
        val effects = PhotoEffects.read { legacy[it] }
        assertEquals(PhotoEffects(), effects)
        assertTrue(effects.scene(PhotoCrop()).effectsIdentity)
        assertEquals(PhotoEffects(), PhotoEffects.read("active_") { legacy[it] })
    }

    @Test fun malformedAndOutOfRangeValuesSanitizeIndependently() {
        val values = mapOf(
            "fx_exposure" to Double.NaN, "fx_saturation" to 20.0,
            "fx_vignette" to -1f, "fx_wind_amplitude" to 2.0,
            "fx_wind_period" to Float.POSITIVE_INFINITY, "fx_dust_count" to 999L,
            "fx_dust_opacity" to "broken", "fx_dust_radius" to 0.0,
            "fx_dust_seed" to 1.5,
        )
        assertEquals(PhotoEffects(saturation = 2f, windAmplitude = .02f, dustCount = 256,
            dustRadius = 1f), PhotoEffects.read { values[it] })
        assertEquals(PhotoEffects(), PhotoEffects(exposure = Float.NaN,
            saturation = Float.NEGATIVE_INFINITY, windPeriod = Float.NaN,
            dustOpacity = Float.NaN).normalized())
    }

    @Test fun codecRoundTripPreservesTypedValuesAndAllThirteenKeys() {
        val fx = PhotoEffects(.75f, 1.5f, .3f, .012f, 7f, 80, .7f, 6f, Int.MIN_VALUE, 1.2f, -.4f, .3f, -.2f)
        val jsonNumbers = fx.values().mapValues { (_, n) -> if (n is Float) n.toDouble() else n }
        assertEquals(13, jsonNumbers.size)
        assertEquals(fx, PhotoEffects.read { jsonNumbers[it] })
        val prefs = fx.values("draft_")
        assertTrue(prefs["draft_fx_dust_seed"] is Int)
        assertTrue(prefs["draft_fx_dust_count"] is Int)
        assertTrue(prefs["draft_fx_wind_amplitude"] is Float)
        assertEquals(fx, PhotoEffects.read("draft_") { prefs[it] })
    }

    @Test fun draftWritesAndCancellationCannotChangeActiveEffectKeys() {
        val active = PhotoEffects(exposure = -.8f, dustCount = 23)
        val draft = PhotoEffects(vignette = .4f, windAmplitude = .015f, contrast = 1.4f, temperature = -.3f, shadows = .2f, highlights = -.5f)
        val prefs = active.values("active_").toMutableMap()
        prefs.putAll(draft.values("draft_"))
        // Cancellation performs no active commit. The production codec writes only its prefix.
        assertEquals(active, PhotoEffects.read("active_") { prefs[it] })
        assertEquals(draft, PhotoEffects.read("draft_") { prefs[it] })
        assertTrue(draft.values("draft_").keys.intersect(active.values("active_").keys).isEmpty())
        prefs.putAll(draft.values("active_"))
        assertEquals(draft, PhotoEffects.read("active_") { prefs[it] })
    }

    @Test fun normalizationKeepsCropFpsAndVideoIdentity() {
        val item = LocalItem("content://example/photo", "test", "photo",
            start = .8f, end = .2f, y = .7f, fps = 60, effects = PhotoEffects(exposure = 7f))
        val normalized = item.normalized()
        assertEquals(.2f, normalized.start, 0f)
        assertEquals(.8f, normalized.end, 0f)
        assertEquals(.7f, normalized.y, 0f)
        assertEquals(60, normalized.fps)
        assertEquals(2f, normalized.effects.exposure, 0f)
        assertEquals(normalized.copy(effects = PhotoEffects()), normalized.copy(effects = PhotoEffects()).normalized())
        val video = item.copy(kind = "video").normalized()
        assertEquals(PhotoEffects(), video.effects)
        assertEquals(normalized.start, video.start, 0f)
        assertEquals(normalized.end, video.end, 0f)
    }

    @Test fun extendedColorsClampAndResetWithoutLosingLegacy() {
        val raw = PhotoEffects(contrast = 9f, temperature = Float.NaN, shadows = -9f,
            highlights = .7f, exposure = 1f, dustCount = 5)
        val n = raw.normalized()
        assertEquals(2f, n.contrast, 0f)
        assertEquals(0f, n.temperature, 0f)
        assertEquals(-1f, n.shadows, 0f)
        assertEquals(.7f, n.highlights, 0f)
        assertEquals(PhotoEffects(dustCount = 5), n.resetColor())
        assertEquals(n.copy(dustCount = 0), n.resetLegacy())
        assertTrue(n.legacyPresent)
        assertFalse(PhotoEffects(contrast = 1.3f).legacyPresent)
    }

    @Test fun sceneUsesTypedCropAndOnlyEnablesOptInEffects() {
        val crop = PhotoCrop(.1f, .9f, .4f, .1f, .25f)
        val fx = PhotoEffects(windAmplitude = .01f, windPeriod = 9f,
            dustCount = 16, dustOpacity = .4f, dustSeed = -7)
        val scene = fx.scene(crop)
        assertEquals(crop, scene.crop)
        assertEquals(.3f, scene.crop.horizontalAnchor, .00001f)
        assertEquals(.01f, scene.windAmplitude, 0f)
        assertEquals(9f, scene.windPeriodSeconds, 0f)
        assertEquals(16, scene.dustCount)
        assertEquals(-7, scene.dustSeed)
        assertTrue(scene.dustActive)
        assertFalse(scene.effectsIdentity)
        assertTrue(PhotoEffects(dustCount = 16, dustOpacity = 0f).scene(crop).effectsIdentity)
    }
}
