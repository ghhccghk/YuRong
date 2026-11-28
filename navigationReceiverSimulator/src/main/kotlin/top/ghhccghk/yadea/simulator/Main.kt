package top.ghhccghk.yadea.simulator

import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Image
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.ImageIcon
import javax.swing.JButton
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SpinnerNumberModel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer

fun main() {
    SwingUtilities.invokeLater { ReceiverWindow().show() }
}

private class ReceiverWindow {
    private val frame = JFrame("导航投屏接收模拟器")
    private val bindAddress = JTextField("0.0.0.0", 12)
    private val tcpPort = JSpinner(SpinnerNumberModel(8888, 1, 65535, 1))
    private val udpPort = JSpinner(SpinnerNumberModel(8889, 1, 65535, 1))
    private val widthSpinner = JSpinner(SpinnerNumberModel(800, 320, 4096, 16))
    private val heightSpinner = JSpinner(SpinnerNumberModel(480, 160, 2160, 16))
    private val fps = JSpinner(SpinnerNumberModel(10, 1, 30, 1))
    private val startButton = JButton("启动接收")
    private val stopButton = JButton("停止")
    private val statusLabel = JLabel("已停止")
    private val statsLabel = JLabel("TCP 等待连接 · UDP 等待图片")
    private val previewLabel = JLabel("等待导航画面", SwingConstants.CENTER)
    private val logArea = JTextArea(8, 80).apply { isEditable = false }
    private val simulator = AtomicReference<NavigationReceiverSimulator?>(null)
    private val statsTimer = Timer(500) { updateStats() }

    fun show() {
        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        frame.minimumSize = Dimension(900, 650)
        frame.layout = BorderLayout(8, 8)
        frame.add(buildControls(), BorderLayout.NORTH)
        frame.add(buildPreview(), BorderLayout.CENTER)
        frame.add(buildLog(), BorderLayout.SOUTH)
        frame.addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosing(event: java.awt.event.WindowEvent) {
                stopReceiver()
                statsTimer.stop()
                frame.dispose()
            }
        })
        stopButton.isEnabled = false
        startButton.addActionListener { startReceiver() }
        stopButton.addActionListener { stopReceiver() }
        statsTimer.start()
        frame.pack()
        frame.setLocationRelativeTo(null)
        frame.isVisible = true
    }

    private fun buildControls(): JPanel = JPanel(BorderLayout(8, 8)).apply {
        border = BorderFactory.createEmptyBorder(8, 8, 0, 8)
        val fields = JPanel(FlowLayout(FlowLayout.LEADING, 8, 4)).apply {
            add(JLabel("监听地址"))
            add(bindAddress)
            add(JLabel("TCP"))
            add(tcpPort)
            add(JLabel("UDP"))
            add(udpPort)
            add(JLabel("宽"))
            add(widthSpinner)
            add(JLabel("高"))
            add(heightSpinner)
            add(JLabel("帧率"))
            add(fps)
        }
        val actions = JPanel(FlowLayout(FlowLayout.TRAILING, 6, 4)).apply {
            add(startButton)
            add(stopButton)
        }
        add(fields, BorderLayout.CENTER)
        add(actions, BorderLayout.EAST)
        add(statusLabel, BorderLayout.SOUTH)
    }

    private fun buildPreview(): JPanel = JPanel(BorderLayout()).apply {
        border = BorderFactory.createTitledBorder("接收画面")
        previewLabel.preferredSize = Dimension(800, 480)
        add(JScrollPane(previewLabel), BorderLayout.CENTER)
        add(statsLabel, BorderLayout.SOUTH)
    }

    private fun buildLog(): JScrollPane = JScrollPane(logArea).apply {
        border = BorderFactory.createTitledBorder("会话日志")
        preferredSize = Dimension(900, 170)
    }

    private fun startReceiver() {
        try {
            val config = ReceiverConfig(
                bindAddress = InetAddress.getByName(bindAddress.text.trim()),
                tcpPort = tcpPort.value as Int,
                udpPort = udpPort.value as Int,
                width = widthSpinner.value as Int,
                height = heightSpinner.value as Int,
                maxFps = fps.value as Int,
            )
            val created = NavigationReceiverSimulator(config, ::appendLog, ::showImage)
            created.start()
            simulator.set(created)
            setControlsEnabled(false)
            statusLabel.text = "监听 ${bindAddress.text} TCP ${config.tcpPort} / ${config.udpPort} UDP"
        } catch (error: Exception) {
            appendLog("启动失败: ${error.message}")
            statusLabel.text = "启动失败"
        }
    }

    private fun stopReceiver() {
        simulator.getAndSet(null)?.close()
        setControlsEnabled(true)
        statusLabel.text = "已停止"
        statsLabel.text = "TCP 等待连接 · UDP 等待图片"
    }

    private fun setControlsEnabled(enabled: Boolean) {
        bindAddress.isEnabled = enabled
        tcpPort.isEnabled = enabled
        udpPort.isEnabled = enabled
        widthSpinner.isEnabled = enabled
        heightSpinner.isEnabled = enabled
        fps.isEnabled = enabled
        startButton.isEnabled = enabled
        stopButton.isEnabled = !enabled
    }

    private fun updateStats() {
        val active = simulator.get() ?: return
        val stats = active.snapshot()
        statsLabel.text = "TCP ${if (stats.tcpConnected) "已连接" else "等待连接"} · " +
            "图片 ${stats.imagesReceived} 帧 · ${stats.bytesReceived / 1024} KB · " +
            "丢弃 ${stats.imagesDropped} 帧 · UDP ${stats.datagramsReceived} 包"
    }

    private fun appendLog(message: String) {
        SwingUtilities.invokeLater {
            logArea.append("${message}\n")
            if (logArea.lineCount > 500) {
                val firstLineEnd = logArea.getLineEndOffset(logArea.lineCount - 500)
                logArea.document.remove(0, firstLineEnd)
            }
            logArea.caretPosition = logArea.document.length
        }
    }

    private fun showImage(bytes: ByteArray) {
        val image = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return
        SwingUtilities.invokeLater {
            val availableWidth = (previewLabel.width - 24).coerceAtLeast(1)
            val availableHeight = (previewLabel.height - 24).coerceAtLeast(1)
            val scale = minOf(
                availableWidth.toDouble() / image.width,
                availableHeight.toDouble() / image.height,
            ).coerceAtMost(1.0)
            val displayImage = if (scale < 1.0) {
                image.getScaledInstance(
                    (image.width * scale).toInt().coerceAtLeast(1),
                    (image.height * scale).toInt().coerceAtLeast(1),
                    Image.SCALE_FAST,
                )
            } else {
                image
            }
            previewLabel.text = null
            previewLabel.icon = ImageIcon(displayImage)
        }
    }
}
