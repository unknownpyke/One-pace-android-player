package com.personal.paceplayer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Keeps watch progress the same on every device signed in to the same Google
 * account. Sign-in uses Google's "TVs and limited-input devices" flow (enter a
 * code at google.com/device), so it works the same on a TV and a phone. The
 * progress is one small JSON file in the app's hidden folder in the user's own
 * Google Drive (drive.appdata), which this app can see and nothing else.
 */
object Sync {
    private const val SCOPE = "openid email https://www.googleapis.com/auth/drive.appdata"
    private const val FILE_NAME = "pace-progress.json"

    val configured get() = BuildConfig.GOOGLE_CLIENT_ID.isNotBlank()

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { App.instance.getSharedPreferences("sync", Context.MODE_PRIVATE) }

    private var refreshToken: String?
        get() = prefs.getString("refresh", null)
        set(v) = prefs.edit().putString("refresh", v).apply()
    private var accessToken: String? = null
    private var accessExpires = 0L

    /** Signed-in Google address, or null. */
    val email: String? get() = prefs.getString("email", null)?.takeIf { refreshToken != null }
    val signedIn get() = refreshToken != null

    var lastSync: Long
        get() = prefs.getLong("last", 0L)
        private set(v) = prefs.edit().putLong("last", v).apply()

    @Volatile private var running = false
    @Volatile private var signInJob = 0

    // ---------------- sign-in ----------------

    class DeviceCode(val userCode: String, val url: String, val expiresInS: Int)

    /**
     * Starts sign-in. [onCode] gets the code to type at the address; [onDone] is
     * called with null on success or an error message. Both run on the main thread.
     */
    fun signIn(onCode: (DeviceCode) -> Unit, onDone: (String?) -> Unit) {
        val job = ++signInJob
        io.execute {
            try {
                val dc = post("https://oauth2.googleapis.com/device/code", mapOf(
                    "client_id" to BuildConfig.GOOGLE_CLIENT_ID, "scope" to SCOPE))
                val code = DeviceCode(dc.getString("user_code"),
                    dc.optString("verification_url", dc.optString("verification_uri", "https://www.google.com/device")),
                    dc.optInt("expires_in", 1800))
                main.post { if (job == signInJob) onCode(code) }
                var interval = dc.optInt("interval", 5).coerceAtLeast(5) * 1000L
                val deadline = System.currentTimeMillis() + code.expiresInS * 1000L
                while (job == signInJob && System.currentTimeMillis() < deadline) {
                    Thread.sleep(interval)
                    if (job != signInJob) return@execute
                    val r = postRaw("https://oauth2.googleapis.com/token", mapOf(
                        "client_id" to BuildConfig.GOOGLE_CLIENT_ID,
                        "client_secret" to BuildConfig.GOOGLE_CLIENT_SECRET,
                        "device_code" to dc.getString("device_code"),
                        "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"))
                    when (r.optString("error")) {
                        "" -> {
                            refreshToken = r.getString("refresh_token")
                            accessToken = r.getString("access_token")
                            accessExpires = System.currentTimeMillis() + r.optLong("expires_in", 3600) * 1000 - 60_000
                            prefs.edit().putString("email", emailFrom(r.optString("id_token"))).apply()
                            main.post { if (job == signInJob) onDone(null) }
                            syncNow()
                            return@execute
                        }
                        "authorization_pending" -> Unit
                        "slow_down" -> interval += 5000
                        "access_denied" -> { main.post { onDone("Sign-in was cancelled.") }; return@execute }
                        else -> { main.post { onDone("Google refused the sign-in (${r.optString("error")}).") }; return@execute }
                    }
                }
                if (job == signInJob) main.post { onDone("The code expired. Try again.") }
            } catch (e: Exception) {
                main.post { if (job == signInJob) onDone("Couldn't reach Google: ${e.message}") }
            }
        }
    }

    /** Stops waiting for a sign-in that is in progress. */
    fun cancelSignIn() { signInJob++ }

    fun signOut() {
        val token = refreshToken
        refreshToken = null
        accessToken = null
        prefs.edit().remove("email").remove("last").remove("fileId").apply()
        if (token != null) io.execute {
            runCatching { postRaw("https://oauth2.googleapis.com/revoke", mapOf("token" to token)) }
        }
    }

