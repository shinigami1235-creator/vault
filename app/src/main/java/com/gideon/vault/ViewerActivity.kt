package com.gideon.vault

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.ImageDecoder
import android.graphics.SurfaceTexture
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Plays videos and audio and shows photos inside Vault, so the screen is covered by Vault's lock:
 * black in the recent apps list, no screenshots, paused the moment Vault leaves the screen.
 */
class ViewerActivity : Activity() {
    companion object {
        const val EXTRA_IDS = "ids"
        const val EXTRA_INDEX = "index"

        fun canView(e: Entry) = e.mime.startsWith("video/") || e.mime.startsWith("audio/") || e.mime.startsWith("image/")
    }

    private val work = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var title: TextView
    private lateinit var topBar: android.widget.LinearLayout
    private var ids = listOf<String>()
    private var index = 0
    private var shown = 0 // bumps on every file shown, so a late photo decode for an old file is dropped

    private var reader: VaultCrypto.Reader? = null
    private var player: MediaPlayer? = null
    private var controller: MediaController? = null
    private var surface: Surface? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (!Vault.isUnlocked) { finish(); return }
        Ui.secure(this)
        window.statusBarColor = 0xFF000000.toInt()
        window.navigationBarColor = 0xFF000000.toInt()
        root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        title = Ui.text(this, "", 14f, Ui.TEXT).apply {
            setPadding(48, 36, 24, 36)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        topBar = android.widget.LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x99000000.toInt())
            addView(title, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Ui.flatButton(this@ViewerActivity, "Share") { entry()?.let { e -> runCatching { player?.pause() }; Sharing.share(this@ViewerActivity, e) } })
        }
        setContentView(root)
        ids = intent.getStringArrayListExtra(EXTRA_IDS) ?: arrayListOf()
        index = intent.getIntExtra(EXTRA_INDEX, 0)
        show()
    }

    override fun onStart() {
        super.onStart()
        if (!Vault.isUnlocked) finish()
    }

    override fun onPause() {
        super.onPause()
        // swiping up to the recent apps list pauses at once
        runCatching { player?.pause() }
        controller?.hide()
    }

    override fun onStop() {
        super.onStop()
        if (!Vault.isUnlocked) { root.visibility = View.INVISIBLE; release(); finish() }
    }

    override fun onDestroy() {
        super.onDestroy()
        release()
        work.shutdownNow()
    }

    private fun release() {
        controller?.hide(); controller = null
        player?.let { runCatching { it.reset(); it.release() } }
        player = null
        surface?.release(); surface = null
        reader?.let { r -> synchronized(r) { runCatching { r.close() } } }
        reader = null
    }

    private fun entry(): Entry? = ids.getOrNull(index)?.let { id -> Vault.entries.firstOrNull { it.id == id } }

    private fun go(step: Int) {
        val next = index + step
        if (next < 0 || next >= ids.size) return
        index = next
        show()
    }

    private fun show() {
        val e = entry() ?: run { finish(); return }
        shown++
        release()
        root.removeAllViews()
        root.setOnTouchListener(null)
        title.text = "${e.name}   ${index + 1} of ${ids.size}"
        val r = try { Vault.reader(e) } catch (ex: Exception) { message("Couldn't open ${e.name}: ${ex.message}"); return }
        reader = r
        when {
            e.mime.startsWith("image/") -> showPhoto(r)
            else -> showMedia(e, r)
        }
        root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
    }

    private fun message(s: String) {
        root.removeAllViews()
        root.addView(Ui.text(this, s, 15f, Ui.DIM).apply { gravity = Gravity.CENTER; setPadding(60, 0, 60, 0) },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun toggleTitle() {
        topBar.visibility = if (topBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    // ---- photos ----

    private fun showPhoto(r: VaultCrypto.Reader) {
        val spinner = ProgressBar(this)
        root.addView(spinner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val ticket = shown
        val screen = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        work.execute {
            val result = runCatching {
                val bytes = ByteArrayOutputStream(r.size.toInt().coerceAtLeast(16)).also { out -> synchronized(r) { r.copyTo(out) } }.toByteArray()
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    // decode at up to twice the screen size so zooming in stays sharp without running out of memory
                    val longest = maxOf(info.size.width, info.size.height)
                    var sample = 1
                    while (longest / (sample * 2) >= screen * 2) sample *= 2
                    decoder.setTargetSampleSize(sample)
                }
            }
            main.post {
                if (ticket != shown || isFinishing) return@post
                root.removeView(spinner)
                val d = result.getOrNull() ?: run { message("Couldn't show this photo: ${result.exceptionOrNull()?.message}"); root.addView(topBar); return@post }
                val v = ZoomImageView(this).apply {
                    setImageDrawable(d)
                    onSwipe = { go(it) }
                    setOnClickListener { toggleTitle() }
                }
                root.addView(v, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                (d as? AnimatedImageDrawable)?.start()
            }
        }
    }

    // ---- videos and audio ----

    private class Source(private val r: VaultCrypto.Reader) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = synchronized(r) {
            if (position >= r.size) -1 else r.read(position, buffer, offset, size)
        }
        override fun getSize() = r.size
        override fun close() {}
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showMedia(e: Entry, r: VaultCrypto.Reader) {
        val isVideo = e.mime.startsWith("video/")
        val texture = TextureView(this)
        val mp = MediaPlayer()
        player = mp
        val mc = MediaController(this)
        controller = mc
        mc.setMediaPlayer(object : MediaController.MediaPlayerControl {
            override fun start() = mp.start()
            override fun pause() = mp.pause()
            override fun getDuration() = runCatching { mp.duration }.getOrDefault(0)
            override fun getCurrentPosition() = runCatching { mp.currentPosition }.getOrDefault(0)
            override fun seekTo(pos: Int) = mp.seekTo(pos.toLong(), MediaPlayer.SEEK_CLOSEST)
            override fun isPlaying() = runCatching { mp.isPlaying }.getOrDefault(false)
            override fun getBufferPercentage() = 100
            override fun canPause() = true
            override fun canSeekBackward() = true
            override fun canSeekForward() = true
            override fun getAudioSessionId() = mp.audioSessionId
        })
        mc.setAnchorView(root)

        mc.setPrevNextListeners({ go(1) }, { go(-1) })
        root.setOnTouchListener(MediaGestures(mp, mc))

        mp.setDataSource(Source(r))
        mp.setOnVideoSizeChangedListener { _, w, h -> fit(texture, w, h) }
        mp.setOnPreparedListener {
            if (isVideo) fit(texture, it.videoWidth, it.videoHeight)
            it.start()
            mc.show(3000)
        }
        mp.setOnErrorListener { _, what, extra -> message("Couldn't play this file (error $what, $extra)."); true }

        if (isVideo) {
            texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    if (player !== mp) return
                    surface = Surface(st)
                    mp.setSurface(surface)
                    mp.prepareAsync()
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
            root.addView(texture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        } else {
            root.addView(Ui.text(this, e.name, 18f).apply { gravity = Gravity.CENTER; setPadding(60, 0, 60, 0) },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            mp.prepareAsync()
        }
    }

    private val hint by lazy {
        Ui.text(this, "", 20f, Ui.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(40, 24, 40, 24)
            background = Ui.rounded(0xAA000000.toInt(), 24f)
            visibility = View.GONE
        }
    }
    private val hideHint = Runnable { hint.visibility = View.GONE }

    private fun showHint(s: String) {
        if (hint.parent !== root) {
            (hint.parent as? ViewGroup)?.removeView(hint)
            root.addView(hint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        hint.text = s
        hint.visibility = View.VISIBLE
        hint.bringToFront()
        main.removeCallbacks(hideHint)
    }

    private fun time(ms: Int): String {
        val s = maxOf(0, ms) / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /**
     * Slide sideways to seek, slide up or down on the right half for volume and on the left half for brightness.
     * A tap shows the play bar.
     */
    private inner class MediaGestures(private val mp: MediaPlayer, private val mc: MediaController) : View.OnTouchListener {
        private val slop = android.view.ViewConfiguration.get(this@ViewerActivity).scaledTouchSlop * 2
        private val audio = getSystemService(android.media.AudioManager::class.java)
        private val maxVol = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        private var mode = 0 // 0 none, 1 seek, 2 volume, 3 brightness
        private var x0 = 0f
        private var y0 = 0f
        private var startPos = 0
        private var target = 0
        private var startVol = 0
        private var startBright = 0.5f
        private var lastSeek = 0L

        private fun currentBrightness(): Float {
            val b = window.attributes.screenBrightness
            if (b >= 0) return b
            return runCatching { android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mode = 0; x0 = e.x; y0 = e.y
                    startPos = runCatching { mp.currentPosition }.getOrDefault(0)
                    startVol = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                    startBright = currentBrightness()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - x0
                    val dy = e.y - y0
                    if (mode == 0 && (abs(dx) > slop || abs(dy) > slop)) {
                        mode = if (abs(dx) > abs(dy)) 1 else if (x0 > v.width / 2) 2 else 3
                        mc.hide()
                    }
                    when (mode) {
                        1 -> {
                            val duration = runCatching { mp.duration }.getOrDefault(0)
                            if (duration <= 0) return true
                            // the full width of the screen covers 90 seconds, or the whole file when it's shorter
                            val span = minOf(duration, 90_000)
                            target = (startPos + dx / v.width * span).toInt().coerceIn(0, duration)
                            val diff = (target - startPos) / 1000
                            showHint("${time(target)} / ${time(duration)}\n${if (diff >= 0) "+" else "-"}${abs(diff)} s")
                            val now = android.os.SystemClock.uptimeMillis()
                            if (now - lastSeek > 200) {
                                lastSeek = now
                                runCatching { mp.seekTo(target.toLong(), MediaPlayer.SEEK_PREVIOUS_SYNC) }
                            }
                        }
                        2 -> {
                            val vol = (startVol - dy / v.height * maxVol * 1.5f).toInt().coerceIn(0, maxVol)
                            audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, vol, 0)
                            showHint("Volume ${vol * 100 / maxOf(1, maxVol)}%")
                        }
                        3 -> {
                            val b = (startBright - dy / v.height * 1.5f).coerceIn(0.01f, 1f)
                            window.attributes = window.attributes.apply { screenBrightness = b }
                            showHint("Brightness ${(b * 100).toInt()}%")
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    when (mode) {
                        0 -> if (e.actionMasked == MotionEvent.ACTION_UP) {
                            if (mc.isShowing) mc.hide() else mc.show(4000)
                            toggleTitle()
                        }
                        1 -> runCatching { mp.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST) }
                    }
                    if (mode != 0) main.postDelayed(hideHint, 700)
                    mode = 0
                }
            }
            return true
        }
    }

    /** Sizes the video to fill the screen without stretching. */
    private fun fit(v: View, w: Int, h: Int) {
        if (w <= 0 || h <= 0 || root.width == 0) return
        val s = minOf(root.width / w.toFloat(), root.height / h.toFloat())
        v.layoutParams = FrameLayout.LayoutParams((w * s).toInt(), (h * s).toInt(), Gravity.CENTER)
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        // refit the video after rotating
        root.post { player?.let { p -> root.getChildAt(0)?.let { v -> if (v is TextureView) fit(v, p.videoWidth, p.videoHeight) } } }
    }
}
