package top.ghhccghk.yadea.mirror

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.flow.StateFlow

enum class NavigationMirrorSource(val frameSourceType: FrameSourceType) {
    Address(FrameSourceType.Navigation),
    CarWith(FrameSourceType.CarWith),
    CarLifePlus(FrameSourceType.CarLifePlus),
}

enum class NavigationMirrorTouchAction { Down, Move, Up, Cancel }

data class NavigationMirrorPreview(
    val image: ImageBitmap,
    val dimensions: FrameSourceDimensions,
    val acceptsTouch: Boolean,
    val surfaceId: Long,
)

interface NavigationMirrorFrameSource : FrameSource {
    val navigationPreview: StateFlow<NavigationMirrorPreview?>
    val navigationStatus: StateFlow<String>
    val navigationAudioControl: NavigationMirrorAudioControl? get() = null

    /** The phone screen can run before a vehicle is connected. Only request vehicle frames while sending. */
    fun setProjectionEnabled(enabled: Boolean)

    fun onNavigationReset(handler: () -> Unit)

    fun sendTouch(surfaceId: Long, action: NavigationMirrorTouchAction, x: Int, y: Int)
}
