package au.com.whiterabbit.secretsquirrels.mlsdev

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.util.Base64
import android.view.WindowManager
import android.widget.*
import org.json.JSONObject
import java.util.concurrent.Executors

private val worker = Executors.newSingleThreadExecutor()
private fun ByteArray.b64() = Base64.encodeToString(this, Base64.NO_WRAP)
private fun String.bytes64() = Base64.decode(this, Base64.NO_WRAP)

/** One lab pair per epoch. MLS state stays exclusively in MlsDevStore. */
private class PairStore(
    private val privacyScope: PrivacyIndicator.Scope,
    val context: Context,
    val me: String,
    val token: String,
    val readReceipts: Boolean = false
) {
    private val peer = if (me=="#lab-a") "#lab-b" else "#lab-a"
    // Messaging identity epoch: independent of transport credentials/epochs.
    private val identityEpoch = LabConfig.EPOCH
    private val prefix = "torlab_${identityEpoch}_${me.last()}"
    /** Inbound ids included in the last Receive result; still DELIVERED until displayed. */
    @Volatile var presented: List<String> = emptyList()
        private set
    /** Local message-delivery rows shown separately from the transport privacy indicator. */
    @Volatile var lastStatuses: List<MlsDevMessageStatus> = emptyList()
        private set
    private fun open()=MlsDevMessaging(context,me,identityEpoch,prefix+"_key",
        prefix+"_state.bin",prefix+"_out.bin",prefix+"_in.bin",
        deliveryReceiptsEnabled = true, readReceiptsEnabled = readReceipts)
    /** Call only after the Receive result is on screen. Local only; no network. */
    fun markPresentedRead() {
        val ids=presented
        if(ids.isEmpty()) return
        val session=open()
        try {
            ids.forEach { session.markRead(it) }
            runCatching { lastStatuses=session.messageStatuses() }
        } finally { session.close() }
    }
    /** [onMessages] gets received text once it is durably saved, before any slow relay ACKs. */
    fun run(op:String, fingerprint:String, message:String, ticket:Route.Ticket, wire:PersistentWire,
            onMessages:(String)->Unit):String {
        val opStartedAt=LabTiming.now()
        val mode=ticket.mode.name
        ticket.check(mode)
        fun request(action:String, body:JSONObject=JSONObject())=
            privacyScope.observe(ticket) {
                wire.call(ticket,token,me,action,body,"epoch:$identityEpoch")
            }
        val session=open()
        try {
            val id=session.identity()
            fun summary():String {
                val q=session.outboxEnvelopes()
                val pending=session.messageStatuses().count {
                    it.direction==MlsDevMessageDirection.INBOUND && it.state==MlsDevDeliveryState.DELIVERED
                }
                return "$me • verify this on the other device\n${id.fingerprint}\n"+
                    "Queued: ${q.size} • next route: ${q.firstOrNull()?.route ?: "none"} • undisplayed delivered: $pending"
            }
            fun flush():String {
                val flushStart=LabTiming.now()
                var n=0
                for(item in session.outboxEnvelopes()) {
                    if(item.route!=mode) return "Stopped. Next envelope requires ${item.route}.\n"+summary()
                    ticket.check(item.route)
                    check(item.from==me && item.to==peer && item.identityEpoch==identityEpoch)
                    val result=request("send",JSONObject().put("kind",item.kind)
                        .put("ciphertext_b64",item.ciphertext.b64()))
                    val relayId=result.getString("id")
                    check(relayId.matches(Regex("[0-9a-f]{32}")))
                    val ackStart=LabTiming.now()
                    check(session.ackOutbox(item.id, relayId))
                    LabTiming.record(me, "local_ack_persist", LabTiming.elapsedMs(ackStart), "flush", mode, me,
                        JSONObject().put("kind",item.kind))
                    n++
                }
                LabTiming.record(me, "flush_total", LabTiming.elapsedMs(flushStart), "flush", mode, me,
                    JSONObject().put("accepted",n))
                return "Relay accepted $n (state: relay accepted; delivery not yet confirmed).\n"+summary()
            }
            val valid=fingerprint.matches(Regex("[a-f0-9]{64}"))
            when(op) {
                "Show test identity" -> return summary()
                "Check route" -> { request("health"); return "Relay reached via $mode\n"+summary() }
                "Retry queue" -> return flush()
                "Publish B key" -> {
                    check(me=="#lab-b" && session.outboxEnvelopes().isEmpty())
                    request("publish",JSONObject().put("identity_fingerprint",id.fingerprint)
                        .put("key_package_b64",session.createKeyPackage().b64()))
                }
                "Pair A with B" -> {
                    check(me=="#lab-a" && valid && session.outboxEnvelopes().isEmpty())
                    check(runCatching { session.snapshot() }.isFailure)
                    val pkg=request("take")
                    check(pkg.getString("identity_fingerprint")==fingerprint && pkg.getString("handle")==peer)
                    val start=session.createGroup(pkg.getString("key_package_b64").bytes64(),peer,fingerprint)
                    session.queueOutgoing(peer,MlsDevEnvelope.KIND_WELCOME,start.welcome,id.fingerprint,mode)
                    return flush()
                }
                "Queue text","Send text" -> {
                    val plain=message.toByteArray()
                    val plaintextBytes=plain.size
                    check(message.isNotBlank() && plain.size<=4096 && session.outboxEnvelopes().size<50)
                    val encryptStart=LabTiming.now()
                    try { session.encryptAndQueue(peer,plain,mode) } finally {
                        plain.fill(0)
                        LabTiming.record(me, "local_encrypt_persist", LabTiming.elapsedMs(encryptStart), op, mode, me,
                            JSONObject().put("bytes",plaintextBytes))
                    }
                    if(op=="Queue text") return "Queued via $mode.\n"+summary()
                    return try { flush() } catch (_:Exception) { "Send unconfirmed. Check queue before retry.\n"+summary() }
                }
                "Receive" -> {
                    val receiveStartedAt=LabTiming.now()
                    val rows=request("inbox").getJSONArray("envelopes")
                    val incoming=ArrayList<MlsDevEnvelope>()
                    val receipts=ArrayList<String>()
                    for(i in 0 until rows.length()) {
                        val row=rows.getJSONObject(i)
                        val kind=row.getString("kind")
                        val welcome=kind==MlsDevEnvelope.KIND_WELCOME
                        require(row.getString("sender")==peer && (welcome || kind==MlsDevEnvelope.KIND_APPLICATION))
                        if(welcome && (!valid || me!="#lab-b")) return "Enter A’s verified fingerprint first."
                        receipts.add(row.getString("id"))
                        incoming.add(MlsDevEnvelope.create(peer,me,kind,
                            row.getString("ciphertext_b64").bytes64(),identityEpoch,if(welcome) fingerprint else "").copy(route=mode))
                    }
                    val decryptStart=LabTiming.now()
                    session.receive(incoming)
                    val result=session.drainInbox()
                    val decryptDoneAt=LabTiming.now()
                    val receiveCounts=JSONObject().put("messages",result.messages.size)
                        .put("receipts",result.receipts.size).put("joined",result.joinedGroups.size)
                        .put("rejected",result.rejected.size)
                    LabTiming.record(me, "recipient_decrypt_persist", (decryptDoneAt-decryptStart)/1_000_000.0, "Receive", mode, me, receiveCounts)
                    LabTiming.record(me, "recipient_retrieval_decrypt_total", (decryptDoneAt-receiveStartedAt)/1_000_000.0, "Receive", mode, me, receiveCounts)
                    if(result.receipts.isNotEmpty()) {
                        LabTiming.record(me, "receipt_return_fetch", (decryptDoneAt-receiveStartedAt)/1_000_000.0, "Receive", mode, me,
                            JSONObject().put("receipts",result.receipts.size))
                    }
                    // Everything below is already in the encrypted ledger, so show it now.
                    // Recover received-but-undisplayed messages from the ledger and
                    // show each envelope id at most once.
                    val shown=LinkedHashMap<String,MlsDevMessaging.DecryptedMessage>()
                    result.messages.forEach { shown[it.envelopeId]=it }
                    session.pendingInbound().forEach {
                        if (!shown.containsKey(it.envelopeId)) shown[it.envelopeId]=it else it.plaintext.fill(0)
                    }
                    val lines=shown.values.joinToString("\n") {
                        try { String(it.plaintext,Charsets.UTF_8) } finally { it.plaintext.fill(0) }
                    }
                    // Not READ yet: the screen may already be gone. The activity
                    // marks these only after it has actually shown the text.
                    presented=shown.keys.toList()
                    if(presented.isNotEmpty())
                        onMessages("Received ${presented.size}. Saved on this phone. Confirming with the relay…\n"+lines)
                    // Never acknowledge rejected or unrecognised items. Acknowledged
                    // only after the encrypted durable ledger commit inside drainInbox.
                    val accepted=(result.messages.map { it.envelopeId }+result.alreadyDelivered+result.receipts.map { it.envelopeId }).toSet()
                    var pending=0
                    val ackStartedAt=LabTiming.now()
                    for((i,item) in incoming.withIndex()) {
                        if(item.id !in accepted && !(item.kind==MlsDevEnvelope.KIND_WELCOME &&
                            result.joinedGroups.isNotEmpty() && result.rejected.none { it.envelopeId==item.id })) continue
                        try { check(request("ack",JSONObject().put("id",receipts[i])).getBoolean("acked")) }
                        catch (_:Exception) { pending++ }
                    }
                    if(incoming.isNotEmpty()) {
                        LabTiming.record(me, "ack_requests_total", LabTiming.elapsedMs(ackStartedAt), "Receive", mode, me,
                            JSONObject().put("pending",pending))
                    }
                    // Send any encrypted delivery receipts queued by drainInbox, and any
                    // optional read receipts left from earlier display, on this route.
                    val receiptFlush=if(session.outboxEnvelopes().isNotEmpty()) {
                        val receiptFlushStart=LabTiming.now()
                        val flushed=runCatching { flush() }.getOrElse { "Receipts queued; use Retry queue." }
                        LabTiming.record(me, "receipt_flush_total", LabTiming.elapsedMs(receiptFlushStart), "Receive", mode, me)
                        flushed
                    } else ""
                    return "Joined ${result.joinedGroups.size} • received ${result.messages.size} • already delivered ${result.alreadyDelivered.size} • receipts ${result.receipts.size} • rejected ${result.rejected.size} • unconfirmed ACKs $pending\n"+lines+
                        (if(receiptFlush.isNotEmpty()) "\n"+receiptFlush else "")
                }
                else -> error("Unexpected operation")
            }
            return "Request complete.\n"+summary()
        } finally {
            runCatching { lastStatuses=session.messageStatuses() }
            LabTiming.record(me, "op_total", LabTiming.elapsedMs(opStartedAt), op, mode, me)
            session.close()
        }
    }
}

