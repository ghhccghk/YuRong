package top.ghhccghk.yadea.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import top.ghhccghk.yadea.mirror.NavigationMirrorAudioState
import top.ghhccghk.yadea.ui.AppDesign
import top.ghhccghk.yadea.ui.AppFilterChip
import top.ghhccghk.yadea.ui.AppText

@Composable
fun NavigationMirrorAudioPanel(
    state: NavigationMirrorAudioState,
    onSelectOutput: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = state.selectedOutput
    val selectedAvailable = state.bluetoothOutputs.any { it.id == selected?.id }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(AppDesign.dimensions.compactSpacing)) {
        AppText("车联音频输出", style = AppDesign.typography.label)
        AppFilterChip(
            selected = selected == null,
            onClick = { onSelectOutput(null) },
            label = "跟随系统媒体输出",
            modifier = Modifier.fillMaxWidth(),
        )
        state.bluetoothOutputs.forEach { output ->
            AppFilterChip(
                selected = selected?.id == output.id,
                onClick = { onSelectOutput(output.id) },
                label = output.name,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val hint = when {
            selected != null && !selectedAvailable -> "${selected.name} 已断开，车联音频已静音"
            state.playbackError -> "车联音频暂时无法播放"
            state.waitingForSelectedOutput && selected != null -> "等待 Android 将音频切换到 ${selected.name}"
            state.activeOutputNames.isNotEmpty() -> "当前输出：${state.activeOutputNames.joinToString("、")}"
            state.bluetoothOutputs.isEmpty() -> "请在 Android 蓝牙设置中连接车辆，并启用媒体音频"
            else -> "播放音乐或触发导航播报后可查看实际输出"
        }
        AppText(hint, style = AppDesign.typography.caption, color = AppDesign.colors.onSurfaceVariant)
    }
}
