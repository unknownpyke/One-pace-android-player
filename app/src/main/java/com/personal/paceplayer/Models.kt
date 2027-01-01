package com.personal.paceplayer

import org.json.JSONArray
import org.json.JSONObject

data class Episode(
    val slug: String,
    val arcSlug: String,
    val arcTitle: String,
    val number: Int,
    val title: String,
    val description: String,
    val image: String?,
    val meta: Map<String, String>,
    val links: Map<String, List<String>>,
) {
    val duration: String get() = meta["Duration"].orEmpty()
    val chapters: String get() = meta["Covered manga chapters"].orEmpty()
    val animeEps: String get() = meta["Covered anime episodes"].orEmpty()
    val label: String get() = "E%02d".format(number)
}

data class Arc(
    val slug: String,
    val title: String,
    val description: String,
    val image: String?,
    val meta: Map<String, String>,
    val links: Map<String, List<String>>,
    val episodes: List<Episode>,
) {
    val duration: String get() = meta["Duration"].orEmpty()
    val chapters: String get() = meta["Covered manga chapters"].orEmpty()
}

/** Languages offered by onepace.net (code used in its URLs to its own name). */
object Languages {
    val all = listOf(
        "en" to "English",
        "es-419" to "Español (Latinoamérica)",
        "pt-BR" to "Português (Brasil)",
        "fr" to "Français",
        "de" to "Deutsch",
        "it" to "Italiano",
        "pl" to "Polski",
        "cs" to "Čeština",
        "fi" to "Suomi",
        "tr" to "Türkçe",
        "el" to "Ελληνικά",
        "ru" to "Русский",
        "he" to "עברית",
        "ar" to "العربية",
        "ja" to "日本語",
        "zh-Hans" to "简体中文",
        "zh-Hant" to "繁體中文",
    )
    fun name(code: String) = canonical(code).let { c -> all.firstOrNull { it.first == c }?.second ?: code }
    fun short(code: String) = canonical(code).substringBefore('-').uppercase()

    /**
     * Maps a code as the site writes it ("es", "es_419", "ES-419") to one of ours
     * ("es-419"). Unknown codes are returned unchanged.
     */
    fun canonical(code: String): String {
        if (all.any { it.first == code }) return code
        val norm = code.replace('_', '-').lowercase()
        all.firstOrNull { it.first.lowercase() == norm }?.let { return it.first }
        val base = norm.substringBefore('-')
        val sameBase = all.filter { it.first.substringBefore('-').lowercase() == base }
        return if (sameBase.size == 1) sameBase[0].first else code
    }

    fun same(a: String, b: String) = canonical(a) == canonical(b)
}

/** Kinds of release (the "type" in the site's links). */
object Versions {
    val all = listOf(
        "sub" to "Subtitles",
        "dub" to "Dub",
        "cc" to "Dub + closed captions",
        "dubtitles" to "Dub + dubtitles",
    )
    fun name(type: String) = all.firstOrNull { it.first == type }?.second ?: type

    /** "es-419/sub" → "Español (Latinoamérica) · Subtitles" */
    fun label(key: String): String {
        val (lang, type) = split(key)
        return "${Languages.name(lang)} · ${name(type)}"
    }

    /** Our language code for a link key, e.g. "es/sub" → "es-419". */
    fun langOf(key: String) = Languages.canonical(split(key).first)

    fun split(key: String): Pair<String, String> =
        if ('/' in key) key.substringBefore('/') to key.substringAfter('/') else "en" to key

    /** Every version key available anywhere in this arc, in a sensible order. */
    fun availableIn(arc: Arc): List<String> {
        val keys = (arc.links.keys + arc.episodes.flatMap { it.links.keys })
            .filter { k -> (arc.links[k].orEmpty() + arc.episodes.flatMap { it.links[k].orEmpty() }).isNotEmpty() }
            .toSet()
        val langOrder = Languages.all.map { it.first }
        val typeOrder = all.map { it.first }
        return keys.sortedWith(compareBy(
            { langOrder.indexOf(langOf(it)).let { i -> if (i < 0) 99 else i } },
            { typeOrder.indexOf(split(it).second).let { i -> if (i < 0) 99 else i } },
        ))
    }
}

