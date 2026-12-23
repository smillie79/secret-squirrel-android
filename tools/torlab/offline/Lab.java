import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity;
import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Mode.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Result.*;
import java.io.*;
import java.util.*;

public class Lab {
    static int checks;
    static void check(boolean x) { if (!x) throw new AssertionError("check "+(checks+1)); checks++; }
    static Packet packet(int i,long expiry,Mode consent) {
        return new Packet(new UUID(0,i),new UUID(1,i),consent,expiry,new byte[512]);
    }
    static OfflineConnectivity node(Mode mode) {
        OfflineConnectivity q=new OfflineConnectivity(); q.setMode(mode); return q;
    }
    static OfflineConnectivity queueForMode(Mode mode) {
        OfflineConnectivity q=new OfflineConnectivity();
        if(mode!=OFF) q.setMode(mode);
        if(mode==NEARBY_ONLY) check(q.enqueue(packet(10,600,NEARBY_ONLY),true,1)==STORED);
        if(mode==CARRY) {
            check(q.enqueue(packet(10,600,CARRY),true,1)==STORED);
            check(q.accept(packet(11,600,CARRY),new Contact(Link.LAN,CARRY,true),false,1)==STORED);
        }
        return q;
    }
    static byte[] malformedCargoSnapshot() throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        DataOutputStream d=new DataOutputStream(out);
        d.writeInt(SNAPSHOT_VERSION);
        d.writeByte(CARRY.ordinal());
        d.writeInt(1);
        d.writeByte(0); // cargo
        d.writeByte(NEARBY_ONLY.ordinal()); // illegal cargo consent
        d.writeLong(0); d.writeLong(1);
        d.writeLong(1); d.writeLong(2);
        d.writeLong(600); d.writeInt(1); d.writeByte(7);
        return out.toByteArray();
    }
    static void tests() throws Exception {
        for (Link link:Link.values()) {
            Contact c=new Contact(link,CARRY,true), bad=new Contact(link,CARRY,false);
            OfflineConnectivity a=new OfflineConnectivity(), b=node(CARRY);
            Packet near=packet(1,600,NEARBY_ONLY), carry=packet(1,600,CARRY);
            check(a.mode()==OFF);
            check(a.enqueue(near,true,0)==BLOCKED);
            check(a.enqueue(carry,true,0)==BLOCKED);
            a.setMode(NEARBY_ONLY);
            check(a.enqueue(near,false,0)==BLOCKED);
            check(a.enqueue(carry,true,0)==BLOCKED); // consent/mode mismatch
            check(a.enqueue(near,true,0)==STORED);
            check(!a.canOffer(near,c,false,1));
            check(a.canOffer(near,c,true,1));
            check(!a.canOffer(near,bad,true,1));
            check(!a.canOffer(near,new Contact(link,OFF,true),true,1));
            a.setMode(CARRY);
            check(a.size(1)==0); // live widening clears nearby copies
            check(!a.canOffer(near,c,false,1));
            check(a.enqueue(near,true,1)==BLOCKED); // stale nearby packet needs renewed consent
            check(a.enqueue(carry,true,1)==STORED);
            check(a.canOffer(carry,c,false,1));
            check(b.accept(carry,bad,false,1)==BLOCKED);
            check(b.accept(near,c,false,1)==BLOCKED); // cargo requires CARRY consent
            check(b.accept(carry,c,false,1)==STORED);
            check(b.accept(carry,c,false,2)==DUPLICATE);
            check(b.accept(packet(1,602,CARRY),c,false,2)==CONFLICT);
            byte[] state=b.snapshot(2);
            DataInputStream ver=new DataInputStream(new ByteArrayInputStream(state));
            check(ver.readInt()==SNAPSHOT_VERSION);
            b=restore(state,CARRY,30);
            check(!b.canOffer(carry,c,false,30));
            check(b.canOffer(carry,c,true,30));
            check(restore(state,OFF,30).size(30)==0);
            check(restore(state,NEARBY_ONLY,30).size(30)==0);
            check(restore(state,CARRY,600).size(600)==0);
            check(b.accept(carry,c,true,600)==EXPIRED);
            check(!b.canOffer(carry,c,true,600));
            check(a.size(31)==1);
            check(a.retireVerified(carry.id) && !a.retireVerified(carry.id));
            try { restore(Arrays.copyOf(state,state.length-1),CARRY,30); throw new AssertionError(); }
            catch(IOException ok) { checks++; }
            b=restore(state,CARRY,3); b.setMode(NEARBY_ONLY);
            check(b.size(4)==0);
        }
        // Every origin/target mode transition across a snapshot/restart.
        Contact carryPeer=new Contact(Link.LAN,CARRY,true);
        for (Mode originMode:Mode.values()) {
            for (Mode targetMode:Mode.values()) {
                OfflineConnectivity origin=queueForMode(originMode);
                byte[] snap=origin.snapshot(2);
                OfflineConnectivity restored=restore(snap,targetMode,3);
                if (targetMode==OFF || originMode==OFF) {
                    check(restored.size(3)==0);
                    continue;
                }
                if (targetMode==NEARBY_ONLY) {
                    Packet own=originMode==NEARBY_ONLY?packet(10,600,NEARBY_ONLY):packet(10,600,CARRY);
                    check(restored.size(3)==1); // own kept; cargo not carried under narrower mode
                    check(restored.canOffer(own,carryPeer,true,3));
                    check(!restored.canOffer(own,carryPeer,false,3));
                    continue;
                }
                // target CARRY
                if (originMode==NEARBY_ONLY) {
                    Packet near=packet(10,600,NEARBY_ONLY);
                    check(restored.size(3)==1);
                    check(restored.alreadyQueued(near,3));
                    check(!restored.canOffer(near,carryPeer,false,3)); // never widen on restore
                    check(restored.canOffer(near,carryPeer,true,3));
                    byte[] recarry=restored.snapshot(3);
                    OfflineConnectivity again=restore(recarry,CARRY,4);
                    check(!again.canOffer(near,carryPeer,false,4)); // re-snapshot preserves restriction
                    check(!again.renewForCarry(near.id,false,4));
                    check(again.renewForCarry(near.id,true,4));
                    Packet renewed=near.withConsent(CARRY);
                    check(again.canOffer(renewed,carryPeer,false,4));
                    byte[] renewedSnap=again.snapshot(5);
                    check(restore(renewedSnap,CARRY,6).canOffer(renewed,carryPeer,false,6));
                } else { // CARRY origin
                    Packet own=packet(10,600,CARRY), cargo=packet(11,600,CARRY);
                    check(restored.size(3)==2);
                    check(restored.alreadyQueued(own,3));
                    check(restored.alreadyQueued(cargo,3));
                    check(restored.canOffer(own,carryPeer,false,3));
                    check(!restored.canOffer(cargo,carryPeer,false,3));
                    check(restored.canOffer(cargo,carryPeer,true,3));
                }
            }
        }
        // Live mode transition matrix keeps the same no-widening policy.
        for (Mode from:Mode.values()) {
            for (Mode to:Mode.values()) {
                OfflineConnectivity q=queueForMode(from);
                q.setMode(to);
                if (to==OFF) check(q.size(2)==0);
                else if (from==NEARBY_ONLY && to==CARRY) check(q.size(2)==0);
                else if (to==NEARBY_ONLY) check(q.size(2)==(from==OFF?0:1));
                else check(q.size(2)==(from==OFF?0:(from==CARRY?2:0)));
            }
        }
        // Limits, expiry, size and consent validation.
        OfflineConnectivity q=node(CARRY);
        for(int i=0;i<128;i++) check(q.enqueue(packet(i,100,CARRY),true,1)==STORED);
        check(q.enqueue(packet(500,100,CARRY),true,1)==FULL);
        check(q.enqueue(packet(500,200,CARRY),true,100)==STORED);
        check(q.enqueue(packet(501,100000,CARRY),true,100)==EXPIRED);
        q.cancel(packet(500,200,CARRY).id); check(q.size(101)==0);
        try { new Packet(new UUID(0,1),new UUID(0,2),CARRY,22,new byte[4097]); throw new AssertionError(); }
        catch(IllegalArgumentException ok) { checks++; }
        try { new Packet(new UUID(0,1),new UUID(0,2),OFF,22,new byte[1]); throw new AssertionError(); }
        catch(IllegalArgumentException ok) { checks++; }
        Packet base=packet(50,600,NEARBY_ONLY);
        check(base.withConsent(CARRY).consent==CARRY && base.consent==NEARBY_ONLY);
        try { base.withConsent(OFF); throw new AssertionError(); }
        catch(IllegalArgumentException ok) { checks++; }
        // Explicit renewed consent gating.
        OfflineConnectivity nearby=node(NEARBY_ONLY);
        Packet near=packet(40,600,NEARBY_ONLY);
        check(nearby.enqueue(near,true,1)==STORED);
        check(!nearby.renewForCarry(near.id,true,2)); // not in CARRY mode
        OfflineConnectivity restored=restore(nearby.snapshot(2),CARRY,3);
        check(!restored.renewForCarry(near.id,false,4));
        check(restored.renewForCarry(near.id,true,4));
        check(!restored.renewForCarry(near.id,true,5));
        check(!restored.renewForCarry(UUID.randomUUID(),true,5));
        // Courier cleanup only through verified delivery receipt handling.
        OfflineConnectivity courier=node(CARRY);
        Packet cargo=packet(30,600,CARRY);
        check(courier.accept(cargo,carryPeer,false,1)==STORED);
        check(courier.canOffer(cargo,carryPeer,true,2));
        check(courier.retireVerified(cargo.id));
        check(courier.size(2)==0);
        check(!courier.retireVerified(cargo.id));
        OfflineConnectivity origin=node(CARRY);
        Packet own=packet(31,600,CARRY);
        check(origin.enqueue(own,true,1)==STORED);
        check(origin.retireVerified(own.id));
        check(origin.size(2)==0);
        check(!origin.retireVerified(null));
        // Version 1 snapshots and malformed cargo consent fail closed.
        byte[] v1=new byte[]{0x53,0x43,0x4f,0x31,0,0,0,0};
        try { restore(v1,CARRY,1); throw new AssertionError(); }
        catch(IOException ok) { checks++; }
        try { restore(malformedCargoSnapshot(),CARRY,1); throw new AssertionError(); }
        catch(IOException ok) { checks++; }
        System.out.println(checks+" policy and snapshot assertions passed");
    }
    // 0 Alice, 1 courier, 2 Bob. Endpoint verification and dedupe are simulated here.
    static class Trial {
        final OfflineConnectivity[] q;
        final Mode mode;
        final Mode consent;
        boolean suppress;
        int delivered=-1, confirmed=-1, duplicates, transfers;
        Trial(Mode m,int ttl) {
            mode=m; consent=(m==CARRY?CARRY:NEARBY_ONLY);
            q=new OfflineConnectivity[]{node(m),node(m),node(m)};
            q[0].enqueue(packet(1,ttl,consent),true,0);
        }
        void contact(int from,int to,int now,Link link) {
            Contact c=new Contact(link,mode,true);
            for(Packet p:q[from].pending(now)) {
                boolean data=p.id.getLeastSignificantBits()==1;
                boolean target=(data?2:0)==to;
                if(!q[from].canOffer(p,c,target,now)) continue;
                if(suppress && q[to].alreadyQueued(p,now)) continue;
                if(suppress && target && (data ? delivered>=0 : confirmed>=0)) continue;
                transfers++;
                Result r=q[to].accept(p,c,target,now);
                if(r!=ENDPOINT) continue;
                if(data) {
                    if(delivered<0) {
                        delivered=now;
                        q[2].enqueue(packet(2,now+3600,consent),true,now);
                    } else duplicates++;
                } else if(confirmed<0) {
                    confirmed=now;
                    q[0].retireVerified(new UUID(0,1));
                }
            }
        }
    }
    public static void main(String[] args) throws Exception {
        tests();
        Trial t=new Trial(CARRY,3600);
        t.contact(0,1,10,Link.BLUETOOTH);
        t.q[1]=restore(t.q[1].snapshot(11),CARRY,12);
        t.contact(1,2,500,Link.LAN);
        t.contact(1,2,505,Link.LAN);
        if(t.delivered!=500 || t.confirmed!=-1 || t.duplicates!=1) throw new AssertionError();
        t.contact(2,1,510,Link.LAN); t.contact(1,0,900,Link.BLUETOOTH);
        if(t.confirmed!=900 || t.q[0].size(901)!=0) throw new AssertionError();
        System.out.println("Separate contacts: Bob received at 500s, Alice confirmed at 900s. Courier restart and replay passed.");
        Random rng=new Random(731);
        try(PrintWriter out=new PrintWriter("data/trials.csv");
            PrintWriter log=new PrintWriter("data/contacts.csv")) {
            out.println("pair_chance_percent,trial,mode,bob_seconds,alice_confirm_seconds,duplicate_data_arrivals,packet_transfers");
            log.println("pair_chance_percent,trial,seconds,first_node,second_node,link,forward_ok,reverse_ok");
            for(int prob:new int[]{1,5,15}) {
                int[] d=new int[3],a=new int[3],x=new int[3],dup=new int[3];
                for(int i=0;i<1000;i++) {
                    Trial[] modes={new Trial(NEARBY_ONLY,3600),new Trial(CARRY,3600),new Trial(CARRY,3600)};
                    modes[0].suppress=true; modes[2].suppress=true;
                    for(int minute=1;minute<=60;minute++) {
                        for(int j=0;j<3;j++) {
                            if(rng.nextInt(100)>=prob) continue;
                            int k=(j+1)%3;
                            Link l=Link.values()[rng.nextInt(4)];
                            boolean ok=rng.nextInt(10)!=0, back=ok && rng.nextInt(5)!=0;
                            int u=j==2?k:j, v=j==2?j:k;
                            log.println(prob+","+i+","+60*minute+","+u+","+v+","+l+","+ok+","+back);
                            if(ok) for(Trial m:modes) {
                                // Permit immediate return of a newly generated receipt, in either direction.
                                m.contact(u,v,minute*60,l); if(back) m.contact(v,u,minute*60,l);
                            }
                        }
                    }
                    for(int h=0;h<3;h++) {
                        Trial m=modes[h];
                        if(m.confirmed>=0 && (m.delivered<0 || m.confirmed<m.delivered)) throw new AssertionError();
                        if(m.delivered>=0) d[h]++;
                        if(m.confirmed>=0) a[h]++;
                        x[h]+=m.transfers; dup[h]+=m.duplicates;
                        out.println(prob+","+i+","+(h==2?"CARRY_SKIP_KNOWN":m.mode)+","+m.delivered+","+m.confirmed+","+m.duplicates+","+m.transfers);
                    }
                }
                for(int h=0;h<3;h++) System.out.println(prob+"% "+(h==0?"direct":h==1?"carry":"carry_skip_known")+" delivered="+d[h]+" confirmed="+a[h]+" transfers="+x[h]+" duplicate arrivals="+dup[h]);
            }
        }
    }
}
