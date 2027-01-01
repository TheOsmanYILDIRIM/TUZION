package io.github.theosmanyildirim.tuzion.wallpaper

import io.github.theosmanyildirim.tuzion.graphics.PhotoScene
import org.junit.Assert.*
import org.junit.Test

class WallpaperEffectsTest {
    @Test fun missingValuesAreIdentity() {
        assertEquals(PhotoScene(), readEffects { null })
        assertFalse(readEffects { null }.motionActive)
    }

    @Test fun corruptAndOutOfRangePreferencesSanitize() {
        val fields = mapOf("fx_exposure" to Float.NaN, "fx_saturation" to 7f,
            "fx_vignette" to -1f, "fx_wind_amplitude" to .5f,
            "fx_wind_period" to Float.POSITIVE_INFINITY, "fx_dust_count" to 999,
            "fx_dust_opacity" to "bad", "fx_dust_radius" to 0f, "fx_dust_seed" to Int.MIN_VALUE)
        val scene = readEffects(fields::get)
        assertEquals(0f, scene.exposure, 0f)
        assertEquals(2f, scene.saturation, 0f)
        assertEquals(0f, scene.vignette, 0f)
        assertEquals(.02f, scene.windAmplitude, 0f)
        assertEquals(4f, scene.windPeriodSeconds, 0f)
        assertEquals(256, scene.dustCount)
        assertEquals(.25f, scene.dustOpacity, 0f)
        assertEquals(1f, scene.dustRadius, 0f)
        assertEquals(Int.MIN_VALUE, scene.dustSeed)
    }

    @Test fun physicalCropOrderAndFixedLeftMatchCanvas() {
        val scene = PhotoScene(exposure = 1f)
        val fixed = sceneWithCrop(scene, .8f, .2f, .7f, null)
        assertEquals(.2f, fixed.crop.horizontalAnchor, .0001f)
        assertEquals(.8f, sceneWithCrop(scene, .8f, .2f, .7f, 1f).crop.horizontalAnchor, .0001f)
        assertEquals(.5f, sceneWithCrop(scene, .8f, .2f, .7f, .5f).crop.horizontalAnchor, .0001f)
        assertEquals(.2f, sceneWithCrop(scene, .8f, .2f, .7f, Float.NaN).crop.horizontalAnchor, .0001f)
        assertEquals(.7f, fixed.crop.verticalAnchor, .0001f)
        assertEquals(1f, fixed.exposure, 0f)
    }

    @Test fun staticAndMotionDecisions() {
        assertFalse(PhotoScene(exposure = 1f, vignette = .5f).motionActive)
        assertFalse(PhotoScene(dustCount = 2, dustOpacity = 0f).motionActive)
        assertTrue(PhotoScene(dustCount = 2).motionActive)
        assertTrue(PhotoScene(windAmplitude = .01f).motionActive)
        assertTrue(PhotoScene(dustCount = 0, windPeriodSeconds = 16f).effectsIdentity)
    }

    @Test fun cadenceIsBoundedAndInvalidFpsDefaults() {
        assertEquals(67L, frameIntervalMillis(15))
        assertEquals(34L, frameIntervalMillis(30))
        assertEquals(17L, frameIntervalMillis(60))
        assertEquals(34L, frameIntervalMillis(120))
        assertEquals(30, sanitizeFps("60"))
    }

    @Test fun schedulerDoesNotQueueOrRedrawStaticScenesWithoutDirtyWork() {
        val grade = PhotoScene(exposure = 1f)
        val motion = PhotoScene(windAmplitude = .01f)
        assertTrue(shouldRenderEffect(true, false, true, grade))
        assertFalse(shouldRenderEffect(true, false, false, grade))
        assertTrue(shouldRenderEffect(true, false, false, motion))
        assertFalse(shouldRenderEffect(true, true, true, motion))
        assertFalse(shouldRenderEffect(false, false, true, motion))
    }

    @Test fun staleGenerationAndHiddenMotionCannotRender() {
        val gate = RenderGate()
        gate.visible = true
        gate.interactive = true
        gate.surface(true)
        val epoch = gate.generation
        assertTrue(gate.accepts(epoch))
        gate.visible = false
        assertFalse(gate.accepts(epoch))
        gate.surface(false)
        gate.surface(true)
        gate.visible = true
        assertFalse(gate.accepts(epoch))
        gate.interactive = false
        assertFalse(gate.open)
        gate.destroy()
        assertFalse(gate.open)
    }
}
