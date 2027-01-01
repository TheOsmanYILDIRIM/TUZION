package io.github.theosmanyildirim.tuzion.graphics

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30 as GL
import android.opengl.GLUtils
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Expected surface/context failures invalidate the active generation. */
class RendererFailure(message: String) : IllegalStateException(message)

/** Shares the renderer's EGL initialization lease across its independent engine threads. */
private object DisplayLease {
    private var users = 0
    private var display = EGL14.EGL_NO_DISPLAY

    @Synchronized
    fun acquire(): EGLDisplay {
        if (users == 0) {
            val candidate = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (candidate == EGL14.EGL_NO_DISPLAY) throw eglFailure("eglGetDisplay")
            if (!EGL14.eglInitialize(candidate, IntArray(1), 0, IntArray(1), 0)) {
                throw eglFailure("eglInitialize")
            }
            display = candidate
        }
        users++
        return display
    }

    @Synchronized
    fun release(value: EGLDisplay) {
        check(users > 0 && value == display)
        if (--users == 0) {
            EGL14.eglTerminate(display)
            display = EGL14.EGL_NO_DISPLAY
        }
    }
}

private fun eglFailure(operation: String): RendererFailure =
    RendererFailure("$operation failed: EGL 0x${EGL14.eglGetError().toString(16)}")

/**
 * Standalone renderer. Construct and call every method on one dedicated owner thread.
 * No timers, callbacks, Surface.release(), bitmap recycling or retained Bitmap references.
 * Attach generations must strictly increase (including after failed attach/context loss).
 * Stale submit/upload/resize/draw/detach are ignored (false); close is permanent.
 */
class PhotoRenderer(private val assets: AssetManager) : AutoCloseable {
    private val owner = Thread.currentThread()
    private var closed = false
    private var lastGeneration = -1L
    private var activeGeneration = -1L
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    // Borrowed from the host for the lifetime of this attachment; never release it here.
    private var nativeWindow: Surface? = null
    private var windowConfig: EGLConfig? = null
    private var resizeRebindPending = false
    private var width = 0
    private var height = 0
    private var scene = PhotoScene()
    private var regional = RegionalScene()
    private var regionalProgram: Program? = null
    private var regionalMaskTexture = 0
    private var motionMaskNonempty = false
    private var emitterWeights: EmitterWeights? = null
    private var regionalRevision = -1L
    private val legacyGeometry = EmitterGeometry()
    private class EmitterGeometry(var vao: Int = 0, var vbo: Int = 0, var seed: Int? = null)
    private class LayerMask(val motion: Boolean, val texture: Int = 0,
                            val weights: EmitterWeights? = null) {
        val geometry = EmitterGeometry()
    }
    private data class MotionDraw(val motion: RegionalMotion, val texture: Int)
    private data class EmitterDraw(val emitter: RegionalEmitter, val mask: LayerMask)
    private var stackMode = false
    private var stack = emptyList<RegionalLayerScene>()
    private val stackMasks = LinkedHashMap<String, LayerMask>()
    private var stackRevision = -1L
    private var motions = emptyList<MotionDraw>()
    private var emitters = emptyList<EmitterDraw>()
    private val layerWind = FloatArray(MAX_REGIONAL_LAYERS * 4)
    private val layerSamplerNames = List(MAX_REGIONAL_LAYERS) { "uLayerMask$it" }
    private var cachedCrop: CropRect? = null
    private var photoProgram: Program? = null
    private var dustProgram: Program? = null
    private var vao = 0
    private var dustVao = 0
    private var dustVbo = 0
    private var uploadedDustSeed: Int? = null
    private var photoTexture = 0
    private var maskTexture = 0
    private var photoWidth = 0
    private var photoHeight = 0
    private var uploadRevision = -1L
    private var maxTextureSize = 0
    private var lastTime = -1L
    private val query = IntArray(1)

    private fun ownerCheck() {
        check(Thread.currentThread() === owner) { "Renderer owner thread violation" }
    }

    private fun active(generation: Long): Boolean {
        ownerCheck()
        return !closed && activeGeneration >= 0 && generation == activeGeneration
    }

