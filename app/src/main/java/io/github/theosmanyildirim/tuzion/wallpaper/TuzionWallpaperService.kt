package io.github.theosmanyildirim.tuzion.wallpaper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(UnstableApi::class)
class TuzionWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = WallpaperEngine()

    private data class PhotoKey(val uri: Uri, val width: Int, val height: Int)

    /** All surface and player operations are serialized on Android's engine/main looper.
     * Only bounded image decoding runs off-thread; completion must pass its epoch/token.
     */
    private inner class WallpaperEngine : Engine() {
        private val main = Handler(Looper.getMainLooper())
        private val power = requireNotNull(getSystemService(PowerManager::class.java))
        private val gate = RenderGate()
        private val decoder = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            LinkedBlockingQueue(1))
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
            val detachedVideo = stopVideo(remember = true)
            val detached = releaseCanvas() && detachedVideo
            cancelPhoto()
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
                main.removeCallbacks(update)
                main.post(update)
            }
        }

        private fun canDraw(): Boolean = gate.open && blockedEpoch != gate.generation &&
            holder?.surface?.isValid == true && width > 0 && height > 0

        private fun reconcile() {
            if (!canDraw()) return
            val next = store.read()
            if (selection != next) {
                if (selection?.uri != next.uri || selection?.video != next.video) {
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
                    if (releaseCanvas()) startVideo(uri)
                }
                return
            }
            if (!stopVideo(remember = false) || !canDraw()) return
            if (!next.video && uri != null) {
                val key = PhotoKey(uri, width, height)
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
            if (dirty) drawStatic(next)
        }

        private fun loadPhoto(key: PhotoKey) {
            val epoch = gate.generation
            val token = ++decodeToken
            pendingKey = key
            pending = decoder.submit {
                val decoded = try {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, key.uri)) { d, info, _ ->
                        val size = decodeSize(info.size.width, info.size.height, key.width, key.height)
                        d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
                        d.setTargetSize(size.width, size.height)
                    }
                } catch (failure: Exception) {
                    Log.w("TuzionWallpaper", "Photo decode failed: " + failure.javaClass.simpleName)
                    null
                } catch (_: OutOfMemoryError) {
                    Log.w("TuzionWallpaper", "Photo decode memory limit reached")
                    null
                }
                main.post {
                    if (token == decodeToken && gate.accepts(epoch) && canDraw() && pendingKey == key) {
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
            if (!canDraw() || player != null) return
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
                canvas.drawColor(0xff16283a.toInt())
                val image = bitmap
                if (image != null && canvas.width > 0 && canvas.height > 0) {
                    val crop = cover(image.width, image.height, canvas.width, canvas.height,
                        next.start, next.end, next.y, offset)
                    matrix.setScale(crop.scale, crop.scale)
                    matrix.postTranslate(crop.left, crop.top)
                    canvas.drawBitmap(image, matrix, paint)
                }
            } catch (_: RuntimeException) {
                canvas.drawColor(0xff16283a.toInt())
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
            cancelPhoto()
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
            bitmap = null
            holder = null
            super.onDestroy()
        }
    }
}
