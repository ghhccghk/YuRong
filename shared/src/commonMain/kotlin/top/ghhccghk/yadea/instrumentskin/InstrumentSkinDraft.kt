package top.ghhccghk.yadea.instrumentskin

/** 当前会话内已校验的生成结果；预览与上传始终来自同一份包。 */
class InstrumentSkinDraft private constructor(
    val preset: InstrumentSkinPreset,
    private val pack: ByteArray,
    private val images: Map<String, ByteArray>,
) {
    val byteCount: Int get() = pack.size
    val frameNames: List<String> get() = InstrumentSkinPack.IMAGE_NAMES

    fun previewJpeg(frameName: String): ByteArray = images.getValue(frameName).copyOf()

    internal fun copyPackBytes(): ByteArray = pack.copyOf()

    companion object {
        internal fun fromPack(preset: InstrumentSkinPreset, bytes: ByteArray): InstrumentSkinDraft {
            require(bytes.size <= InstrumentSkinGenerator.TARGET_PACK_BYTES) { "皮肤包超过仪表上限" }
            val pack = bytes.copyOf()
            val files = InstrumentSkinPack.parse(pack)
            return InstrumentSkinDraft(
                preset = preset,
                pack = pack,
                images = InstrumentSkinPack.IMAGE_NAMES.associateWith { files.getValue(it) },
            )
        }
    }
}
