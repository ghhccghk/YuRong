package top.ghhccghk.yadea

import android.util.AtomicFile
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import top.ghhccghk.yadea.ota.OtaArchiveStore

internal class AndroidOtaArchiveStore(noBackupFilesDir: File) : OtaArchiveStore {
    private val root = File(noBackupFilesDir, "ota")

    override suspend fun write(vin: String, extension: String, content: ByteArray): String =
        withContext(Dispatchers.IO) {
            require(extension == "json" || extension == "bin")
            check(root.isDirectory || root.mkdirs())
            val fileName = "ota-" + UUID.randomUUID() + "." + extension
            val target = File(root, fileName)
            val atomic = AtomicFile(target)
            val stream = atomic.startWrite()
            try {
                stream.write(content)
                ensureActive()
                atomic.finishWrite(stream)
                check(target.isFile && target.length() == content.size.toLong())
            } catch (error: Throwable) {
                atomic.failWrite(stream)
                atomic.delete()
                throw error
            }
            fileName
        }
}
