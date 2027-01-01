package io.github.theosmanyildirim.tuzion.wallpaper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.Parcel
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import io.github.theosmanyildirim.tuzion.graphics.PhotoScene
import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput
import io.github.theosmanyildirim.tuzion.regional.RegionStore
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(UnstableApi::class)
class TuzionWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = WallpaperEngine()

    private data class PhotoKey(val uri: Uri, val width: Int, val height: Int, val effects: Boolean)

    /** All surface and player operations are serialized on Android's engine/main looper.
     * Bounded image decoding and GLES have independent owning workers; completion passes epoch/token.
     */
    private inner class WallpaperEngine : Engine() {
        private val main = Handler(Looper.getMainLooper())
        private val power = requireNotNull(getSystemService(PowerManager::class.java))
        private val gate = RenderGate()
        private val decoder = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            LinkedBlockingQueue(1))
        private val regionWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            LinkedBlockingQueue(1))
        private var pendingRegion: Future<*>? = null
        private var pendingRegionKey: RegionLoadKey? = null
        private var completedRegionKey: RegionLoadKey? = null
        private var loadedRegion: LoadedRegion? = null
        private var regionLoadToken = 0L
        private var actualRegionalAnimation = false
        private val emptyRegion = RegionRenderInput()
        private lateinit var store: WallpaperSelection
        private var holder: SurfaceHolder? = null
        private var canvasSurface: Surface? = null
        private var width = 0
        private var height = 0
        private var offset: Float? = null
        private var selection: Selection? = null
        // Engine detach can be delivered after the service context has been cleaned up.
        // Own the receiver registration explicitly with the process context.
        private val receiverContext = applicationContext
        private var receiverRegistered = false
        private var dirty = true
        private var pending: Future<*>? = null
        private var pendingKey: PhotoKey? = null
        private var completedKey: PhotoKey? = null
        private var decodeToken = 0L
        private var bitmap: Bitmap? = null
        private var effects: EffectSession? = null
        private var effectInput: EffectFrame? = null
        private var effectInFlight = false
        private var effectFailure: Selection? = null
        private var nextEffectAt = 0L
        private val effectTick = Runnable { renderEffectFrame() }
        private var player: ExoPlayer? = null
        private var playerUri: Uri? = null
        private var failedVideo: Uri? = null
        private var savedUri: Uri? = null
        private var savedPosition = 0L
        // If teardown throws, do not allow a competing producer on this surface epoch.
        private var blockedEpoch: Long? = null
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val matrix = Matrix()
        private val update = Runnable { reconcile() }
        private val preferencesListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (store.relevant(key)) requestUpdate()
        }
        private val screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (gate.destroyed) return
                gate.interactive = intent.action != Intent.ACTION_SCREEN_OFF && power.isInteractive
                if (!gate.open) suspendRendering() else requestUpdate()
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            store = WallpaperSelection(this@TuzionWallpaperService, isPreview)
            store.preferences.registerOnSharedPreferenceChangeListener(preferencesListener)
            gate.interactive = power.isInteractive
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                receiverContext.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                receiverContext.registerReceiver(screenReceiver, filter)
            }
            receiverRegistered = true
        }

        override fun onVisibilityChanged(visible: Boolean) {
            if (gate.destroyed) return
            gate.visible = visible
            gate.interactive = power.isInteractive
            if (gate.open) {
                dirty = true
                failedVideo = null
                requestUpdate()
            } else suspendRendering()
        }

        override fun onSurfaceCreated(surfaceHolder: SurfaceHolder) {
            super.onSurfaceCreated(surfaceHolder)
            if (gate.destroyed) return
            replaceSurface(surfaceHolder)
        }

        override fun onSurfaceChanged(surfaceHolder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(surfaceHolder, format, w, h)
            if (gate.destroyed) return
            replaceSurface(surfaceHolder, w, h)
        }

        private fun replaceSurface(newHolder: SurfaceHolder, w: Int = 0, h: Int = 0) {
            // Stop the old producer before publishing a new surface generation.
            stopEffects()
            effectFailure = null
            val detachedVideo = stopVideo(remember = true)
            val detached = releaseCanvas() && detachedVideo
            cancelPhoto()
            cancelRegion()
            main.removeCallbacks(update)
            gate.surface(w > 0 && h > 0 && newHolder.surface.isValid)
            if (!detached) blockedEpoch = gate.generation
            holder = newHolder
            width = w
            height = h
            dirty = true
            requestUpdate()
        }

        override fun onSurfaceDestroyed(surfaceHolder: SurfaceHolder) {
            gate.surface(false)
            suspendRendering()
            holder = null
            width = 0
            height = 0
            offset = null
            super.onSurfaceDestroyed(surfaceHolder)
        }

        override fun onSurfaceRedrawNeeded(surfaceHolder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(surfaceHolder)
            if (holder === surfaceHolder && gate.open) {
                dirty = true
                main.removeCallbacks(update)
                reconcile()
            }
        }

        override fun onOffsetsChanged(
            xOffset: Float, yOffset: Float, xOffsetStep: Float, yOffsetStep: Float,
            xPixelOffset: Int, yPixelOffset: Int
        ) {
            val next = scrollFraction(xOffset, xOffsetStep)
            if (offset != next) {
                offset = next
                dirty = true
                requestUpdate()
            }
        }

        private fun requestUpdate() {
            // Preference callbacks and platform events are coalesced, never a repeating timer.
            if (gate.open) {
                main.removeCallbacks(effectTick)
                main.removeCallbacks(update)
                main.post(update)
            }
        }

        private fun canDraw(): Boolean = gate.open && blockedEpoch != gate.generation &&
            holder?.surface?.isValid == true && width > 0 && height > 0 && effects?.stopping != true

        private fun reconcile() {
            if (!canDraw()) return
            val next = store.read()
            if (selection != next) {
                effectFailure = null
                if (selection?.uri != next.uri || selection?.video != next.video ||
                    selection?.regionToken != next.regionToken) {
                    cancelRegion()
                    completedRegionKey = null
                    loadedRegion = null
                    actualRegionalAnimation = false
                    effectInput = null
                    if (next.regionToken != null && next.uri == null)
                        Log.w("TuzionWallpaper", "Regional source unavailable; Canvas fallback")
                }
                if (selection?.uri != next.uri || selection?.video != next.video) {
                    stopEffects()
                    stopVideo(remember = false)
                    savedUri = null
                    savedPosition = 0L
                    failedVideo = null
                    cancelPhoto()
                    completedKey = null
                    bitmap = null
                }
                selection = next
                dirty = true
            }
            if (!canDraw()) return
            val uri = next.uri
            if (next.video && uri != null && failedVideo != uri) {
                cancelPhoto()
                completedKey = null
                bitmap = null
                if (player == null) {
                    if (stopEffects() && releaseCanvas()) startVideo(uri)
                }
                return
            }
            if (!stopVideo(remember = false) || !canDraw()) return
            val regionKey = if (!next.video && uri != null)
                next.regionToken?.let { RegionLoadKey(uri.toString(), it) } else null
            if (regionKey != null && completedRegionKey != regionKey) {
                // No stale draw or tick while immutable snapshot IO is pending.
                effectInput = null
                actualRegionalAnimation = false
                if (pendingRegionKey != regionKey) {
                    cancelRegion()
                    loadRegionSnapshot(regionKey)
                }
                if (effects == null && dirty) drawStatic(next)
                return
            }
            val region = if (regionKey != null) loadedRegion else null
            val regional = region?.input ?: emptyRegion
            val regionValid = regionKey == null || region != null
            val scene = next.effectScene(offset)
            val needsEffects = requiresGpu(scene, regional, regionValid)
            if (!next.video && uri != null) {
                val key = PhotoKey(uri, width, height, needsEffects)
                if (pendingKey != null && pendingKey != key) cancelPhoto()
                if (completedKey != key && pendingKey != key) {
                    cancelPhoto()
                    // Keep the last decoded bitmap during a resize, but never across selection changes.
                    loadPhoto(key)
                }
            } else {
                cancelPhoto()
                completedKey = null
                bitmap = null
            }
            val image = bitmap
            val ready = uri != null && image != null && completedKey == PhotoKey(uri, width, height, needsEffects)
            val aspectValid = !ready || image == null || region == null ||
                region.matchesPhoto(image.width, image.height)
            if (!aspectValid && effectFailure != next) {
                Log.w("TuzionWallpaper", "Regional source aspect differs from decoded photo; Canvas fallback")
                effectFailure = next
            }
            if (!next.video && needsEffects && effectFailure != next && ready && image != null) {
                if (effects == null && !releaseCanvas()) return
                val output = holder?.surface ?: return
                if (effects == null) {
                    effects = EffectSession(assets, main, output, gate.generation, width, height,
                        onClosed = { session, success ->
                            if (effects === session) {
                                effects = null
                                effectInFlight = false
                                if (!success) blockedEpoch = gate.generation
                                dirty = true
                                requestUpdate()
                            }
                        })
                    nextEffectAt = 0L
                    dirty = true
                }
                effectInput = EffectFrame(image, scene, next.fps, regional)
                scheduleEffect()
                return
            }
            if (!stopEffects()) return
            if (dirty) drawStatic(next)
        }

        private fun scheduleEffect() {
            main.removeCallbacks(effectTick)
            val input = effectInput ?: return
            if (!shouldRenderEffect(canDraw(), effectInFlight, dirty, input.scene, actualRegionalAnimation)) return
            val at = if (input.scene.motionActive || actualRegionalAnimation) maxOf(SystemClock.uptimeMillis(), nextEffectAt)
                else SystemClock.uptimeMillis()
            main.postAtTime(effectTick, at)
        }

        private fun renderEffectFrame() {
            val input = effectInput ?: return
            val session = effects ?: return
            if (!shouldRenderEffect(canDraw(), effectInFlight, dirty, input.scene, actualRegionalAnimation)) return
            val epoch = gate.generation
            val submittedSelection = selection
            effectInFlight = true
            dirty = false
            nextEffectAt = SystemClock.uptimeMillis() + frameIntervalMillis(input.fps)
            session.render(input) { failure, regionalAnimation ->
                if (effects === session && gate.accepts(epoch) && !session.stopping) {
                    effectInFlight = false
                    if (failure != null) {
                        Log.w("TuzionWallpaper", "GLES effects unavailable; Canvas fallback", failure)
                        if (selection == submittedSelection) effectFailure = submittedSelection
                        stopEffects()
                        dirty = true
                        requestUpdate()
                    } else {
                        if (effectInput === input) actualRegionalAnimation = regionalAnimation
                        scheduleEffect()
                    }
                }
            }
        }

        private fun stopEffects(): Boolean {
            main.removeCallbacks(effectTick)
            effectInput = null
            actualRegionalAnimation = false
            effectInFlight = false
            val session = effects ?: return true
            // Invalidate queued work immediately; wait briefly for the owner to detach.
            // If a driver stalls, the close callback resumes only after actual release.
            if (!session.stopAndWait()) return false
            effects = null
            dirty = true
            return true
        }

        private fun loadRegionSnapshot(key: RegionLoadKey) {
            val epoch = gate.generation
            val token = ++regionLoadToken
            pendingRegionKey = key
            pendingRegion = regionWorker.submit {
                val loaded = try {
                    loadRegion(RegionStore(filesDir), key)
                } catch (failure: Exception) {
                    // No URI/token or asset contents in diagnostics.
                    Log.w("TuzionWallpaper", "Regional snapshot unavailable or unsupported; Canvas fallback: " +
                        failure.javaClass.simpleName + " " + when (failure.message) {
                            "Unsupported active regional layers" -> "overflow"
                            "Invalid regional snapshot token" -> "invalid token"
                            else -> "validation/read failure"
                        })
                    null
                } catch (_: OutOfMemoryError) {
                    Log.w("TuzionWallpaper", "Regional snapshot memory limit; Canvas fallback")
                    null
                }
                main.post {
                    if (acceptRegionResult(gate, epoch, token, regionLoadToken, pendingRegionKey, key)) {
                        pendingRegion = null
                        pendingRegionKey = null
                        completedRegionKey = key
                        loadedRegion = loaded
                        dirty = true
                        requestUpdate()
                    }
                }
            }
        }

        private fun cancelRegion() {
            regionLoadToken++
            pendingRegion?.cancel(true)
            pendingRegion = null
            pendingRegionKey = null
            regionWorker.purge()
        }

        private fun loadPhoto(key: PhotoKey) {
            val epoch = gate.generation
            val token = ++decodeToken
            pendingKey = key
            pending = decoder.submit {
                val decoded = try {
                    val raw = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, key.uri)) { d, info, _ ->
                        val size = decodeSize(info.size.width, info.size.height, key.width, key.height)
                        d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
                        d.setTargetSize(size.width, size.height)
                        if (key.effects) d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    }
                    if (key.effects) normalizeEffectPhoto(raw) else raw
                } catch (failure: Exception) {
                    Log.w("TuzionWallpaper", "Photo decode failed: " + failure.javaClass.simpleName)
                    null
                } catch (_: OutOfMemoryError) {
                    Log.w("TuzionWallpaper", "Photo decode memory limit reached")
                    null
                }
                main.post {
                    if (token == decodeToken && gate.accepts(epoch) && pendingKey == key) {
                        pending = null
                        pendingKey = null
                        completedKey = key
                        bitmap = decoded
                        dirty = true
                        requestUpdate()
                    } else {
                        // Never drawn: safe to dispose the stale decode.
                        decoded?.recycle()
                    }
                }
            }
        }

        private fun cancelPhoto() {
            decodeToken++
            pending?.cancel(true)
            pending = null
            pendingKey = null
            decoder.purge()
        }

        private fun drawStatic(next: Selection) {
            if (!canDraw() || player != null || effects != null) return
            val output = canvasSurface ?: try {
                // Own a separate Surface wrapper, never release the framework's holder Surface.
                // Parcel flags=0 preserve the original; release() destroys this wrapper's HWUI
                // context before MediaCodec is allowed to connect to the underlying queue.
                val parcel = Parcel.obtain()
                try {
                    val source = holder?.surface ?: return
                    source.writeToParcel(parcel, 0)
                    parcel.setDataPosition(0)
                    Surface.CREATOR.createFromParcel(parcel).also { canvasSurface = it }
                } finally {
                    parcel.recycle()
                }
            } catch (_: RuntimeException) {
                return
            }
            val canvas: Canvas = try {
                output.lockHardwareCanvas()
            } catch (_: RuntimeException) {
                // CPU lockCanvas attaches for the lifetime of the BufferQueue; never use it
                // on a wallpaper surface that may later be a MediaCodec output.
                releaseCanvas()
                return
            }
            try {
                canvas.drawColor(PHOTO_FALLBACK_COLOR)
                val image = bitmap
                if (image != null && canvas.width > 0 && canvas.height > 0) {
                    val crop = cover(image.width, image.height, canvas.width, canvas.height,
                        next.start, next.end, next.y, offset)
                    matrix.setScale(crop.scale, crop.scale)
                    matrix.postTranslate(crop.left, crop.top)
                    canvas.drawBitmap(image, matrix, paint)
                }
            } catch (_: RuntimeException) {
                canvas.drawColor(PHOTO_FALLBACK_COLOR)
            } finally {
                try {
                    output.unlockCanvasAndPost(canvas)
                    dirty = false
                } catch (_: RuntimeException) {
                    dirty = true
                }
            }
        }

        private fun releaseCanvas(): Boolean {
            val local = canvasSurface ?: return blockedEpoch != gate.generation
            canvasSurface = null
            return try {
                local.release()
                true
            } catch (_: RuntimeException) {
                blockedEpoch = gate.generation
                false
            }
        }

        private fun startVideo(uri: Uri) {
            if (!canDraw() || player != null) return
            val output = holder ?: return
            try {
                val factory = DefaultRenderersFactory(this@TuzionWallpaperService)
                    .setEnableDecoderFallback(true)
                    .setMediaCodecSelector { mime, secure, tunneling ->
                        MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                            .sortedByDescending { it.hardwareAccelerated }
                    }
                // A ContentDataSource and progressive media only: no HTTP or playlist fetches.
                val source = ProgressiveMediaSource.Factory(
                    DataSource.Factory { ContentDataSource(this@TuzionWallpaperService) }
                ).createMediaSource(MediaItem.fromUri(uri))
                val local = ExoPlayer.Builder(this@TuzionWallpaperService, factory).build()
                player = local
                playerUri = uri
                local.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        videoFailed(local, uri)
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY &&
                            !local.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                            videoFailed(local, uri)
                        }
                    }
                    override fun onTracksChanged(tracks: Tracks) {
                        if (!tracks.isEmpty && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                            videoFailed(local, uri)
                        }
                    }
                })
                local.trackSelectionParameters = local.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
                local.volume = 0f
                local.repeatMode = Player.REPEAT_MODE_ONE
                local.setVideoSurface(output.surface)
                local.setMediaSource(source)
                if (savedUri == uri && savedPosition > 0L) local.seekTo(savedPosition)
                local.prepare()
                local.play()
            } catch (failure: RuntimeException) {
                Log.w("TuzionWallpaper", "Video setup failed: " + failure.javaClass.simpleName)
                failedVideo = uri
                stopVideo(remember = false)
                dirty = true
                requestUpdate()
            }
        }

        private fun videoFailed(instance: ExoPlayer, uri: Uri) {
            // Do not release inside a Media3 listener; stale player events are ignored.
            main.post {
                if (player === instance && !gate.destroyed) {
                    failedVideo = uri
                    stopVideo(remember = false)
                    dirty = true
                    requestUpdate()
                }
            }
        }

        private fun stopVideo(remember: Boolean): Boolean {
            val local = player ?: return blockedEpoch != gate.generation
            player = null
            val uri = playerUri
            playerUri = null
            var detached = true
            try {
                if (remember) {
                    savedUri = uri
                    savedPosition = local.currentPosition.coerceAtLeast(0L)
                }
                local.pause()
                local.clearVideoSurface()
            } catch (_: RuntimeException) {
                detached = false
            } finally {
                try { local.release() } catch (_: RuntimeException) { detached = false }
            }
            if (!detached) blockedEpoch = gate.generation
            return detached
        }

        private fun suspendRendering() {
            main.removeCallbacks(update)
            stopEffects()
            cancelPhoto()
            cancelRegion()
            stopVideo(remember = true)
            releaseCanvas()
            dirty = true
        }

        override fun onDestroy() {
            if (gate.destroyed) return
            gate.destroy()
            suspendRendering()
            if (::store.isInitialized) store.preferences.unregisterOnSharedPreferenceChangeListener(preferencesListener)
            if (receiverRegistered) {
                receiverRegistered = false
                try {
                    receiverContext.unregisterReceiver(screenReceiver)
                } catch (failure: IllegalArgumentException) {
                    // Framework cleanup may already have detached the receiver.
                    // Continue releasing all other engine resources, and preserve diagnostics.
                    Log.w("TuzionWallpaper", "Screen receiver already detached", failure)
                }
            }
            decoder.shutdownNow()
            regionWorker.shutdownNow()
            loadedRegion = null
            bitmap = null
            holder = null
            super.onDestroy()
        }
    }
}
