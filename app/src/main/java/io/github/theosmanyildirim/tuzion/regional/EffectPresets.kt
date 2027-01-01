package io.github.theosmanyildirim.tuzion.regional

import io.github.theosmanyildirim.tuzion.graphics.RegionalMotionKind
import io.github.theosmanyildirim.tuzion.graphics.RegionalParticleKind

/** Explicit user-selected presets; no implicit migration, mask/seed/falloff mutation,
 * or changes to the inactive effect family. Reselecting the same kind is a no-op.
 */
internal fun RegionParams.motionPreset(kind: RegionalMotionKind): RegionParams {
    if (kind == motionKind) return this
    return when (kind) {
        RegionalMotionKind.WIND -> copy(motionKind = kind, amplitude = .008f, periodSeconds = 4f,
            directionX = 1f, directionY = 0f)
        RegionalMotionKind.BREATH -> copy(motionKind = kind, amplitude = .009f, periodSeconds = 5f, breathHorizontal = .65f)
        RegionalMotionKind.SWAY -> copy(motionKind = kind, amplitude = .008f, periodSeconds = 5f)
        RegionalMotionKind.RIPPLE -> copy(motionKind = kind, amplitude = .006f, periodSeconds = 4f, motionFrequency = 4f)
    }
}

internal fun RegionParams.particlePreset(kind: RegionalParticleKind): RegionParams {
    if (kind == particleKind) return this
    val defaults = when (kind) {
        RegionalParticleKind.DUST -> ParticlePreset(1f, 0f, 64, .35f, 3f, .04f, 2f, 0xffffe7c7.toInt(), .7f, .08f, 0f, 1f)
        RegionalParticleKind.POLLEN -> ParticlePreset(0f, -1f, 48, .38f, 3f, .025f, 7f, 0xffffe6a1.toInt(), .75f, .12f, .005f, 1f)
        RegionalParticleKind.FIREFLY -> ParticlePreset(0f, -1f, 24, .55f, 4f, .018f, 8f, 0xffffe37c.toInt(), .8f, .12f, 0f, 1f)
        RegionalParticleKind.RAIN -> ParticlePreset(0f, 1f, 128, .42f, 2f, .14f, 2f, 0xffccdff7.toInt(), .12f, .01f, .035f, 7f)
        RegionalParticleKind.SNOW -> ParticlePreset(0f, 1f, 96, .48f, 3f, .035f, 8f, 0xfff1f7ff.toInt(), .5f, .10f, .005f, 1f)
    }
    return copy(particleKind = kind, directionX = defaults.x, directionY = defaults.y,
        count = defaults.count, opacity = defaults.opacity, radius = defaults.radius, speed = defaults.speed,
        lifetimeSeconds = defaults.life, colorArgb = defaults.color, particleSpread = defaults.spread,
        particleTurbulence = defaults.turbulence, particleGravity = defaults.gravity, particleStretch = defaults.stretch)
}

private data class ParticlePreset(val x: Float, val y: Float, val count: Int, val opacity: Float,
    val radius: Float, val speed: Float, val life: Float, val color: Int, val spread: Float,
    val turbulence: Float, val gravity: Float, val stretch: Float)

internal fun RegionLayer.motionPivot(): UV =
    if (params.pivotAuto) mask.centroid else UV(params.pivotX, params.pivotY)
