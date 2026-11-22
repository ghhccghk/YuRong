package top.ghhccghk.yadea.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.ghhccghk.yadea.instrumentskin.InstrumentSkinPack
import top.ghhccghk.yadea.instrumentskin.InstrumentSkinPreset
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Close

@Composable
fun InstrumentThemeScreen(
    controller: InstrumentThemeController,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val dimensions = AppDesign.dimensions
    val pickerAvailable = controller.canPickImages
    val controlsEnabled = pickerAvailable && state.canEdit
    var showFrames by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
    ) {
        if (!pickerAvailable) {
            item {
                AppTip(
                    kind = AppTipKind.Info,
                    title = "当前平台暂不支持图片管线",
                    message = "Android 与 Desktop 提供图片选择、重绘和上传；其他平台会明确禁用本页操作。",
                )
            }
        }
        state.selectingImage?.let { label ->
            item {
                AppTip(kind = AppTipKind.Info, title = "正在选择$label", message = "请选择图片或关闭系统图片选择器。")
            }
        }
        item {
            AppSection(title = "仪表皮肤") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.itemVerticalPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
                ) {
                    AppPopupPreference(
                        title = "皮肤预设",
                        options = InstrumentSkinPreset.entries.map { it.label },
                        selectedIndex = InstrumentSkinPreset.entries.indexOf(state.preset),
                        onSelectedIndexChange = { controller.selectPreset(InstrumentSkinPreset.entries[it]) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = controlsEnabled,
                        contentPadding = PaddingValues(vertical = dimensions.itemVerticalPadding),
                    )
                    if (state.preset.usesPortrait && state.needsPresetImages) {
                        ImageSourceRow(
                            title = "小圈图片",
                            source = state.portraitSource,
                            enabled = controlsEnabled,
                            onPick = controller::choosePortrait,
                        )
                    }
                    if (state.preset.usesBackground && state.needsPresetImages) {
                        ImageSourceRow(
                            title = "背景图片",
                            source = state.backgroundSource,
                            enabled = controlsEnabled,
                            onPick = controller::chooseBackground,
                        )
                    }
                    AppText(
                        text = when (state.preset) {
                            InstrumentSkinPreset.PortraitOnly -> "保留参考背景，替换圆形图片；图片按圆形区域居中裁切。"
                            InstrumentSkinPreset.BackgroundOnly -> "替换全屏背景并保留圆形描边，原小圈内容不会保留。"
                            InstrumentSkinPreset.PortraitAndBackground -> "同时替换背景与圆形图片，两张图片分别居中裁切。"
                            InstrumentSkinPreset.FrameOnly -> "未替换的帧沿用参考模板，无需导入小圈或背景图。"
                        },
                        style = AppDesign.typography.summary,
                        color = AppDesign.colors.onSurfaceVariant,
                    )
                    AppActionPreference(
                        title = "逐帧自定义",
                        value = "${state.frameSources.size}/${InstrumentSkinPack.IMAGE_NAMES.size}",
                        summary = "自定义图替换整帧，按 800×480 居中裁切",
                        enabled = controlsEnabled,
                        onClick = { showFrames = true },
                        contentPadding = PaddingValues(vertical = dimensions.itemVerticalPadding),
                    )
                    AppOutlinedButton(
                        onClick = controller::generateSkin,
                        enabled = controlsEnabled && state.skinSourcesReady,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        AppText(if (state.generatedSkin == null) "生成预览" else "重新生成预览", style = AppDesign.typography.button)
                    }
                    AppText(
                        text = "生成预览无需连接仪表。皮肤固定用于 800×480 仪表，最多 332496 字节；" +
                            "请先检查实际资源帧，再连接仪表 Wi-Fi 上传。",
                        style = AppDesign.typography.summary,
                        color = AppDesign.colors.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            AppSection(title = "仪表连接") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.itemVerticalPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
                ) {
                    AppTextField(
                        value = state.targetHost,
                        onValueChange = controller::updateTargetHost,
                        label = "仪表 IP",
                        enabled = controlsEnabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    AppText(
                        text = "上传前请连接仪表 Wi-Fi 并停止投屏。AP 模式通常使用 192.168.7.1，P2P 模式使用群主地址。",
                        style = AppDesign.typography.summary,
                        color = AppDesign.colors.onSurfaceVariant,
                    )
                }
            }
        }
        state.generatedSkin?.let { draft ->
            item {
                AppSection(title = "皮肤预览与上传") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(
                            horizontal = dimensions.itemHorizontalPadding,
                            vertical = dimensions.itemVerticalPadding,
                        ),
                        verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
                    ) {
                        InstrumentSkinPreview(draft = draft)
                        AppButton(
                            onClick = controller::uploadGeneratedSkin,
                            enabled = controlsEnabled && state.targetHost.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            AppText("上传此皮肤", style = AppDesign.typography.button)
                        }
                        if (controller.canExportSkin) {
                            AppOutlinedButton(
                                onClick = controller::exportGeneratedSkin,
                                enabled = state.canEdit,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                AppText("导出皮肤包", style = AppDesign.typography.button)
                            }
                        }
                        AppText(
                            text = "未导出的生成包仅保留在当前应用会话中。上传失败或停止后可直接重试；" +
                                "更改图片或预设后需要重新生成。仪表确认前不代表皮肤已生效。",
                            style = AppDesign.typography.summary,
                            color = AppDesign.colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item {
            AppSection(title = "仪表壁纸") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.itemVerticalPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
                ) {
                    ImageSourceRow(
                        title = "壁纸图片",
                        source = state.wallpaperSource,
                        enabled = controlsEnabled,
                        onPick = controller::chooseWallpaper,
                    )
                    AppButton(
                        onClick = controller::startWallpaper,
                        enabled = controlsEnabled && !state.wallpaperSource.isNullOrBlank() && state.targetHost.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        AppText("设置壁纸", style = AppDesign.typography.button)
                    }
                }
            }
        }
        item {
            AppSection(title = "任务状态") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.itemVerticalPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
                ) {
                    AppTip(
                        kind = when {
                            state.error != null -> AppTipKind.Error
                            !state.busy && state.status.contains("成功") -> AppTipKind.Success
                            else -> AppTipKind.Info
                        },
                        title = state.status,
                        message = state.error,
                    )
                    if (state.busy) {
                        AppLinearProgressIndicator(
                            progress = state.progress,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        AppOutlinedButton(
                            onClick = controller::cancelCurrent,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            AppText("停止任务", style = AppDesign.typography.button)
                        }
                    }
                }
            }
        }
        item {
            AppText(
                text = "仪表确认生效前，请保持页面在前台并确保手机与仪表 Wi-Fi 连接稳定。",
                style = AppDesign.typography.summary,
                color = AppDesign.colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = dimensions.compactSpacing),
            )
        }
    }
    if (showFrames) {
        AppBottomSheet(
            show = true,
            title = "逐帧自定义",
            onDismissRequest = { showFrames = false },
        ) {
            val selecting = state.selectingImage
            if (selecting != null) {
                AppText("正在选择$selecting…", style = AppDesign.typography.summary)
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
            ) {
                items(InstrumentSkinPack.IMAGE_NAMES, key = { it }) { name ->
                    val source = state.frameSources[name]
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppActionPreference(
                            title = name,
                            summary = source?.let(::sourceLabel) ?: if (state.preset == InstrumentSkinPreset.FrameOnly) {
                                "参考图"
                            } else {
                                "随预设生成"
                            },
                            onClick = { controller.chooseSkinFrame(name) },
                            modifier = Modifier.weight(1f),
                            enabled = controlsEnabled,
                        )
                        if (source != null) {
                            AppIconButton(
                                icon = MiuixIcons.Close,
                                contentDescription = "移除 $name 的自定义图",
                                onClick = { controller.resetSkinFrame(name) },
                                enabled = controlsEnabled,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageSourceRow(
    title: String,
    source: String?,
    enabled: Boolean,
    onPick: () -> Unit,
) {
    AppActionPreference(
        title = if (source == null) "导入$title" else "更换$title",
        summary = source?.let(::sourceLabel),
        onClick = onPick,
        enabled = enabled,
        contentPadding = PaddingValues(vertical = AppDesign.dimensions.itemVerticalPadding),
    )
}

private fun sourceLabel(source: String): String =
    source.substringAfterLast('/').substringAfterLast('\\').ifBlank { source }
