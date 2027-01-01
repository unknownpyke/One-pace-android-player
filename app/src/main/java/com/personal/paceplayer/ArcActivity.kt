package com.personal.paceplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class ArcActivity : Activity() {

    private lateinit var arc: Arc
    private lateinit var play: TextView
    private lateinit var version: TextView
    private lateinit var watchedCount: TextView
    private lateinit var list: RecyclerView
    private val adapter = EpisodeAdapter(onClick = ::playEpisode, onLongClick = ::episodeMenu)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val found = Catalog.arc(intent.getStringExtra(EXTRA_ARC).orEmpty())
        if (found == null) { finish(); return }
        arc = found
        setContentView(R.layout.activity_arc)

        findViewById<ImageView>(R.id.backdrop).loadArt(arc.image ?: arc.episodes.firstOrNull()?.image)
        bindInfo()

        play = findViewById(R.id.play)
        version = findViewById(R.id.version)
        watchedCount = findViewById(R.id.watchedCount)
        list = findViewById(R.id.episodes)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        adapter.items = arc.episodes

        play.zoomOnFocus(1.04f)
        version.zoomOnFocus(1.04f)
        play.setOnClickListener { App.store.resumeEpisode(arc)?.let(::playEpisode) }
        version.setOnClickListener {
            pickArcVersion(this, arc) { change ->
                if (change == SettingChange.LANGUAGE) reloadForLanguage()
                updateButtons()
            }
        }

        updateButtons()
        play.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        if (::play.isInitialized) {
            adapter.notifyItemRangeChanged(0, adapter.itemCount)
            updateButtons()
        }
    }

    private fun bindInfo() {
        val index = Catalog.arcs.indexOfFirst { it.slug == arc.slug } + 1
        findViewById<TextView>(R.id.kicker).text = "ARC $index OF ${Catalog.arcs.size}"
        findViewById<TextView>(R.id.title).text = arc.title
        findViewById<TextView>(R.id.meta).text = arc.metaLine() + "\n" + availabilityLine(arc)
        findViewById<TextView>(R.id.desc).text = arc.description
    }

    /** Language switched from this screen: use the saved list for it (the home screen refreshes it). */
    private fun reloadForLanguage() {
        val cached = App.store.cachedArcs()
        if (cached.isNotEmpty()) Catalog.set(cached)
        Catalog.arc(arc.slug)?.let { arc = it }
        bindInfo()
        adapter.items = arc.episodes
    }

    private fun updateButtons() {
        val store = App.store
        val ep = store.resumeEpisode(arc)
        val watched = arc.episodes.count { store.isWatched(it.slug) }
        play.text = when {
            ep == null -> "▶  Play"
            watched == arc.episodes.size -> "▶  Watch again"
            store.position(ep.slug) > 0 || watched > 0 -> "▶  Continue  E${ep.number}"
            else -> "▶  Start watching"
        }
        version.text = versionLabel(store)
        watchedCount.text = "$watched of ${arc.episodes.size} watched  •  Hold OK on an episode for more options"
    }

    private fun playEpisode(ep: Episode) {
        if (App.store.isWatched(ep.slug)) App.store.clearProgress(ep.slug)
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_EPISODE, ep.slug))
    }

    private fun episodeMenu(ep: Episode) {
        val store = App.store
        val watched = store.isWatched(ep.slug)
        val rest = arc.episodes.dropWhile { it.slug != ep.slug }
        val dl = Downloads.state(ep.slug)
        val options = arrayOf(
            "Play from the beginning",
            if (watched) "Mark as not watched" else "Mark as watched",
            "Mark everything up to here as watched",
            when (dl) {
                Downloads.State.Done -> "Delete download"
                is Downloads.State.Running -> "Cancel download (${dl.percent}%)"
                else -> "Download for offline (${store.downloadResolution}p)"
            },
            "Download this and the rest of the arc (${rest.size} episodes)",
        )
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("E${ep.number}: ${ep.title}")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> { store.clearProgress(ep.slug); playEpisode(ep) }
                    1 -> if (watched) store.clearProgress(ep.slug) else store.markWatched(ep.slug)
                    2 -> arc.episodes.takeWhile { it.slug != ep.slug }.plus(ep).forEach { store.markWatched(it.slug) }
                    3 -> if (dl == Downloads.State.Done || dl is Downloads.State.Running) Downloads.delete(ep.slug)
                         else Downloads.download(this, listOf(ep), ::refreshRows)
                    4 -> Downloads.download(this, rest, ::refreshRows)
                }
                adapter.notifyItemRangeChanged(0, adapter.itemCount)
                updateButtons()
            }
            .show()
    }

    private fun refreshRows() {
        if (!isFinishing) adapter.notifyItemRangeChanged(0, adapter.itemCount)
    }

    /** Keeps the download percentages on the list fresh while this screen is open. */
    private val ticker = object : Runnable {
        override fun run() {
            if (arc.episodes.any { Downloads.state(it.slug) is Downloads.State.Running }) refreshRows()
            list.postDelayed(this, 3000)
        }
    }

    override fun onStart() { super.onStart(); if (::list.isInitialized) list.post(ticker) }
    override fun onStop() { if (::list.isInitialized) list.removeCallbacks(ticker); super.onStop() }

    companion object { const val EXTRA_ARC = "arc" }
}
