package au.com.whiterabbit.secretsquirrels.transport.secure.carry

/**
 * Joins the encrypted message queue to the mailbag. The Bluetooth link will call [received]
 * and read [bag]; nothing in the released app creates one of these yet.
 */
class CarryBridge(val bag: Mailbag = Mailbag()) {
    private val inbound = ArrayDeque<CarryParcel>()

    /** The same message always makes the same parcel on a given day, so retries add nothing. */
    fun send(
        senderFingerprint: String,
        recipientFingerprint: String,
        ciphertext: ByteArray,
        nowMs: Long
    ) {
        val today = CarryParcel.dayOf(nowMs)
        val already = bag.parcelsFor(emptySet(), today).any { it.ciphertext.contentEquals(ciphertext) }
        if (already) return
        CarryParcel.create(senderFingerprint, recipientFingerprint, ciphertext, today)
            ?.let { bag.addOwn(it) }
    }

    fun received(parcels: List<CarryParcel>, today: Int) {
        val fresh = bag.accept(parcels, today)
        synchronized(inbound) {
            inbound.addAll(fresh)
            while (inbound.size > MAX_INBOUND) inbound.removeFirst()
        }
    }

    fun drainInbound(): List<CarryParcel> = synchronized(inbound) {
        inbound.toList().also { inbound.clear() }
    }

    fun clear() {
        bag.clear()
        synchronized(inbound) { inbound.clear() }
    }

    private companion object {
        const val MAX_INBOUND = 500
    }
}
