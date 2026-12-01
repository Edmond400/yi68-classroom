package cn.thuart68.app

import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Base64
import java.util.Locale

internal object FileRules {
    const val CHUNK_BYTES = 65536
    const val MAX_MESSAGE = 90000
    const val MAX_FILE_BYTES = 8L * 1024 * 1024 * 1024
    private val unsafe = Regex("""[\p{Cc}\p{Cf}<>:"/\\|?*]""")
    private val reserved = Regex("(?i)^(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:[.]|$)")
    private val mimeSyntax = Regex("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+")
    private val extByMime = mapOf("application/zip" to ".zip", "image/jpeg" to ".jpg",
        "image/png" to ".png", "image/webp" to ".webp", "image/gif" to ".gif",
        "text/csv" to ".csv", "application/pdf" to ".pdf")

    fun mime(raw: String?): String? {
        val clean = raw?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (clean == "text/html" || clean == "application/xhtml+xml") return null
        return clean?.takeIf { mimeSyntax.matches(it) } ?: "application/octet-stream"
    }

    fun clean(raw: String?, mime: String): String {
        val cleaned = unsafe.replace(Normalizer.normalize(raw.orEmpty().take(1024),
            Normalizer.Form.NFKC), "_").trim { it.isWhitespace() || it == '.' }
        val ext = cleaned.substringAfterLast('.', "").takeIf { it.matches(Regex("[A-Za-z0-9]{1,12}")) }
        val suffix = ext?.let { ".$it" } ?: extByMime[mime].orEmpty()
        val body = if (ext == null) cleaned else cleaned.dropLast(ext.length + 1)
        val bytesSafe = StringBuilder()
        var length = 0
        for (cp in body.codePoints().toArray()) {
            val c = String(Character.toChars(cp))
            length += c.toByteArray(StandardCharsets.UTF_8).size
            if (length > 145) break
            bytesSafe.append(c)
        }
        val finalName = bytesSafe.toString().trimEnd(' ', '.').ifBlank { "艺68文件" } + suffix
        return if (reserved.containsMatchIn(finalName)) "_$finalName" else finalName
    }

    fun fromDisposition(header: String?): String? {
        if (header.isNullOrBlank() || header.length > 4096) return null
        val utf = Regex("(?i)(?:^|;)\\s*filename\\*\\s*=\\s*UTF-8'[^']*'([^;]+)")
            .find(header)?.groupValues?.get(1)?.trim()
        val plain = Regex("(?i)(?:^|;)\\s*filename\\s*=\\s*(?:\"([^\"]*)\"|([^;]+))").find(header)
        return utf?.let {
            runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrNull()
        } ?: plain?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.trim()
    }

    fun decodeChunk(value: String): ByteArray {
        require(value.length in 1..((CHUNK_BYTES + 2) / 3 * 4))
        return Base64.getDecoder().decode(value).also { require(it.size in 1..CHUNK_BYTES) }
    }

    fun validStart(bytes: ByteArray, size: Int, type: String, filename: String): Boolean {
        if (size <= 0) return false
        val head = String(bytes, 0, minOf(size, 256), StandardCharsets.UTF_8)
            .trimStart { it.isWhitespace() || it == '\uFEFF' }.lowercase(Locale.ROOT)
        if (Regex("^<(?:!doctype\\s+html|html\\b|head\\b|body\\b|title\\b)").containsMatchIn(head)) return false
        fun prefix(vararg values: Int) = size >= values.size &&
            values.indices.all { (bytes[it].toInt() and 255) == values[it] }
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            type == "application/zip" || ext in setOf("zip", "docx", "xlsx", "pptx") ->
                prefix(80, 75, 3, 4) || prefix(80, 75, 5, 6)
            type == "image/png" || ext == "png" -> prefix(137, 80, 78, 71, 13, 10, 26, 10)
            type == "image/jpeg" || ext in setOf("jpg", "jpeg") -> prefix(255, 216, 255)
            type == "image/gif" || ext == "gif" -> head.startsWith("gif8")
            type == "image/webp" || ext == "webp" ->
                size >= 12 && prefix(82, 73, 70, 70) && String(bytes, 8, 4, StandardCharsets.US_ASCII) == "WEBP"
            type == "application/pdf" || ext == "pdf" -> head.startsWith("%pdf-")
            else -> true
        }
    }
}

internal class StreamOrder(private val expected: Long) {
    init { require(expected in -1..FileRules.MAX_FILE_BYTES) }
    var seq = 0L
        private set
    var total = 0L
        private set
    var closed = false
        private set

    fun accept(index: Long, bytes: Int) {
        require(!closed && index == seq && bytes in 1..FileRules.CHUNK_BYTES)
        require(total + bytes <= FileRules.MAX_FILE_BYTES &&
            (expected < 0 || total + bytes <= expected))
        total += bytes
        seq += 1
    }

    fun finish(index: Long) {
        require(!closed && index == seq && total > 0 && (expected < 0 || total == expected))
        closed = true
    }

    fun cancel() { closed = true }
}
