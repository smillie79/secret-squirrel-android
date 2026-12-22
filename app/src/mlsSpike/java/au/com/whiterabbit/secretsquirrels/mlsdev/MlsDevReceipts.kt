package au.com.whiterabbit.secretsquirrels.mlsdev

enum class MlsDevReceiptType {
    DELIVERY,
    READ
}

data class MlsDevReceipt(
    val type: MlsDevReceiptType,
    val envelopeId: String
)

data class MlsDevReceiptEvent(
    val envelopeId: String,
    val type: MlsDevReceiptType,
    val targetEnvelopeId: String
)

/**
 * Authenticated control frames carried inside encrypted MLS application
 * messages. They are never stored as conversation ledger entries. The binary
 * magic prefix (NUL + "SSR" + version) cannot collide with normal lab text.
 */
internal object MlsDevReceipts {
    private val MAGIC = byteArrayOf(0, 'S'.code.toByte(), 'S'.code.toByte(), 'R'.code.toByte(), 1)
    private val HEX_ID = Regex("[0-9a-f]{64}")
    private const val ID_BYTES = 64
    private const val FRAME_BYTES = 5 + 1 + ID_BYTES

    fun encode(type: MlsDevReceiptType, envelopeId: String): ByteArray {
        require(HEX_ID.matches(envelopeId)) { "invalid receipt target id" }
        val id = envelopeId.toByteArray(Charsets.UTF_8)
        require(id.size == ID_BYTES) { "invalid receipt id length" }
        return ByteArray(FRAME_BYTES).also { out ->
            System.arraycopy(MAGIC, 0, out, 0, MAGIC.size)
            out[MAGIC.size] = type.ordinal.toByte()
            System.arraycopy(id, 0, out, MAGIC.size + 1, ID_BYTES)
        }
    }

    fun decode(plaintext: ByteArray): MlsDevReceipt? {
        if (plaintext.size != FRAME_BYTES) return null
        for (i in MAGIC.indices) {
            if (plaintext[i] != MAGIC[i]) return null
        }
        val type = when (plaintext[MAGIC.size].toInt()) {
            0 -> MlsDevReceiptType.DELIVERY
            1 -> MlsDevReceiptType.READ
            else -> return null
        }
        val id = String(plaintext, MAGIC.size + 1, ID_BYTES, Charsets.UTF_8)
        if (!HEX_ID.matches(id)) return null
        return MlsDevReceipt(type, id)
    }
}