    fun attach(surface: Surface, generation: Long, width: Int, height: Int) {
        ownerCheck()
        check(!closed)
        require(generation >= 0 && generation > lastGeneration)
        require(width > 0 && height > 0 && surface.isValid)
        check(EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT ||
            EGL14.eglGetCurrentContext() == context) { "Dedicated EGL thread required" }
        releaseAttachment()
        lastGeneration = generation
        try {
            display = DisplayLease.acquire()
            val attrs = intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RENDERABLE_TYPE, 0x40, // EGL_OPENGL_ES3_BIT_KHR
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 0, EGL14.EGL_STENCIL_SIZE, 0,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            if (!EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) || count[0] == 0) {
                throw eglFailure("eglChooseConfig ES3 RGBA8")
            }
            val config = configs[0] ?: throw RendererFailure("No EGL config")
            nativeWindow = surface
            windowConfig = config
            if (!EGL14.eglBindAPI(EGL14.EGL_OPENGL_ES_API)) throw eglFailure("eglBindAPI")
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            if (context == EGL14.EGL_NO_CONTEXT) throw eglFailure("eglCreateContext")
            window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            if (window == EGL14.EGL_NO_SURFACE) throw eglFailure("eglCreateWindowSurface")
            makeCurrent()
            GL.glGetIntegerv(GL.GL_MAX_TEXTURE_SIZE, query, 0)
            maxTextureSize = minOf(query[0], 4096)
            if (maxTextureSize <= 0) throw RendererFailure("No supported texture size")
            GL.glGetIntegerv(GL.GL_MAX_TEXTURE_IMAGE_UNITS, query, 0)
            if (query[0] < 3 + MAX_REGIONAL_LAYERS)
                throw RendererFailure("Regional stack needs 11 fragment texture units; device exposes ${query[0]}")
            GL.glGenVertexArrays(1, query, 0)
            vao = query[0]
            if (vao == 0) throw RendererFailure("No vertex array")
            GL.glBindVertexArray(vao)
            photoProgram = program("photo", listOf("uPhoto", "uMask", "uCrop", "uTexel", "uWind",
                "uPhase", "uExposure", "uSaturation", "uVignette", "uGrade", "uRegionalMask", "uRegionalWind",
                "uLayerWind[0]", "uLayerCount") + layerSamplerNames)
            dustProgram = program("dust", listOf("uPhase", "uViewport", "uRadius", "uOpacity"))
            regionalProgram = program("regional_dust", listOf("uPhase", "uCrop", "uViewport", "uMotion", "uRadius", "uColor"))
            GL.glDisable(GL.GL_DEPTH_TEST)
            GL.glDisable(GL.GL_CULL_FACE)
            GL.glDisable(GL.GL_SCISSOR_TEST)
            GL.glDisable(GL.GL_DITHER)
            checkGl("initialize")
            this.width = width
            this.height = height
            activeGeneration = generation
        } catch (e: Exception) {
            releaseAttachment()
            throw e
        }
    }

    fun resize(generation: Long, width: Int, height: Int): Boolean {
        if (!active(generation)) return false
        require(width > 0 && height > 0)
        if (this.width != width || this.height != height) resizeRebindPending = true
        this.width = width
        this.height = height
        cachedCrop = null
        return true
    }

    fun submit(generation: Long, snapshot: PhotoScene): Boolean {
        if (!active(generation)) return false
        if (scene.crop != snapshot.crop) cachedCrop = null
        scene = snapshot
        return true
    }

    /** Parameters may be staged before masks; absent/blank masks never enable an effect. */
    fun submitRegional(generation: Long, snapshot: RegionalScene): Boolean {
        if (!active(generation)) return false
        if (stackMode) {
            gpu { makeCurrent(); clearStackMasks() }
            stack = emptyList()
            stackMode = false
        }
        regional = snapshot
        return true
    }

    /** Owner-thread gates reflect uploaded nonempty masks, not just configured parameters. */
    fun regionalAnimationActive(generation: Long): Boolean =
        active(generation) && if (stackMode) motions.isNotEmpty() || emitters.isNotEmpty()
        else regional.animationActive(motionMaskNonempty, emitterWeights?.total?.let { it > 0 } == true)

    fun regionalEffectsIdentity(generation: Long): Boolean =
        !regionalAnimationActive(generation)

    /**
     * Immutable revision identifies the pair of masks. null clears a slot; old revisions rejected.
     * Upload photo first. Every new photo upload revision clears regional masks; re-upload the pair.
     * Caller owns opaque software sRGB ARGB_8888 bitmaps; red channel is data (0..255).
     * Mask dimensions independent of photo, max side 1024; aspect must match within pixel rounding.
     * Emitter weights are prepared once here; no retained Bitmap references.
     */
    fun uploadRegionalMasks(generation: Long, revision: Long, motionMask: Bitmap?, emitterMask: Bitmap?): Boolean {
        if (!active(generation) || photoTexture == 0 || stackMode) return false
        require(revision >= 0)
        if (revision < regionalRevision) return false
        if (revision == regionalRevision) return true
        val motionPixels = motionMask?.let { readMask(it) }
        val packedMotion = if (motionMask != null && motionPixels != null &&
            motionPixels.any { pixel -> ((pixel ushr 16) and 255) != 0 })
            packedMotionMask(motionMask.width, motionMask.height, motionPixels) else null
        val motionNonempty = packedMotion?.any { pixel -> ((pixel ushr 8) and 255) != 0 } == true
        val weights = emitterMask?.let { EmitterWeights(it.width, it.height, readMask(it)) }
        return gpu {
            makeCurrent()
            val nextMotion = if (motionNonempty && motionMask != null && packedMotion != null) {
                val derived = Bitmap.createBitmap(packedMotion, motionMask.width, motionMask.height, Bitmap.Config.ARGB_8888)
                try {
                    derived.setHasAlpha(false)
                    texture(derived)
                } finally { derived.recycle() }
            } else 0
            deleteTexture(regionalMaskTexture)
            regionalMaskTexture = nextMotion
            motionMaskNonempty = motionNonempty
            emitterWeights = weights?.takeIf { it.total > 0 }
            legacyGeometry.seed = null
            regionalRevision = revision
            true
        }
    }

    private fun readMask(bitmap: Bitmap): IntArray {
        validateBitmap(bitmap)
        require(bitmap.width <= 1024 && bitmap.height <= 1024)
        val expectedH = bitmap.width.toDouble() * photoHeight / photoWidth
        val expectedW = bitmap.height.toDouble() * photoWidth / photoHeight
        require(kotlin.math.abs(expectedH - bitmap.height) <= 1.0 ||
            kotlin.math.abs(expectedW - bitmap.width) <= 1.0) { "Regional mask aspect differs from source" }
        return IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }
    }

    /** Submit ordered parameters before uploading masks. Missing masks are identity.
     * Deletion and type changes discard old GPU resources; order/parameter changes retain them.
     */
    fun submitRegionalLayers(generation: Long, layers: List<RegionalLayerScene>): Boolean {
        if (!active(generation)) return false
        validateRegionalLayers(layers)
        if (stackMode && stack == layers) return true
        return gpu {
            makeCurrent()
            if (!stackMode) {
                clearRegionalMasks()
                regional = RegionalScene()
                stackMode = true
            }
            val types = layers.associate { it.id to (it.motion != null) }
            val iterator = stackMasks.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (types[entry.key] != entry.value.motion) {
                    releaseLayerMask(entry.value)
                    iterator.remove()
                }
            }
            stack = layers.toList()
            rebuildStackDraws()
            true
        }
    }

    /** Full replacement. Missing entries clear; bitmap ownership stays with the caller. */
    fun uploadRegionalLayerMasks(generation: Long, revision: Long, masks: Map<String, Bitmap>): Boolean =
        uploadRegionalLayerMasks(generation, revision, masks, emptySet())

    /** Incremental replacement: retain only explicitly named unchanged IDs; other omissions clear.
     * Host must invalidate retained IDs after source/legacy-mask upload or type change.
     */
    fun uploadRegionalLayerMasks(generation: Long, revision: Long, masks: Map<String, Bitmap>,
                                 retain: Set<String>): Boolean {
        if (!active(generation) || photoTexture == 0 || !stackMode) return false
        require(revision >= 0)
        if (revision < stackRevision) return false
        if (revision == stackRevision) return true
        val types = stack.associate { it.id to (it.motion != null) }
        require(masks.keys.all { it in types } && retain.all { it in stackMasks && it in types } &&
            masks.keys.none { it in retain }) { "Unknown or overlapping regional mask ID" }
        return gpu {
            makeCurrent()
            // Release replaced resources first; even a full update stays within the eight-layer budget.
            val iterator = stackMasks.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in retain) {
                    releaseLayerMask(entry.value)
                    iterator.remove()
                }
            }
            for ((id, bitmap) in masks) {
                val pixels = readMask(bitmap)
                val motion = types.getValue(id)
                val mask = if (motion) {
                    val packed = packedMotionMask(bitmap.width, bitmap.height, pixels)
                    val tex = if (packed.any { ((it ushr 8) and 255) != 0 }) {
                        val derived = Bitmap.createBitmap(packed, bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
                        try { derived.setHasAlpha(false); texture(derived) }
                        finally { derived.recycle() }
                    } else 0
                    LayerMask(true, texture = tex)
                } else LayerMask(false, weights = EmitterWeights(bitmap.width, bitmap.height, pixels)
                    .takeIf { it.total > 0 })
                stackMasks[id] = mask
            }
            stackRevision = revision
            rebuildStackDraws()
            true
        }
    }

    private fun rebuildStackDraws() {
        motions = stack.mapNotNull { layer ->
            val motion = layer.motion
            val mask = stackMasks[layer.id]
            if (motion != null && motion.enabled && mask != null && mask.texture != 0)
                MotionDraw(motion, mask.texture) else null
        }
        emitters = stack.mapNotNull { layer ->
            val emitter = layer.emitter
            val mask = stackMasks[layer.id]
            if (emitter != null && emitter.enabled && mask != null && mask.weights != null)
                EmitterDraw(emitter, mask) else null
        }
    }

    private fun releaseLayerMask(mask: LayerMask) {
        deleteTexture(mask.texture)
        if (mask.geometry.vao != 0) GL.glDeleteVertexArrays(1, intArrayOf(mask.geometry.vao), 0)
        if (mask.geometry.vbo != 0) GL.glDeleteBuffers(1, intArrayOf(mask.geometry.vbo), 0)
    }

    private fun clearStackMasks() {
        for (mask in stackMasks.values) releaseLayerMask(mask)
        stackMasks.clear()
        stackRevision = -1L
        motions = emptyList()
        emitters = emptyList()
    }

    /** Clear source-specific masks before using a different upload revision. */
    private fun clearRegionalMasks() {
        deleteTexture(regionalMaskTexture)
        regionalMaskTexture = 0
        motionMaskNonempty = false
        emitterWeights = null
        legacyGeometry.seed = null
        regionalRevision = -1L
    }

    /**
     * Synchronous upload; caller keeps both bitmaps live and immutable until return.
     * Software ARGB_8888, sRGB, opaque photo and optional opaque grayscale red-channel mask.
     * Caller normalizes EXIF/color and flattens alpha before passing. Revision covers BOTH assets;
     * equal revision is a no-op, older revision rejected. After reattach upload again.
     * Never silently rescale an oversized source. No persistent CPU copy.
     */
    fun upload(generation: Long, revision: Long, photo: Bitmap, mask: Bitmap? = null): Boolean {
        if (!active(generation)) return false
        require(revision >= 0)
        if (revision < uploadRevision) return false
        if (revision == uploadRevision) return true
        validateBitmap(photo)
        if (mask != null) {
            validateBitmap(mask)
            require(mask.width == photo.width && mask.height == photo.height) { "Mask must match source dimensions" }
        }
        return gpu {
            makeCurrent()
            val nextPhoto = texture(photo)
            var nextMask = 0
            try {
                if (mask != null) nextMask = texture(mask)
            } catch (e: Exception) {
                deleteTexture(nextPhoto)
                throw e
            }
            deleteTexture(photoTexture)
            deleteTexture(maskTexture)
            photoTexture = nextPhoto
            maskTexture = nextMask
            photoWidth = photo.width
            photoHeight = photo.height
            uploadRevision = revision
            clearRegionalMasks()
            clearStackMasks()
            cachedCrop = null
            true
        }
    }

    /** Draw once. False means stale generation, missing photo, or pending native resize. */
    fun draw(generation: Long, monotonicNanos: Long): Boolean {
        if (!active(generation) || photoTexture == 0) return false
        require(monotonicNanos >= 0 && monotonicNanos >= lastTime) { "Nonmonotonic frame time" }
        check(scene.windAmplitude == 0f || maskTexture != 0) { "Enabled wind requires a mask" }
        return gpu {
            makeCurrent()
            // Some TextureView EGL implementations keep the dequeued back buffer's old
            // dimensions until the window is rebound. Never publish a wrong-size crop.
            // Rebind at most once per requested resize, keeping the same EGL context,
            // textures, shaders, mask revisions, animation time and TextureView.
            var actualWidth = surfaceDimension(EGL14.EGL_WIDTH)
            var actualHeight = surfaceDimension(EGL14.EGL_HEIGHT)
            if ((actualWidth != width || actualHeight != height) && resizeRebindPending) {
                resizeRebindPending = false
                android.util.Log.i("TuzionRenderer", "Rebind resized EGL window ${actualWidth}x${actualHeight} -> ${width}x${height}")
                rebindWindow()
                actualWidth = surfaceDimension(EGL14.EGL_WIDTH)
                actualHeight = surfaceDimension(EGL14.EGL_HEIGHT)
            }
            if (actualWidth != width || actualHeight != height) {
                android.util.Log.w("TuzionRenderer", "Waiting for EGL size ${actualWidth}x${actualHeight}, expected ${width}x${height}")
                return@gpu false
            }
            resizeRebindPending = false
            GL.glViewport(0, 0, width, height)
            GL.glBindVertexArray(vao)
            GL.glDisable(GL.GL_BLEND)
            val crop = cachedCrop ?: coverCrop(photoWidth, photoHeight, width, height, scene.crop).also { cachedCrop = it }
            val p = checkNotNull(photoProgram)
            GL.glUseProgram(p.handle)
            GL.glActiveTexture(GL.GL_TEXTURE0)
            GL.glBindTexture(GL.GL_TEXTURE_2D, photoTexture)
            GL.glUniform1i(p["uPhoto"], 0)
            GL.glActiveTexture(GL.GL_TEXTURE1)
            GL.glBindTexture(GL.GL_TEXTURE_2D, if (maskTexture != 0) maskTexture else photoTexture)
            GL.glUniform1i(p["uMask"], 1)
            GL.glUniform4f(p["uCrop"], crop.x, crop.y, crop.width, crop.height)
            GL.glUniform2f(p["uTexel"], 1f / photoWidth, 1f / photoHeight)
            GL.glUniform1f(p["uWind"], scene.windAmplitude)
            GL.glUniform1f(p["uPhase"], loopPhase(monotonicNanos, scene.windPeriodNanos))
            GL.glUniform1f(p["uExposure"], scene.exposure)
            GL.glUniform1f(p["uSaturation"], scene.saturation)
            GL.glUniform1f(p["uVignette"], scene.vignette)
            GL.glUniform4f(p["uGrade"], scene.contrast, scene.temperature, scene.shadows, scene.highlights)
            GL.glActiveTexture(GL.GL_TEXTURE2)
            GL.glBindTexture(GL.GL_TEXTURE_2D, if (regionalMaskTexture != 0) regionalMaskTexture else photoTexture)
            GL.glUniform1i(p["uRegionalMask"], 2)
            val motion = regional.motion
            if (motion != null && regional.motionActive(motionMaskNonempty)) {
                GL.glUniform4f(p["uRegionalWind"], motion.directionX, motion.directionY, motion.amplitude,
                    loopPhase(monotonicNanos, motion.periodNanos))
            } else GL.glUniform4f(p["uRegionalWind"], 0f, 0f, 0f, 0f)
            GL.glUniform1i(p["uLayerCount"], motions.size)
            for (i in 0 until MAX_REGIONAL_LAYERS) {
                GL.glActiveTexture(GL.GL_TEXTURE3 + i)
                val draw = if (i < motions.size) motions[i] else null
                GL.glBindTexture(GL.GL_TEXTURE_2D, draw?.texture ?: photoTexture)
                GL.glUniform1i(p[layerSamplerNames[i]], 3 + i)
                if (draw != null) {
                    val m = draw.motion
                    layerWind[i * 4] = m.directionX
                    layerWind[i * 4 + 1] = m.directionY
                    layerWind[i * 4 + 2] = m.amplitude
                    layerWind[i * 4 + 3] = loopPhase(monotonicNanos, m.periodNanos)
                }
            }
            if (motions.isNotEmpty()) GL.glUniform4fv(p["uLayerWind[0]"], motions.size, layerWind, 0)
            GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
            if (scene.dustActive) {
                val d = checkNotNull(dustProgram)
                GL.glUseProgram(d.handle)
                prepareDustGeometry(scene.dustSeed)
                GL.glBindVertexArray(dustVao)
                GL.glUniform1f(d["uPhase"], loopPhase(monotonicNanos, 8_000_000_000L))
                GL.glUniform2f(d["uViewport"], width.toFloat(), height.toFloat())
                GL.glUniform1f(d["uRadius"], scene.dustRadius)
                GL.glUniform1f(d["uOpacity"], scene.dustOpacity)
                GL.glEnable(GL.GL_BLEND)
                GL.glBlendFunc(GL.GL_ONE, GL.GL_ONE_MINUS_SRC_ALPHA)
                // One batched draw from immutable per-seed vertex data.
                GL.glDrawArrays(GL.GL_TRIANGLES, 0, scene.dustCount * 6)
                GL.glDisable(GL.GL_BLEND)
            }
            val emitter = regional.emitter
            val weights = emitterWeights
            if (emitter != null && weights != null && regional.emitterActive(weights.total > 0))
                drawRegionalEmitter(emitter, weights, legacyGeometry, crop, monotonicNanos)
            for (i in emitters.indices) {
                val draw = emitters[i]
                drawRegionalEmitter(draw.emitter, checkNotNull(draw.mask.weights), draw.mask.geometry, crop, monotonicNanos)
            }
            checkGl("draw")
            if (!EGL14.eglSwapBuffers(display, window)) throw eglFailure("eglSwapBuffers")
            lastTime = monotonicNanos
            true
        }
    }

    fun detach(generation: Long): Boolean {
        if (!active(generation)) return false
        releaseAttachment()
        return true
    }

    override fun close() {
        ownerCheck()
        if (closed) return
        releaseAttachment()
        closed = true
    }

    /** 256 quads, six vertices each, 36 KiB; uploaded once per seed/context.
     * No CPU particle motion, per-frame allocations, or per-frame buffer updates.
     */
    private fun prepareDustGeometry(seed: Int) {
        if (uploadedDustSeed == seed) return
        if (dustVao == 0) {
            GL.glGenVertexArrays(1, query, 0)
            dustVao = query[0]
            GL.glGenBuffers(1, query, 0)
            dustVbo = query[0]
            if (dustVao == 0 || dustVbo == 0) throw RendererFailure("Dust buffer allocation failed")
        }
        val bytes = ByteBuffer.allocateDirect(256 * 6 * 6 * 4).order(ByteOrder.nativeOrder())
        val vertices = bytes.asFloatBuffer()
        for (i in 0 until 256) {
            val x = dustUnit(seed, i, 0)
            val phase = dustUnit(seed, i, 1)
            val drift = dustUnit(seed, i, 2)
            val radius = dustUnit(seed, i, 3)
            for (corner in 0 until 6) {
                vertices.put(x).put(phase).put(drift).put(radius)
                vertices.put(if (corner == 1 || corner == 3 || corner == 5) 1f else -1f)
                vertices.put(if (corner == 2 || corner == 4 || corner == 5) 1f else -1f)
            }
        }
        vertices.flip()
        GL.glBindVertexArray(dustVao)
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, dustVbo)
        GL.glBufferData(GL.GL_ARRAY_BUFFER, bytes.capacity(), vertices, GL.GL_STATIC_DRAW)
        GL.glEnableVertexAttribArray(0)
        GL.glVertexAttribPointer(0, 4, GL.GL_FLOAT, false, 24, 0)
        GL.glEnableVertexAttribArray(1)
        GL.glVertexAttribPointer(1, 2, GL.GL_FLOAT, false, 24, 16)
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, 0)
        checkGl("dust geometry upload")
        uploadedDustSeed = seed
    }

    private fun drawRegionalEmitter(emitter: RegionalEmitter, weights: EmitterWeights,
                                    geometry: EmitterGeometry, crop: CropRect, monotonicNanos: Long) {
        val d = checkNotNull(regionalProgram)
        GL.glUseProgram(d.handle)
        prepareRegionalGeometry(weights, emitter.seed, geometry)
        GL.glBindVertexArray(geometry.vao)
        GL.glUniform1f(d["uPhase"], loopPhase(monotonicNanos, emitter.periodNanos))
        GL.glUniform4f(d["uCrop"], crop.x, crop.y, crop.width, crop.height)
        GL.glUniform2f(d["uViewport"], width.toFloat(), height.toFloat())
        GL.glUniform4f(d["uMotion"], emitter.directionX, emitter.directionY, emitter.speed, emitter.lifetimeSeconds)
        GL.glUniform1f(d["uRadius"], emitter.radius)
        val argb = emitter.colorArgb
        GL.glUniform4f(d["uColor"], ((argb ushr 16) and 255) / 255f,
            ((argb ushr 8) and 255) / 255f, (argb and 255) / 255f,
            (argb ushr 24) / 255f * emitter.opacity)
        GL.glEnable(GL.GL_BLEND)
        GL.glBlendFunc(GL.GL_ONE, GL.GL_ONE_MINUS_SRC_ALPHA)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, emitter.count * 6)
        GL.glDisable(GL.GL_BLEND)
    }

    /** Static 48 KiB vertex buffer rebuilt only for a new mask revision/seed/context. */
    private fun prepareRegionalGeometry(weights: EmitterWeights, seed: Int, geometry: EmitterGeometry) {
        if (geometry.seed == seed) return
        if (geometry.vao == 0) {
            GL.glGenVertexArrays(1, query, 0)
            geometry.vao = query[0]
            GL.glGenBuffers(1, query, 0)
            geometry.vbo = query[0]
            if (geometry.vao == 0 || geometry.vbo == 0) throw RendererFailure("Regional emitter buffer allocation failed")
        }
        val bytes = ByteBuffer.allocateDirect(256 * 6 * 8 * 4).order(ByteOrder.nativeOrder())
        val vertices = bytes.asFloatBuffer()
        for (i in 0 until 256) {
            val (x, y) = checkNotNull(weights.origin(seed, i))
            val phase = dustUnit(seed, i, 1)
            val spread = dustUnit(seed, i, 2)
            val speed = dustUnit(seed, i, 3)
            val size = dustUnit(seed xor 0x65acb813, i, 3)
            for (corner in 0 until 6) {
                vertices.put(x).put(y).put(phase).put(spread)
                vertices.put(speed).put(size)
                vertices.put(if (corner == 1 || corner == 3 || corner == 5) 1f else -1f)
                vertices.put(if (corner == 2 || corner == 4 || corner == 5) 1f else -1f)
            }
        }
        vertices.flip()
        GL.glBindVertexArray(geometry.vao)
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, geometry.vbo)
        GL.glBufferData(GL.GL_ARRAY_BUFFER, bytes.capacity(), vertices, GL.GL_STATIC_DRAW)
        GL.glEnableVertexAttribArray(0)
        GL.glVertexAttribPointer(0, 4, GL.GL_FLOAT, false, 32, 0)
        GL.glEnableVertexAttribArray(1)
        GL.glVertexAttribPointer(1, 4, GL.GL_FLOAT, false, 32, 16)
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, 0)
        checkGl("regional emitter geometry upload")
        geometry.seed = seed
    }

    private fun validateBitmap(bitmap: Bitmap) {
        require(!bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888)
        require(bitmap.width in 1..maxTextureSize && bitmap.height in 1..maxTextureSize) {
            "Bitmap exceeds explicit texture limit $maxTextureSize"
        }
        require(!bitmap.hasAlpha()) { "Caller must provide an opaque bitmap" }
        require(bitmap.colorSpace?.isSrgb == true) { "Caller must normalize bitmap to sRGB" }
    }

    private fun makeCurrent() {
        if (EGL14.eglGetCurrentContext() == context && EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW) == window) return
        if (!EGL14.eglMakeCurrent(display, window, window, context)) throw eglFailure("eglMakeCurrent")
    }

    private fun rebindWindow() {
        val target = checkNotNull(nativeWindow)
        val config = checkNotNull(windowConfig)
        if (!EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT))
            throw eglFailure("unbind resized window")
        if (!EGL14.eglDestroySurface(display, window)) throw eglFailure("destroy resized window")
        window = EGL14.EGL_NO_SURFACE
        window = EGL14.eglCreateWindowSurface(display, config, target, intArrayOf(EGL14.EGL_NONE), 0)
        if (window == EGL14.EGL_NO_SURFACE) throw eglFailure("create resized window")
        makeCurrent()
    }

    private fun surfaceDimension(attribute: Int): Int {
        if (!EGL14.eglQuerySurface(display, window, attribute, query, 0)) throw eglFailure("eglQuerySurface")
        return query[0]
    }

    private inline fun <T> gpu(block: () -> T): T {
        try {
            return block()
        } catch (e: RuntimeException) {
            // Context lost / bad window / GL failure: never keep invalid handles or swap again.
            releaseAttachment()
            throw e
        }
    }

    private fun texture(bitmap: Bitmap): Int {
        GL.glActiveTexture(GL.GL_TEXTURE0)
        GL.glGenTextures(1, query, 0)
        val id = query[0]
        if (id == 0) throw RendererFailure("Texture allocation failed")
        try {
            GL.glBindTexture(GL.GL_TEXTURE_2D, id)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
            GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4)
            GLUtils.texImage2D(GL.GL_TEXTURE_2D, 0, bitmap, 0)
            checkGl("texture upload")
            return id
        } catch (e: Exception) {
            deleteTexture(id)
            throw e
        }
    }

    private fun deleteTexture(id: Int) {
        if (id != 0) GL.glDeleteTextures(1, intArrayOf(id), 0)
    }

    private data class Program(val handle: Int, val uniforms: Map<String, Int>) {
        operator fun get(name: String): Int = uniforms.getValue(name)
    }

    private fun shader(name: String, type: Int): Int {
        val source = assets.open("tuzion_graphics/$name").bufferedReader().use { it.readText() }
        val handle = GL.glCreateShader(type)
        if (handle == 0) throw RendererFailure("No shader: $name")
        GL.glShaderSource(handle, source)
        GL.glCompileShader(handle)
        GL.glGetShaderiv(handle, GL.GL_COMPILE_STATUS, query, 0)
        if (query[0] == 0) {
            val log = GL.glGetShaderInfoLog(handle)
            GL.glDeleteShader(handle)
            throw RendererFailure("$name: $log")
        }
        return handle
    }

    private fun program(name: String, uniforms: List<String>): Program {
        val vertex = shader("$name.vert", GL.GL_VERTEX_SHADER)
        var fragment = 0
        var handle = 0
        try {
            fragment = shader("$name.frag", GL.GL_FRAGMENT_SHADER)
            handle = GL.glCreateProgram()
            if (handle == 0) throw RendererFailure("No program: $name")
            GL.glAttachShader(handle, vertex)
            GL.glAttachShader(handle, fragment)
            GL.glLinkProgram(handle)
            GL.glGetProgramiv(handle, GL.GL_LINK_STATUS, query, 0)
            if (query[0] == 0) throw RendererFailure("$name: ${GL.glGetProgramInfoLog(handle)}")
            val locations = uniforms.associateWith { GL.glGetUniformLocation(handle, it) }
            if (locations.values.any { it < 0 }) throw RendererFailure("Missing uniform: $name")
            return Program(handle, locations)
        } catch (e: Exception) {
            if (handle != 0) GL.glDeleteProgram(handle)
            throw e
        } finally {
            GL.glDeleteShader(vertex)
            if (fragment != 0) GL.glDeleteShader(fragment)
        }
    }

    private fun checkGl(operation: String) {
        val error = GL.glGetError()
        if (error != GL.GL_NO_ERROR) throw RendererFailure("$operation failed: GL 0x${error.toString(16)}")
    }

    private fun releaseAttachment() {
        activeGeneration = -1L
        if (display != EGL14.EGL_NO_DISPLAY) {
            // Destruction of the context releases all GL resources, including partial allocations.
            // No GL calls on a lost context or another engine's context.
            if (context != EGL14.EGL_NO_CONTEXT && EGL14.eglGetCurrentContext() == context) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            DisplayLease.release(display)
        }
        display = EGL14.EGL_NO_DISPLAY
        context = EGL14.EGL_NO_CONTEXT
        window = EGL14.EGL_NO_SURFACE
        nativeWindow = null
        windowConfig = null
        resizeRebindPending = false
        vao = 0
        dustVao = 0
        dustVbo = 0
        uploadedDustSeed = null
        photoProgram = null
        dustProgram = null
        photoTexture = 0
        maskTexture = 0
        photoWidth = 0
        photoHeight = 0
        uploadRevision = -1L
        maxTextureSize = 0
        lastTime = -1L
        width = 0
        height = 0
        scene = PhotoScene()
        regional = RegionalScene()
        regionalProgram = null
        regionalMaskTexture = 0
        motionMaskNonempty = false
        emitterWeights = null
        regionalRevision = -1L
        legacyGeometry.vao = 0
        legacyGeometry.vbo = 0
        legacyGeometry.seed = null
        stackMode = false
        stack = emptyList()
        stackMasks.clear()
        stackRevision = -1L
        motions = emptyList()
        emitters = emptyList()
        cachedCrop = null
    }
}
