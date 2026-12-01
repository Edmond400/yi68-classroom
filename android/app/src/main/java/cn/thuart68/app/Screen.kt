package cn.thuart68.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.navigation.NavigationBarView

internal class Screen(
    private val context: Context,
    refresh: () -> Unit,
    share: () -> Unit,
    retry: () -> Unit,
    private val cancelSave: () -> Unit,
    private val open: (Saves.Saved, Boolean) -> Unit
) {
    val root = FrameLayout(context).apply { setBackgroundColor(color(R.color.yi68_paper)) }
    val frame = FrameLayout(context)
    val network = label("", 14).apply {
        setBackgroundColor(color(R.color.yi68_line)); setPadding(dp(16), dp(7), dp(16), dp(7))
        isVisible = false
    }
    private val title = label("艺68 · 班级服务站", 19, true)
    private val topRefresh = button("刷新", refresh)
    private val topShare = button("分享", share)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(color(R.color.yi68_accent))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val nav = BottomNavigationView(context).apply {
        setBackgroundColor(color(R.color.yi68_paper))
        labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
        setItemHorizontalTranslationEnabled(false)
        itemTextAppearanceActive = R.style.Yi68NavigationLabel
        itemTextAppearanceInactive = R.style.Yi68NavigationLabel
        itemIconSize = dp(22)
        val icons = intArrayOf(R.drawable.nav_home, R.drawable.nav_calendar, R.drawable.nav_album, R.drawable.nav_person)
        Tab.entries.forEachIndexed { index, tab -> menu.add(0, tab.id, index, tab.label).setIcon(icons[index]) }
    }
    private val files = column().apply {
        isVisible = false
        setBackgroundColor(color(R.color.yi68_line))
        setPadding(dp(14), dp(4), dp(14), 0)
    }
    private val fileText = label("", 14).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val fileActions = LinearLayout(context).apply { gravity = Gravity.END }
    private val cover = column().apply {
        setBackgroundColor(color(R.color.yi68_paper))
        setPadding(dp(24), dp(22), dp(24), dp(20))
        gravity = Gravity.CENTER
    }
    private val coverTitle = label("艺68", 24, true).apply { gravity = Gravity.CENTER }
    private val coverMessage = label("", 16).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(12)) }
    private val retryButton = button("重试", retry)
    private val coverSpinner = ProgressBar(context).apply { isIndeterminate = true }
    var native: View? = null
        private set

    init {
        val emblem = ImageView(context).apply {
            setImageResource(R.mipmap.ic_launcher); contentDescription = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val top = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(4), 0)
            minimumHeight = dp(56)
            addView(emblem, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(5) })
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(topRefresh)
            addView(topShare)
        }
        files.addView(fileText)
        files.addView(fileActions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val column = column().apply {
            addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(progress, LinearLayout.LayoutParams(MATCH_PARENT, dp(3)))
            addView(network, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(files, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(nav, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        cover.addView(ImageView(context).apply {
            setImageResource(R.mipmap.ic_launcher); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(88), dp(88)))
        cover.addView(coverTitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        cover.addView(coverMessage, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        cover.addView(coverSpinner, LinearLayout.LayoutParams(dp(28), dp(28)))
        cover.addView(retryButton)
        frame.addView(cover, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        startup()
    }

    fun startup() {
        cover("艺68", "正在连接班级服务站…", false)
    }

    fun error(reason: String) = cover("暂时无法打开", reason, true)

    fun displayPage() {
        if (native == null) cover.isVisible = false
    }

    fun bringCover() {
        cover.bringToFront()
    }

    fun setNative(view: View?, name: String = "艺68 · 班级服务站") {
        native?.let { frame.removeView(it) }
        native = view
        if (view != null) frame.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        title.text = name
        topRefresh.isVisible = view == null
        topShare.isVisible = view == null
    }

    fun setLoading(value: Int) {
        progress.isVisible = value in 0..99 && native == null
        progress.progress = value
    }

    fun showFile(text: String, busy: Boolean, saved: Saves.Saved?) {
        files.isVisible = true
        fileText.text = text
        fileActions.removeAllViews()
        if (busy) fileActions.addView(button("取消", cancelSave))
        else {
            if (saved != null) {
                fileActions.addView(button("打开") { open(saved, false) })
                fileActions.addView(button("分享") { open(saved, true) })
            }
            fileActions.addView(button("收起") { files.isVisible = false })
        }
    }

    fun menu(title: String, note: String, build: LinearLayout.() -> Unit): View {
        val content = column().apply {
            setPadding(dp(20), dp(20), dp(20), dp(22))
            addView(label(title, 27, true))
            addView(label(note, 16).apply { setPadding(0, dp(6), 0, dp(15)) })
            build()
        }
        return NestedScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(color(R.color.yi68_paper))
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    fun LinearLayout.row(text: String, action: () -> Unit) {
        addView(button(text, action).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(View(context).apply { setBackgroundColor(color(R.color.yi68_line)) },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
    }

    private fun cover(title: String, message: String, allowRetry: Boolean) {
        coverTitle.text = title
        coverMessage.text = message
        retryButton.isVisible = allowRetry
        coverSpinner.isVisible = !allowRetry
        cover.isVisible = true
        cover.bringToFront()
        native?.bringToFront()
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun label(text: String, sp: Int, strong: Boolean = false) = TextView(context).apply {
        this.text = text; textSize = sp.toFloat(); setTextColor(color(R.color.yi68_ink))
        if (strong) typeface = Typeface.DEFAULT_BOLD
    }
    private fun button(text: String, action: () -> Unit) = MaterialButton(context).apply {
        this.text = text
        textSize = 14f
        minWidth = dp(48)
        minimumHeight = dp(48)
        minHeight = dp(48)
        setPadding(dp(8), 0, dp(8), 0)
        backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
        setTextColor(color(R.color.yi68_accent))
        elevation = 0f
        stateListAnimator = null
        isAllCaps = false
        setOnClickListener { action() }
    }
    private fun dp(value: Int) = (context.resources.displayMetrics.density * value + .5f).toInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)
}
