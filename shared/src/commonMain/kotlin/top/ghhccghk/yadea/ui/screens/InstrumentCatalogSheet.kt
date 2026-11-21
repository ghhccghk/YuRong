package top.ghhccghk.yadea.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import top.ghhccghk.yadea.instrumentskin.InstrumentCatalogGateway
import top.ghhccghk.yadea.instrumentskin.InstrumentCatalogItem
import top.ghhccghk.yadea.instrumentskin.InstrumentCatalogType

@Composable
internal fun InstrumentCatalogSheet(
    gateway: InstrumentCatalogGateway,
    vin: String,
    modelNo: String,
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
            InstrumentCatalogContent(gateway, vin, modelNo, type, detail) { selected = it }
        }
    }
}

@Composable
private fun InstrumentCatalogContent(
    gateway: InstrumentCatalogGateway,
    vin: String,
    modelNo: String,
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
        val images = (listOfNotNull(detail.coverUrl) + detail.detailUrls).distinct()
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            items(images, key = { it }) { url ->
                AppRemoteImage(url, detail.name, Modifier.fillMaxWidth().height(184.dp))
            }
            if (images.isEmpty()) item { AppText("此资源没有预览图") }
            item { AppText("仅供预览，暂不能应用到仪表", style = AppDesign.typography.summary) }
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
