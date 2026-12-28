package au.com.whiterabbit.secretsquirrels.transport.secure
import org.junit.Assert.*
import org.junit.Test
class BindingTest {
    private val id="a".repeat(64)
    private fun valid(target:String=id,from:String="#bob",group:String="chat",
                      fp:String="bob-key",member:String?="bob-key",expected:String="chat")=
        ReceiptBinding.matches(target,id,"#bob",expected,from,group,fp,member)
    @Test fun correct(){assertTrue(valid())}
    @Test fun otherMember(){assertFalse(valid(from="#carrier"))}
    @Test fun wrongConversation(){assertFalse(valid(group="another"))}
    @Test fun missingHistory(){assertFalse(valid(group="",expected=""))}
    @Test fun wrongTarget(){assertFalse(valid(target="b".repeat(64)))}
    @Test fun wrongKey(){assertFalse(valid(fp="carrier-key"))}
    @Test fun removedMember(){assertFalse(valid(member=null))}
    @Test fun noEcho(){assertNull(MlsReceipts.decode(("echo3:"+id).toByteArray()))}
    @Test fun receiptRoundtrip(){
        val x=MlsReceipt(MlsReceiptType.DELIVERY,id)
        assertEquals(x,MlsReceipts.decode(MlsReceipts.encode(x.type,id)))
    }
}
