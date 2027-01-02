package com.personal.paceplayer

import android.app.Activity
import android.app.AlertDialog
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import coil.load

/** Gentle zoom on the focused card, like TV streaming apps. */
fun View.zoomOnFocus(scale: Float = 1.06f, extra: ((Boolean) -> Unit)? = null) {
    setOnFocusChangeListener { v, has ->
        v.animate().scaleX(if (has) scale else 1f).scaleY(if (has) scale else 1f).setDuration(140).start()
        v.translationZ = if (has) 8f else 0f
        extra?.invoke(has)
    }
}

fun ImageView.loadArt(url: String?) {
    if (url.isNullOrBlank()) { setImageDrawable(null); return }
    load(url) { crossfade(true) }
}

fun Arc.metaLine(): String = listOfNotNull(
    "${episodes.size} episode${if (episodes.size == 1) "" else "s"}",
    duration.takeIf { it.isNotBlank() },
    chapters.takeIf { it.isNotBlank() }?.let { "Chapters $it" },
).joinToString("  •  ").uppercase()

fun Episode.metaLine(): String = listOfNotNull(
    chapters.takeIf { it.isNotBlank() }?.let { "Chapters $it" },
    animeEps.takeIf { it.isNotBlank() }?.let { "Anime $it" },
).joinToString("   •   ")

fun versionLabel(store: Store) =
    "${Languages.name(store.language)} · ${Versions.name(store.version)} · ${store.resolution}p"

enum class SettingChange { LANGUAGE, VERSION, QUALITY, AUTOPLAY, INTRO, SYNC }

val introModes = listOf(
    "off" to "Off",
    "button" to "Show a Skip button (press ▲)",
    "auto" to "Skip button, then automatic for that arc",
)
fun introModeName(m: String) = introModes.firstOrNull { it.first == m }?.second ?: m

private fun dialog(activity: Activity) =
    AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)

/** Settings: language, version, quality, autoplay. Calls [changed] after any change. */
fun showSettings(activity: Activity, changed: (SettingChange) -> Unit) {
    val store = App.store
    val items = arrayOf(
        "Language:  ${Languages.name(store.language)}",
        "Version:  ${Versions.name(store.version)}",
        "Quality:  ${store.resolution}p",
        "Autoplay next episode:  ${if (store.autoplayNext) "On" else "Off"}",
        "Skip opening:  ${introModeName(store.introMode)}",
        "Opening length:  ${store.introSeconds} s",
        "Download quality:  ${store.downloadResolution}p",
        "Sync with Google:  ${Sync.email ?: if (Sync.signedIn) "On" else "Off"}",
    )
    val reopen = { c: SettingChange -> changed(c); showSettings(activity, changed) }
    dialog(activity)
        .setTitle("Settings")
        .setItems(items) { _, which ->
            when (which) {
                0 -> pickLanguage(activity) { reopen(SettingChange.LANGUAGE) }
                1 -> pickVersion(activity) { reopen(SettingChange.VERSION) }
                2 -> pickQuality(activity) { reopen(SettingChange.QUALITY) }
                3 -> { store.autoplayNext = !store.autoplayNext; reopen(SettingChange.AUTOPLAY) }
                4 -> pickIntroMode(activity) { reopen(SettingChange.INTRO) }
                5 -> pickIntroLength(activity) { reopen(SettingChange.INTRO) }
                6 -> pickDownloadQuality(activity) { reopen(SettingChange.QUALITY) }
                7 -> showSync(activity) { reopen(SettingChange.SYNC) }
            }
        }
        .setNegativeButton("Close", null)
        .show()
}

fun pickLanguage(activity: Activity, done: () -> Unit) {
    val store = App.store
    val names = Languages.all.map { it.second }.toTypedArray()
    val cur = Languages.all.indexOfFirst { it.first == store.language }.coerceAtLeast(0)
    dialog(activity)
        .setTitle("Language (episodes not available in it play in English)")
        .setSingleChoiceItems(names, cur) { d, which ->
            d.dismiss()
            val code = Languages.all[which].first
            if (code != store.language) { store.language = code; done() }
        }
        .show()
}

