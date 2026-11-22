package top.ghhccghk.yadea.instrumentskin

import java.io.ByteArrayOutputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class AndroidInstrumentCatalogPackageTransport : InstrumentCatalogPackageTransport {
    override suspend fun download(url: String, maxBytes: Int): ByteArray = withContext(Dispatchers.IO) {
        var target = URI(url)
        repeat(4) { hop ->
            ensureActive()
            require(target.scheme.equals("https", ignoreCase = true) && target.host != null && target.userInfo == null)
            val conn = (target.toURL().openConnection() as HttpsURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 8_000
                requestMethod = "GET"
                useCaches = false
            }
            try {
                val status = conn.responseCode
                if (status in REDIRECTS && hop < 3) {
                    target = target.resolve(conn.getHeaderField("Location") ?: error("Missing download redirect"))
                } else {
                    check(status == 200) { "Download request failed" }
                    if (conn.contentLengthLong > maxBytes) throw InstrumentCatalogPackageTooLarge()
                    return@withContext conn.inputStream.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            ensureActive()
                            val size = input.read(buffer)
                            if (size < 0) break
                            if (size > maxBytes - output.size()) throw InstrumentCatalogPackageTooLarge()
                            output.write(buffer, 0, size)
                        }
                        output.toByteArray()
                    }
                }
            } finally {
                conn.disconnect()
            }
        }
        error("Too many download redirects")
    }

    private companion object {
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}
