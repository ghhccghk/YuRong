package top.ghhccghk.yadea.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import top.ghhccghk.yadea.mirror.NavigationMirrorAudioState
import top.ghhccghk.yadea.mirror.NavigationMirrorPairedBluetoothAudio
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
    val selectedAvailable = state.availableOutputs.any { it.id == selected?.id }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(AppDesign.dimensions.compactSpacing)) {
        AppText("车联音频输出", style = AppDesign.typography.label)
        AppFilterChip(
            selected = selected == null,
            onClick = { onSelectOutput(null) },
            label = "跟随系统媒体输出",
            modifier = Modifier.fillMaxWidth(),
        )
        state.availableOutputs.forEach { output ->
            AppFilterChip(
                selected = selected?.id == output.id,
                onClick = { onSelectOutput(output.id) },
                label = output.name,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val hint = when {
            selected != null && !selectedAvailable -> "${selected.name} 当前不可用于媒体输出，车联音频已静音"
            state.playbackError -> "车联音频暂时无法播放"
            state.waitingForSelectedOutput && selected != null -> "等待 Android 将音频切换到 ${selected.name}"
            state.activeOutputNames.isNotEmpty() -> "当前输出：${state.activeOutputNames.joinToString("、")}"
            state.availableOutputs.isEmpty() -> "当前没有可用的媒体输出设备"
            else -> "播放音乐或触发导航播报后可查看实际输出"
        }
        AppText(hint, style = AppDesign.typography.caption, color = AppDesign.colors.onSurfaceVariant)
        AppText("已配对蓝牙音频设备", style = AppDesign.typography.label)
        when (val paired = state.pairedBluetoothAudio) {
            NavigationMirrorPairedBluetoothAudio.Loading -> PairedBluetoothAudioNote("正在读取已配对设备")
            NavigationMirrorPairedBluetoothAudio.PermissionRequired ->
                PairedBluetoothAudioNote("请在系统设置中授予本应用“附近设备”权限")
            NavigationMirrorPairedBluetoothAudio.BluetoothOff ->
                PairedBluetoothAudioNote("蓝牙已关闭，开启后可查看已配对设备")
            NavigationMirrorPairedBluetoothAudio.Unavailable ->
                PairedBluetoothAudioNote("当前无法读取已配对蓝牙设备")
            is NavigationMirrorPairedBluetoothAudio.Devices -> {
                if (paired.items.isEmpty()) {
                    PairedBluetoothAudioNote("暂无已配对的蓝牙音频设备")
                }
                paired.items.forEach { device ->
                    val availability = when (device.availableAsMediaOutput) {
                        true -> "可选为媒体输出"
                        false -> "当前不可选为媒体输出"
                        null -> "已配对"
                    }
                    PairedBluetoothAudioNote("${device.name} · $availability")
                }
            }
        }
    }
}

@Composable
private fun PairedBluetoothAudioNote(text: String) {
    AppText(text, style = AppDesign.typography.caption, color = AppDesign.colors.onSurfaceVariant)
}