fun pickVersion(activity: Activity, done: () -> Unit) {
    val store = App.store
    val names = Versions.all.map { it.second }.toTypedArray()
    val cur = Versions.all.indexOfFirst { it.first == store.version }.coerceAtLeast(0)
    dialog(activity)
        .setTitle("Preferred version (falls back to subtitles if missing)")
        .setSingleChoiceItems(names, cur) { d, which ->
            store.version = Versions.all[which].first; d.dismiss(); done()
        }
        .show()
}

fun pickIntroMode(activity: Activity, done: () -> Unit) {
    val store = App.store
    dialog(activity)
        .setTitle("Skip opening")
        .setSingleChoiceItems(introModes.map { it.second }.toTypedArray(),
            introModes.indexOfFirst { it.first == store.introMode }.coerceAtLeast(0)) { d, which ->
            store.introMode = introModes[which].first; d.dismiss(); done()
        }
        .show()
}

fun pickIntroLength(activity: Activity, done: () -> Unit) {
    val store = App.store
    val opts = listOf(60, 75, 85, 90, 100, 110, 120)
    dialog(activity)
        .setTitle("Opening length (how far Skip jumps)")
        .setSingleChoiceItems(opts.map { "$it s" }.toTypedArray(), opts.indexOf(store.introSeconds)) { d, which ->
            store.introSeconds = opts[which]; d.dismiss(); done()
        }
        .show()
}

/** Google account sync: sign in with a code, sync now, or sign out. */
fun showSync(activity: Activity, done: () -> Unit) {
    if (!Sync.configured) {
        dialog(activity).setTitle("Sync with Google")
            .setMessage("This build has no Google sign-in set up yet (GOOGLE_CLIENT_ID is missing).")
            .setPositiveButton("OK", null).show()
        return
    }
    if (Sync.signedIn) {
        val last = Sync.lastSync.takeIf { it > 0 }?.let {
            android.text.format.DateUtils.getRelativeTimeSpanString(it).toString()
        } ?: "not yet"
        dialog(activity).setTitle("Sync with Google")
            .setMessage("Signed in as ${Sync.email ?: "your Google account"}.\n\nWatched episodes and where you stopped are shared by every device signed in to this account.\n\nLast synced: $last")
            .setPositiveButton("Sync now") { _, _ ->
                Toast.makeText(activity, "Syncing…", Toast.LENGTH_SHORT).show()
                Sync.syncNow { done() }
            }
            .setNegativeButton("Sign out") { _, _ -> Sync.signOut(); done() }
            .setNeutralButton("Close", null)
            .show()
        return
    }
    val waiting = dialog(activity).setTitle("Sign in with Google")
        .setMessage("Getting a sign-in code…")
        .setNegativeButton("Cancel") { _, _ -> Sync.cancelSignIn() }
        .setOnCancelListener { Sync.cancelSignIn() }
        .show()
    Sync.signIn(
        onCode = { code ->
            if (activity.isFinishing) return@signIn
            waiting.setMessage("On your phone or computer, open\n\n${code.url}\n\nand enter this code:\n\n${code.userCode}\n\nThis screen continues by itself once you allow access.")
            waiting.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.visibility = View.GONE
        },
        onDone = { error ->
            if (activity.isFinishing) return@signIn
            waiting.dismiss()
            Toast.makeText(activity, error ?: "Signed in. Your progress will now sync.", Toast.LENGTH_LONG).show()
            done()
        },
    )
}

