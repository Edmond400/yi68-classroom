package cn.thuart68.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.Locale

internal class WebSession(
    private val activity: AppCompatActivity,
    private val site: SitePolicy,
    private val chooser: FileChooser,
    private val saves: Saves,
    private val event: Event
) {
    interface Event {
        fun started(url: String)
        fun page(url: String, commit: Boolean)
        fun loading(progress: Int)
        fun failed(message: String)
        fun external(url: String)
        fun toast(message: String)
        fun renderGone(view: WebView)
        fun fullScreen(view: View?, callback: WebChromeClient.CustomViewCallback?)
        fun visibleDocument(): Boolean
    }

    private val shellScript = asset("yi68-shell-v1.js")
    private val saveScript = asset("yi68-save-v1.js")
    private fun asset(name: String) = activity.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }

    @SuppressLint("SetJavaScriptEnabled")
    fun create(): WebView = WebView(activity).apply web@ {
        WebView.setWebContentsDebuggingEnabled(false)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            // SAF's explicitly granted content: results are supplied by onShowFileChooser.
            // Never allow document-side arbitrary content: navigation or subresource reads.
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            mediaPlaybackRequiresUserGesture = true
            safeBrowsingEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = false
            textZoom = (resources.configuration.fontScale * 100).toInt().coerceIn(100, 250)
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(this@web, false)
        }
        val bridgeAllowed = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        if (bridgeAllowed) {
            WebViewCompat.addWebMessageListener(this, "Yi68SaveV1", setOf(site.origin)) {
                view, message, origin, main, reply ->
                if (main && site.trusted(origin.toString()) && site.trusted(view.url) &&
                    event.visibleDocument() && message.type == WebMessageCompat.TYPE_STRING) {
                    message.data?.let { saves.onWebMessage(it, reply) }
                }
            }
        }
        val documentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        val script = shellScript + "\n" + if (bridgeAllowed) saveScript else ""
        if (documentStart) WebViewCompat.addDocumentStartJavaScript(this, script, setOf(site.origin))
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val url = request.url.toString()
                if (site.trusted(url)) return false
                if (site.external(url) && (request.hasGesture() || request.isRedirect)) event.external(url)
                else if (request.hasGesture()) event.toast("此链接不能在艺68中打开。")
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (request.isForMainFrame &&
                    request.url.scheme?.lowercase(Locale.ROOT) in setOf("file", "content", "http")) {
                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(),
                        "Unsupported page source".byteInputStream())
                }
                return if (BuildConfig.DEBUG) TestWebFixture.response?.invoke(request) else null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!site.trusted(url)) {
                    view.stopLoading()
                    return
                }
                event.started(url)
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (site.trusted(url)) event.page(url, true)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!site.trusted(url) || !site.trusted(view.url)) return
                if (!documentStart) view.evaluateJavascript(script, null)
                event.page(url, false)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (site.trusted(url)) event.page(url, false)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && site.trusted(request.url.toString()))
                    event.failed("网页未加载。检查网络后可手动重试。")
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame && response.statusCode >= 500 && site.trusted(request.url.toString()))
                    event.failed("服务暂时不可用（HTTP " + response.statusCode + "）。")
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
            }

            override fun onFormResubmission(view: WebView, dontResend: Message, resend: Message) {
                dontResend.sendToTarget()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                event.renderGone(view)
                return true
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) = event.loading(newProgress)
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
                callback.invoke(origin, false, false)
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message) = false
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                if (!site.trusted(view.url) || !event.visibleDocument()) {
                    callback.onReceiveValue(null)
                    return true
                }
                return chooser.show(params, callback)
            }
            override fun onShowCustomView(view: View, callback: CustomViewCallback) = event.fullScreen(view, callback)
            override fun onHideCustomView() = event.fullScreen(null, null)
        }
        setDownloadListener { url, agent, disposition, type, _ ->
            when {
                !event.visibleDocument() || !site.trusted(this.url) -> Unit
                site.trusted(url) -> saves.https(url, agent, disposition, type, this.url)
                site.external(url) -> event.external(url)
                url?.startsWith("blob:") == true ->
                    event.toast("此 WebView 无法接管该文件，请更新 Android System WebView 后重试。")
                else -> event.toast("此文件来源无法在 App 内保存。")
            }
        }
    }
}

// Only instrumentation in this module can replace network responses. No Intent,
// deep-link, settings option or connection to an alternate host exposes this hook.
internal object TestWebFixture {
    @Volatile var response: ((WebResourceRequest) -> WebResourceResponse?)? = null
}
