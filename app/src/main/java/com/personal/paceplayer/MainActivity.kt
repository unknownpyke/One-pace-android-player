package com.personal.paceplayer

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : Activity() {

    private lateinit var web: WebHelper
    private lateinit var hero: ImageView
    private lateinit var heroTitle: TextView
    private lateinit var heroMeta: TextView
    private lateinit var heroDesc: TextView
    private lateinit var continueLabel: TextView
    private lateinit var continueRow: RecyclerView
    private lateinit var downloadsLabel: TextView
    private lateinit var downloadsRow: RecyclerView
    private lateinit var arcRow: RecyclerView
    private lateinit var loading: View
    private lateinit var status: TextView
    private lateinit var retry: TextView

    private val arcAdapter = ArcAdapter(onFocus = ::showArcHero, onClick = ::openArc)
    private val continueAdapter = ContinueAdapter(onFocus = ::showEpisodeHero, onClick = ::play)
    private val downloadsAdapter = ContinueAdapter(onFocus = ::showEpisodeHero, onClick = ::play, badge = "⬇ OFFLINE")
    private var refreshing = false
    private var firstRender = true
    private var loadedLanguage = App.store.language

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        hero = findViewById(R.id.hero)
        heroTitle = findViewById(R.id.heroTitle)
        heroMeta = findViewById(R.id.heroMeta)
        heroDesc = findViewById(R.id.heroDesc)
        continueLabel = findViewById(R.id.continueLabel)
        continueRow = findViewById(R.id.continueRow)
        arcRow = findViewById(R.id.arcRow)
        loading = findViewById(R.id.loading)
        status = findViewById(R.id.status)
        retry = findViewById(R.id.retry)

        web = WebHelper(this, findViewById<FrameLayout>(R.id.root))

        arcRow.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        arcRow.adapter = arcAdapter
        continueRow.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        continueRow.adapter = continueAdapter
        downloadsLabel = findViewById(R.id.downloadsLabel)
        downloadsRow = findViewById(R.id.downloadsRow)
        downloadsRow.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        downloadsRow.adapter = downloadsAdapter

        findViewById<View>(R.id.settings).setOnClickListener { openSettings() }
        findViewById<View>(R.id.refresh).setOnClickListener { refresh(userAsked = true) }
        retry.setOnClickListener { refresh(userAsked = true) }

        if (Catalog.arcs.isNotEmpty()) render()
        refresh(userAsked = false)
    }

    override fun onResume() {
        super.onResume()
        if (!firstRender && App.store.language != loadedLanguage) {
            Catalog.set(App.store.cachedArcs().ifEmpty { Catalog.arcs })
            arcAdapter.items = Catalog.arcs
            refresh(userAsked = false, languageChanged = true)
        }
        if (Catalog.arcs.isNotEmpty() && !firstRender) {
            arcAdapter.notifyItemRangeChanged(0, arcAdapter.itemCount)
            updateContinueRow()
        }
        // Pick up progress made on other devices.
        Sync.syncNow { changed ->
            if (changed && !isFinishing && Catalog.arcs.isNotEmpty()) {
                arcAdapter.notifyItemRangeChanged(0, arcAdapter.itemCount)
                updateContinueRow()
            }
        }
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    private fun refresh(userAsked: Boolean, languageChanged: Boolean = false) {
        if (refreshing && !languageChanged) return
        refreshing = true
        val store = App.store
        val lang = store.language
        loadedLanguage = lang
        val blocking = Catalog.arcs.isEmpty()
        val what = if (lang == "en") "the episode list" else "the episode list (${Languages.name(lang)})"
        if (blocking) showLoading("Loading $what from onepace.net…")
        else if (userAsked || languageChanged) Toast.makeText(this, "Loading $what from onepace.net…", Toast.LENGTH_SHORT).show()

        fun parse(json: String?) = json?.let { runCatching { Catalog.parse(it) }.getOrNull() }?.takeIf { it.isNotEmpty() }

        fun done(en: List<Arc>?, translated: List<Arc>?) {
            refreshing = false
            if (en == null) {
                if (Catalog.arcs.isEmpty()) {
                    showError("Couldn't load the episode list from onepace.net.\nCheck the internet connection and try again.")
                } else if (userAsked || languageChanged) {
                    Toast.makeText(this, "Couldn't reach onepace.net — showing the saved list.", Toast.LENGTH_LONG).show()
                }
                return
            }
            if (lang != "en" && translated == null) {
                Toast.makeText(this, "Couldn't load the ${Languages.name(lang)} page — showing English for now.", Toast.LENGTH_LONG).show()
            }
            val before = Catalog.arcs.sumOf { it.episodes.size }
            val arcs = Catalog.merge(en, translated ?: store.loadCatalog(lang)?.takeIf { lang != "en" }?.let(::parse))
            Catalog.set(arcs)
            loading.visibility = View.GONE
            val after = arcs.sumOf { it.episodes.size }
            if (blocking || firstRender) render()
            else {
                arcAdapter.items = arcs
                updateContinueRow()
                arcs.getOrNull(0)?.let(::showArcHero)
                if (userAsked) Toast.makeText(
                    this,
                    if (after > before) "${after - before} new episode(s) added" else "Episode list is up to date",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        web.loadCatalog(App.watchUrl("en")) { enJson ->
            val en = parse(enJson)
            if (en != null) store.saveCatalog("en", enJson!!)
            if (lang == "en" || en == null) { done(en, null); return@loadCatalog }
            web.loadCatalog(App.watchUrl(lang)) { trJson ->
                val tr = parse(trJson)
                if (tr != null) store.saveCatalog(lang, trJson!!)
                done(en, tr)
            }
        }
    }

    private fun openSettings() = showSettings(this) { what ->
        if (what == SettingChange.LANGUAGE) {
            // Show the saved list for that language right away, then fetch the fresh one.
            val cached = App.store.cachedArcs()
            if (cached.isNotEmpty()) {
                Catalog.set(cached)
                arcAdapter.items = cached
                updateContinueRow()
                cached.firstOrNull()?.let(::showArcHero)
            }
            refresh(userAsked = false, languageChanged = true)
        }
    }

    private fun render() {
        loading.visibility = View.GONE
        arcAdapter.items = Catalog.arcs
        updateContinueRow()
        if (firstRender) {
            firstRender = false
            val cont = continueAdapter.items.firstOrNull()
            if (cont != null) showEpisodeHero(cont) else Catalog.arcs.firstOrNull()?.let(::showArcHero)
            val target = if (cont != null) continueRow else arcRow
            target.post { target.getChildAt(0)?.requestFocus() }
        }
    }

    private fun updateContinueRow() {
        val items = App.store.continueWatching(Catalog.arcs)
        continueAdapter.items = items
        val vis = if (items.isEmpty()) View.GONE else View.VISIBLE
        continueLabel.visibility = vis
        continueRow.visibility = vis
        val offline = Downloads.all().filter(Downloads::isDone).mapNotNull(Catalog::episode)
            .sortedWith(compareBy({ e -> Catalog.arcs.indexOfFirst { it.slug == e.arcSlug } }, { it.number }))
        downloadsAdapter.items = offline
        val dvis = if (offline.isEmpty()) View.GONE else View.VISIBLE
        downloadsLabel.visibility = dvis
        downloadsRow.visibility = dvis
    }

    private fun showArcHero(arc: Arc) {
        hero.loadArt(arc.image ?: arc.episodes.firstOrNull()?.image)
        heroTitle.text = arc.title
        heroMeta.text = arc.metaLine()
        heroDesc.text = arc.description
    }

    private fun showEpisodeHero(ep: Episode) {
        hero.loadArt(Catalog.arc(ep.arcSlug)?.image ?: ep.image)
        heroTitle.text = ep.title
        heroMeta.text = "${ep.arcTitle} • Episode ${ep.number}".uppercase() +
            (ep.duration.takeIf { it.isNotBlank() }?.let { " • ${it.uppercase()}" } ?: "")
        heroDesc.text = ep.description
    }

    private fun openArc(arc: Arc) =
        startActivity(Intent(this, ArcActivity::class.java).putExtra(ArcActivity.EXTRA_ARC, arc.slug))

    private fun play(ep: Episode) =
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_EPISODE, ep.slug))

    private fun showLoading(msg: String) {
        loading.visibility = View.VISIBLE
        status.text = msg
        retry.visibility = View.GONE
        loading.findViewById<View>(android.R.id.progress)?.visibility = View.VISIBLE
    }

    private fun showError(msg: String) {
        loading.visibility = View.VISIBLE
        status.text = msg
        retry.visibility = View.VISIBLE
        retry.requestFocus()
    }
}
