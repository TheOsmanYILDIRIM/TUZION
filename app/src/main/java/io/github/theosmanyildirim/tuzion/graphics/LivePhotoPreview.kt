package io.github.theosmanyildirim.tuzion.graphics

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.compose.ui.res.stringResource
import io.github.theosmanyildirim.tuzion.R
import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput
import io.github.theosmanyildirim.tuzion.regional.toOpaqueBitmap

enum class LivePhotoPreviewStatus { PREPARING, RENDERED, UNAVAILABLE }

/**
 * Actual GLES photo preview, no Canvas approximation of effects. Caller retains ownership of
 * photo, keeps it live/immutable during use and pending asynchronous work, and supplies an
 * EXIF-oriented preview within the existing 1200px decode budget. No mutation/recycle by us.
 * Supply a new immutable Bitmap object for new source content. Status runs on main thread;
 * UNAVAILABLE is visibly covered by an error (not a falsely successful static effect).
 * Crop uses physical left/right endpoints; absent launcher offset anchors to left.
 */
@Composable
fun LivePhotoPreview(
    photo: Bitmap,
    scene: PhotoScene,
    fps: Int,
    modifier: Modifier = Modifier,
    onStatus: (LivePhotoPreviewStatus) -> Unit = {},
) {
    RegionalLivePhotoPreview(photo, scene, fps, RegionRenderInput(), modifier, onStatus)
}

/**
 * Same single GLES host with source-local motion and emitter masks. Caller must submit the
 * photo and its matching sourceId snapshot together; Bitmap alone carries no item identity.
 * RENDERED describes the first supported motion/emitter pair; overflow is explicitly labeled.
 */
