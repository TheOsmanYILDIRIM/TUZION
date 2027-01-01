package io.github.theosmanyildirim.tuzion.wallpaper

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.view.Surface
import io.github.theosmanyildirim.tuzion.graphics.PhotoRenderer
import io.github.theosmanyildirim.tuzion.graphics.PhotoScene
import io.github.theosmanyildirim.tuzion.graphics.RendererFailure
import io.github.theosmanyildirim.tuzion.graphics.RegionalLayerScene
import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput
import io.github.theosmanyildirim.tuzion.regional.toOpaqueBitmap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal const val PHOTO_FALLBACK_COLOR: Int = -15325126

/** Called only on the bounded decode worker. Android ImageDecoder handles EXIF/ICC. */
internal fun normalizeEffectPhoto(raw: Bitmap): Bitmap {
    require(raw.colorSpace?.isSrgb == true) { "Unsupported photo color space" }
    if (raw.config == Bitmap.Config.ARGB_8888 && !raw.hasAlpha()) return raw
    val result = Bitmap.createBitmap(raw.width, raw.height, Bitmap.Config.ARGB_8888,
        true, ColorSpace.get(ColorSpace.Named.SRGB))
    Canvas(result).apply {
        drawColor(PHOTO_FALLBACK_COLOR)
        drawBitmap(raw, null, Rect(0, 0, result.width, result.height), null)
    }
    result.setHasAlpha(false)
    raw.recycle() // exclusively owned by decode worker, never submitted
    return result
}

internal data class EffectFrame(val photo: Bitmap, val scene: PhotoScene, val fps: Int,
                                val regional: RegionRenderInput = RegionRenderInput())

/** Main submits at most one frame at a time. All EGL calls live on a single private owner.
 * The Surface and immutable photo remain caller-owned; the temporary mask is recycled after upload.
 */
internal class EffectSession(
    private val assets: AssetManager,
    private val main: Handler,
    private val surface: Surface,
    private val generation: Long,
    private val width: Int,
    private val height: Int,
    private val onClosed: (EffectSession, Boolean) -> Unit
) {
    private val owner = Executors.newSingleThreadExecutor { task -> Thread(task, "TuzionPhotoGL") }
    private val stopped = AtomicBoolean(false)
    private val closed = CountDownLatch(1)
    @Volatile private var closeSuccess = false
    val stopping: Boolean get() = stopped.get()

    // Owner-thread only.
    private var renderer: PhotoRenderer? = null
    private var uploaded: Bitmap? = null
    private var uploadedWind = false
    private var revision = 0L
    private var lastScene: PhotoScene? = null
    private var lastRegional: List<RegionalLayerScene>? = null
    private val regionalUploads = RegionalUploadState()

    fun render(frame: EffectFrame, done: (Throwable?, Boolean) -> Unit) {
        if (stopping) return
        owner.execute {
            if (stopping) return@execute
            var failure: Throwable? = null
            var regionalAnimation = false
            try {
                val gl = renderer ?: PhotoRenderer(assets).also {
                    renderer = it
                    it.attach(surface, generation, width, height)
                }
                if (!stopping) {
                    val wind = frame.scene.windAmplitude > 0f
                    val photoUploaded = uploaded !== frame.photo || uploadedWind != wind
                    if (photoUploaded) {
                        val mask = if (wind) Bitmap.createBitmap(frame.photo.width, frame.photo.height,
                            Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB)).apply {
                            eraseColor(Color.WHITE)
                        } else null
                        try {
                            if (!gl.upload(generation, ++revision, frame.photo, mask))
                                throw RendererFailure("Photo upload rejected")
                        } finally { mask?.recycle() }
                        uploaded = frame.photo
                        uploadedWind = wind
                    }
                    if (!stopping && lastScene != frame.scene) {
                        if (!gl.submit(generation, frame.scene)) throw RendererFailure("Scene rejected")
                        lastScene = frame.scene
                    }
                    if (!stopping && lastRegional != frame.regional.layerScenes) {
                        if (!gl.submitRegionalLayers(generation, frame.regional.layerScenes))
                            throw RendererFailure("Regional scene stack rejected")
                        lastRegional = frame.regional.layerScenes
                    }
                    val key = frame.regional.layerMaskKey
                    if (!stopping && regionalUploads.needsUpload(key, photoUploaded)) {
                        val retained = regionalUploads.retained(key, photoUploaded)
                        val changed = LinkedHashMap<String, Bitmap>()
                        try {
                            for (layer in frame.regional.renderLayers) {
                                if (layer.id !in retained) changed[layer.id] = layer.mask.toOpaqueBitmap()
                            }
                            if (!stopping) {
                                if (!gl.uploadRegionalLayerMasks(generation, regionalUploads.nextRevision(), changed, retained))
                                    throw RendererFailure("Regional mask stack rejected")
                                regionalUploads.uploaded(key)
                            }
                        } finally { changed.values.forEach { it.recycle() } }
                    }
                    if (!stopping) {
                        if (!gl.draw(generation, SystemClock.elapsedRealtimeNanos()))
                            throw RendererFailure("Frame not presented (surface size or generation)")
                        regionalAnimation = gl.regionalAnimationActive(generation)
                    }
                }
            } catch (e: Exception) {
                failure = e
            } catch (e: OutOfMemoryError) {
                failure = e
            }
            if (!stopping) main.post { done(failure, regionalAnimation) }
        }
    }

    /** Idempotent, with bounded main-thread wait. No competing producer before close succeeds.
     * An already running swap cannot be forcibly interrupted; queued draws check stopped.
     */
    fun stopAndWait(): Boolean {
        if (stopped.compareAndSet(false, true)) {
            owner.execute {
                try {
                    renderer?.close() // releases attachment on its owner; never releases holder Surface
                    closeSuccess = true
                } catch (failure: RuntimeException) {
                    android.util.Log.w("TuzionWallpaper", "GLES detach failed", failure)
                } finally {
                    renderer = null
                    uploaded = null
                    closed.countDown()
                    main.post { onClosed(this, closeSuccess) }
                }
            }
            owner.shutdown()
        } else {
            return closed.count == 0L && closeSuccess
        }
        return try { closed.await(800, TimeUnit.MILLISECONDS) && closeSuccess }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); false }
    }
}
