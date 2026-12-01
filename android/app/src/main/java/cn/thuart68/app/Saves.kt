package cn.thuart68.app

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.JavaScriptReplyProxy
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

internal class Saves(
    private val activity: ComponentActivity,
    private val site: SitePolicy,
    private val show: (String, Boolean, Saved?) -> Unit
) {
    data class Saved(val uri: Uri, val name: String, val mime: String)
    private data class Reply(val proxy: JavaScriptReplyProxy, val request: Long)
    private data class Http(val url: String, val referer: String?, val userAgent: String?)
    private enum class Stage { PICKING, OPENING, READY, WRITING, CLOSING, STOPPING }
    private class Job(
        val id: String, val name: String, val mime: String, val http: Http?,
        val order: StreamOrder, val begin: Reply?
    ) {
        @Volatile var cancelled = false
        @Volatile var httpConnection: HttpsURLConnection? = null
        var stage = Stage.PICKING
        var uri: Uri? = null
        var output: OutputStream? = null // Access after OPENING is confined to the I/O executor.
        var lastUpdate = 0L
    }

    private val disk = Executors.newSingleThreadExecutor()
    private val interrupts = Executors.newSingleThreadExecutor()
    private var active: Job? = null
    private var disposed = false
    val busy: Boolean get() = active != null
    private val taskId = Regex("[a-f0-9-]{36}")

    private val picker = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val job = active ?: return@registerForActivityResult
        if (job.stage != Stage.PICKING) return@registerForActivityResult
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) {
            done(job, job.begin, "cancel", "已取消保存。")
            return@registerForActivityResult
        }
        if (!runCatching { safeExternalContent(activity, uri) }.getOrDefault(false)) {
            done(job, job.begin, "error", "系统返回的保存位置不可用。")
            return@registerForActivityResult
        }
        job.uri = uri
        job.stage = Stage.OPENING
        show("正在打开系统保存位置…", true, null)
        if (job.cancelled) {
            stop(job, job.begin, "cancel", "已取消保存。")
        } else if (job.http != null) {
            disk.execute { download(job, job.http, uri) }
        } else {
            disk.execute {
                try {
                    checkActive(job)
                    job.output = open(uri)
                    checkActive(job)
                    activity.runOnUiThread {
                        if (active === job && !job.cancelled && !disposed) {
                            job.stage = Stage.READY
                            show("正在保存 " + job.name + "…", true, null)
                            answer(job.id, job.begin, "ok")
                        }
                    }
                } catch (_: Exception) {
                    val clean = removePartial(job)
                    activity.runOnUiThread {
                        if (active === job && job.stage != Stage.STOPPING) {
                            done(job, job.begin, if (job.cancelled) "cancel" else "error",
                                failure(job, clean, "无法写入该位置，请检查可用空间或更换文件夹。"))
                        }
                    }
                }
            }
        }
    }

    fun onWebMessage(data: String, proxy: JavaScriptReplyProxy) {
        if (disposed || data.length !in 1..FileRules.MAX_MESSAGE) return
        val json = runCatching { JSONObject(data) }.getOrNull() ?: return
        val id = json.opt("id") as? String ?: return
        val request = integer(json, "r")?.takeIf { it in 1..1_000_000_000 } ?: return
        if (!taskId.matches(id)) return
        val reply = Reply(proxy, request)
        val job = active
        when (json.opt("op")) {
            "begin" -> {
                val size = integer(json, "size")
                val name = json.opt("name") as? String
                val type = (json.opt("mime") as? String)?.takeIf { it.length <= 180 }?.let(FileRules::mime)
                if (name == null || name.length !in 1..512 || type == null ||
                    size == null || size !in -1..FileRules.MAX_FILE_BYTES) {
                    answer(id, reply, "error", "文件参数不符合保存要求。")
                } else {
                    begin(Job(id, FileRules.clean(name, type), type, null, StreamOrder(size), reply))
                }
            }
            "chunk" -> {
                val seq = integer(json, "seq")
                val encoded = json.opt("data") as? String
                if (job?.id != id || job.http != null || job.stage != Stage.READY || job.cancelled) {
                    answer(id, reply, if (job?.cancelled == true) "cancel" else "error", "保存任务未准备或已结束。")
                } else if (seq == null || encoded == null || encoded.length > 87384) {
                    stop(job, reply, "error", "文件分块不合法。")
                } else {
                    writeChunk(job, seq, encoded, reply)
                }
            }
            "commit" -> {
                val seq = integer(json, "seq")
                if (job?.id != id || job.http != null || job.stage != Stage.READY || job.cancelled) {
                    answer(id, reply, if (job?.cancelled == true) "cancel" else "error", "无法结束未就绪的保存任务。")
                } else if (seq == null) {
                    stop(job, reply, "error", "文件保存顺序不正确。")
                } else {
                    commit(job, seq, reply)
                }
            }
            "cancel" -> {
                if (job?.id == id && job.http == null) cancel()
                answer(id, reply, "ok")
            }
        }
    }

    fun https(url: String, ua: String?, disposition: String?, rawType: String?, referer: String?) {
        if (!site.trusted(url)) return
        val mime = FileRules.mime(rawType)
        if (mime == null) {
            show("服务器返回了网页，文件未保存。请检查登录状态。", false, null)
            return
        }
        val urlName = SitePolicy.parseHttps(url)?.path?.substringAfterLast('/')?.takeIf { '.' in it }
        val name = FileRules.clean(FileRules.fromDisposition(disposition) ?: urlName, mime)
        begin(Job(UUID.randomUUID().toString(), name, mime,
            Http(url, referer?.takeIf(site::trusted), ua?.take(350)?.takeIf { s -> s.none { it < ' ' } }),
            StreamOrder(-1), null))
    }

    fun cancel() {
        val job = active ?: return
        if (job.stage == Stage.STOPPING) return
        job.cancelled = true
        if (job.stage == Stage.PICKING) return
        job.httpConnection?.let { connection -> interrupts.execute { runCatching { connection.disconnect() } } }
        answer(job.id, job.begin?.copy(request = -1), "cancel", "已取消保存。")
        stop(job, null, "cancel", "已取消保存。")
    }

    fun dispose() {
        disposed = true
        cancel()
        disk.shutdown()
        interrupts.shutdown()
    }

    fun openFile(saved: Saved, share: Boolean) {
        val intent = if (share) {
            Intent(Intent.ACTION_SEND).setType(saved.mime).putExtra(Intent.EXTRA_STREAM, saved.uri)
        } else Intent(Intent.ACTION_VIEW).setDataAndType(saved.uri, saved.mime)
        intent.clipData = ClipData.newRawUri(saved.name, saved.uri)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching {
            activity.startActivity(if (share) Intent.createChooser(intent, "分享已保存的文件") else intent)
        }.onFailure { show("没有可以打开此文件类型的应用；文件已保存在所选位置。", false, saved) }
    }

    private fun begin(job: Job) {
        if (active != null || disposed) {
            answer(job.id, job.begin, "error", "请先完成或取消当前保存。")
            return
        }
        active = job
        show("请选择文件保存位置", true, null)
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(job.mime).putExtra(Intent.EXTRA_TITLE, job.name)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { picker.launch(intent) }.onFailure {
            done(job, job.begin, "error", "此设备没有可用的系统保存位置。")
        }
    }

    private fun writeChunk(job: Job, seq: Long, data: String, reply: Reply) {
        job.stage = Stage.WRITING
        disk.execute {
            try {
                checkActive(job)
                val bytes = FileRules.decodeChunk(data)
                if (seq == 0L && !FileRules.validStart(bytes, bytes.size, job.mime, job.name)) {
                    throw IllegalArgumentException("Invalid file type")
                }
                job.order.accept(seq, bytes.size)
                requireNotNull(job.output).write(bytes)
                val total = job.order.total
                activity.runOnUiThread {
                    if (active === job && !job.cancelled && !disposed) {
                        job.stage = Stage.READY
                        progress(job, total)
                        answer(job.id, reply, "ok")
                    }
                }
            } catch (_: Exception) {
                val clean = removePartial(job)
                activity.runOnUiThread {
                    if (active === job && job.stage != Stage.STOPPING) {
                        done(job, reply, "error", failure(job, clean, "文件内容不完整、类型有误或无法写入。"))
                    }
                }
            }
        }
    }

    private fun commit(job: Job, seq: Long, reply: Reply) {
        job.stage = Stage.CLOSING
        disk.execute {
            try {
                checkActive(job)
                job.order.finish(seq)
                finishOutput(job, job.order.total)
                checkActive(job)
                activity.runOnUiThread {
                    if (!job.cancelled && active === job) done(job, reply, "ok", "已保存：" + job.name)
                }
            } catch (_: Exception) {
                val clean = removePartial(job)
                activity.runOnUiThread {
                    if (active === job && job.stage != Stage.STOPPING) {
                        done(job, reply, "error", failure(job, clean, "无法完成写入，文件未保存。"))
                    }
                }
            }
        }
    }

    private fun download(job: Job, spec: Http, uri: Uri) {
        var conn: HttpsURLConnection? = null
        var outputMime = job.mime
        try {
            checkActive(job)
            conn = connect(job, spec)
            val actualMime = FileRules.mime(conn.contentType) ?: throw IOException("Unexpected response")
            if (actualMime != "application/octet-stream") outputMime = actualMime
            val expected = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            val order = StreamOrder(expected)
            BufferedInputStream(conn.inputStream).use { stream ->
                val buffer = ByteArray(FileRules.CHUNK_BYTES)
                var count = 0
                while (count < 256) {
                    val read = stream.read(buffer, count, 256 - count)
                    if (read < 0) break
                    count += read
                }
                if (!FileRules.validStart(buffer, count, outputMime, job.name)) throw IOException("Incorrect file")
                job.output = open(uri)
                do {
                    checkActive(job)
                    order.accept(order.seq, count)
                    requireNotNull(job.output).write(buffer, 0, count)
                    val total = order.total
                    if (order.seq % 20L == 1L) activity.runOnUiThread { progress(job, total) }
                    count = stream.read(buffer)
                } while (count > 0)
            }
            order.finish(order.seq)
            finishOutput(job, order.total)
            checkActive(job)
            activity.runOnUiThread {
                if (!job.cancelled && active === job) done(job, null, "ok", "已保存：" + job.name, outputMime)
            }
        } catch (_: Exception) {
            val clean = removePartial(job)
            activity.runOnUiThread {
                if (active === job && job.stage != Stage.STOPPING) {
                    done(job, null, if (job.cancelled) "cancel" else "error",
                        failure(job, clean, "未保存。请检查连接、登录状态、文件类型或剩余空间后重试。"))
                }
            }
        } finally {
            job.httpConnection = null
            conn?.disconnect()
        }
    }

    private fun connect(job: Job, spec: Http): HttpsURLConnection {
        var url = spec.url
        repeat(6) { hops ->
            checkActive(job)
            if (!site.trusted(url)) throw IOException("Untrusted redirect")
            val uri = requireNotNull(SitePolicy.parseHttps(url))
            val conn = uri.toURL().openConnection() as HttpsURLConnection
            job.httpConnection = conn
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Accept-Encoding", "identity")
            spec.userAgent?.let { conn.setRequestProperty("User-Agent", it) }
            spec.referer?.substringBefore('#')?.let { conn.setRequestProperty("Referer", it) }
            CookieManager.getInstance().getCookie(url)?.let { conn.setRequestProperty("Cookie", it) }
            try {
                when (conn.responseCode) {
                    200 -> return conn
                    301, 302, 303, 307, 308 -> {
                        if (hops == 5) throw IOException("Too many redirects")
                        url = uri.resolve(conn.getHeaderField("Location") ?: throw IOException("Missing redirect"))
                            .toASCIIString()
                    }
                    else -> throw IOException("Download refused")
                }
            } catch (e: Exception) {
                conn.disconnect()
                throw e
            }
            conn.disconnect()
        }
        throw IOException("Download refused")
    }

    private fun open(uri: Uri): OutputStream = BufferedOutputStream(
        activity.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Unavailable destination"),
        FileRules.CHUNK_BYTES
    )

    private fun finishOutput(job: Job, bytes: Long) {
        job.output?.close()
        job.output = null
        val uri = requireNotNull(job.uri)
        val reported = runCatching {
            activity.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        }.getOrNull()
        if (reported != null && reported >= 0 && reported != bytes) throw IOException("Destination size differs")
    }

    private fun checkActive(job: Job) { if (job.cancelled) throw InterruptedIOException("Cancelled") }

    private fun stop(job: Job, reply: Reply?, state: String, message: String) {
        if (job.stage == Stage.STOPPING) return
        job.stage = Stage.STOPPING
        disk.execute {
            val cleaned = removePartial(job)
            activity.runOnUiThread { done(job, reply, state, failure(job, cleaned, message)) }
        }
    }

    private fun removePartial(job: Job): Boolean {
        job.order.cancel()
        runCatching { job.output?.close() }
        job.output = null
        val uri = job.uri ?: return true
        val deleted = runCatching {
            DocumentsContract.deleteDocument(activity.contentResolver, uri)
        }.getOrDefault(false)
        return deleted || runCatching {
            activity.contentResolver.openFileDescriptor(uri, "r")?.use { false } ?: true
        }.getOrElse { it is java.io.FileNotFoundException }
    }

    private fun failure(job: Job, cleaned: Boolean, message: String) =
        (if (job.cancelled) "已取消保存。" else message) +
            (if (cleaned) "" else " 所选目录可能留有不完整文件。")

    private fun done(job: Job, reply: Reply?, state: String, message: String, mime: String = job.mime) {
        if (active !== job) return
        active = null
        if (disposed) return
        answer(job.id, reply, state, message)
        val saved = if (state == "ok") Saved(requireNotNull(job.uri), job.name, mime) else null
        show(message, false, saved)
    }

    private fun progress(job: Job, bytes: Long) {
        if (disposed || active !== job || job.cancelled) return
        val now = SystemClock.uptimeMillis()
        if (now - job.lastUpdate < 280) return
        job.lastUpdate = now
        show("正在写入 · " + (bytes / 1024) + " KiB", true, null)
    }

    private fun answer(id: String, reply: Reply?, status: String, message: String = "") {
        if (reply != null && !disposed) runCatching {
            reply.proxy.postMessage(JSONObject().put("id", id).put("r", reply.request)
                .put("status", status).put("message", message).toString())
        }
    }

    private fun integer(value: JSONObject, key: String): Long? =
        (value.opt(key) as? Number)?.let { n -> n.toLong().takeIf { it.toDouble() == n.toDouble() } }
}