@Composable
fun RegionalLivePhotoPreview(
    photo: Bitmap,
    scene: PhotoScene,
    fps: Int,
    regional: RegionRenderInput,
    modifier: Modifier = Modifier,
    onStatus: (LivePhotoPreviewStatus) -> Unit = {},
) {
    var status by remember { mutableStateOf(LivePhotoPreviewStatus.PREPARING) }
    val callback by rememberUpdatedState(onStatus)
    val turkish = LocalConfiguration.current.locales[0].language == "tr"
    Box(modifier) {
        AndroidView(
            factory = { context ->
                PreviewTextureView(context) { next ->
                    status = next
                    callback(next)
                }
            },
            modifier = Modifier.fillMaxSize(),
            onReset = null,
            onRelease = { it.dispose() },
            update = { it.submit(photo, previewScene(scene), previewFps(fps), regional) },
        )
        if (status != LivePhotoPreviewStatus.RENDERED) {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                val label = if (status == LivePhotoPreviewStatus.UNAVAILABLE) {
                    if (turkish) "Canlı önizleme kullanılamıyor" else "Live preview unavailable"
                } else {
                    if (turkish) "Önizleme hazırlanıyor" else "Preparing preview"
                }
                Text(label, color = MaterialTheme.colorScheme.onSurface)
            }
        } else if (regional.overflowIds.isNotEmpty()) {
            Text(
                stringResource(R.string.regional_overflow, regional.overflowIds.size),
                modifier = Modifier.align(Alignment.BottomCenter)
                    .background(MaterialTheme.colorScheme.surface),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/** Main-thread TextureView; only the worker owns EGL and its Surface wrapper. */
private class PreviewTextureView(
    context: Context,
    private val status: (LivePhotoPreviewStatus) -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private val worker = PreviewWorker(context.applicationContext, status)
    private val power = context.getSystemService(PowerManager::class.java)
    private var lifecycleOwner: LifecycleOwner? = null
    private var registered = false
    private var disposed = false
    private var aggregatedVisible = false
    private val visibleRect = Rect()
    private val lifecycleObserver = LifecycleEventObserver { _, _ -> syncGate() }
    private val scrollObserver = ViewTreeObserver.OnScrollChangedListener { syncGate() }
    private val layoutObserver = ViewTreeObserver.OnGlobalLayoutListener { syncGate() }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = syncGate()
    }
    private var observedTree: ViewTreeObserver? = null

    init {
        surfaceTextureListener = this
        isOpaque = true
    }

    fun submit(photo: Bitmap, scene: PhotoScene, fps: Int, regional: RegionRenderInput) {
        if (!disposed) worker.submit(photo, scene, fps, regional)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (disposed) return
        lifecycleOwner = findViewTreeLifecycleOwner()
        lifecycleOwner?.lifecycle?.addObserver(lifecycleObserver)
        observedTree = viewTreeObserver.also {
            it.addOnScrollChangedListener(scrollObserver)
            it.addOnGlobalLayoutListener(layoutObserver)
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        registered = true
        aggregatedVisible = isShown && windowVisibility == View.VISIBLE
        syncGate()
    }

    override fun onDetachedFromWindow() {
        worker.visible(false)
        unobserve()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        aggregatedVisible = isVisible
        syncGate()
    }

    private fun syncGate() {
        if (disposed) return
        val gate = PreviewGate(
            attached = isAttachedToWindow,
            visible = aggregatedVisible && isShown && windowVisibility == View.VISIBLE &&
                getGlobalVisibleRect(visibleRect),
            started = lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true,
            interactive = power?.isInteractive == true,
            surfaceReady = isAvailable,
        )
        worker.visible(gate.open)
    }

    private fun unobserve() {
        lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        lifecycleOwner = null
        observedTree?.takeIf { it.isAlive }?.let {
            it.removeOnScrollChangedListener(scrollObserver)
            it.removeOnGlobalLayoutListener(layoutObserver)
        }
        observedTree = null
        if (registered) {
            context.unregisterReceiver(receiver)
            registered = false
        }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (!disposed) {
            worker.surface(texture, width, height)
            syncGate()
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        if (!disposed) {
            worker.resize(texture, width, height)
            syncGate()
        }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        // false transfers ownership to worker, which releases after EGL detaches.
        // true only if worker already fully terminated (no EGL/Surface references remain).
        return worker.destroySurface(texture)
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    fun dispose() {
        if (disposed) return
        disposed = true
        unobserve()
        worker.dispose()
        // Keep listener until TextureView destroys the consumer; worker handles late callbacks.
    }
}

private data class PreviewTarget(val texture: SurfaceTexture, val generation: Long, val width: Int, val height: Int)
private class PreviewInput(
    val photo: Bitmap, val scene: PhotoScene, val fps: Int, val regional: RegionRenderInput,
)
private data class PreviewRequest(
    val serial: Long, val target: PreviewTarget?, val input: PreviewInput?,
    val visible: Boolean, val disposed: Boolean,
)

/**
 * One serialized HandlerThread, one replaceable render callback. UI updates overwrite the latest
 * mailbox, not a queue of images/sliders/frames. Only destruction transfers consumer ownership.
 * An already executing GL call may finish during gate closure; no subsequent frame is scheduled.
 */
private class PreviewWorker(context: Context, private val callback: (LivePhotoPreviewStatus) -> Unit) {
    private val assets = context.assets
    private val lock = Any()
    private val thread = HandlerThread("TUZION-photo-preview").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var request = PreviewRequest(0L, null, null, false, false)
    private var generation = 0L
    private var terminated = false
    private val retired = ArrayDeque<SurfaceTexture>()
    private var reported = LivePhotoPreviewStatus.PREPARING
    private var pendingStatus: LivePhotoPreviewStatus? = null
    private val publish = Runnable {
        val value = synchronized(lock) {
            val result = pendingStatus
            pendingStatus = null
            if (request.disposed) null else result
        }
        if (value != null) callback(value)
    }

    // Worker-only fields.
    private var renderer: PhotoRenderer? = null
    private var attached: PreviewTarget? = null
    private var surface: Surface? = null
    private var preparedSource: Bitmap? = null
    private var prepared: Bitmap? = null
    private var mask: Bitmap? = null
    private var uploadRevision = 0L
    private var regionalUploadRevision = 0L
    private val regionalCache = PreviewRegionalCache()
    private var uploadedPhoto: Bitmap? = null
    private var uploadedMask: Bitmap? = null
    private var submitted: PhotoScene? = null
    private var missed = 0
    private var lastSerial = -1L
    private val frame = Runnable { render() }

    private fun wakeLocked() {
        handler.removeCallbacks(frame)
        handler.post(frame)
    }

    private fun changeLocked(next: PreviewRequest) {
        request = next.copy(serial = request.serial + 1)
        wakeLocked()
    }

    fun submit(photo: Bitmap, scene: PhotoScene, fps: Int, regional: RegionRenderInput) = synchronized(lock) {
        if (request.disposed) return@synchronized
        val old = request.input
        if (old != null && previewSameInput(old.photo, old.scene, old.fps, old.regional,
                photo, scene, fps, regional)) return@synchronized
        // Replace pending success for the old input even when the Bitmap itself did not change.
        // The latest serial is the only request permitted to publish a rendered frame.
        changeLocked(request.copy(input = PreviewInput(photo, scene, fps, regional)))
        reportLocked(LivePhotoPreviewStatus.PREPARING)
    }

    fun visible(value: Boolean) = synchronized(lock) {
        if (!request.disposed && request.visible != value) changeLocked(request.copy(visible = value))
    }

    fun surface(texture: SurfaceTexture, width: Int, height: Int) = synchronized(lock) {
        if (request.disposed) return@synchronized
        val existing = request.target
        if (existing != null && existing.texture === texture) {
            if (existing.width != width || existing.height != height) {
                changeLocked(request.copy(target = existing.copy(width = width, height = height)))
            }
        } else {
            reportLocked(LivePhotoPreviewStatus.PREPARING)
            changeLocked(request.copy(target = PreviewTarget(texture, ++generation, width, height)))
        }
    }

    fun resize(texture: SurfaceTexture, width: Int, height: Int) = synchronized(lock) {
        val target = request.target
        if (!request.disposed && target != null && target.texture === texture &&
            (target.width != width || target.height != height)) {
            changeLocked(request.copy(target = target.copy(width = width, height = height)))
        }
    }

    fun destroySurface(texture: SurfaceTexture): Boolean = synchronized(lock) {
        if (terminated) return@synchronized true
        retired.addLast(texture)
        val target = request.target
        if (target?.texture === texture) {
            reportLocked(LivePhotoPreviewStatus.PREPARING)
            changeLocked(request.copy(target = null, visible = false))
        } else wakeLocked()
        false
    }

    fun dispose() = synchronized(lock) {
        if (request.disposed) return@synchronized
        main.removeCallbacks(publish)
        pendingStatus = null
        changeLocked(request.copy(disposed = true, visible = false, target = null, input = null))
    }

    private fun reportLocked(value: LivePhotoPreviewStatus) {
        if (request.disposed) return
        if (reported == value) return
        reported = value
        pendingStatus = value
        main.removeCallbacks(publish)
        main.post(publish)
    }

    private fun isCurrent(snapshot: PreviewRequest): Boolean = synchronized(lock) {
        previewAccepts(snapshot.serial, request.serial, request.visible, request.disposed)
    }

    private fun releaseSurface() {
        val old = attached
        try {
            if (old != null) renderer?.detach(old.generation)
        } finally {
            surface?.release()
            surface = null
            attached = null
            uploadedPhoto = null
            uploadedMask = null
            submitted = null
            regionalCache.invalidate()
        }
    }

    private fun recyclePrepared() {
        mask?.recycle()
        mask = null
        prepared?.recycle()
        prepared = null
        preparedSource = null
    }

    private fun drainRetiredLocked() {
        while (retired.isNotEmpty()) retired.removeFirst().release()
    }

    private fun prepare(source: Bitmap): Bitmap {
        require(!source.isRecycled && source.width in 1..1200 && source.height in 1..1200) {
            "Source exceeds preview decode budget or is recycled"
        }
        val target = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888,
            false, ColorSpace.get(ColorSpace.Named.SRGB))
        var software: Bitmap? = null
        try {
            val drawable = if (source.config == Bitmap.Config.HARDWARE) {
                source.copy(Bitmap.Config.ARGB_8888, false)?.also { software = it }
                    ?: throw RendererFailure("Cannot copy hardware preview")
            } else source
            Canvas(target).apply {
                drawColor(Color.BLACK)
                drawBitmap(drawable, null, Rect(0, 0, target.width, target.height), null)
            }
            target.setHasAlpha(false)
            return target
        } catch (e: Throwable) {
            target.recycle()
            throw e
        } finally {
            software?.recycle()
        }
    }

    private fun render() {
        val snapshot = synchronized(lock) { request }
        // Always release old producer before any destroyed SurfaceTexture.
        if (attached?.generation != snapshot.target?.generation || snapshot.disposed) releaseSurface()
        synchronized(lock) {
            // A destruction may have arrived while a frame was running. Never release the
            // consumer still referenced by the current EGL producer; next pass detaches it.
            if (retired.isNotEmpty() && (attached == null || retired.none { it === attached?.texture })) drainRetiredLocked()
        }
        if (snapshot.disposed) {
            renderer?.close()
            renderer = null
            recyclePrepared()
            synchronized(lock) {
                drainRetiredLocked()
                terminated = true
                handler.removeCallbacks(frame)
            }
            thread.quitSafely()
            return
        }
        val target = snapshot.target ?: return
        val input = snapshot.input ?: return
        val gateOpen = snapshot.visible && target.width > 0 && target.height > 0
        if (!gateOpen || !isCurrent(snapshot)) return
        if (lastSerial != snapshot.serial) {
            missed = 0
            lastSerial = snapshot.serial
        }
        val start = SystemClock.uptimeMillis()
        try {
            if (preparedSource !== input.photo) {
                recyclePrepared()
                prepared = prepare(input.photo)
                preparedSource = input.photo
            }
            val photo = checkNotNull(prepared)
            if (input.scene.windAmplitude > 0f && mask == null) {
                mask = Bitmap.createBitmap(photo.width, photo.height, Bitmap.Config.ARGB_8888,
                    false, ColorSpace.get(ColorSpace.Named.SRGB)).apply {
                    eraseColor(Color.WHITE)
                    setHasAlpha(false)
                }
            } else if (input.scene.windAmplitude == 0f && mask != null) {
                mask?.recycle()
                mask = null
            }
            if (!isCurrent(snapshot)) return
            val engine = renderer ?: PhotoRenderer(assets).also { renderer = it }
            if (attached == null) {
                val output = Surface(target.texture)
                surface = output
                // Record before attach so failure cleanup releases even a partial attachment.
                attached = target
                engine.attach(output, target.generation, target.width, target.height)
            } else if (attached?.width != target.width || attached?.height != target.height) {
                check(engine.resize(target.generation, target.width, target.height))
                attached = target
            }
            if (!isCurrent(snapshot)) return
            if (uploadedPhoto !== photo || uploadedMask !== mask) {
                check(engine.upload(target.generation, ++uploadRevision, photo, mask))
                uploadedPhoto = photo
                uploadedMask = mask
                // Every photo/legacy-mask upload clears renderer-local masks.
                regionalCache.invalidate()
            }
            if (!isCurrent(snapshot)) return
            if (submitted != input.scene) {
                check(engine.submit(target.generation, input.scene))
                submitted = input.scene
            }
            if (!isCurrent(snapshot)) return
            val regional = input.regional
            require(regional.sourceId != null || (regional.motionMask == null && regional.emitterMask == null)) {
                "Regional mask requires a source ID"
            }
            if (regionalCache.needsScene(regional.scene)) {
                check(engine.submitRegional(target.generation, regional.scene))
                regionalCache.markScene(regional.scene)
            }
            if (regionalCache.needsMasks(regional.maskKey)) {
                // The renderer retains no Bitmap references. Convert only on revision changes.
                var motionBitmap: Bitmap? = null
                var emitterBitmap: Bitmap? = null
                try {
                    if (!isCurrent(snapshot)) return
                    motionBitmap = regional.motionMask?.toOpaqueBitmap()
                    if (!isCurrent(snapshot)) return
                    emitterBitmap = regional.emitterMask?.toOpaqueBitmap()
                    if (!isCurrent(snapshot)) return
                    check(engine.uploadRegionalMasks(target.generation, ++regionalUploadRevision,
                        motionBitmap, emitterBitmap))
                    regionalCache.markMasks(regional.maskKey)
                } finally {
                    motionBitmap?.recycle()
                    emitterBitmap?.recycle()
                }
            }
            if (!isCurrent(snapshot)) return
            val motion = previewMotion(input.scene, engine.regionalAnimationActive(target.generation))
            val presented = engine.draw(target.generation, SystemClock.elapsedRealtimeNanos())
            synchronized(lock) {
                if (!previewAccepts(snapshot.serial, request.serial, request.visible, request.disposed)) return
                if (presented) {
                    missed = 0
                    reportLocked(LivePhotoPreviewStatus.RENDERED)
                } else if (missed >= 3) {
                    reportLocked(LivePhotoPreviewStatus.UNAVAILABLE)
                }
                val delay = previewNextDelay(gateOpen, motion, presented, missed,
                    input.fps, SystemClock.uptimeMillis() - start)
                if (!presented) missed++
                if (delay != null) handler.postDelayed(frame, delay)
            }
        } catch (e: RuntimeException) {
            fail(snapshot)
        } catch (e: java.io.IOException) {
            fail(snapshot)
        } catch (e: OutOfMemoryError) {
            fail(snapshot)
        }
    }

    private fun fail(snapshot: PreviewRequest) {
        releaseSurface()
        // Renderer enforces increasing generations even after failed attach. Replace the
        // failed engine only for a subsequent host event; do not retry continuously.
        renderer?.close()
        renderer = null
        recyclePrepared()
        synchronized(lock) {
            if (previewAccepts(snapshot.serial, request.serial, request.visible, request.disposed)) {
                reportLocked(LivePhotoPreviewStatus.UNAVAILABLE)
            }
        }
    }
}
