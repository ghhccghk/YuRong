package top.ghhccghk.yadea.mirror.source.carlife

import android.util.Log

/** One bounded queue and one wire gesture belong to a CTRL socket. */
internal class CarLifeTouchInput(private val canvas: CarLifeCanvas, private val protocol: String) {
    private data class Point(val x: Int, val y: Int)
    private data class Report(val action: Int, val point: Point)

    private val reports = ArrayDeque<Report>()
    private var accepting = true
    private var submittedDown = false
    private var sentDown: Point? = null

    @Synchronized
    fun offer(action: Int, x: Int, y: Int): Boolean {
        if (!accepting || action !in DOWN..CANCEL) return false
        if (action == DOWN) {
            if (submittedDown || x !in 0 until canvas.width || y !in 0 until canvas.height) return false
            // Leave room for the matching release, even if no moves can be removed.
            if (!makeRoom(MAX_REPORTS - 1)) return false
            submittedDown = true
        } else {
            if (!submittedDown) return false
            if (action == MOVE && reports.lastOrNull()?.action == MOVE) reports.removeLast()
            if (!makeRoom(if (action == MOVE) MAX_REPORTS - 1 else MAX_REPORTS)) return false
            if (action != MOVE) submittedDown = false
        }
        val point = Point(x.coerceIn(0, canvas.width - 1), y.coerceIn(0, canvas.height - 1))
        reports.addLast(Report(action, point))
        return true
    }

    private fun makeRoom(limit: Int): Boolean {
        if (reports.size < limit) return true
        val move = reports.indexOfFirst { it.action == MOVE }
        if (move < 0) return false
        reports.removeAt(move)
        return true
    }

    @Synchronized
    fun retire() {
        accepting = false
        reports.clear()
        submittedDown = false
    }

    fun flushNext(socket: CarLifeSocket, handshake: CarLifeHandshake, now: Long): Boolean {
        val report = synchronized(this) { reports.removeFirstOrNull() } ?: return false
        val point = when (report.action) {
            UP, CANCEL -> sentDown ?: return true
            else -> report.point
        }
        write(report.action, point, socket, handshake, now)
        sentDown = if (report.action == DOWN || report.action == MOVE) point else null
        return true
    }

    fun cancelSent(socket: CarLifeSocket, handshake: CarLifeHandshake, now: Long) {
        val point = sentDown ?: return
        Log.i(CAR_LIFE_TOUCH_LOG, "$protocol CTRL 正在取消已发送手势 reason=touchInputRetired")
        write(CANCEL, point, socket, handshake, now)
        sentDown = null
    }

    private fun write(action: Int, point: Point, socket: CarLifeSocket, handshake: CarLifeHandshake, now: Long) {
        val command = when (action) {
            DOWN -> CarLifeWire.TOUCH_DOWN
            UP -> CarLifeWire.TOUCH_UP
            MOVE -> CarLifeWire.TOUCH_MOVE
            else -> CarLifeWire.TOUCH_CANCEL
        }
        val body = carLifeProto {
            if (action == CANCEL) {
                int(1, CANCEL)
                int(2, point.x)
                int(3, point.y)
            } else {
                int(1, point.x)
                int(2, point.y)
            }
        }
        socket.send(CarLifeWire.command(command, handshake.encrypt(body)), now) {
            if (action != MOVE) {
                Log.i(CAR_LIFE_TOUCH_LOG, "$protocol CTRL 已写入 ${touchName(action)} xy=${point.x},${point.y}")
            }
        }
    }

    private companion object {
        const val DOWN = 0
        const val UP = 1
        const val MOVE = 2
        const val CANCEL = 3
        const val MAX_REPORTS = 64
    }
}

internal const val CAR_LIFE_TOUCH_LOG = "CarLifeTouch"

internal fun touchName(action: Int): String = when (action) {
    0 -> "DOWN"
    1 -> "UP"
    2 -> "MOVE"
    3 -> "CANCEL"
    else -> "UNKNOWN"
}