    private fun emailFrom(idToken: String): String? = runCatching {
        val payload = idToken.split('.')[1]
        JSONObject(String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))).optString("email")
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun token(): String {
        val now = System.currentTimeMillis()
        accessToken?.let { if (now < accessExpires) return it }
        val rt = refreshToken ?: throw IOException("not signed in")
        val r = postRaw("https://oauth2.googleapis.com/token", mapOf(
            "client_id" to BuildConfig.GOOGLE_CLIENT_ID,
            "client_secret" to BuildConfig.GOOGLE_CLIENT_SECRET,
            "refresh_token" to rt,
            "grant_type" to "refresh_token"))
        if (r.optString("error") == "invalid_grant") {
            // Access was removed in the Google account; forget it.
            refreshToken = null
            throw IOException("signed out")
        }
        val t = r.optString("access_token").takeIf { it.isNotBlank() } ?: throw IOException(r.optString("error", "no token"))
        accessToken = t
        accessExpires = now + r.optLong("expires_in", 3600) * 1000 - 60_000
        return t
    }

    // ---------------- syncing ----------------

    /**
     * Merges this device's progress with the copy in Drive (newest wins per
     * episode) and saves the result on both sides. [done] runs on the main thread
     * with true when anything on this device changed.
     */
    fun syncNow(done: ((Boolean) -> Unit)? = null) {
        if (!configured || !signedIn || running) return
        running = true
        io.execute {
            var changed = false
            try {
                val tok = token()
                val store = App.store
                var fileId = findFile(tok)
                // If the saved copy can't be read, stop rather than overwrite it with
                // this device's progress alone. Only a missing file counts as empty.
                val remote = fileId?.let {
                    try { JSONObject(get("https://www.googleapis.com/drive/v3/files/$it?alt=media", tok)) }
                    catch (e: HttpError) {
                        if (e.code != 404) throw e
                        prefs.edit().remove("fileId").apply(); fileId = null; null
                    }
                }
                val local = store.exportProgress()
                val merged = JSONObject()
                val keys = (local.keys().asSequence() + (remote?.keys()?.asSequence() ?: emptySequence())).toSet()
                for (k in keys) {
                    val l = local.optJSONObject(k)
                    val r = remote?.optJSONObject(k)
                    val win = when {
                        l == null -> r
                        r == null -> l
                        r.optLong("t") > l.optLong("t") -> r
                        else -> l
                    } ?: continue
                    merged.put(k, win)
                    if (win !== l) { store.importProgress(k, win); changed = true }
                }
                if (remote == null || merged.toString() != remote.toString()) upload(tok, fileId, merged.toString())
                lastSync = System.currentTimeMillis()
            } catch (_: Exception) {
                // Offline or signed out: try again next time.
            } finally {
                running = false
                main.post { done?.invoke(changed) }
            }
        }
    }

    private fun findFile(tok: String): String? {
        prefs.getString("fileId", null)?.let { return it }
        val q = URLEncoder.encode("name='$FILE_NAME'", "UTF-8")
        val r = JSONObject(get("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&q=$q&fields=files(id)", tok))
        val id = r.optJSONArray("files")?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() }
        if (id != null) prefs.edit().putString("fileId", id).apply()
        return id
    }

    private fun upload(tok: String, fileId: String?, body: String) {
        if (fileId != null) {
            try {
                // HttpURLConnection can't send PATCH; Google accepts this override.
                send("POST", "https://www.googleapis.com/upload/drive/v3/files/$fileId?uploadType=media", tok,
                    "application/json", body.toByteArray(), mapOf("X-HTTP-Method-Override" to "PATCH"))
                return
            } catch (e: HttpError) {
                if (e.code != 404) throw e
                prefs.edit().remove("fileId").apply()
            }
        }
        val boundary = "pace${System.nanoTime()}"
        val meta = JSONObject().put("name", FILE_NAME).put("parents", org.json.JSONArray().put("appDataFolder"))
        val multipart = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n" +
            "--$boundary\r\nContent-Type: application/json\r\n\r\n$body\r\n--$boundary--"
        val r = JSONObject(send("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id", tok,
            "multipart/related; boundary=$boundary", multipart.toByteArray(), emptyMap()))
        prefs.edit().putString("fileId", r.getString("id")).apply()
    }

    // ---------------- HTTP ----------------

    class HttpError(val code: Int, msg: String) : IOException("HTTP $code: $msg")

    private fun form(params: Map<String, String>) =
        params.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }.toByteArray()

    /** POST a form and return the JSON, error responses included. */
    private fun postRaw(url: String, params: Map<String, String>): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write(form(params)) }
        val stream = if (c.responseCode < 400) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        c.disconnect()
        return runCatching { JSONObject(text) }.getOrElse { JSONObject().put("error", "http_${c.responseCode}") }
    }

    private fun post(url: String, params: Map<String, String>): JSONObject {
        val r = postRaw(url, params)
        if (r.has("error")) throw IOException(r.optString("error_description", r.optString("error")))
        return r
    }

    private fun get(url: String, tok: String) = send("GET", url, tok, null, null, emptyMap())

    private fun send(method: String, url: String, tok: String, type: String?, body: ByteArray?, headers: Map<String, String>): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer $tok")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", type)
            c.outputStream.use { it.write(body) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        c.disconnect()
        if (code >= 400) throw HttpError(code, text.take(200))
        return text
    }
}