class TextLab : Activity() {
    private val privacyBar by lazy { PrivacyIndicator(this) }
    private lateinit var credential: EditText
    private lateinit var msg: EditText
    private val route=Route()
    private val wire=PersistentWire()
    private lateinit var status:TextView
    private lateinit var mode:TextView
    private lateinit var delivery:TextView
    private var generation=0
    private var busy=false
    private fun reset() {
        generation++
        route.selectTor()
        wire.cancel()
        privacyBar.routeSelected(false)
        mode.text="Tor only • Orbot SOCKS on 127.0.0.1:${LabConfig.SOCKS}"
        status.text="Tap Show test identity to check queued state."
        if(::delivery.isInitialized)
            delivery.text="No message status loaded for this session. Run Show test identity or Receive to refresh."
    }
    override fun onPause() { privacyBar.pause(); reset(); credential.text.clear(); msg.text.clear(); super.onPause() }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val col=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(40,88,40,100) }
        setContentView(ScrollView(this).apply { addView(col) })
        privacyBar.attach()
        fun label(s:String)=TextView(this).apply { text=s; textSize=16f; col.addView(this) }
        fun button(s:String, action:()->Unit) {
            col.addView(Button(this).apply { text=s; isAllCaps=false; setOnClickListener { action() } })
        }
        label("Secret Squirrel   /   Text lab").textSize=24f
        label("Development only. Use synthetic data. This screen covers test texts and keys only. No background delivery. Other features keep their existing routes.")
        label("Tor and direct use separate transport credentials, epochs and connection pools. They keep the same verified messaging identity; separate credentials do not guarantee unlinkability if the same mailbox, identity or traffic patterns are exposed on both routes.")
        label("Strict route affinity: both phones must use the same route. A message stays on the route it was sent on and is not visible on the other route. For the first two-phone test keep both phones on Tor. Do not switch routes mid-conversation: older messages left on the other route can become undecryptable after newer group traffic; messages are not migrated between routes. Automatic delivery receipts also consume the same five-message ratchet window. States: queued → relay accepted → delivered (durably stored) → read.")
        mode=label("")
        status=label("").apply { setTextIsSelectable(true) }
        label("Message delivery • what happened to each message").textSize=18f
        delivery=label("").apply { setTextIsSelectable(true) }
        reset()
        button("Use Tor only") { reset(); credential.text.clear() }
        button("Allow direct WSS…") {
            AlertDialog.Builder(this).setTitle("Expose this connection’s IP?")
                .setMessage("Direct WSS uses a separate transport credential and epoch, but keeps the same messaging identity. The relay and network observers can see your IP and may still link it to your identity, mailbox contents or traffic patterns. Direct access ends when you leave this screen. Tor-queued messages stay on Tor. Do not switch routes mid-conversation for the first two-phone test: older messages on the other route can become undecryptable after newer group traffic. Enter your direct token; Tor tokens are rejected on direct.")
                .setNegativeButton("Keep Tor only",null)
                .setPositiveButton("Use direct WSS") { _,_ ->
                    reset(); credential.text.clear(); route.confirmDirect()
                    privacyBar.routeSelected(true)
                    mode.text="Direct WSS • relay can see IP • enter direct token"
                }.show()
        }
        button("Assistance lab (test only)…") {
            startActivity(android.content.Intent(this, au.com.whiterabbit.secretsquirrels.mlsdev.assist.AssistLabActivity::class.java))
        }
        button("Safety & privacy information…") {
            startActivity(android.content.Intent(this, au.com.whiterabbit.secretsquirrels.mlsdev.transparency.TransparencyActivity::class.java))
        }
        val role=CheckBox(this).apply { text="This phone is B (unchecked = A)"; col.addView(this) }
        val readReceipts=CheckBox(this).apply {
            text="Optional encrypted read receipts (off by default; sent on next Receive/Retry)"
            isChecked=false
            col.addView(this)
        }
        fun field(prompt:String)=EditText(this).apply {
            hint=prompt; isSaveEnabled=false; inputType=android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            col.addView(this)
        }
        credential=field("Temporary token for the current route (Tor or direct)").apply {
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        credential.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { privacyBar.clear() }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        val fp=field("Other phone’s 64-character fingerprint")
        msg=field("Test text • up to 4096 bytes")
        role.setOnCheckedChangeListener { _,_-> reset(); credential.text.clear(); fp.text.clear(); msg.text.clear() }
        for(op in listOf("Show test identity","Check route","Publish B key","Pair A with B","Receive","Queue text","Send text","Retry queue")) {
            button(op) {
                if(!busy) {
                    busy=true
                    val ticket=route.ticket()
                    val token=credential.text.toString().trim()
                    val v=generation
                    val who=if(role.isChecked) "#lab-b" else "#lab-a"
                    val f=fp.text.toString().trim()
                    val text=msg.text.toString()
                    val rr=readReceipts.isChecked
                    val privacyScope=privacyBar.scope()
                    status.text="Working via ${ticket.mode}…"
                    worker.execute {
                        val store=PairStore(privacyScope,applicationContext,who,token,rr)
                        var displayed=false // main thread only
                        val result=runCatching {
                            store.run(op,f,text,ticket,wire) { received ->
                                runOnUiThread {
                                    if(v==generation && !isDestroyed) {
                                        displayed=true
                                        status.text=received
                                        // Queued on the single worker: runs after this Receive's ACKs and
                                        // before any later tap, even if the user leaves meanwhile.
                                        // If it fails, the message is shown again rather than lost.
                                        worker.execute {
                                            runCatching { store.markPresentedRead() }
                                            runOnUiThread {
                                                if(v==generation && !isDestroyed)
                                                    delivery.text=deliveryStatusText(store.lastStatuses)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        runOnUiThread {
                            busy=false
                            if(v==generation && !isDestroyed) {
                                // Never replace received text already on screen with an error.
                                if(result.isFailure && displayed)
                                    status.append("\nCould not finish confirming with the relay. These messages are saved. Tap Receive to retry.")
                                else
                                    status.text=result.getOrElse { "Could not confirm. Check role, token, fingerprint and network. Show test identity before retrying. No automatic route change." }
                                delivery.text=deliveryStatusText(store.lastStatuses)
                                if(result.isSuccess && op in listOf("Queue text","Send text") && msg.text.toString()==text) msg.text.clear()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun deliveryStatusText(statuses: List<MlsDevMessageStatus>): String {
        if (statuses.isEmpty())
            return "No message records for this session yet. Delivery status is separate from the transport indicator above."
        fun tag(state: MlsDevDeliveryState) = when (state) {
            MlsDevDeliveryState.QUEUED -> "○ queued"
            MlsDevDeliveryState.RELAY_ACCEPTED -> "◐ relay accepted"
            MlsDevDeliveryState.DELIVERED -> "● delivered"
            MlsDevDeliveryState.READ -> "✓ read"
        }
        val counts = MlsDevDeliveryState.values().joinToString("  ·  ") {
            "${tag(it)} ${statuses.count { row -> row.state == it }}"
        }
        val rows = statuses.mapIndexed { index, row ->
            val direction = if (row.direction == MlsDevMessageDirection.OUTBOUND) "sent" else "received"
            val number = (index + 1).toString().padStart(2, '0')
            "$number  $direction via ${row.route}  —  ${tag(row.state)}"
        }.joinToString("\n")
        return "Summary: $counts\n$rows"
    }
}