fun pickDownloadQuality(activity: Activity, done: () -> Unit) {
    val store = App.store
    val opts = arrayOf("1080", "720", "480")
    dialog(activity)
        .setTitle("Download quality (about 0.5 / 0.25 / 0.15 GB per episode)")
        .setSingleChoiceItems(opts.map { "${it}p" }.toTypedArray(), opts.indexOf(store.downloadResolution).coerceAtLeast(0)) { d, which ->
            store.downloadResolution = opts[which]; d.dismiss(); done()
        }
        .show()
}

fun pickQuality(activity: Activity, done: () -> Unit) {
    val store = App.store
    val opts = arrayOf("1080", "720", "480")
    dialog(activity)
        .setTitle("Quality")
        .setSingleChoiceItems(opts.map { "${it}p" }.toTypedArray(), opts.indexOf(store.resolution).coerceAtLeast(0)) { d, which ->
            store.resolution = opts[which]; d.dismiss(); done()
        }
        .show()
}

/**
 * Lists every language/version this arc has. Picking one makes it the default
 * (language + version). Languages other than the current one are listed too, but
 * choosing one of those changes the app language, so it reports LANGUAGE.
 */
fun pickArcVersion(activity: Activity, arc: Arc, done: (SettingChange) -> Unit) {
    val store = App.store
    val keys = Versions.availableIn(arc)
    if (keys.isEmpty()) return
    val current = keys.indexOfFirst { Versions.langOf(it) == store.language && Versions.split(it).second == store.version }
    val labels = keys.map { k ->
        val eps = arc.episodes.count { it.links[k].orEmpty().isNotEmpty() }
        val count = if (arc.episodes.isEmpty() || eps == arc.episodes.size) "" else "  ($eps of ${arc.episodes.size} episodes)"
        Versions.label(k) + count
    }.toTypedArray()
    dialog(activity)
        .setTitle("Available for ${arc.title}")
        .setSingleChoiceItems(labels, current) { d, which ->
            d.dismiss()
            val lang = Versions.langOf(keys[which])
            val type = Versions.split(keys[which]).second
            store.version = type
            if (lang != store.language) { store.language = lang; done(SettingChange.LANGUAGE) }
            else done(SettingChange.VERSION)
        }
        .setNeutralButton("Quality…") { _, _ -> pickQuality(activity) { done(SettingChange.QUALITY) } }
        .show()
}

/** Short tags like "EN SUB · ES SUB · ES DUB" for an arc. */
fun availabilityLine(arc: Arc): String =
    Versions.availableIn(arc).joinToString("  ·  ") { k ->
        val (lang, type) = Versions.split(k)
        "${Languages.short(lang)} ${type.uppercase()}"
    }

// ---------------- Adapters ----------------

class CardHolder(v: View) : RecyclerView.ViewHolder(v) {
    val image: ImageView = v.findViewById(R.id.image)
    val title: TextView = v.findViewById(R.id.title)
    val sub: TextView = v.findViewById(R.id.sub)
    val badge: TextView = v.findViewById(R.id.badge)
    val progress: ProgressBar = v.findViewById(R.id.progress)
}

class ArcAdapter(
    private val onFocus: (Arc) -> Unit,
    private val onClick: (Arc) -> Unit,
) : RecyclerView.Adapter<CardHolder>() {
    var items: List<Arc> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }

    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        CardHolder(LayoutInflater.from(p.context).inflate(R.layout.item_card, p, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: CardHolder, pos: Int) {
        val arc = items[pos]
        val store = App.store
        h.image.loadArt(arc.image ?: arc.episodes.firstOrNull()?.image)
        h.title.text = arc.title
        val lang = store.language
        val hasLang = lang != "en" && Versions.availableIn(arc).any { Versions.langOf(it) == lang }
        h.sub.text = "ARC ${pos + 1}" + if (hasLang) "  ·  ${Languages.short(lang)}" else ""
        val watched = arc.episodes.count { store.isWatched(it.slug) }
        h.badge.visibility = View.VISIBLE
        h.badge.text = if (arc.episodes.isNotEmpty() && watched == arc.episodes.size) "✓ DONE" else "${arc.episodes.size} EP"
        h.progress.visibility = if (watched > 0) View.VISIBLE else View.GONE
        h.progress.progress = if (arc.episodes.isEmpty()) 0 else watched * 1000 / arc.episodes.size
        h.itemView.zoomOnFocus { if (it) onFocus(arc) }
        h.itemView.setOnClickListener { onClick(arc) }
    }
}

