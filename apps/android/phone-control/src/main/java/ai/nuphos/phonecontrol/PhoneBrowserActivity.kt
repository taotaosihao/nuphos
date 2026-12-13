package ai.nuphos.phonecontrol

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.net.toUri
import androidx.core.view.drawToBitmap
import java.lang.ref.WeakReference
import java.net.URI
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal fun webAddress(url: String): Boolean = runCatching {
    val parsed = URI(url)
    url.length <= 4096 && parsed.scheme == "https" && !parsed.host.isNullOrEmpty() && parsed.userInfo == null
}.getOrDefault(false)

// A visible, independently closable browser. No JS bridge or caller-supplied script.
class PhoneBrowserActivity : Activity() {
    private lateinit var browser: WebView
    private var revision = ""
    private var loading = true

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.dataString?.takeIf(::webAddress) ?: return finish()
        val bar = LinearLayout(this)
        val address = TextView(this).apply { maxLines = 2; text = url }
        bar.addView(address, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(Button(this).apply {
            setText(R.string.extra_back)
            setOnClickListener { if (browser.canGoBack()) browser.goBack() else finish() }
        })
        bar.addView(Button(this).apply { setText(android.R.string.cancel); setOnClickListener { finish() } })
        browser = WebView(this).apply {
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            importantForAutofill = ViewGroup.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    !webAddress(request.url.toString())
                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    loading = true
                    revision = ""
                    address.text = url
                }
                override fun onPageFinished(view: WebView, url: String) {
                    if (view.url != url) return
                    loading = false
                    address.text = url
                }
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            addView(bar)
            addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        browser.loadUrl(url)
    }

    override fun onResume() {
        super.onResume()
        if (::browser.isInitialized) active = WeakReference(this)
    }

    override fun onPause() {
        if (active?.get() === this) active = null
        super.onPause()
    }

    override fun onDestroy() {
        if (::browser.isInitialized) browser.destroy()
        super.onDestroy()
    }

    private suspend fun evaluate(js: String): JSONObject {
        val value = withTimeoutOrNull(5000) {
            suspendCancellableCoroutine<String> { result ->
                browser.evaluateJavascript(js) { if (result.isActive) result.resume(it ?: "null") }
            }
        }
        return if (value == null || value == "null") errorResult("browser_unavailable") else JSONObject(value)
    }

    private suspend fun act(service: PhoneAccessibilityService, tool: String, args: JSONObject): JSONObject {
        val url = browser.url ?: return errorResult("not_ready")
        if (loading || !webAddress(url)) return errorResult("not_ready")
        when (tool) {
            "browser_read" -> {
                revision = UUID.randomUUID().toString()
                return evaluate("""(() => {
                  const nodes = Array.from(document.querySelectorAll('a[href],button,input,textarea,select,[role=button]'))
                    .filter(e=>e.getClientRects().length && !e.disabled).slice(0,120);
                  return {url:location.href,title:document.title,text:(document.body?.innerText || '').slice(0,16000),
                    elements:nodes.map((e,i)=>{
                      const id='$revision-'+i;
                      e.setAttribute('data-nuphos-target',id);
                      return {id,tag:e.tagName,type:e.type,label:(e.innerText||e.ariaLabel||e.placeholder||e.title||'').slice(0,128)};
                    })};
                })()""")
            }
            "browser_back" -> if (browser.canGoBack()) browser.goBack() else return errorResult("no_history")
            "browser_scroll" -> browser.scrollBy(0, (if (args.optString("direction") == "backward") -1 else 1) * browser.height * 3 / 4)
            "browser_screenshot" -> {
                if (browser.width <= 0 || browser.height <= 0) return errorResult("not_ready")
                val bitmap = browser.drawToBitmap()
                try {
                    return compressPhoneImage(bitmap)
                } finally { bitmap.recycle() }
            }
            "browser_click", "browser_type" -> {
                val id = args.getString("id")
                if (revision.isBlank() || !id.startsWith("$revision-") ||
                    id.removePrefix("$revision-").toIntOrNull() !in 0..119) return errorResult("stale_target")
                val text = args.optString("text")
                if (!confirmPhoneAction(service, service.getString(R.string.extra_confirm), "$tool\n$url\n$text"))
                    return errorResult("cancelled")
                // The review activity can finish just after the confirmation resumes.
                withTimeoutOrNull(3000) {
                    while (active?.get() !== this@PhoneBrowserActivity && !isFinishing && !isDestroyed) delay(50)
                }
                requirePhoneUnlocked(service)
                if (active?.get() !== this || url != browser.url || !id.startsWith("$revision-") || revision.isBlank())
                    return errorResult("stale_target")
                revision = ""
                return evaluate("""(() => {
                  const e=document.querySelector('[data-nuphos-target="'+${JSONObject.quote(id)}+'"]');
                  if(!e || !e.getClientRects().length || e.disabled) return {error:"stale_target"};
                  if(${tool == "browser_click"}) e.click();
                  else {
                    if(!e.matches('textarea,input') || ['password','file','hidden'].includes(e.type) || e.readOnly) return {error:"not_editable"};
                    e.value=${JSONObject.quote(text)};
                    e.dispatchEvent(new Event('input',{bubbles:true}));
                    e.dispatchEvent(new Event('change',{bubbles:true}));
                  }
                  return {submitted:true};
                })()""")
            }
            else -> return errorResult("unsupported_tool")
        }
        revision = ""
        return JSONObject().put("submitted", true)
    }

    companion object {
        private var active: WeakReference<PhoneBrowserActivity>? = null
        private fun errorResult(reason: String) = JSONObject().put("error", reason)

        internal suspend fun call(service: PhoneAccessibilityService, tool: String, args: JSONObject): JSONObject {
            if (tool == "browser_open") {
                val url = args.getString("url")
                require(webAddress(url))
                service.startActivity(Intent(service, PhoneBrowserActivity::class.java)
                    .setData(url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                return JSONObject().put("opening", true)
            }
            return active?.get()?.act(service, tool, args) ?: errorResult("browser_not_foreground")
        }
    }
}