object Catalog {
    @Volatile var arcs: List<Arc> = emptyList()
        private set

    fun set(list: List<Arc>) { arcs = list }

    fun arc(slug: String) = arcs.firstOrNull { it.slug == slug }

    fun episode(slug: String): Episode? {
        for (a in arcs) for (e in a.episodes) if (e.slug == slug) return e
        return null
    }

    /** Episode before [slug], going back into the previous arc. */
    fun previous(slug: String): Episode? {
        val flat = arcs.flatMap { it.episodes }
        val i = flat.indexOfFirst { it.slug == slug }
        return if (i > 0) flat[i - 1] else null
    }

    /** Episode that follows [slug], continuing into the next arc. */
    fun next(slug: String): Episode? {
        val flat = arcs.flatMap { it.episodes }
        val i = flat.indexOfFirst { it.slug == slug }
        return if (i >= 0 && i + 1 < flat.size) flat[i + 1] else null
    }

    /**
     * Combines the English list (complete, the base) with a translated list:
     * translated titles/descriptions where present, and the links of both.
     */
    fun merge(base: List<Arc>, translated: List<Arc>?): List<Arc> {
        if (translated.isNullOrEmpty()) return base
        val tArcs = translated.associateBy { it.slug }
        val tEps = translated.flatMap { it.episodes }.associateBy { it.slug }
        // If the translated page names things differently, fall back to matching by
        // position, but only when the two lists have the same shape.
        val sameShape = translated.size == base.size &&
            translated.zip(base).all { (t, b) -> t.episodes.size == b.episodes.size }
        fun <T> pick(a: T?, b: T): T = if (a is String && a.isBlank()) b else a ?: b
        val merged = base.mapIndexed { ai, arc ->
            val t = tArcs[arc.slug] ?: if (sameShape) translated[ai] else null
            val title = pick(t?.title, arc.title)
            arc.copy(
                title = title,
                description = pick(t?.description, arc.description),
                links = arc.links + t?.links.orEmpty(),
                episodes = arc.episodes.mapIndexed { ei, ep ->
                    val te = tEps[ep.slug] ?: t?.takeIf { sameShape }?.episodes?.getOrNull(ei)
                    ep.copy(
                        arcTitle = title,
                        title = pick(te?.title, ep.title),
                        description = pick(te?.description, ep.description),
                        links = ep.links + te?.links.orEmpty(),
                    )
                },
            )
        }
        // Anything only the translated page has (unlikely) is kept too.
        if (sameShape) return merged
        val known = base.map { it.slug }.toSet()
        return merged + translated.filter { it.slug !in known }
    }

    fun parse(json: String): List<Arc> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val a = arr.getJSONObject(i)
            val arcSlug = a.getString("s")
            val arcTitle = a.optString("t")
            val eps = a.optJSONArray("e") ?: JSONArray()
            Arc(
                slug = arcSlug,
                title = arcTitle,
                description = a.optString("d"),
                image = a.optStringOrNull("i"),
                meta = a.optJSONObject("m").toStringMap(),
                links = a.optJSONObject("l").toLinks(),
                episodes = (0 until eps.length()).map { j ->
                    val e = eps.getJSONObject(j)
                    Episode(
                        slug = e.getString("s"),
                        arcSlug = arcSlug,
                        arcTitle = arcTitle,
                        number = if (e.isNull("n")) j + 1 else e.optInt("n", j + 1),
                        title = e.optString("t"),
                        description = e.optString("d"),
                        image = e.optStringOrNull("i"),
                        meta = e.optJSONObject("m").toStringMap(),
                        links = e.optJSONObject("l").toLinks(),
                    )
                },
            )
        }
    }

    private fun JSONObject.optStringOrNull(k: String): String? =
        if (isNull(k)) null else optString(k).takeIf { it.isNotBlank() }

    private fun JSONObject?.toStringMap(): Map<String, String> {
        if (this == null) return emptyMap()
        return keys().asSequence().associateWith { optString(it) }
    }

    private fun JSONObject?.toLinks(): Map<String, List<String>> {
        if (this == null) return emptyMap()
        return keys().asSequence().associateWith { k ->
            val r = optJSONArray(k) ?: JSONArray()
            (0 until r.length()).map { r.getString(it) }
        }
    }
}
