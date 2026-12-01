package cn.thuart68.app

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.max

internal class MainActivity : AppCompatActivity(), WebSession.Event {
    private val site = SitePolicy(BuildConfig.SITE_ORIGIN)
    private lateinit var screen: Screen
    private lateinit var chooser: FileChooser
    private lateinit var saves: Saves
    private lateinit var session: WebSession
    private var web: WebView? = null
    private var tab = Tab.HOME
    private var selectionSync = false
    private var settings = false
    private var failed = false
    private var committed = false
    private var resetHistory = true
    private var ime = false
    private var historyBackPending = false
    private var privacy = false
    private var lastAttempt = site.url("/")
    private var full: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    private val connectivity get() = getSystemService(ConnectivityManager::class.java)
    private var observingNetwork = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { runOnUiThread(::networkNotice) }
        override fun onLost(network: Network) { runOnUiThread(::networkNotice) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        screen = Screen(this, ::refresh, ::sharePage, ::retry, { saves.cancel() }, { file, share ->
            saves.openFile(file, share)
        })
        chooser = FileChooser(this, ::toast)
        saves = Saves(this, site, screen::showFile)
        session = WebSession(this, site, chooser, saves, this)
        setContentView(screen.root)
        WindowCompat.getInsetsController(window, screen.root).isAppearanceLightNavigationBars = true
        ViewCompat.setOnApplyWindowInsetsListener(screen.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            ime = insets.isVisible(WindowInsetsCompat.Type.ime())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, max(bars.bottom, keyboard.bottom))
            screen.nav.isVisible = !ime && full == null
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(screen.root)
        screen.nav.setOnItemSelectedListener { item ->
            if (!selectionSync) switch(Tab.entries.first { it.id == item.itemId })
            selectionSync
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { back() }
        })
        val path = site.resumePath(savedInstanceState?.getString("openPublicPath"))
        open(site.tabHint(site.url(path)) ?: Tab.HOME, path)
    }

    override fun onStart() {
        super.onStart()
        val manager = connectivity
        if (!observingNetwork && manager != null) runCatching {
            manager.registerDefaultNetworkCallback(networkCallback)
            observingNetwork = true
        }
        networkNotice()
    }

    override fun onStop() {
        if (observingNetwork) {
            runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
            observingNetwork = false
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        web?.onResume()
        networkNotice()
    }

    override fun onPause() {
        web?.onPause()
        if (web != null) CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        web?.settings?.textZoom = (newConfig.fontScale * 100).toInt().coerceIn(100, 250)
        ViewCompat.requestApplyInsets(screen.root)
    }

    override fun onSaveInstanceState(state: Bundle) {
        // Never serialize WebView form values, private history or bearer credentials into a Bundle.
        site.publicUrl(web?.url)?.let { state.putString("openPublicPath", site.path(it)) }
        super.onSaveInstanceState(state)
    }

    override fun onDestroy() {
        chooser.dispose()
        saves.dispose()
        dismissFullscreen()
        web?.let(::destroyWebView)
        super.onDestroy()
    }

    override fun visibleDocument() = !isDestroyed && screen.native == null && !failed

    override fun started(url: String) {
        if (isDestroyed) return
        lastAttempt = url
        failed = false
        if (saves.busy) saves.cancel()
        if (!committed) screen.startup()
        screen.setLoading(8)
    }

    override fun page(url: String, commit: Boolean) {
        if (isDestroyed || failed) return
        val current = web ?: return
        if (commit) {
            committed = true
            screen.displayPage()
        }
        if (resetHistory && (commit || current.progress == 100) && current.url == url) {
            current.clearHistory()
            resetHistory = false
        }
        if (screen.native == null && !resetHistory)
            site.tabHint(url)?.let { select(it) }
        if (current.progress == 100) screen.setLoading(100)
        if (privacy && current.progress == 100) {
            current.evaluateJavascript("Boolean(window.__yi68UiV1 && window.__yi68UiV1.privacy())") {
                if (it == "true") privacy = false
            }
        }
    }

    override fun loading(progress: Int) {
        if (!failed && !isDestroyed) screen.setLoading(progress)
    }

    override fun failed(message: String) {
        if (isDestroyed) return
        failed = true
        committed = false
        screen.setLoading(100)
        screen.error(message)
    }

    override fun toast(message: String) {
        if (!isDestroyed) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun external(url: String) {
        if (site.external(url)) launchBrowser(url)
    }

    override fun renderGone(view: WebView) {
        if (web === view) web = null
        dismissFullscreen()
        saves.cancel()
        destroyWebView(view)
        failed("网页组件已结束。点击重试可重新打开页面，不会自动提交任何内容。")
    }

    override fun fullScreen(view: View?, callback: WebChromeClient.CustomViewCallback?) {
        dismissFullscreen()
        if (view == null || callback == null) return
        full = view
        fullCallback = callback
        view.setBackgroundColor(Color.BLACK)
        screen.root.addView(view, FrameLayout.LayoutParams(-1, -1))
        screen.nav.isVisible = false
    }

    private fun dismissFullscreen() {
        val view = full ?: return
        full = null
        screen.root.removeView(view)
        fullCallback?.onCustomViewHidden()
        fullCallback = null
        screen.nav.isVisible = !ime
    }

    private fun destroyWebView(view: WebView) {
        screen.frame.removeView(view)
        view.destroy()
    }

    private fun networkNotice() {
        if (isDestroyed || !::screen.isInitialized) return
        val disconnected = connectivity?.let { it.activeNetwork == null } == true
        screen.network.isVisible = disconnected
        screen.network.text = if (disconnected) "当前未连接网络 · 页面内容可能不是最新" else ""
    }

    private fun switch(target: Tab) {
        if (target == tab && (screen.native != null || site.path(web?.url) == target.path)) return
        guard {
            if (target == Tab.MINE) showMine() else open(target, requireNotNull(target.path))
        }
    }

    private fun select(target: Tab) {
        tab = target
        selectionSync = true
        screen.nav.selectedItemId = target.id
        selectionSync = false
    }

    private fun open(target: Tab, path: String, scrollPrivacy: Boolean = false) {
        privacy = scrollPrivacy
        lastAttempt = site.url(path)
        dismissFullscreen()
        screen.setNative(null)
        select(target)
        val view = getWeb() ?: return
        view.isVisible = true
        if (view.url == lastAttempt && !failed && committed) {
            view.clearHistory()
            resetHistory = false
            screen.displayPage()
            if (privacy) page(lastAttempt, false)
        } else {
            failed = false
            resetHistory = true
            committed = false
            screen.startup()
            view.loadUrl(lastAttempt)
        }
    }

    private fun getWeb(): WebView? {
        web?.let { return it }
        return runCatching { session.create() }.getOrElse {
            failed("找不到可用的网页组件。请检查 Android System WebView 后重试。")
            return null
        }.also { view ->
            web = view
            screen.frame.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
            screen.bringCover()
        }
    }

    private fun refresh() = guard { retry() }

    private fun retry() {
        if (screen.native != null || !site.trusted(lastAttempt)) return
        val view = getWeb() ?: return
        val previouslyFailed = failed
        failed = false
        networkNotice()
        screen.startup()
        committed = false
        if (previouslyFailed || !site.trusted(view.url)) view.loadUrl(lastAttempt) else view.reload()
    }

    private fun back() {
        if (ime) {
            ViewCompat.getWindowInsetsController(screen.root)?.hide(WindowInsetsCompat.Type.ime())
            return
        }
        if (full != null) { dismissFullscreen(); return }
        if (screen.native != null) {
            if (settings) showMine() else open(Tab.HOME, "/")
            return
        }
        if (historyBackPending) return
        val view = web
        if (view == null || failed || !site.trusted(view.url)) {
            guard { backFromDocument() }
            return
        }
        historyBackPending = true
        view.evaluateJavascript("Boolean(window.__yi68UiV1 && window.__yi68UiV1.closeDialog())") {
            historyBackPending = false
            if (it != "true") guard { backFromDocument() }
        }
    }

    private fun backFromDocument() {
        val view = web
        if (view != null && !resetHistory) {
            val list = view.copyBackForwardList()
            val at = list.currentIndex
            val currentUrl = list.currentItem?.url
            val prior = (at - 1 downTo 0).firstOrNull { i ->
                list.getItemAtIndex(i)?.url?.let { site.trusted(it) && it != currentUrl } == true
            }
            if (prior != null) {
                failed = false
                view.goBackOrForward(prior - at)
                return
            }
        }
        if (tab == Tab.MINE) { showMine(); return }
        if (tab == Tab.ALBUMS || tab == Tab.SCHEDULE ||
            site.path(view?.url ?: lastAttempt) != "/") open(Tab.HOME, "/")
        else if (!moveTaskToBack(false)) finish()
    }

    private fun guard(run: () -> Unit) {
        if (isDestroyed) return
        if (saves.busy) {
            toast("正在保存文件。完成保存或点击「取消」后再切换页面。")
            return
        }
        val view = web
        if (screen.native != null || view == null || failed || !site.trusted(view.url)) {
            run()
            return
        }
        view.evaluateJavascript("window.__yi68UiV1 ? window.__yi68UiV1.editState() : 'clean'") {
            if (isDestroyed) return@evaluateJavascript
            val busy = it == "\"busy\""
            if (busy || it == "\"draft\"") {
                MaterialAlertDialogBuilder(this)
                    .setTitle(if (busy) "页面仍在处理操作" else "离开当前页面？")
                    .setMessage(if (busy) "上传或提交还在处理，离开后不保证完成。" else "未提交的表单内容不保证保留。")
                    .setNegativeButton("继续留在此页", null)
                    .setPositiveButton("离开") { _, _ -> run() }.show()
            } else run()
        }
    }

    private fun showMine() {
        settings = false
        web?.isVisible = false
        select(Tab.MINE)
        val menu = screen.menu("我的", "个人记录、班级公开事务和应用设置。登录及查看权限由网站管理。") {
            with(screen) {
                row("我的参与") { open(Tab.MINE, "/participation") }
                row("月度感谢") { open(Tab.MINE, "/rewards") }
                row("班费公开") { open(Tab.MINE, "/funds") }
                row("意见反馈") { open(Tab.MINE, "/feedback") }
                row("重要事项与班务日志") {
                    directory(arrayOf("重要事项", "班务日志"), arrayOf("/notices", "/journal"))
                }
                row("作业移交进度") {
                    directory(arrayOf("素描作业", "色彩作业"), arrayOf("/sketch-homework", "/color-homework"))
                }
                row("班务管理") { open(Tab.MINE, "/admin") }
                row("应用设置", ::showSettings)
            }
        }
        screen.setNative(menu, "我的")
        screen.setLoading(100)
    }

    private fun directory(labels: Array<String>, paths: Array<String>) {
        MaterialAlertDialogBuilder(this).setTitle("选择要查看的栏目").setItems(labels) { _, i ->
            open(Tab.MINE, paths[i])
        }.setNegativeButton("取消", null).show()
    }

    private fun showSettings() {
        settings = true
        val menu = screen.menu("应用设置", "版本 " + BuildConfig.VERSION_NAME + " · 艺68班级服务站") {
            with(screen) {
                row("打开网页版") { launchBrowser(site.origin) }
                row("回到首页并刷新") { open(Tab.HOME, "/"); web?.let { if (it.progress == 100) retry() } }
                row("统计隐私") { open(Tab.HOME, "/", scrollPrivacy = true) }
                row("清理普通缓存") {
                    MaterialAlertDialogBuilder(this@MainActivity).setTitle("清理普通缓存？")
                        .setMessage("只清理网页资源缓存。保留登录会话、昵称和统计选项。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("清理") { _, _ ->
                            web?.clearCache(true)
                            toast("已清理普通缓存。")
                        }.show()
                }
                row("返回我的", ::showMine)
            }
        }
        screen.setNative(menu, "应用设置")
    }

    private fun sharePage() {
        val url = site.publicUrl(web?.url)
        if (url == null) {
            toast("此页不属于可直接分享的公开页面。")
            return
        }
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        runCatching { startActivity(Intent.createChooser(intent, "分享网页")) }
            .onFailure { toast("此设备没有可用的分享应用。") }
    }

    private fun launchBrowser(url: String) {
        if (SitePolicy.parseHttps(url) == null) return
        val uri = Uri.parse(url)
        runCatching { CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(this, uri) }
            .recoverCatching { startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
            .onFailure { toast("此设备没有可用的浏览器。") }
    }
}
