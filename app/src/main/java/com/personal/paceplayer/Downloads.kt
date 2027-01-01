package com.personal.paceplayer

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.widget.FrameLayout
import android.widget.Toast
import java.io.File

/**
 * Episodes saved on the device for watching offline. Files are fetched by the
 * system DownloadManager (so they keep going with the app closed) into the
 * app's own folder, which needs no storage permission and is removed with the app.
 */
object Downloads {
    sealed class State {
        object None : State()
        data class Running(val percent: Int) : State()
        object Done : State()
        object Failed : State()
    }

    private val ctx: Context get() = App.instance
    private val prefs by lazy { ctx.getSharedPreferences("downloads", Context.MODE_PRIVATE) }
    private val dm get() = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    private fun dir(): File =
        (ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(ctx.filesDir, "downloads")).apply { mkdirs() }

    private fun fileName(slug: String) = "$slug.video"
    fun file(slug: String) = File(dir(), fileName(slug))

    private fun id(slug: String) = prefs.getLong("id_$slug", -1L)

    /** What was downloaded, e.g. "Español (Latinoamérica) · Subtitles · 720p". */
    fun label(slug: String): String = prefs.getString("label_$slug", "").orEmpty()

    fun state(slug: String): State {
        val id = id(slug)
        if (id < 0) return State.None
        val c = runCatching { dm.query(DownloadManager.Query().setFilterById(id)) }.getOrNull()
            ?: return if (file(slug).length() > 0) State.Done else State.None
        c.use {
            if (!it.moveToFirst()) {
                // The system forgot the job; trust the file if it is there.
                return if (file(slug).length() > 0) State.Done else State.None
            }
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            return when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> if (file(slug).length() > 0) State.Done else State.None
                DownloadManager.STATUS_FAILED -> State.Failed
                else -> State.Running(if (total > 0) (done * 100 / total).toInt() else 0)
            }
        }
    }

    fun isDone(slug: String) = state(slug) == State.Done

    /** A file:// address for a finished download, or null. */
    fun localUri(slug: String): String? = if (isDone(slug)) Uri.fromFile(file(slug)).toString() else null

    fun all(): List<String> = prefs.all.keys.filter { it.startsWith("id_") }.map { it.removePrefix("id_") }

    fun delete(slug: String) {
        val id = id(slug)
        if (id >= 0) runCatching { dm.remove(id) }
        file(slug).delete()
        prefs.edit().remove("id_$slug").remove("label_$slug").apply()
    }

    private fun enqueue(ep: Episode, url: String, label: String) {
        delete(ep.slug)
        val req = DownloadManager.Request(Uri.parse(url))
            .addRequestHeader("User-Agent", App.instance.userAgent)
            .setTitle("${ep.arcTitle} · E${ep.number}: ${ep.title}")
            .setDescription("Pace Player · $label")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
        val external = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        if (external != null) req.setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_MOVIES, fileName(ep.slug))
        else req.setDestinationUri(Uri.fromFile(file(ep.slug)))
        val id = dm.enqueue(req)
        prefs.edit().putLong("id_${ep.slug}", id).putString("label_${ep.slug}", label).apply()
    }

    /**
     * Finds each episode's video (one at a time, through the hidden browser) and
     * hands it to the DownloadManager. [progress] is called after each one.
     */
    fun download(activity: Activity, eps: List<Episode>, progress: () -> Unit = {}) {
        val todo = eps.filter { val s = state(it.slug); s !is State.Done && s !is State.Running }
        if (todo.isEmpty()) {
            Toast.makeText(activity, "Already downloaded", Toast.LENGTH_SHORT).show()
            return
        }
        val store = App.store
        val web = WebHelper(activity, activity.window.decorView as FrameLayout)
        Toast.makeText(activity, "Preparing ${todo.size} download(s)… keep this screen open for a moment", Toast.LENGTH_LONG).show()
        var failed = 0

        fun next(i: Int) {
            if (activity.isFinishing || activity.isDestroyed) { web.destroy(); return }
            if (i >= todo.size) {
                web.destroy()
                val ok = todo.size - failed
                Toast.makeText(
                    activity,
                    if (failed == 0) "Downloading $ok episode(s). You can leave the app; progress is in the notifications."
                    else "Downloading $ok episode(s); $failed couldn't be started. Try those again later.",
                    Toast.LENGTH_LONG,
                ).show()
                progress()
                return
            }
            val ep = todo[i]
            val pick = App.pickLink(ep.links, store, store.downloadResolution)
            if (pick == null) { failed++; next(i + 1); return }
            val (lang, type, res) = pick
            val label = "${Languages.name(lang)} · ${Versions.name(type)} · ${res}p"
            val key = "${ep.slug}|$lang|$type|$res"
            fun go(url: String) {
                runCatching { enqueue(ep, url, label) }.onFailure { failed++ }
                progress()
                next(i + 1)
            }
            val cached = store.cachedLink(key)
            if (cached != null) { go(cached); return }
            web.resolve(App.goUrl(ep.slug, lang, type, res)) { url ->
                if (url == null) { failed++; next(i + 1) }
                else { store.cacheLink(key, url); go(url) }
            }
        }
        next(0)
    }

    /** Short text for an episode row, or "" when it isn't downloaded. */
    fun tag(slug: String): String = when (val s = state(slug)) {
        State.Done -> "⬇ DOWNLOADED"
        is State.Running -> "⬇ ${s.percent}%"
        State.Failed -> "⬇ FAILED"
        State.None -> ""
    }
}
