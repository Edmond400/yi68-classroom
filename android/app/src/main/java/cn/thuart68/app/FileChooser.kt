package cn.thuart68.app

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import java.util.Locale
import java.util.concurrent.Executors

internal fun safeExternalContent(activity: Activity, uri: Uri): Boolean {
    val authority = uri.authority ?: return false
    if (uri.scheme != "content" || uri.userInfo != null || uri.port != -1 ||
        authority == activity.packageName || authority.startsWith(activity.packageName + ".")) return false
    val owner = activity.packageManager.resolveContentProvider(authority, 0)
    return owner?.applicationInfo?.uid != Process.myUid()
}

internal class FileChooser(private val activity: ComponentActivity, private val message: (String) -> Unit) {
    private data class Request(val callback: ValueCallback<Array<Uri>>, val types: List<String>, val multiple: Boolean)
    private var pending: Request? = null
    private var inFlight = false
    private val verify = Executors.newSingleThreadExecutor()

    private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        inFlight = false
        val req = pending ?: return@registerForActivityResult
        val intent = result.data
        if (result.resultCode != Activity.RESULT_OK || intent == null) {
            complete(req, null)
            return@registerForActivityResult
        }
        val uris = selectedUris(intent)
        if (uris.isEmpty() || uris.size > 150 || (!req.multiple && uris.size != 1)) {
            complete(req, null)
            return@registerForActivityResult
        }
        verify.execute {
            val valid = uris.all { uri ->
                runCatching {
                    val resolver = activity.contentResolver
                    safeExternalContent(activity, uri) && matches(resolver.getType(uri), req.types) &&
                        resolver.openAssetFileDescriptor(uri, "r")?.use { true } == true
                }.getOrDefault(false)
            }
            activity.runOnUiThread {
                if (pending === req && !valid) message("所选文件无法读取，或格式不符合此页面的要求。请重新选择。")
                complete(req, if (valid) uris.toTypedArray() else null)
            }
        }
    }

    fun show(params: FileChooserParams, callback: ValueCallback<Array<Uri>>): Boolean {
        if (inFlight || params.mode == FileChooserParams.MODE_SAVE) {
            callback.onReceiveValue(null)
            return true
        }
        pending?.let { complete(it, null) }
        val multiple = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
        val types = params.acceptTypes.orEmpty().flatMap { it.split(',') }.mapNotNull {
            val mime = it.trim().lowercase(Locale.ROOT)
            when {
                mime.isEmpty() -> null
                mime.startsWith('.') -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(mime.drop(1))
                '/' in mime -> mime
                else -> null
            }
        }.distinct()
        val req = Request(callback, types, multiple)
        pending = req
        val intent = runCatching {
            if (types.isNotEmpty() && types.all { it.startsWith("image/") } &&
                ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(activity)) {
                val type = types.singleOrNull()?.takeUnless { it.endsWith("/*") }
                    ?.let { ActivityResultContracts.PickVisualMedia.SingleMimeType(it) }
                    ?: ActivityResultContracts.PickVisualMedia.ImageOnly
                val request = PickVisualMediaRequest(type)
                if (multiple) ActivityResultContracts.PickMultipleVisualMedia(100).createIntent(activity, request)
                else ActivityResultContracts.PickVisualMedia().createIntent(activity, request)
            } else documents(types, multiple)
        }.getOrElse { documents(types, multiple) }
        inFlight = true
        runCatching { launcher.launch(intent) }.recoverCatching {
            launcher.launch(documents(types, multiple))
        }.onFailure {
            inFlight = false
            complete(req, null)
            message("此设备没有可用的文件选择器。")
        }
        return true
    }

    fun dispose() {
        pending?.let { complete(it, null) }
        verify.shutdownNow()
    }

    private fun complete(req: Request, files: Array<Uri>?) {
        if (pending !== req) return
        pending = null
        req.callback.onReceiveValue(files)
    }

    private fun documents(types: List<String>, multiple: Boolean) =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            type = types.singleOrNull() ?: "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
            if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        }

    private fun selectedUris(intent: Intent): List<Uri> {
        val clip: ClipData = intent.clipData ?: return listOfNotNull(intent.data)
        if (clip.itemCount > 150) return emptyList()
        return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.distinct()
    }

    private fun matches(type: String?, allowed: List<String>): Boolean {
        if (allowed.isEmpty() || "*/*" in allowed) return true
        if (type == null) return false
        val value = type.lowercase(Locale.ROOT)
        return allowed.any { it == value || it.endsWith("/*") && value.startsWith(it.dropLast(1)) }
    }
}
