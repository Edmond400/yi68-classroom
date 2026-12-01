package cn.thuart68.app

import java.net.URI
import java.util.Locale

internal class SitePolicy(val origin: String) {
    private val siteHost = requireNotNull(parseHttps(origin)?.host).lowercase(Locale.ROOT)

    fun trusted(url: String?): Boolean = parseHttps(url)?.host.equals(siteHost, ignoreCase = true)

    fun external(url: String?): Boolean = parseHttps(url)?.let { !trusted(url) } ?: false

    fun path(url: String?): String? = if (trusted(url)) {
        parseHttps(url)?.rawPath?.ifEmpty { "/" }
    } else null

    fun url(path: String) = origin + path

    fun publicUrl(url: String?): String? {
        val path = path(url) ?: return null
        return if (path in publicRoots || publicDetail.matches(path)) this.url(path) else null
    }

    fun resumePath(raw: String?): String =
        raw?.takeIf { it in publicRoots || publicDetail.matches(it) } ?: "/"

    fun tabHint(url: String?): Tab? = when (val p = path(url)) {
        "/" -> Tab.HOME
        "/schedule" -> Tab.SCHEDULE
        "/albums" -> Tab.ALBUMS
        else -> when {
            p?.startsWith("/albums/") == true -> Tab.ALBUMS
            p?.startsWith("/schedule/") == true -> Tab.SCHEDULE
            else -> null
        }
    }

    companion object {
        private val publicRoots = setOf("/", "/notices", "/journal", "/schedule",
            "/sketch-homework", "/color-homework", "/albums", "/rewards", "/funds")
        private val publicDetail = Regex("/(?:items|journal|albums)/[a-zA-Z0-9_-]{1,100}/?")

        fun parseHttps(raw: String?): URI? {
            if (raw.isNullOrBlank() || raw.length > 8192 || raw.any { it <= ' ' || it == '\\' }) return null
            val uri = runCatching { URI(raw) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", true) || uri.isOpaque || uri.host.isNullOrEmpty() ||
                uri.rawUserInfo != null || (uri.port != -1 && uri.port != 443)) return null
            return uri
        }
    }
}

internal enum class Tab(val id: Int, val label: String, val path: String?) {
    HOME(101, "首页", "/"), SCHEDULE(102, "日程", "/schedule"),
    ALBUMS(103, "相册", "/albums"), MINE(104, "我的", null)
}
