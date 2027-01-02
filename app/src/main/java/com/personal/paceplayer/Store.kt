package com.personal.paceplayer

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/** Settings, watch progress and cached data, all kept on the device. */
class Store(private val ctx: Context) {
    private val prefs: SharedPreferences = ctx.getSharedPreferences("pace", Context.MODE_PRIVATE)
    private val progress: SharedPreferences = ctx.getSharedPreferences("progress", Context.MODE_PRIVATE)
    private val links: SharedPreferences = ctx.getSharedPreferences("links", Context.MODE_PRIVATE)

    /** Site language code, e.g. "en", "es-419". */
    var language: String
        get() = prefs.getString("lang", "en") ?: "en"
        set(v) = prefs.edit().putString("lang", v).apply()

    /** Preferred kind: sub, dub, cc, dubtitles. */
    var version: String
        get() = prefs.getString("version", "sub") ?: "sub"
        set(v) = prefs.edit().putString("version", v).apply()

    var resolution: String
        get() = prefs.getString("res", "1080") ?: "1080"
        set(v) = prefs.edit().putString("res", v).apply()

    var autoplayNext: Boolean
        get() = prefs.getBoolean("autonext", true)
        set(v) = prefs.edit().putBoolean("autonext", v).apply()

    /** Quality used for downloads (smaller files than streaming by default). */
    var downloadResolution: String
        get() = prefs.getString("dlres", "720") ?: "720"
        set(v) = prefs.edit().putString("dlres", v).apply()

    /** Skip opening: "off", "button" (▲ shows a Skip button) or "auto" (button, then automatic in that arc). */
    var introMode: String
        get() = prefs.getString("intro", "auto") ?: "auto"
        set(v) = prefs.edit().putString("intro", v).apply()

    /** How far the Skip button jumps, in seconds. */
    var introSeconds: Int
        get() = prefs.getInt("introLen", 90)
        set(v) = prefs.edit().putInt("introLen", v).apply()

    /** Where the opening starts in this arc's episodes (ms), learned from the Skip button; -1 if unknown. */
    fun introStart(arcSlug: String) = prefs.getLong("introAt_$arcSlug", -1L)
    fun setIntroStart(arcSlug: String, ms: Long) = prefs.edit().putLong("introAt_$arcSlug", ms).apply()
    fun forgetIntro(arcSlug: String) = prefs.edit().remove("introAt_$arcSlug").apply()

    // ---- catalog cache ----
    private fun catalogFile(lang: String) = File(ctx.filesDir, "catalog_$lang.json")
    fun loadCatalog(lang: String): String? = catalogFile(lang).takeIf { it.exists() }?.readText()
    fun saveCatalog(lang: String, json: String) = catalogFile(lang).writeText(json)

    /** English list merged with the chosen language, from the saved copies. */
    fun cachedArcs(): List<Arc> {
        val en = loadCatalog("en")?.let { runCatching { Catalog.parse(it) }.getOrNull() } ?: return emptyList()
        if (language == "en") return en
        val tr = loadCatalog(language)?.let { runCatching { Catalog.parse(it) }.getOrNull() }
        return Catalog.merge(en, tr)
    }

    // ---- progress ----
    fun position(slug: String) = progress.getLong("p_$slug", 0L)
    fun duration(slug: String) = progress.getLong("d_$slug", 0L)
    fun lastWatched(slug: String) = progress.getLong("t_$slug", 0L)

    fun saveProgress(slug: String, pos: Long, dur: Long) {
        progress.edit()
            .remove("x_$slug")
            .putLong("p_$slug", pos)
            .putLong("d_$slug", dur)
            .putLong("t_$slug", System.currentTimeMillis())
            .apply()
    }

    /** 0..1000 */
    fun progressPermille(slug: String): Int {
        val d = duration(slug); if (d <= 0) return 0
        return ((position(slug) * 1000) / d).toInt().coerceIn(0, 1000)
    }

    fun isWatched(slug: String): Boolean {
        val d = duration(slug); if (d <= 0) return false
        return position(slug) >= d * 0.92 || d - position(slug) < 90_000
    }

    /** Also leaves a dated note, so syncing spreads the reset instead of bringing the old progress back. */
    fun clearProgress(slug: String) =
        progress.edit().remove("p_$slug").remove("d_$slug").remove("t_$slug")
            .putLong("x_$slug", System.currentTimeMillis()).apply()

    /** All progress as {slug: {p, d, t}} or, for a reset episode, {slug: {x: 1, t}}. For syncing. */
    fun exportProgress(): org.json.JSONObject {
        val out = org.json.JSONObject()
        for ((k, v) in progress.all) {
            if (v !is Long) continue
            val slug = k.substring(2)
            when {
                k.startsWith("t_") -> out.put(slug, org.json.JSONObject()
                    .put("p", position(slug)).put("d", duration(slug)).put("t", v))
                k.startsWith("x_") && !progress.contains("t_$slug") ->
                    out.put(slug, org.json.JSONObject().put("x", 1).put("t", v))
            }
        }
        return out
    }

    /** Writes one synced entry exactly as given (keeping its time). */
    fun importProgress(slug: String, e: org.json.JSONObject) {
        val ed = progress.edit()
        if (e.optInt("x") == 1) {
            ed.remove("p_$slug").remove("d_$slug").remove("t_$slug").putLong("x_$slug", e.optLong("t"))
        } else {
            ed.remove("x_$slug").putLong("p_$slug", e.optLong("p")).putLong("d_$slug", e.optLong("d")).putLong("t_$slug", e.optLong("t"))
        }
        ed.apply()
    }

    fun markWatched(slug: String) {
        val d = duration(slug).takeIf { it > 0 } ?: 1L
        saveProgress(slug, d, d)
    }

    /** Most recent first: in-progress episodes, or the next one after a finished episode. */
    fun continueWatching(arcs: List<Arc>, limit: Int = 12): List<Episode> {
        val result = mutableListOf<Pair<Long, Episode>>()
        for (arc in arcs) {
            val latest = arc.episodes.maxByOrNull { lastWatched(it.slug) } ?: continue
            val t = lastWatched(latest.slug); if (t == 0L) continue
            val ep = if (isWatched(latest.slug)) Catalog.next(latest.slug) else latest
            if (ep != null && !isWatched(ep.slug)) result += t to ep
        }
        return result.sortedByDescending { it.first }.map { it.second }.distinctBy { it.slug }.take(limit)
    }

    /** Where to start in an arc: first unfinished episode. */
    fun resumeEpisode(arc: Arc): Episode? =
        arc.episodes.firstOrNull { !isWatched(it.slug) } ?: arc.episodes.firstOrNull()

    // ---- resolved video links (Pixeldrain file ids) ----
    fun cachedLink(key: String): String? = links.getString(key, null)
    fun cacheLink(key: String, url: String) = links.edit().putString(key, url).apply()
    fun dropLink(key: String) = links.edit().remove(key).apply()
}
