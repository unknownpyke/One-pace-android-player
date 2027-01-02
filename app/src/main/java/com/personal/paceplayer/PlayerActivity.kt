package com.personal.paceplayer

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {

    private lateinit var playerView: PlayerView
    private lateinit var topInfo: View
    private lateinit var infoArc: TextView
    private lateinit var infoTitle: TextView
    private lateinit var loading: View
    private lateinit var spinner: View
    private lateinit var status: TextView
    private lateinit var retry: TextView
    private lateinit var nextUp: View
    private lateinit var nextLabel: TextView
    private lateinit var nextTitle: TextView
    private lateinit var web: WebHelper

    private var player: ExoPlayer? = null
    private lateinit var episode: Episode
    private var linkKey: String? = null
    private var currentUrl: String? = null
    private var usedCachedLink = false
    private var retriedFresh = false
    private var countdown = 0
    private lateinit var skipIntro: TextView
    private lateinit var downloadBtn: TextView
    /** Opening already skipped (or dismissed) in the current episode. */
    private var introDone = false

    private val main = Handler(Looper.getMainLooper())
    private val saver = object : Runnable {
        private var n = 0
        override fun run() {
            saveProgress()
            if (++n % 36 == 0) Sync.syncNow() // every 3 minutes while watching
            main.postDelayed(this, 5000)
        }
    }
    /** Shows the Skip opening button early in an episode, and skips by itself where it has learned to. */
    private val introWatch = object : Runnable {
        override fun run() {
            main.postDelayed(this, 500)
            val p = player ?: return
            val store = App.store
            val pos = p.currentPosition
            val len = store.introSeconds * 1000L
            val ready = p.playbackState == Player.STATE_READY && loading.visibility != View.VISIBLE
            if (store.introMode == "off" || introDone || !ready || pos > INTRO_WINDOW_MS) {
                skipIntro.visibility = View.GONE
                return
            }
            val at = store.introStart(episode.arcSlug)
            if (store.introMode == "auto" && at >= 0 && pos >= at - 500 && pos < at + len - 5_000) {
                introDone = true
                skipIntro.visibility = View.GONE
                p.seekTo(at + len)
                Toast.makeText(this@PlayerActivity, "Opening skipped (◀ to go back)", Toast.LENGTH_SHORT).show()
                return
            }
            skipIntro.visibility = View.VISIBLE
        }
    }

    private fun skipOpening() {
        val p = player ?: return
        val store = App.store
        val pos = p.currentPosition
        introDone = true
        skipIntro.visibility = View.GONE
        p.seekTo(pos + store.introSeconds * 1000L)
        // Remember where this arc's opening starts, so later episodes skip it alone.
        if (store.introMode == "auto") store.setIntroStart(episode.arcSlug, pos)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (countdown <= 0) { playNext(); return }
            nextLabel.text = "UP NEXT IN $countdown…"
            countdown--
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ep = Catalog.episode(intent.getStringExtra(EXTRA_EPISODE).orEmpty())
        if (ep == null) { finish(); return }
        episode = ep
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)

        playerView = findViewById(R.id.player)
        topInfo = findViewById(R.id.topInfo)
        infoArc = findViewById(R.id.infoArc)
        infoTitle = findViewById(R.id.infoTitle)
        loading = findViewById(R.id.loading)
        spinner = findViewById(R.id.spinner)
        status = findViewById(R.id.status)
        retry = findViewById(R.id.retry)
        nextUp = findViewById(R.id.nextUp)
        nextLabel = findViewById(R.id.nextLabel)
        nextTitle = findViewById(R.id.nextTitle)
        web = WebHelper(this, findViewById<FrameLayout>(R.id.root))
        downloadBtn = findViewById(R.id.download)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        downloadBtn.setOnClickListener { onDownloadClicked() }
        skipIntro = findViewById(R.id.skipIntro)
        skipIntro.setOnClickListener { skipOpening() }

        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            topInfo.visibility = v
            if (v == View.VISIBLE) updateDownloadButton()
        })
        playerView.controllerShowTimeoutMs = 4000
        playerView.requestFocus()
        retry.setOnClickListener { retriedFresh = false; start(episode, forceFresh = true) }
        findViewById<View>(R.id.nextPlay).setOnClickListener { playNext() }
        findViewById<View>(R.id.nextCancel).setOnClickListener { cancelNext(); finish() }
    }

    override fun onStart() {
        super.onStart()
        if (!::episode.isInitialized) return
        buildPlayer()
        val url = currentUrl
        if (url != null) play(url) else start(episode)
        main.post(saver)
        main.post(introWatch)
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacks(saver)
        main.removeCallbacks(introWatch)
        cancelNext()
        saveProgress()
        Sync.syncNow()
        player?.release()
        player = null
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun buildPlayer() {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(App.instance.userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(30_000)
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) loading.visibility = View.GONE
                if (state == Player.STATE_ENDED) onEnded()
            }
            override fun onPlayerError(error: PlaybackException) = onError(error)
        })
        // The player only ever holds one episode, so it greys out ⏮ / ⏭ by itself.
        // This wrapper turns them on and makes them change episode.
        playerView.player = object : ForwardingPlayer(p) {
            override fun isCommandAvailable(command: Int): Boolean =
                command == Player.COMMAND_SEEK_TO_NEXT || command == Player.COMMAND_SEEK_TO_PREVIOUS ||
                    super.isCommandAvailable(command)

            override fun getAvailableCommands(): Player.Commands =
                super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .build()

            override fun seekToNext() { playNext() }
            override fun seekToNextMediaItem() { playNext() }
            override fun seekToPrevious() { playPrevious() }
            override fun seekToPreviousMediaItem() { playPrevious() }
        }
        player = p
    }

    /** Finds the video file for [ep] (cached, or via the /go/ link) and plays it. */
    private fun start(ep: Episode, forceFresh: Boolean = false) {
        if (!::episode.isInitialized || episode.slug != ep.slug) introDone = false
        episode = ep
        cancelNext()
        infoArc.text = "${ep.arcTitle} • Episode ${ep.number}".uppercase()
        infoTitle.text = ep.title
        val store = App.store
        // A downloaded copy plays without internet.
        val local = Downloads.localUri(ep.slug)
        if (local != null) {
            linkKey = "local|${ep.slug}"
            usedCachedLink = false
            showLoading("Loading ${ep.label}: ${ep.title}\n${Downloads.label(ep.slug)} · downloaded")
            play(local)
            return
        }
        val pick = App.pickLink(ep.links, store)
        if (pick == null) { showError("This episode has no video available yet."); return }
        val (lang, type, res) = pick
        val key = "${ep.slug}|$lang|$type|$res"
        linkKey = key
        val chosen = "${Languages.name(lang)} · ${Versions.name(type)} · ${res}p"
        val note = if (!Languages.same(lang, store.language) || type != store.version) "\n($chosen — your choice isn't available for this episode)" else "\n$chosen"
        showLoading("Loading ${ep.label}: ${ep.title}$note")

        val cached = if (forceFresh) null else store.cachedLink(key)
        if (cached != null) {
            usedCachedLink = true
            play(cached)
            return
        }
        usedCachedLink = false
        web.resolve(App.goUrl(ep.slug, lang, type, res)) { url ->
            if (isFinishing || linkKey != key) return@resolve
            if (url == null) {
                showError("Couldn't get the video from onepace.net / Pixeldrain.\nCheck the internet connection and try again.")
            } else {
                store.cacheLink(key, url)
                play(url)
            }
        }
    }

    private fun play(url: String) {
        currentUrl = url
        val p = player ?: return
        val ep = episode
        val item = MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(ep.title).setArtist(ep.arcTitle).build())
            .build()
        p.setMediaItem(item)
        val store = App.store
        val pos = store.position(ep.slug)
        if (!store.isWatched(ep.slug) && pos > 10_000) p.seekTo(pos - 3_000)
        p.prepare()
        p.playWhenReady = true
    }

    private fun onError(error: PlaybackException) {
        val key = linkKey
        // A saved link can go stale; look it up again once before giving up.
        if (usedCachedLink && !retriedFresh && key != null) {
            retriedFresh = true
            App.store.dropLink(key)
            currentUrl = null
            start(episode, forceFresh = true)
            return
        }
        val hint = if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
            "\nPixeldrain refused the request. It may be rate-limiting; wait a bit and try again."
        else ""
        showError("Playback failed (${error.errorCodeName}).$hint")
    }

    private fun onEnded() {
        App.store.markWatched(episode.slug)
        val next = Catalog.next(episode.slug)
        if (next == null || !App.store.autoplayNext) { finish(); return }
        nextTitle.text = "${next.arcTitle} • E${next.number}\n${next.title}"
        nextUp.visibility = View.VISIBLE
        playerView.hideController()
        findViewById<View>(R.id.nextPlay).requestFocus()
        countdown = 8
        main.post(tick)
    }

    private fun playNext() {
        val next = Catalog.next(episode.slug) ?: run { finish(); return }
        saveProgress()
        cancelNext()
        currentUrl = null
        retriedFresh = false
        start(next)
    }

    /** ⏮: back to the start, or to the previous episode if already near the start. */
    private fun playPrevious() {
        val p = player ?: return
        val prev = Catalog.previous(episode.slug)
        if (p.currentPosition > 5_000 || prev == null) { p.seekTo(0); return }
        saveProgress()
        cancelNext()
        currentUrl = null
        retriedFresh = false
        start(prev)
    }

    private fun updateDownloadButton() {
        if (!::episode.isInitialized) return
        downloadBtn.text = when (val s = Downloads.state(episode.slug)) {
            Downloads.State.Done -> "✓  Downloaded"
            is Downloads.State.Running -> "⬇  ${s.percent}%"
            Downloads.State.Failed -> "⬇  Retry download"
            Downloads.State.None -> "⬇  Download"
        }
    }

    private fun onDownloadClicked() {
        when (val s = Downloads.state(episode.slug)) {
            Downloads.State.Done -> Toast.makeText(this, "Already downloaded: ${Downloads.label(episode.slug)}", Toast.LENGTH_SHORT).show()
            is Downloads.State.Running -> Toast.makeText(this, "Downloading… ${s.percent}%", Toast.LENGTH_SHORT).show()
            else -> Downloads.download(this, listOf(episode)) { updateDownloadButton() }
        }
        updateDownloadButton()
    }

    private fun cancelNext() {
        main.removeCallbacks(tick)
        if (::nextUp.isInitialized) nextUp.visibility = View.GONE
    }

    private fun saveProgress() {
        val p = player ?: return
        val dur = p.duration
        if (dur > 0 && p.currentPosition > 0 && ::episode.isInitialized) {
            App.store.saveProgress(episode.slug, p.currentPosition, dur)
        }
    }

    private fun showLoading(msg: String) {
        loading.visibility = View.VISIBLE
        spinner.visibility = View.VISIBLE
        retry.visibility = View.GONE
        status.text = msg
    }

    private fun showError(msg: String) {
        loading.visibility = View.VISIBLE
        spinner.visibility = View.GONE
        retry.visibility = View.VISIBLE
        status.text = msg
        retry.requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val p = player
        if (nextUp.visibility == View.VISIBLE || loading.visibility == View.VISIBLE || p == null) {
            return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN && !playerView.isControllerFullyVisible) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { p.seekBack(); playerView.showController(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { p.seekForward(); playerView.showController(); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (p.isPlaying) p.pause() else p.play()
                    playerView.showController(); return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (skipIntro.visibility == View.VISIBLE) skipOpening() else playerView.showController()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> { playerView.showController(); return true }
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && playerView.isControllerFullyVisible) {
            if (event.action == KeyEvent.ACTION_UP) playerView.hideController()
            return true
        }
        return playerView.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    companion object {
        const val EXTRA_EPISODE = "episode"
        /** The Skip opening button is offered during the first minutes only. */
        const val INTRO_WINDOW_MS = 4 * 60_000L
    }
}
