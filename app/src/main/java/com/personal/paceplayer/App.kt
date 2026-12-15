package com.personal.paceplayer

import android.app.Application
import android.webkit.CookieManager
import android.webkit.WebSettings
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.OkHttpClient

class App : Application(), ImageLoaderFactory {

    lateinit var store: Store
        private set

    /** Same user agent as the hidden browser, so Cloudflare cookies stay valid for images. */
    val userAgent: String by lazy {
        runCatching { WebSettings.getDefaultUserAgent(this) }.getOrDefault("Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome Mobile Safari/537.36")
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = Store(this)
        Catalog.set(store.cachedArcs())
    }

    override fun newImageLoader(): ImageLoader {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val b = req.newBuilder().header("User-Agent", userAgent)
                runCatching { CookieManager.getInstance().getCookie(req.url.toString()) }
                    .getOrNull()?.let { b.header("Cookie", it) }
                chain.proceed(b.build())
            }
            .build()
        return ImageLoader.Builder(this)
            .okHttpClient(client)
            .crossfade(true)
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.2).build() }
            .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(150L * 1024 * 1024).build() }
            .respectCacheHeaders(false)
            .build()
    }

    companion object {
        lateinit var instance: App
            private set
        val store get() = instance.store

        const val SITE = "https://onepace.net"

        /**
         * Picks the best available link for the user's settings: their language first
         * (preferred kind, then subtitles, then anything), then English the same way.
         * Returns (lang, type, res).
         */
        fun pickLink(links: Map<String, List<String>>, store: Store): Triple<String, String, String>? {
            fun has(k: String) = links[k].orEmpty().isNotEmpty()
            val candidates = buildList {
                for (lang in listOf(store.language, "en").distinct()) {
                    add("$lang/${store.version}")
                    add("$lang/sub")
                    Versions.all.forEach { add("$lang/${it.first}") }
                }
                addAll(links.keys)
            }
            val key = candidates.firstOrNull(::has) ?: return null
            val resList = links[key].orEmpty().mapNotNull { it.toIntOrNull() }.sorted()
            val want = store.resolution.toIntOrNull() ?: 1080
            val res = resList.lastOrNull { it <= want } ?: resList.firstOrNull() ?: return null
            val (lang, type) = Versions.split(key)
            return Triple(lang, type, res.toString())
        }

        fun goUrl(slug: String, lang: String, type: String, res: String) = "$SITE/go/$slug?lang=$lang&type=$type&res=$res"

        fun watchUrl(lang: String) = "$SITE/$lang/watch"
    }
}
