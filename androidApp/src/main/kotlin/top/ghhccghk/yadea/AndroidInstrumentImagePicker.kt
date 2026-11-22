package top.ghhccghk.yadea

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import top.ghhccghk.yadea.instrumentskin.InstrumentImagePicker
import top.ghhccghk.yadea.instrumentskin.InstrumentSkinExporter

/**
 * Android 图片选择器：用于仪表壁纸/皮肤图片来源。
 */
class AndroidInstrumentImagePicker(
    private val activity: ComponentActivity,
) : InstrumentImagePicker, InstrumentSkinExporter {

    private var pendingCallback: ((String?) -> Unit)? = null
    private var pendingExport: CancellableContinuation<Uri?>? = null

    private val exportPicker = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri: Uri? ->
        val continuation = pendingExport
        pendingExport = null
        if (continuation?.isActive == true) continuation.resume(uri)
    }

    private val imagePicker = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val callback = pendingCallback
        pendingCallback = null
        val result = uri?.toString()
        if (uri != null) {
            try {
                activity.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
                // 某些提供器不支持持久化授权，但当前进程仍可读取。
            }
        }
        callback?.invoke(result)
    }

    override val canPick: Boolean
        get() = true

    override fun pick(onResult: (String?) -> Unit) {
        if (pendingCallback != null) {
            onResult(null)
            return
        }
        pendingCallback = onResult
        try {
            imagePicker.launch(arrayOf("image/*"))
        } catch (error: Throwable) {
            pendingCallback = null
            onResult(null)
        }
    }

    override suspend fun saveSkinPack(bytes: ByteArray): Boolean {
        val destination = suspendCancellableCoroutine<Uri?> { continuation ->
            check(pendingExport == null) { "请先关闭上一个保存对话框" }
            pendingExport = continuation
            try {
                exportPicker.launch(InstrumentSkinExporter.FILE_NAME)
            } catch (error: Exception) {
                pendingExport = null
                continuation.resumeWithException(error)
            }
        } ?: return false

        return withContext(Dispatchers.IO) {
            val output = activity.contentResolver.openOutputStream(destination, "wt")
                ?: error("无法打开保存位置")
            output.use { it.write(bytes) }
            true
        }
    }
}
