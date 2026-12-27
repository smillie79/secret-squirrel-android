package au.com.whiterabbit.secretsquirrels.carry

import android.content.Context
import au.com.whiterabbit.secretsquirrels.transport.secure.*
import android.widget.*
import java.io.*
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryHub
import au.com.whiterabbit.secretsquirrels.messaging.SecureBackgroundSync

internal class FieldEnvironment(context: Context) {
    private val app = context.applicationContext
    val bridge = requireNotNull(CarryHub.bridge(app))
    val synthetic = false
    fun storageStatus()=""
    fun received() { Thread { SecureBackgroundSync.syncAndNotify(app) }.start() }
    private lateinit var picker: Spinner
    private lateinit var me: String
    private lateinit var peers: Array<String>
    private lateinit var pins: Array<String>
    fun picker(a:android.app.Activity,v:LinearLayout) {
        me=requireNotNull(a.intent.getStringExtra("me")).lowercase()
        peers=a.intent.getStringArrayExtra("peers") ?: emptyArray()
        pins=a.intent.getStringArrayExtra("pins") ?: emptyArray()
        picker=Spinner(a)
        picker.adapter=ArrayAdapter(a,android.R.layout.simple_spinner_dropdown_item,
            listOf("Select approved friend")+peers.toList())
        v.addView(picker)
    }
    fun pairing():(java.net.Socket,Boolean)->Unit {
        val i=picker.selectedItemPosition-1
        require(i in peers.indices && i in pins.indices)
        val peer=peers[i].lowercase()
        val pin=pins[i].lowercase()
        require(peer!=me && peer.matches(Regex("#[a-z0-9]{4,32}")))
        return { socket,client ->
            val input=DataInputStream(socket.getInputStream())
            val out=DataOutputStream(socket.getOutputStream())
            val transport=SecureTextTransport.implementation
            fun <T> session(block:(MlsMessaging)->T):T {
                bridge.checkLink()
                check(!socket.isClosed)
                return transport.localSession(app,me){s->
                    require(s.directGroupIdsFor(peer).isEmpty()){"Existing chat"}
                    require(s.listGroups().size<SecureGroupStore.MAX_GROUPS)
                    block(s)
                }
            }
            if(client){
                val offer=session { s->PairWire.Packet(me,peer,s.identity().fingerprint,s.createKeyPackage()) }
                PairWire.write(out,offer)
                val welcome=PairWire.read(input,me,peer,pin)
                session { s->
                    require(s.identity().fingerprint==offer.fingerprint)
                    s.receive(listOf(MlsEnvelope.create(peer,me,MlsEnvelope.KIND_WELCOME,welcome.body,
                        SecureTextTransportImpl.IDENTITY_EPOCH,welcome.fingerprint)))
                    val drained=s.drainInbox()
                    check(drained.joinedGroups.isNotEmpty() && s.directGroupIdFor(peer,welcome.fingerprint)!=null)
                }
                out.writeByte(1);out.flush()
            } else {
                val offer=PairWire.read(input,me,peer,pin)
                val welcome=session { s->
                    val start=s.createGroup(offer.body,peer,offer.fingerprint)
                    PairWire.Packet(me,peer,s.identity().fingerprint,start.welcome)
                }
                PairWire.write(out,welcome)
                check(input.read()==1)
            }
            received()
        }
    }
}
