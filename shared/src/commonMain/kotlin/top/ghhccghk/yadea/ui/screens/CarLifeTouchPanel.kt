package top.ghhccghk.yadea.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import top.ghhccghk.yadea.mirror.FrameSourceDimensions
import top.ghhccghk.yadea.mirror.NavigationMirrorPreview
import top.ghhccghk.yadea.mirror.NavigationMirrorTouchAction

private val MaxNavigationPreviewHeight = 360.dp

@Composable
internal fun CarLifeTouchPanel(
    preview: NavigationMirrorPreview,
    onTouch: (surfaceId: Long, action: NavigationMirrorTouchAction, x: Int, y: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val source = preview.dimensions
    if (source.width <= 0 || source.height <= 0) return
    val imageSize = IntSize(preview.image.width, preview.image.height)

    val sendTouch by rememberUpdatedState(onTouch)
    val focused = LocalWindowInfo.current.isWindowFocused
    val inputModifier = if (preview.acceptsTouch && focused) {
        val surfaceId = preview.surfaceId
        Modifier.pointerInput(surfaceId, source, imageSize) {
            awaitEachGesture {
                // Claim a gesture inside the image before the enclosing LazyColumn can scroll it.
                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                val gestureSize = size
                val bounds = navigationCanvasBounds(gestureSize, imageSize)
                if (down.position.x < bounds.left || down.position.x >= bounds.right ||
                    down.position.y < bounds.top || down.position.y >= bounds.bottom
                ) {
                    return@awaitEachGesture
                }

                var lastPosition = bounds.toSourcePixels(down.position, source)
                var released = false
                down.consume()
                try {
                    sendTouch(surfaceId, NavigationMirrorTouchAction.Down, lastPosition.x, lastPosition.y)
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        // Compose reports platform cancellation as a consumed release.
                        if (change.isConsumed || size != gestureSize) break
                        val position = bounds.toSourcePixels(change.position, source)
                        event.changes.forEach { it.consume() }
                        if (!change.pressed) {
                            sendTouch(surfaceId, NavigationMirrorTouchAction.Up, position.x, position.y)
                            released = true
                            break
                        }
                        if (position != lastPosition) {
                            sendTouch(surfaceId, NavigationMirrorTouchAction.Move, position.x, position.y)
                            lastPosition = position
                        }
                    }
                } finally {
                    if (!released) {
                        sendTouch(surfaceId, NavigationMirrorTouchAction.Cancel, lastPosition.x, lastPosition.y)
                    }
                }
            }
        }
    } else {
        Modifier
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier.fillMaxWidth()
                .height(minOf(maxWidth / (imageSize.width.toFloat() / imageSize.height), MaxNavigationPreviewHeight))
                .background(Color.Black)
                .semantics {
                    contentDescription = if (preview.acceptsTouch) "可触控的手机导航画面" else "手机导航画面，等待触控就绪"
                }
                .then(inputModifier),
        ) {
            val bounds = navigationCanvasBounds(IntSize(size.width.roundToInt(), size.height.roundToInt()), imageSize)
            if (bounds.width > 0 && bounds.height > 0) {
                drawImage(
                    image = preview.image,
                    dstOffset = IntOffset(bounds.left, bounds.top),
                    dstSize = IntSize(bounds.width, bounds.height),
                )
            }
        }
    }
}

private fun navigationCanvasBounds(panelSize: IntSize, source: IntSize): IntRect {
    if (panelSize.width <= 0 || panelSize.height <= 0) return IntRect(0, 0, 0, 0)
    val scale = minOf(panelSize.width.toDouble() / source.width, panelSize.height.toDouble() / source.height)
    val width = (source.width * scale).roundToInt().coerceIn(1, panelSize.width)
    val height = (source.height * scale).roundToInt().coerceIn(1, panelSize.height)
    val left = (panelSize.width - width) / 2
    val top = (panelSize.height - height) / 2
    return IntRect(left, top, left + width, top + height)
}

private fun IntRect.toSourcePixels(position: Offset, source: FrameSourceDimensions): IntOffset {
    val x = ((position.x - left) / width * source.width).toInt().coerceIn(0, source.width - 1)
    val y = ((position.y - top) / height * source.height).toInt().coerceIn(0, source.height - 1)
    return IntOffset(x, y)
}
