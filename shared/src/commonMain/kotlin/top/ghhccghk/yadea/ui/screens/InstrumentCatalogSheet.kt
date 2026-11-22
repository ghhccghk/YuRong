package top.ghhccghk.yadea.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import top.ghhccghk.yadea.instrumentskin.InstrumentCatalogGateway
import top.ghhccghk.yadea.instrumentskin.InstrumentCatalogItem
import top.ghhccghk.yadea.instrumentskin.InstrumentCatalogPackageResult
import top.ghhccghk.yadea.instrumentskin.InstrumentCatalogType
import top.ghhccghk.yadea.instrumentskin.hasPackageMetadata

@Composable
internal fun InstrumentCatalogSheet(
    gateway: InstrumentCatalogGateway,
    vin: String,
    modelNo: String,
    catalogSession: String,
    onDismiss: () -> Unit,
) {
    var type by remember { mutableStateOf(InstrumentCatalogType.Skin) }
    var selected by remember(type) { mutableStateOf<InstrumentCatalogItem?>(null) }
    val detail = selected
    AppBottomSheet(
        show = true,
        onDismissRequest = onDismiss,
        title = detail?.name ?: "云端仪表外观",
    ) {
        if (detail == null) {
            AppSegmentedControl(
                options = listOf("皮肤", "壁纸"),
                selectedIndex = if (type == InstrumentCatalogType.Skin) 0 else 1,
                onSelected = { type = if (it == 0) InstrumentCatalogType.Skin else InstrumentCatalogType.Wallpaper },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            AppOutlinedButton(onClick = { selected = null }) { AppText("返回目录") }
        }
        key(type) {
            InstrumentCatalogContent(gateway, vin, modelNo, catalogSession, type, detail) { selected = it }
        }
    }
}

@Composable
private fun InstrumentCatalogContent(
    gateway: InstrumentCatalogGateway,
    vin: String,
    modelNo: String,
    catalogSession: String,
    type: InstrumentCatalogType,
    detail: InstrumentCatalogItem?,
    onSelect: (InstrumentCatalogItem) -> Unit,
) {
    var records by remember { mutableStateOf(emptyList<InstrumentCatalogItem>()) }
    var requestPage by remember { mutableStateOf<Int?>(1) }
    var nextPage by remember { mutableStateOf<Int?>(1) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(requestPage) {
        val page = requestPage ?: return@LaunchedEffect
        val result = try {
            gateway.loadInstrumentCatalog(vin, modelNo, type, page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        ensureActive()
        failed = result == null
        if (result != null) {
            records = (records + result.items).distinctBy { it.id }
            nextPage = if (result.hasNext && page < Int.MAX_VALUE) page + 1 else null
        }
        requestPage = null
    }
    val spacing = AppDesign.dimensions.controlSpacing
    if (detail != null) {
        var requestId by remember(detail, catalogSession, vin) { mutableIntStateOf(0) }
        var downloading by remember(detail, catalogSession, vin) { mutableStateOf(false) }
        var result by remember(detail, catalogSession, vin) { mutableStateOf<InstrumentCatalogPackageResult?>(null) }
        LaunchedEffect(gateway, detail, catalogSession, vin, requestId, downloading) {
            if (!downloading) return@LaunchedEffect
            val activeRequestId = requestId
            val received = try {
                gateway.downloadCatalogPackage(catalogSession, detail)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                InstrumentCatalogPackageResult.Failure.DownloadFailed
            }
            ensureActive()
            if (!downloading || requestId != activeRequestId) return@LaunchedEffect
            result = received
            downloading = false
        }
        val images = (listOfNotNull(detail.coverUrl) + detail.detailUrls).distinct()
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            item {
                InstrumentCatalogPackageActions(
                    supported = gateway.supportsPackageDownload,
                    hasMetadata = detail.hasPackageMetadata(),
                    downloading = downloading,
                    result = result,
                    onDownload = {
                        if (!downloading) {
                            result = null
                            requestId++
                            downloading = true
                        }
                    },
                    onCancel = { downloading = false },
                )
            }
            items(images, key = { it }) { url ->
                AppRemoteImage(url, detail.name, Modifier.fillMaxWidth().height(184.dp))
            }
            if (images.isEmpty()) item { AppText("此资源没有预览图") }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            items(records, key = { it.id }) { record ->
                AppCard {
                    record.coverUrl?.let { url ->
                        AppRemoteImage(url, record.name, Modifier.fillMaxWidth().height(112.dp))
                    }
                    AppActionPreference(title = record.name, onClick = { onSelect(record) })
                }
            }
            item {
                when {
                    requestPage != null -> AppText("正在加载…")
                    failed -> AppOutlinedButton(onClick = { requestPage = nextPage }) {
                        AppText("加载失败，重试")
                    }
                    records.isEmpty() && nextPage == null -> AppText("当前车辆暂无此类云端资源")
                    nextPage != null -> AppOutlinedButton(onClick = { requestPage = nextPage }) {
                        AppText("加载更多")
                    }
                }
            }
        }
    }
}

@Composable
private fun InstrumentCatalogPackageActions(
    supported: Boolean,
    hasMetadata: Boolean,
    downloading: Boolean,
    result: InstrumentCatalogPackageResult?,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppDesign.dimensions.compactSpacing)) {
        when {
            !supported -> AppText("当前平台仅支持预览")
            !hasMetadata -> AppText("此资源缺少可用的下载地址或校验值")
            downloading -> {
                AppText("正在下载并校验资源")
                AppLinearProgressIndicator(progress = null, modifier = Modifier.fillMaxWidth())
                AppOutlinedButton(onClick = onCancel) { AppText("取消下载") }
            }
            result is InstrumentCatalogPackageResult.Verified -> {
                AppTip(
                    kind = AppTipKind.Success,
                    title = "下载校验通过",
                    message = "${result.sizeBytes} 字节，仅在当前详情页保留，未应用到仪表。",
                )
            }
            else -> {
                if (result is InstrumentCatalogPackageResult.Failure) {
                    val message = when (result) {
                        InstrumentCatalogPackageResult.Failure.InvalidMetadata -> "资源缺少有效下载信息"
                        InstrumentCatalogPackageResult.Failure.SessionChanged -> "账号已切换，请重新打开目录"
                        InstrumentCatalogPackageResult.Failure.DownloadFailed -> "资源下载失败"
                        InstrumentCatalogPackageResult.Failure.TooLarge -> "资源超出 16 MiB 下载上限"
                        InstrumentCatalogPackageResult.Failure.TimedOut -> "资源下载超时"
                        InstrumentCatalogPackageResult.Failure.ChecksumMismatch -> "文件校验不匹配，已丢弃下载"
                    }
                    AppTip(kind = AppTipKind.Error, title = message)
                }
                AppOutlinedButton(
                    onClick = onDownload,
                    enabled = result != InstrumentCatalogPackageResult.Failure.SessionChanged,
                ) {
                    AppText(if (result == null) "下载并校验" else "重新下载")
                }
                AppText("暂不能应用到仪表", style = AppDesign.typography.summary)
            }
        }
    }
}
