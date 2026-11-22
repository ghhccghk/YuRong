package top.ghhccghk.yadea

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import javax.swing.filechooser.FileNameExtensionFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.ghhccghk.yadea.instrumentskin.InstrumentImagePicker
import top.ghhccghk.yadea.instrumentskin.InstrumentSkinExporter

class DesktopInstrumentImagePicker : InstrumentImagePicker, InstrumentSkinExporter {
    override val canPick: Boolean = true

    override fun pick(onResult: (String?) -> Unit) {
        val chooser = JFileChooser().apply {
            dialogTitle = "选择仪表图片"
            fileFilter = FileNameExtensionFilter(
                "图片文件",
                "jpg",
                "jpeg",
                "png",
                "webp",
                "bmp",
            )
        }
        val result = chooser.showOpenDialog(null)
        onResult(
            if (result == JFileChooser.APPROVE_OPTION) {
                chooser.selectedFile?.absolutePath
            } else {
                null
            },
        )
    }

    override suspend fun saveSkinPack(bytes: ByteArray): Boolean {
        val chooser = JFileChooser().apply {
            dialogTitle = "导出仪表皮肤包"
            selectedFile = File(currentDirectory, InstrumentSkinExporter.FILE_NAME)
        }
        if (chooser.showSaveDialog(null) != JFileChooser.APPROVE_OPTION) return false
        val destination = chooser.selectedFile.toPath()
        val exists = Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
        if (exists && JOptionPane.showConfirmDialog(
                null, "替换已存在的文件？", "导出仪表皮肤包", JOptionPane.YES_NO_OPTION,
            ) != JOptionPane.YES_OPTION
        ) return false

        return withContext(Dispatchers.IO) {
            if (exists) {
                Files.write(destination, bytes, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)
            } else {
                Files.write(destination, bytes, StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW)
            }
            true
        }
    }
}
