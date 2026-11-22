package top.ghhccghk.yadea.instrumentskin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.ghhccghk.yadea.auth.Crypto

fun interface InstrumentCatalogPackageTransport {
    /** Downloads a public resource without passing account headers. Must enforce [maxBytes] while reading. */
    suspend fun download(url: String, maxBytes: Int): ByteArray
}

internal class InstrumentCatalogPackageTooLarge : Exception()

sealed interface InstrumentCatalogPackageResult {
    class Verified internal constructor(internal val bytes: ByteArray) : InstrumentCatalogPackageResult {
        val sizeBytes: Int get() = bytes.size
    }

    enum class Failure : InstrumentCatalogPackageResult {
        InvalidMetadata,
        SessionChanged,
        DownloadFailed,
        TooLarge,
        TimedOut,
        ChecksumMismatch,
    }
}

private val md5Text = Regex("[a-fA-F0-9]{32}")

private fun InstrumentCatalogItem.packageUrl(): String? =
    resourceUrl?.trim()?.trim('`')?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) }

internal fun InstrumentCatalogItem.hasPackageMetadata(): Boolean =
    packageUrl() != null && downloadHash?.trim()?.let(md5Text::matches) == true

internal suspend fun downloadInstrumentCatalogPackage(
    item: InstrumentCatalogItem,
    transport: InstrumentCatalogPackageTransport,
): InstrumentCatalogPackageResult {
    val url = item.packageUrl() ?: return InstrumentCatalogPackageResult.Failure.InvalidMetadata
    val hash = item.downloadHash?.trim()?.takeIf(md5Text::matches)
        ?: return InstrumentCatalogPackageResult.Failure.InvalidMetadata
    val maxBytes = 16 * 1024 * 1024
    return try {
        withTimeoutOrNull(60_000L) {
            val bytes = transport.download(url, maxBytes)
            when {
                bytes.isEmpty() -> InstrumentCatalogPackageResult.Failure.DownloadFailed
                bytes.size > maxBytes -> InstrumentCatalogPackageResult.Failure.TooLarge
                withContext(Dispatchers.Default) { !Crypto.md5Hex(bytes).equals(hash, ignoreCase = true) } ->
                    InstrumentCatalogPackageResult.Failure.ChecksumMismatch
                else -> InstrumentCatalogPackageResult.Verified(bytes)
            }
        } ?: InstrumentCatalogPackageResult.Failure.TimedOut
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: InstrumentCatalogPackageTooLarge) {
        InstrumentCatalogPackageResult.Failure.TooLarge
    } catch (_: Exception) {
        InstrumentCatalogPackageResult.Failure.DownloadFailed
    }
}
