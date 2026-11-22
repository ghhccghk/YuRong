package top.ghhccghk.yadea.instrumentskin

import top.ghhccghk.yadea.network.JsonSupport

internal const val INSTRUMENT_CATALOG_SETTING_ID = "special:meter_wallpaper_skin"

enum class InstrumentCatalogType(internal val wireValue: String) {
    Wallpaper("1"),
    Skin("2"),
}

data class InstrumentCatalogItem(
    val id: Long,
    val name: String,
    val coverUrl: String?,
    val detailUrls: List<String>,
    val resourceUrl: String?,
    val downloadHash: String?,
    val firmwareCode: String?,
    val resourceCode: String?,
    val packageSize: String?,
    val downloadTimeout: Int?,
    val installTimeout: Int?,
)

data class InstrumentCatalogPage(val items: List<InstrumentCatalogItem>, val hasNext: Boolean)

interface InstrumentCatalogGateway {
    val supportsPackageDownload: Boolean get() = false

    suspend fun downloadCatalogPackage(
        catalogSession: String,
        item: InstrumentCatalogItem,
    ): InstrumentCatalogPackageResult = InstrumentCatalogPackageResult.Failure.DownloadFailed

    suspend fun loadInstrumentCatalog(
        vin: String,
        modelNo: String,
        type: InstrumentCatalogType,
        page: Int,
    ): InstrumentCatalogPage?
}

internal fun parseInstrumentCatalogPage(json: String, type: InstrumentCatalogType): InstrumentCatalogPage? {
    if (JsonSupport.topLevelScalarText(json, "success") != "true") return null
    val data = JsonSupport.topLevelObject(json, "data") ?: return null
    val hasNext = JsonSupport.topLevelScalarText(data, "hasNext")?.toBooleanStrictOrNull() ?: return null
    val records = JsonSupport.topLevelArray(data, "records") ?: return null
    val items = records.mapNotNull { record ->
        fun field(key: String) = JsonSupport.topLevelScalarText(record, key)?.takeIf { it.isNotBlank() }
        val id = field("id")?.toLongOrNull() ?: return@mapNotNull null
        if (field("type")?.let { it != type.wireValue } == true) return@mapNotNull null
        val name = field("resourceName") ?: return@mapNotNull null
        InstrumentCatalogItem(
            id = id,
            name = name,
            coverUrl = field("surfaceUrl")?.takeIf { it.startsWith("https://", ignoreCase = true) },
            detailUrls = JsonSupport.topLevelArray(record, "detailUrlList").orEmpty()
                .mapNotNull(JsonSupport::decodeStringLiteral)
                .filter { it.startsWith("https://", ignoreCase = true) }
                .distinct(),
            resourceUrl = field("resourceUrl"),
            downloadHash = field("downloadHash"),
            firmwareCode = field("firmwareCode"),
            resourceCode = field("resourceCode"),
            packageSize = field("packageSize"),
            downloadTimeout = field("downloadOverTime")?.toIntOrNull(),
            installTimeout = field("installOverTime")?.toIntOrNull(),
        )
    }
    if (records.isNotEmpty() && items.isEmpty()) return null
    return InstrumentCatalogPage(items.distinctBy { it.id }, hasNext)
}
