package top.ghhccghk.yadea.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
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
private typealias NavigationTouchCallback = (Long, NavigationMirrorTouchAction, Int, Int) -> Unit

@Composable
internal fun CarLifeTouchPanel(
    preview: NavigationMirrorPreview,
    onTouch: NavigationTouchCallback,
    modifier: Modifier = Modifier,
) {
    val source = preview.dimensions
    if (source.width <= 0 || source.height <= 0) return
    val imageSize = IntSize(preview.image.width, preview.image.height)

    // CarWith can focus its virtual display on DOWN while Android still routes the
    // rest of that physical gesture to this window. Keep the handler attached for UP.
    val inputModifier = if (preview.acceptsTouch) {
        NavigationTouchInput(preview.surfaceId, source, imageSize, onTouch)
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

private data class NavigationTouchInput(
    val surfaceId: Long,
    val source: FrameSourceDimensions,
    val imageSize: IntSize,
    val onTouch: NavigationTouchCallback,
) : ModifierNodeElement<NavigationTouchNode>() {
    override fun create() = NavigationTouchNode(this)

    override fun update(node: NavigationTouchNode) {
        node.update(this)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "navigationTouch"
    }
}

private class NavigationTouchNode(private var input: NavigationTouchInput) :
    Modifier.Node(), PointerInputModifierNode {
    private data class Gesture(
        val pointerId: PointerId,
        val panelSize: IntSize,
        val imageBounds: IntRect,
        var lastPosition: IntOffset,
    )

    private var gesture: Gesture? = null

    fun update(next: NavigationTouchInput) {
        // A new video frame or callback does not interrupt the gesture.
        if (input.surfaceId != next.surfaceId || input.source != next.source || input.imageSize != next.imageSize) {
            cancelGesture {
                "inputChanged nextSurface=${next.surfaceId} nextSource=${next.source.width}x${next.source.height} " +
                    "nextImage=${next.imageSize.width}x${next.imageSize.height}"
            }
        }
        input = next
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        // Claim the image gesture before its enclosing LazyColumn handles scrolling.
        if (pass != PointerEventPass.Initial) return
        val changes = pointerEvent.changes
        val active = gesture
        if (active == null) {
            if (changes.any { it.previousPressed }) return
            val down = changes.firstOrNull { it.changedToDown() } ?: return
            val imageBounds = navigationCanvasBounds(bounds, input.imageSize)
            if (down.position.x < imageBounds.left || down.position.x >= imageBounds.right ||
                down.position.y < imageBounds.top || down.position.y >= imageBounds.bottom
            ) return

            val position = imageBounds.toSourcePixels(down.position, input.source)
            gesture = Gesture(down.id, bounds, imageBounds, position)
            changes.forEach { it.consume() }
            logTouch("DOWN", position, "pointer=${down.id.value} panel=${bounds.width}x${bounds.height}")
            send(NavigationMirrorTouchAction.Down, position)
            return
        }

        val change = changes.firstOrNull { it.id == active.pointerId } ?: return
        changes.forEach { it.consume() }
        if (bounds != active.panelSize) {
            cancelGesture { "panelSizeChanged old=${active.panelSize} new=$bounds" }
            return
        }
        val position = active.imageBounds.toSourcePixels(change.position, input.source)
        // Platform cancellation has its own callback. A consumed release is still a release.
        if (!change.pressed) {
            gesture = null
            logTouch("UP", position, "pointer=${change.id.value}")
            send(NavigationMirrorTouchAction.Up, position)
        } else if (position != active.lastPosition) {
            active.lastPosition = position
            send(NavigationMirrorTouchAction.Move, position)
        }
    }

    override fun onCancelPointerInput() = cancelGesture { "composeCancel" }

    override fun onDetach() = cancelGesture { "nodeDetached" }

    override fun onReset() = cancelGesture { "nodeReset" }

    private inline fun cancelGesture(reason: () -> String) {
        val active = gesture ?: return
        gesture = null
        logTouch("CANCEL", active.lastPosition, "pointer=${active.pointerId.value} reason=${reason()}")
        send(NavigationMirrorTouchAction.Cancel, active.lastPosition)
    }

    private fun logTouch(action: String, position: IntOffset, detail: String) {
        logToFile(
            "CarLifeTouch UI $action surface=${input.surfaceId} xy=${position.x},${position.y} " +
                "source=${input.source.width}x${input.source.height} " +
                "image=${input.imageSize.width}x${input.imageSize.height} $detail",
        )
    }

    private fun send(action: NavigationMirrorTouchAction, position: IntOffset) {
        input.onTouch(input.surfaceId, action, position.x, position.y)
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
