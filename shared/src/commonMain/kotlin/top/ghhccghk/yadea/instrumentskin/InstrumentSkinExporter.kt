package top.ghhccghk.yadea.instrumentskin

interface InstrumentSkinExporter {
    /** Returns false if the destination picker is cancelled. Throws on a write failure. */
    suspend fun saveSkinPack(bytes: ByteArray): Boolean

    companion object {
        const val FILE_NAME = "generated_SKINPACKRES"
    }
}
