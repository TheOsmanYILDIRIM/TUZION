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
import androidx.compose.foundation.Canvas as PreviewCanvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput
import io.github.theosmanyildirim.tuzion.regional.toOpaqueBitmap

enum class LivePhotoPreviewStatus { PREPARING, RENDERED, UNAVAILABLE, UPDATING }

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
    RegionalLivePhotoPreview(photo, scene, fps, RegionRenderInput(), modifier, playing = true, onStatus = onStatus)
}

/**
 * Same single GLES host with source-local motion and emitter masks. Caller must submit the
 * photo and its matching sourceId snapshot together; Bitmap alone carries no item identity.
 * RENDERED describes the complete supported regional stack for the latest submitted edit.
 */
// Compatibility for the former positional callback signature.
@Composable
fun RegionalLivePhotoPreview(
    photo: Bitmap,
    scene: PhotoScene,
    fps: Int,
    regional: RegionRenderInput,
    modifier: Modifier,
    legacyOnStatus: (LivePhotoPreviewStatus) -> Unit,
) = RegionalLivePhotoPreview(photo, scene, fps, regional, modifier, playing = true, onStatus = legacyOnStatus)

@Composable
fun RegionalLivePhotoPreview(
    photo: Bitmap,
    scene: PhotoScene,
    fps: Int,
    regional: RegionRenderInput,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
    placement: PreviewPlacement? = null,
    onStatus: (LivePhotoPreviewStatus) -> Unit = {},
) {
    var status by remember { mutableStateOf(LivePhotoPreviewStatus.PREPARING) }
    val callback by rememberUpdatedState(onStatus)
    val turkish = LocalConfiguration.current.locales[0].language == "tr"
    val fallbackPhoto = remember(photo) { photo.asImageBitmap() }
    val owner = LocalView.current.findViewTreeLifecycleOwner()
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
            update = { it.submit(photo, previewScene(scene), previewFps(fps), regional, playing, placement, owner) },
        )
        if (status == LivePhotoPreviewStatus.PREPARING || status == LivePhotoPreviewStatus.UNAVAILABLE) {
            // Never replace an available source with a black or opaque loading
            // panel. This is explicitly a static source fallback, not effect success.
            PreviewCanvas(Modifier.fillMaxSize()) {
                val w = size.width.roundToInt().coerceAtLeast(1)
                val h = size.height.roundToInt().coerceAtLeast(1)
                val crop = coverCrop(photo.width, photo.height, placement?.baseWidth ?: w,
                    placement?.baseHeight ?: h, previewScene(scene).crop)
                val sw = (crop.width * photo.width).roundToInt().coerceIn(1, photo.width)
                val sh = (crop.height * photo.height).roundToInt().coerceIn(1, photo.height)
                drawImage(fallbackPhoto,
                    srcOffset = IntOffset((crop.x * photo.width).roundToInt().coerceIn(0, photo.width - sw),
                        (crop.y * photo.height).roundToInt().coerceIn(0, photo.height - sh)),
                    srcSize = IntSize(sw, sh),
                    dstOffset = IntOffset(((placement?.left ?: 0f) * w).roundToInt(),
                        ((placement?.top ?: 0f) * h).roundToInt()),
                    dstSize = IntSize(((placement?.width ?: 1f) * w).roundToInt().coerceAtLeast(1),
                        ((placement?.height ?: 1f) * h).roundToInt().coerceAtLeast(1)))
            }
            val label = if (status == LivePhotoPreviewStatus.UNAVAILABLE) {
                if (turkish) "Efekt önizlemesi kullanılamıyor" else "Effect preview unavailable"
            } else {
                if (turkish) "Efekt önizlemesi hazırlanıyor" else "Preparing effect preview"
            }
            Text(label, modifier = Modifier.align(Alignment.TopEnd)
                .background(MaterialTheme.colorScheme.surface),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelSmall)
        } else if (status == LivePhotoPreviewStatus.UPDATING) {
            // Keep the last valid pixels; this is a pending edit, not a failed or new render.
            Text(
                if (turkish) "Önizleme güncelleniyor" else "Updating preview",
                modifier = Modifier.align(Alignment.TopEnd)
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
    private var suppliedOwner: LifecycleOwner? = null
    private var previousGate: PreviewGate? = null
    private var receivedFrame = false
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        syncGate()
        if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME)
            post { syncGate() }
    }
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

    fun submit(photo: Bitmap, scene: PhotoScene, fps: Int, regional: RegionRenderInput,
        playing: Boolean, placement: PreviewPlacement?, owner: LifecycleOwner?) {
        if (disposed) return
        suppliedOwner = owner
        bindOwner()
        worker.submit(photo, scene, fps, regional, playing, placement)
        syncGate()
    }

    private fun bindOwner() {
        if (!isAttachedToWindow || disposed) return
        val next = suppliedOwner ?: findViewTreeLifecycleOwner()
        if (lifecycleOwner === next) return
        lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        lifecycleOwner = next
        next?.lifecycle?.addObserver(lifecycleObserver)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (disposed) return
        bindOwner()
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
        syncGate()
        post { syncGate() }
    }

    override fun onDetachedFromWindow() {
        worker.visible(false)
        unobserve()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        syncGate()
        post { syncGate() }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        post { syncGate() }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) post { syncGate() }
    }

    private fun syncGate() {
        if (disposed) return
        bindOwner()
        // The only preview is an untransformed full-workspace native view.
        // Do not latch an early visibility callback or rely on transformed
        // global rectangles. Attachment, window/ancestor visibility, explicit
        // activity lifecycle, screen state and actual surface still gate GPU work.
        val gate = PreviewGate(
            attached = isAttachedToWindow,
            visible = isShown && windowVisibility == View.VISIBLE && width > 0 && height > 0,
            started = lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true,
            interactive = power?.isInteractive == true,
            surfaceReady = isAvailable,
        )
        if (gate != previousGate) {
            android.util.Log.i("TuzionPreview", "Editor gate $gate")
            if (!gate.open) receivedFrame = false
            previousGate = gate
        }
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
            receivedFrame = false
            worker.surface(texture, width, height)
            syncGate()
            post { syncGate() }
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        if (!disposed) {
            worker.resize(texture, width, height)
            syncGate()
            post { syncGate() }
        }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        // false transfers ownership to worker, which releases after EGL detaches.
        // true only if worker already fully terminated (no EGL/Surface references remain).
        return worker.destroySurface(texture)
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (!receivedFrame) {
            receivedFrame = true
            android.util.Log.i("TuzionPreview", "TextureView consumed a GPU frame")
        }
    }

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
    val playing: Boolean, val placement: PreviewPlacement?,
)
private data class PreviewRequest(
    val serial: Long, val target: PreviewTarget?, val input: PreviewInput?,
    val visible: Boolean, val disposed: Boolean, val workEpoch: Long = 0L,
    val producerEpoch: Long = 0L,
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
    // Clock and queue state are shared under lock, transitions timestamped at the UI event.
    private val clock = PreviewAnimationClock()
    private val queue = PreviewFrameQueue()
    private var lastFrameStartMs = -1L
    private var hasPresented = false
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
    private var attachedProducerEpoch = -1L
    private var surface: Surface? = null
    private var preparedSource: Bitmap? = null
    private var prepared: Bitmap? = null
    private var uploadRevision = 0L
    private var regionalUploadRevision = 0L
    private val regionalCache = PreviewRegionalCache()
    private var uploadedPhoto: Bitmap? = null
    private var submitted: PhotoScene? = null
    private var missed = 0
    private var lastSerial = -1L
    private val frame = Runnable { render() }

    private fun scheduleLocked(delayMs: Long = 0L) {
        val due = SystemClock.uptimeMillis() + delayMs.coerceAtLeast(0L)
        if (queue.offer(due)) {
            handler.removeCallbacks(frame)
            handler.postAtTime(frame, due)
        }
    }

    private fun wakeLocked() = scheduleLocked()

    private fun changeLocked(next: PreviewRequest, interrupt: Boolean = true, immediate: Boolean = true) {
        request = next.copy(serial = request.serial + 1,
            workEpoch = request.workEpoch + if (interrupt) 1L else 0L)
        val target = request.target
        clock.setRunning(SystemClock.elapsedRealtimeNanos(), previewClockRunning(
            request.visible, request.disposed, target != null && target.width > 0 && target.height > 0,
            request.input?.playing == true))
        if (immediate) wakeLocked()
        else if (request.visible && target != null && target.width > 0 && target.height > 0) {
            scheduleLocked(previewDirtyDelay(SystemClock.uptimeMillis(), lastFrameStartMs,
                request.input?.fps ?: 30))
        }
    }

    fun submit(photo: Bitmap, scene: PhotoScene, fps: Int, regional: RegionRenderInput, playing: Boolean,
        placement: PreviewPlacement?) =
        synchronized(lock) {
        if (request.disposed) return@synchronized
        val old = request.input
        if (old != null && old.playing == playing && old.placement == placement && previewSameInput(old.photo, old.scene, old.fps, old.regional,
                photo, scene, fps, regional)) return@synchronized
        val sourceChanged = old == null || !previewSameSource(old.photo, old.regional.sourceId, photo, regional.sourceId)
        if (sourceChanged) hasPresented = false
        // Same-source slider/brush edits may finish one coherent in-flight frame rather than
        // starve forever under input. Source, gate, generation and play changes interrupt work.
        val cameraChanged = old?.placement != placement
        // A zoom edit queues an immediate frame but must not interrupt the clock,
        // invalidate a mask upload, or rely on a stale animation deadline.
        changeLocked(request.copy(input = PreviewInput(photo, scene, fps, regional, playing, placement)),
            interrupt = sourceChanged || old?.playing != playing, immediate = sourceChanged || cameraChanged)
        reportLocked(if (hasPresented) LivePhotoPreviewStatus.UPDATING else LivePhotoPreviewStatus.PREPARING)
    }

    fun visible(value: Boolean) = synchronized(lock) {
        if (!request.disposed && request.visible != value) {
            // Hide invalidates the old producer even if a fast return coalesces
            // the hide/show events before the worker reaches its next callback.
            if (!value) {
                hasPresented = false
                reportLocked(LivePhotoPreviewStatus.PREPARING)
            }
            changeLocked(request.copy(visible = value,
                producerEpoch = request.producerEpoch + if (!value) 1L else 0L))
        }
    }

    fun surface(texture: SurfaceTexture, width: Int, height: Int) = synchronized(lock) {
        if (request.disposed) return@synchronized
        val existing = request.target
        if (existing != null && existing.texture === texture) {
            if (existing.width != width || existing.height != height) {
                changeLocked(request.copy(target = existing.copy(width = width, height = height)))
            }
        } else {
            hasPresented = false
            reportLocked(LivePhotoPreviewStatus.PREPARING)
            // A new consumer must be gated by its own visibility callback.
            changeLocked(request.copy(target = PreviewTarget(texture, ++generation, width, height), visible = false))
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
            hasPresented = false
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
        previewAccepts(snapshot.workEpoch, request.workEpoch, request.visible, request.disposed)
    }

    private fun releaseSurface() {
        val old = attached
        try {
            if (old != null) renderer?.detach(old.generation)
        } finally {
            surface?.release()
            surface = null
            attached = null
            attachedProducerEpoch = -1L
            uploadedPhoto = null

            submitted = null
            regionalCache.invalidate()
        }
    }

    private fun recyclePrepared() {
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
        val snapshot = synchronized(lock) {
            // A callback can leave the Handler queue just before a UI event advances
            // its deadline. Remove any redundant pending callback before taking latest input.
            handler.removeCallbacks(frame)
            queue.take()
            val target = request.target
            if (request.visible && !request.disposed && request.input != null &&
                target != null && target.width > 0 && target.height > 0) {
                lastFrameStartMs = SystemClock.uptimeMillis()
            }
            request
        }
        // A hidden consumer may lose its buffers/context while the wallpaper
        // itself acquires GLES. Recreate only the producer on resume; keep the
        // TextureView, decoded photo, draft, camera and accumulated clock.
        val resetProducer = previewProducerNeedsReset(
            attached?.let { attachedProducerEpoch }, snapshot.producerEpoch,
            snapshot.visible, snapshot.disposed)
        if (attached?.generation != snapshot.target?.generation || resetProducer) releaseSurface()
        if (resetProducer) {
            renderer?.close()
            renderer = null
        }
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
                queue.take()
                handler.removeCallbacks(frame)
            }
            thread.quitSafely()
            return
        }
        val target = snapshot.target ?: return
        val input = snapshot.input ?: return
        val gateOpen = snapshot.visible && target.width > 0 && target.height > 0
        if (!gateOpen || !isCurrent(snapshot)) return
        val newSerial = lastSerial != snapshot.serial
        if (newSerial) {
            missed = 0
            lastSerial = snapshot.serial
        }
        val start = synchronized(lock) {
            if (!previewAccepts(snapshot.workEpoch, request.workEpoch, request.visible, request.disposed)) return
            lastFrameStartMs
        }
        try {
            if (preparedSource !== input.photo) {
                recyclePrepared()
                prepared = prepare(input.photo)
                preparedSource = input.photo
            }
            val photo = checkNotNull(prepared)
            if (!isCurrent(snapshot)) return
            val engine = renderer ?: PhotoRenderer(assets).also { renderer = it }
            if (attached == null) {
                val output = Surface(target.texture)
                surface = output
                // Record before attach so failure cleanup releases even a partial attachment.
                attached = target
                attachedProducerEpoch = snapshot.producerEpoch
                engine.attach(output, target.generation, target.width, target.height)
            } else if (attached?.width != target.width || attached?.height != target.height) {
                check(engine.resize(target.generation, target.width, target.height))
                attached = target
            }
            if (!isCurrent(snapshot)) return
            if (uploadedPhoto !== photo) {
                check(engine.upload(target.generation, ++uploadRevision, photo))
                uploadedPhoto = photo
                // Every photo upload clears renderer-local masks.
                regionalCache.invalidate()
            }
            if (!isCurrent(snapshot)) return
            if (submitted != input.scene) {
                check(engine.submit(target.generation, input.scene))
                submitted = input.scene
            }
            if (!isCurrent(snapshot)) return
            val regional = input.regional
            require(regional.sourceId != null || regional.renderLayers.isEmpty()) {
                "Regional mask requires a source ID"
            }
            if (regionalCache.needsLayerScene(regional.layerScenes)) {
                check(engine.submitRegionalLayers(target.generation, regional.layerScenes))
                regionalCache.markLayerScene(regional.layerScenes)
            }
            if (regionalCache.needsLayerMasks(regional.layerMaskKey)) {
                val retained = regionalCache.retainedLayers(regional.layerMaskKey)
                val changed = LinkedHashMap<String, Bitmap>()
                try {
                    for (layer in regional.renderLayers) {
                        if (!isCurrent(snapshot)) return
                        if (layer.id !in retained) changed[layer.id] = layer.toOpaqueBitmap()
                    }
                    if (!isCurrent(snapshot)) return
                    check(engine.uploadRegionalLayerMasks(target.generation, ++regionalUploadRevision,
                        changed, retained))
                    regionalCache.markLayerMasks(regional.layerMaskKey)
                } finally {
                    changed.values.forEach { it.recycle() }
                }
            }
            if (!isCurrent(snapshot)) return
            val motion = input.playing && previewMotion(input.scene, engine.regionalAnimationActive(target.generation))
            val time = synchronized(lock) {
                if (!previewAccepts(snapshot.workEpoch, request.workEpoch, request.visible, request.disposed)) return
                clock.time(SystemClock.elapsedRealtimeNanos())
            }
            val presented = engine.draw(target.generation, time, input.placement)
            if (newSerial && presented) android.util.Log.i("TuzionPreview",
                "Presented serial=${snapshot.serial}, layers=${regional.renderLayers.size}, motion=$motion, playing=${input.playing}, time=$time")
            synchronized(lock) {
                if (!previewAccepts(snapshot.workEpoch, request.workEpoch, request.visible, request.disposed)) return
                val latest = snapshot.serial == request.serial
                if (presented) {
                    missed = 0
                    hasPresented = true
                    reportLocked(if (latest) LivePhotoPreviewStatus.RENDERED else LivePhotoPreviewStatus.UPDATING)
                } else if (latest && missed >= 3) {
                    hasPresented = false
                    reportLocked(LivePhotoPreviewStatus.UNAVAILABLE)
                }
                // A newer edit already has a callback queued. Never publish success for it
                // or replace its deadline with the superseded frame's animation timer.
                if (!latest) return
                val delay = previewNextDelay(gateOpen, motion, presented, missed,
                    input.fps, SystemClock.uptimeMillis() - start)
                if (!presented) missed++
                if (delay != null) scheduleLocked(delay)
            }
        } catch (e: RuntimeException) {
            android.util.Log.w("TuzionPreview", "Preview render failed", e)
            fail(snapshot)
        } catch (e: java.io.IOException) {
            android.util.Log.w("TuzionPreview", "Preview asset failed", e)
            fail(snapshot)
        } catch (e: OutOfMemoryError) {
            android.util.Log.w("TuzionPreview", "Preview memory exhausted", e)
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
            hasPresented = false
            if (!request.disposed) {
                // Even a superseded error destroyed the producer; the latest edit must
                // explicitly prepare a new valid frame before claiming success.
                reportLocked(if (snapshot.serial == request.serial) LivePhotoPreviewStatus.UNAVAILABLE
                    else LivePhotoPreviewStatus.PREPARING)
            }
        }
    }
}
