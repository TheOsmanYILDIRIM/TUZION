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
        assertEquals(PhotoEffects(saturation = 2f), PhotoEffects.read { values[it] })
        assertEquals(PhotoEffects(), PhotoEffects(exposure = Float.NaN,
            saturation = Float.NEGATIVE_INFINITY, temperature = Float.NaN,
            shadows = Float.NaN).normalized())
    }

    @Test fun codecRoundTripPreservesAllSevenColorKeys() {
        val fx = PhotoEffects(.75f, 1.5f, .3f, 1.2f, -.4f, .3f, -.2f)
        val jsonNumbers = fx.values().mapValues { (_, n) -> n.toDouble() }
        assertEquals(7, jsonNumbers.size)
        assertEquals(fx, PhotoEffects.read { jsonNumbers[it] })
        val prefs = fx.values("draft_")
        assertEquals(setOf("draft_fx_exposure", "draft_fx_saturation", "draft_fx_vignette",
            "draft_fx_contrast", "draft_fx_temperature", "draft_fx_shadows", "draft_fx_highlights"), prefs.keys)
        assertEquals(fx, PhotoEffects.read("draft_") { prefs[it] })
    }

    @Test fun draftWritesAndCancellationCannotChangeActiveEffectKeys() {
        val active = PhotoEffects(exposure = -.8f, contrast = .7f)
        val draft = PhotoEffects(vignette = .4f, contrast = 1.4f, temperature = -.3f, shadows = .2f, highlights = -.5f)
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

    @Test fun extendedColorsClampAndReset() {
        val raw = PhotoEffects(contrast = 9f, temperature = Float.NaN, shadows = -9f,
            highlights = .7f, exposure = 1f)
        val n = raw.normalized()
        assertEquals(2f, n.contrast, 0f)
        assertEquals(0f, n.temperature, 0f)
        assertEquals(-1f, n.shadows, 0f)
        assertEquals(.7f, n.highlights, 0f)
        assertEquals(PhotoEffects(), n.resetColor())
    }

    @Test fun sceneUsesTypedCropAndColorOnly() {
        val crop = PhotoCrop(.1f, .9f, .4f, .1f, .25f)
        val scene = PhotoEffects(contrast = 1.4f, shadows = .2f).scene(crop)
        assertEquals(crop, scene.crop)
        assertEquals(.3f, scene.crop.horizontalAnchor, .00001f)
        assertEquals(1.4f, scene.contrast, 0f)
        assertEquals(.2f, scene.shadows, 0f)
        assertFalse(scene.effectsIdentity)
        assertTrue(PhotoEffects().scene(crop).effectsIdentity)
    }

    @Test fun oldGlobalKeysIgnoredAndNeverWrittenAcrossPrefixes() {
        val old = mapOf("fx_wind_amplitude" to .02f, "fx_wind_period" to 9f,
            "fx_dust_count" to 256, "fx_dust_opacity" to 1f,
            "fx_dust_radius" to 12f, "fx_dust_seed" to 123)
        for (prefix in listOf("", "draft_", "active_")) {
            val prefs = old.mapKeys { prefix + it.key }
            assertEquals(PhotoEffects(), PhotoEffects.read(prefix, prefs::get))
            assertTrue(PhotoEffects.read(prefix, prefs::get).scene(PhotoCrop()).effectsIdentity)
            assertTrue(PhotoEffects().values(prefix).keys.intersect(prefs.keys).isEmpty())
            val mixed = prefs + mapOf(prefix + "fx_temperature" to .4f)
            assertEquals(PhotoEffects(temperature = .4f), PhotoEffects.read(prefix, mixed::get))
        }
    }
}
