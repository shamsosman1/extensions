package com.animeblkom

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lagradost.cloudstream3.CommonActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads animeblkom.com pages through one WebView.
 *
 * The site is behind a Cloudflare managed challenge, and its clearance cookie only works for the
 * browser that earned it, so copying it into OkHttp (what CloudflareKiller does) times out.
 * Instead: show the site in a visible dialog once, the user passes the check themselves, then every
 * page is fetched with fetch() from inside that same page.
 */
object BlkomWeb {
    private const val CHALLENGE = "Just a moment"
    private var web: WebView? = null
    private val lock = Mutex()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    private var userAgent: String? = null

    /**
     * Cookie + User-Agent of the cleared WebView, for the app's image loader (posters are behind
     * the same challenge). shortcut: works only if Cloudflare doesn't also bind clearance to the TLS
     * fingerprint; if posters still fail, they'd have to be fetched through the WebView too.
     */
    fun headers(home: String): Map<String, String> {
        val cookie = CookieManager.getInstance().getCookie(home) ?: return emptyMap()
        return listOfNotNull("Cookie" to cookie, userAgent?.let { "User-Agent" to it }, "Referer" to home).toMap()
    }

    private object Bridge {
        @JavascriptInterface
        fun done(id: String, html: String?) {
            pending.remove(id)?.complete(html)
        }
    }

    suspend fun get(url: String, home: String): String = lock.withLock {
        repeat(2) {
            if (web == null) clear(home)
            val html = fetch(url)
            if (html != null && CHALLENGE !in html) return html
            web = null // clearance expired or never granted: show the check again
        }
        throw Exception("AnimeBlkom: Cloudflare check not passed")
    }

    private suspend fun fetch(url: String): String? {
        val id = UUID.randomUUID().toString()
        val result = CompletableDeferred<String?>().also { pending[id] = it }
        withContext(Dispatchers.Main) {
            web?.evaluateJavascript(
                "fetch(${JSONObject.quote(url)},{credentials:'include'})" +
                    ".then(r=>r.text()).then(t=>BlkomBridge.done('$id',t))" +
                    ".catch(e=>BlkomBridge.done('$id',null))",
                null,
            )
        }
        return try {
            withTimeout(30_000) { result.await() }
        } catch (e: Exception) {
            pending.remove(id)
            null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun clear(home: String) {
        val activity = CommonActivity.activity ?: throw Exception("AnimeBlkom: no screen to show the Cloudflare check")
        val (view, dialog) = withContext(Dispatchers.Main) {
            val view = WebView(activity).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                addJavascriptInterface(Bridge, "BlkomBridge")
                userAgent = settings.userAgentString
                webViewClient = WebViewClient()
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                loadUrl(home)
            }
            val dialog = AlertDialog.Builder(activity)
                .setTitle("AnimeBlkom: تحقق Cloudflare")
                .setMessage("أكمل التحقق إن ظهر، وستُغلق النافذة تلقائياً")
                .setView(view)
                .setCancelable(true)
                .show()
            view to dialog
        }
        try {
            // Wait until the real page is showing (the user may need to tick the box), max 2 min.
            withTimeout(120_000) {
                while (true) {
                    delay(700)
                    if (!dialog.isShowing) throw Exception("AnimeBlkom: Cloudflare check cancelled")
                    val title = withContext(Dispatchers.Main) {
                        val t = CompletableDeferred<String>()
                        view.evaluateJavascript("document.readyState+'|'+document.title") { t.complete(it ?: "") }
                        t
                    }.await()
                    if (title.contains("complete") && CHALLENGE !in title && title.length > 12) break
                }
            }
            web = view
        } finally {
            withContext(Dispatchers.Main) {
                (view.parent as? ViewGroup)?.removeView(view) // keep the WebView alive after the dialog closes
                dialog.dismiss()
                if (web == null) view.destroy()
            }
        }
    }
}
