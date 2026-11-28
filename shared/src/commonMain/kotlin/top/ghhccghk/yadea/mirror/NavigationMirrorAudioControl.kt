package top.ghhccghk.yadea.mirror

import kotlinx.coroutines.flow.StateFlow

data class NavigationMirrorAudioOutput(val id: Int, val name: String)

data class NavigationMirrorAudioState(
    val availableOutputs: List<NavigationMirrorAudioOutput> = emptyList(),
    val selectedOutput: NavigationMirrorAudioOutput? = null,
    val activeOutputNames: List<String> = emptyList(),
    val waitingForSelectedOutput: Boolean = false,
    val playbackError: Boolean = false,
)

interface NavigationMirrorAudioControl {
    val state: StateFlow<NavigationMirrorAudioState>

    /** A null ID restores Android's normal media routing. */
    fun selectOutput(id: Int?)
}