class ContinueAdapter(
    private val onFocus: (Episode) -> Unit,
    private val onClick: (Episode) -> Unit,
    private val badge: String = "UP NEXT",
) : RecyclerView.Adapter<CardHolder>() {
    var items: List<Episode> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }

    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        CardHolder(LayoutInflater.from(p.context).inflate(R.layout.item_card, p, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: CardHolder, pos: Int) {
        val ep = items[pos]
        val pm = App.store.progressPermille(ep.slug)
        h.image.loadArt(ep.image)
        h.title.text = ep.title
        h.sub.text = "${ep.arcTitle} · ${ep.label}".uppercase()
        h.badge.visibility = if (pm == 0) View.VISIBLE else View.GONE
        h.badge.text = badge
        h.progress.visibility = if (pm > 0) View.VISIBLE else View.GONE
        h.progress.progress = pm
        h.itemView.zoomOnFocus { if (it) onFocus(ep) }
        h.itemView.setOnClickListener { onClick(ep) }
    }
}

class EpisodeHolder(v: View) : RecyclerView.ViewHolder(v) {
    val image: ImageView = v.findViewById(R.id.image)
    val num: TextView = v.findViewById(R.id.num)
    val title: TextView = v.findViewById(R.id.title)
    val desc: TextView = v.findViewById(R.id.desc)
    val meta: TextView = v.findViewById(R.id.meta)
    val badge: TextView = v.findViewById(R.id.badge)
    val progress: ProgressBar = v.findViewById(R.id.progress)
}

class EpisodeAdapter(
    private val onClick: (Episode) -> Unit,
    private val onLongClick: (Episode) -> Unit,
) : RecyclerView.Adapter<EpisodeHolder>() {
    var items: List<Episode> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }

    /** When not null, the list is in "choose episodes" mode and taps tick episodes. */
    var selection: MutableSet<String>? = null
        set(v) { field = v; notifyDataSetChanged() }

    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        EpisodeHolder(LayoutInflater.from(p.context).inflate(R.layout.item_episode, p, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: EpisodeHolder, pos: Int) {
        val ep = items[pos]
        val store = App.store
        val watched = store.isWatched(ep.slug)
        val pm = store.progressPermille(ep.slug)
        h.image.loadArt(ep.image)
        val sel = selection
        val tick = when {
            sel == null -> null
            Downloads.isDone(ep.slug) -> "✓"
            ep.slug in sel -> "☑"
            else -> "☐"
        }
        h.num.text = listOfNotNull(tick, "EPISODE ${ep.number}", ep.duration.takeIf { it.isNotBlank() }?.uppercase(),
            Downloads.tag(ep.slug).takeIf { it.isNotBlank() }).joinToString("  •  ")
        h.title.text = ep.title
        h.desc.text = ep.description
        h.desc.visibility = if (ep.description.isBlank()) View.GONE else View.VISIBLE
        h.meta.text = ep.metaLine()
        h.badge.visibility = if (watched) View.VISIBLE else View.GONE
        h.progress.visibility = if (!watched && pm > 0) View.VISIBLE else View.GONE
        h.progress.progress = pm
        h.itemView.alpha = if (watched && sel == null) 0.75f else 1f
        h.itemView.zoomOnFocus(1.02f)
        h.itemView.setOnClickListener { onClick(ep) }
        h.itemView.setOnLongClickListener { onLongClick(ep); true }
    }
}
