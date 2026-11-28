package top.ghhccghk.yadea.mirror

import kotlinx.coroutines.flow.StateFlow

data class NavigationMirrorAudioOutput(val id: Int, val name: String)

data class NavigationMirrorPairedBluetoothAudioDevice(
    val name: String,
    // Null when the system does not provide addresses for comparing media routes.
    val availableAsMediaOutput: Boolean?,
)

sealed interface NavigationMirrorPairedBluetoothAudio {
    data object Loading : NavigationMirrorPairedBluetoothAudio
    data object PermissionRequired : NavigationMirrorPairedBluetoothAudio
    data object BluetoothOff : NavigationMirrorPairedBluetoothAudio
    data object Unavailable : NavigationMirrorPairedBluetoothAudio
    data class Devices(val items: List<NavigationMirrorPairedBluetoothAudioDevice>) :
        NavigationMirrorPairedBluetoothAudio
}

data class NavigationMirrorAudioState(
    val availableOutputs: List<NavigationMirrorAudioOutput> = emptyList(),
    val selectedOutput: NavigationMirrorAudioOutput? = null,
    val activeOutputNames: List<String> = emptyList(),
    val waitingForSelectedOutput: Boolean = false,
    val playbackError: Boolean = false,
    val pairedBluetoothAudio: NavigationMirrorPairedBluetoothAudio = NavigationMirrorPairedBluetoothAudio.Loading,
)

interface NavigationMirrorAudioControl {
    val state: StateFlow<NavigationMirrorAudioState>

    /** A null ID restores Android's normal media routing. */
    fun selectOutput(id: Int?)

    fun refreshPairedBluetoothAudio()
}
