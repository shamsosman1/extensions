package common

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Loads pages of a site behind a Cloudflare managed challenge (shared by every plugin that needs it).
 *
 * Requests use the phone's real WebView User-Agent plus the WebView's cookies. When Cloudflare
 * answers with its challenge, the site is shown in a visible dialog so the user passes the check
 * themselves (nothing is clicked for them); then the request is retried with the new cookie.
 * The cookie only works with the User-Agent that earned it, hence the shared UA. (Tested in Aniyomi.)
 */
object CfWeb {
    private const val CHALLENGE = "Just a moment"
    private val lock = Mutex()

    private val userAgent: String? by lazy { CommonActivity.activity?.let { WebSettings.getDefaultUserAgent(it) } }

    /** Cookie + User-Agent for requests and for the app's image loader (posters are behind the same check). */
    fun headers(home: String): Map<String, String> = listOfNotNull(
        CookieManager.getInstance().getCookie(home)?.let { "Cookie" to it },
        userAgent?.let { "User-Agent" to it },
        "Referer" to home,
    ).toMap()

    suspend fun get(url: String, home: String): String = lock.withLock {
        repeat(2) {
            val res = app.get(url, headers = headers(home))
            if (res.code != 403 && CHALLENGE !in res.text) return res.text
            clear(home)
        }
        throw Exception("$home: Cloudflare check not passed")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun clear(home: String) {
        val activity = CommonActivity.activity ?: throw Exception("$home: no screen to show the Cloudflare check")
        val (view, dialog) = withContext(Dispatchers.Main) {
            val view = WebView(activity).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = WebViewClient()
                // Fixed height: wrap_content collapses to 0 while the challenge page is still loading.
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (activity.resources.displayMetrics.heightPixels * 0.6).toInt(),
                )
                loadUrl(home)
            }
            val dialog = AlertDialog.Builder(activity)
                .setTitle("تحقق Cloudflare: " + java.net.URI(home).host)
                .setMessage("أكمل التحقق إن ظهر، وستُغلق النافذة تلقائياً")
                .setView(view)
                .setCancelable(true)
                .show()
            view to dialog
        }
        try {
            // Wait until the real page shows (the user may need to tick the box), max 2 min.
            withTimeout(120_000) {
                while (true) {
                    delay(700)
                    if (!dialog.isShowing) throw Exception("$home: Cloudflare check cancelled")
                    val state = withContext(Dispatchers.Main) {
                        CompletableDeferred<String>().also { d ->
                            view.evaluateJavascript("document.readyState+'|'+document.title") { d.complete(it ?: "") }
                        }
                    }.await()
                    if ("complete" in state && CHALLENGE !in state && state.length > 12) break
                }
            }
            CookieManager.getInstance().flush()
        } finally {
            withContext(Dispatchers.Main) {
                dialog.dismiss()
                view.destroy()
            }
        }
    }
}
