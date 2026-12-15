package com.personal.paceplayer

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray

/**
 * A tiny invisible browser. It does the two things that need a real browser
 * (the site sits behind a Cloudflare check):
 *  1. read the arc/episode list from the One Pace watch page;
 *  2. follow an episode's /go/ link until it lands on Pixeldrain, giving the direct video file.
 */
@SuppressLint("SetJavaScriptEnabled")
class WebHelper(private val activity: Activity, parent: ViewGroup) {

    private val main = Handler(Looper.getMainLooper())
    private val web = WebView(activity)
    private var job = 0
    private val extractJs: String by lazy {
        activity.assets.open("extract.js").bufferedReader().use { it.readText() }
    }

    init {
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = true
        web.settings.blockNetworkImage = true
        web.settings.userAgentString = App.instance.userAgent
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.alpha = 0f
        web.isFocusable = false
        parent.addView(web, FrameLayout.LayoutParams(2, 2))
    }

    /** Calls back on the main thread with the catalog JSON, or null after a timeout. */
    fun loadCatalog(pageUrl: String, timeoutMs: Long = 45_000, cb: (String?) -> Unit) {
        val id = ++job
        var done = false
        val finish: (String?) -> Unit = { r -> if (!done && id == job) { done = true; cb(r) } }

        fun poll(triesLeft: Int) {
            if (done || id != job) return
            web.evaluateJavascript(extractJs) { raw ->
                val json = unquote(raw)
                if (json != null && json.startsWith("[")) {
                    CookieManager.getInstance().flush()
                    finish(json)
                } else if (triesLeft > 0) {
                    main.postDelayed({ poll(triesLeft - 1) }, 1000)
                }
            }
        }

        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (url.contains("onepace.net", ignoreCase = true) && url.contains("/watch")) poll(40)
            }
        }
        web.loadUrl(pageUrl)
        main.postDelayed({ finish(null) }, timeoutMs)
    }

    /** Follows the /go/ link and calls back with a direct video URL, or null. */
    fun resolve(goUrl: String, timeoutMs: Long = 30_000, cb: (String?) -> Unit) {
        val id = ++job
        var done = false
        val finish: (String?) -> Unit = { r ->
            if (!done && id == job) {
                done = true
                if (r != null) { web.stopLoading(); web.loadUrl("about:blank") }
                cb(r)
            }
        }
        val check: (String?) -> Unit = { url -> url?.let { videoUrlFrom(it) }?.let { finish(it) } }

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val v = videoUrlFrom(request.url.toString())
                if (v != null) { finish(v); return true }
                return false
            }
            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                val v = videoUrlFrom(url)
                if (v != null) { finish(v); return true }
                return false
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { check(url) }
            override fun onPageFinished(view: WebView, url: String) { check(url) }
        }
        web.loadUrl(goUrl)
        main.postDelayed({ finish(null) }, timeoutMs)
    }

    fun cancel() { job++; web.stopLoading() }

    fun destroy() {
        job++
        main.removeCallbacksAndMessages(null)
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
    }

    companion object {
        private val PIXELDRAIN = Regex("""^https?://(?:www\.)?(pixeldrain\.[a-z]+)/(?:u|api/file)/([A-Za-z0-9]+)""")

        fun videoUrlFrom(url: String): String? {
            val m = PIXELDRAIN.find(url) ?: return null
            return "https://${m.groupValues[1]}/api/file/${m.groupValues[2]}"
        }

        /** evaluateJavascript hands back a JSON-encoded value; turn it back into a plain string. */
        private fun unquote(raw: String?): String? {
            if (raw == null || raw == "null" || raw == "undefined") return null
            return runCatching { JSONArray("[$raw]").getString(0) }.getOrNull()
        }
    }
}
