package top.ghhccghk.yadea.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import top.ghhccghk.yadea.instrumentskin.InstrumentSkinDraft
import kotlin.math.roundToInt

/** 展示已生成包内的实际 JPEG，不用 UI 重画来近似仪表图像。 */
@Composable
fun InstrumentSkinPreview(
    draft: InstrumentSkinDraft,
    modifier: Modifier = Modifier,
) {
    var frameIndex by remember(draft) { mutableIntStateOf(draft.frameNames.indexOf("LEVEL_1.jpg")) }
    val frameName = draft.frameNames[frameIndex]
    var image by remember(draft, frameName) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(draft, frameName) { mutableStateOf(false) }
    LaunchedEffect(draft, frameName) {
        try {
            image = withContext(Dispatchers.Default) { draft.previewJpeg(frameName).decodeToImageBitmap() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppDesign.dimensions.compactSpacing),
    ) {
        AppText(
            text = "${draft.preset.label} · ${draft.byteCount} 字节 · 800×480",
            style = AppDesign.typography.summary,
            color = AppDesign.colors.onSurfaceVariant,
        )
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(800f / 480f)
                .clip(AppDesign.shapes.item).background(AppDesign.colors.previewBackground),
            contentAlignment = Alignment.Center,
        ) {
            val bitmap = image
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "仪表皮肤资源帧 $frameName",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                AppText(
                    text = if (failed) "预览解码失败，请重新生成" else "正在读取预览…",
                    style = AppDesign.typography.summary,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppDesign.dimensions.compactSpacing),
        ) {
            AppOutlinedButton(
                onClick = { frameIndex = draft.frameNames.indexOf("LEVEL_1.jpg") },
                modifier = Modifier.weight(1f),
            ) { AppText("大圈", style = AppDesign.typography.button) }
            AppOutlinedButton(
                onClick = { frameIndex = draft.frameNames.indexOf("LEVEL_2.jpg") },
                modifier = Modifier.weight(1f),
            ) { AppText("小圈", style = AppDesign.typography.button) }
        }
        AppSliderPreference(
            title = "逐帧检查",
            value = frameIndex.toFloat(),
            onValueChange = { frameIndex = it.roundToInt().coerceIn(draft.frameNames.indices) },
            valueRange = 0f..draft.frameNames.lastIndex.toFloat(),
            steps = draft.frameNames.size - 2,
            valueText = "${frameIndex + 1}/${draft.frameNames.size}",
            summary = frameName,
        )
        AppText(
            text = "预览为包内图像，仪表叠加的信息与动画节奏由固件决定。",
            style = AppDesign.typography.summary,
            color = AppDesign.colors.onSurfaceVariant,
        )
    }
}
