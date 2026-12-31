package au.com.whiterabbit.secretsquirrels.transport.secure.carry

/** Where a mailbag is kept while the app is closed. */
interface BagStore {
    fun load(): ByteArray?
    fun save(bag: ByteArray)
    fun delete()
}

/**
 * Joins the encrypted message queue to the mailbag. Links (Bluetooth now, others later)
 * swap parcels through [CarrySession]; the message queue calls [send] and [drainInbound].
 */
class CarryBridge(val bag: Mailbag = Mailbag(), private val store: BagStore? = null,
    val synthetic: Boolean = false, private val permitted: () -> Boolean = { true }) {
    fun allowed(): Boolean = permitted()
    fun checkLink() {
        if (!allowed()) throw java.io.IOException("Local carrying disabled")
    }
    private val inbound = ArrayDeque<CarryParcel>()

    /** Called after everything was wiped, so a running link can stop. */
    @Volatile
    var onCleared: (() -> Unit)? = null

    init {
        val saved = store?.let { runCatching { it.load() }.getOrNull() }
        if (saved != null && bag.restore(saved)) {
            // The app may have closed after a parcel arrived but before it was opened.
            // Opening one twice is harmless: the message queue already ignores repeats.
            inbound.addAll(bag.carriedParcels())
        }
    }

    /** The same message always makes the same parcel, so retries add nothing. */
    @Synchronized
    fun send(
        senderFingerprint: String,
        recipientFingerprint: String,
        ciphertext: ByteArray,
        nowMs: Long
    ): Boolean {
        if (!allowed()) return false
        val today = CarryParcel.dayOf(nowMs)
        if (bag.holdsOwn(ciphertext, today)) return true
        val parcel = CarryParcel.create(senderFingerprint, recipientFingerprint, ciphertext, today)
            ?: return false
        bag.addOwn(parcel)
        save()
        return true
    }

    /** Returns how many of these parcels were new to this phone. */
    @Synchronized
    fun received(parcels: List<CarryParcel>, today: Int): Int {
        if (!allowed()) return 0
        // Storage limits apply to carrying for others. Everything new is still checked for
        // this phone, or copies with a stolen tag could keep its real messages out.
        val fresh = bag.unseen(parcels, today)
        bag.accept(parcels, today)
        if (fresh.isEmpty()) return 0
        synchronized(inbound) {
            inbound.addAll(fresh)
            while (inbound.size > MAX_INBOUND) inbound.removeFirst()
        }
        save()
        return fresh.size
    }

    /** Parcels carried for other people that the relay has not had from this phone yet. */
    fun toHandIn(today: Int): List<CarryParcel> = if (allowed()) bag.toHandIn(today) else emptyList()

    @Synchronized
    fun handedIn(ids: Collection<String>) {
        if (ids.isEmpty()) return
        bag.markHandedIn(ids)
        save()
    }

    fun drainInbound(): List<CarryParcel> = synchronized(inbound) {
        inbound.toList().also { inbound.clear() }
    }

    @Synchronized
    fun clear() {
        bag.clear()
        synchronized(inbound) { inbound.clear() }
        runCatching { store?.delete() }
        onCleared?.invoke()
    }

    private fun save() {
        val target = store ?: return
        // A full disk must not stop a message being passed on.
        runCatching { target.save(bag.encode()) }
    }

    private companion object {
        const val MAX_INBOUND = 500
    }
}
