import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity;
import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Mode.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Result.*;
import java.io.*;
import java.util.*;

public class Lab {
    static int checks;
    static void check(boolean x) { if (!x) throw new AssertionError("check "+(checks+1)); checks++; }
    static Packet packet(int i,long expiry) {
        return new Packet(new UUID(0,i),new UUID(1,i),expiry,new byte[512]);
    }
    static OfflineConnectivity node(Mode mode) {
        OfflineConnectivity q=new OfflineConnectivity(); q.setMode(mode); return q;
    }
    static void tests() throws Exception {
        for (Link link:Link.values()) {
            Contact c=new Contact(link,CARRY,true), bad=new Contact(link,CARRY,false);
            OfflineConnectivity a=new OfflineConnectivity(), b=node(CARRY);
            Packet p=packet(1,600);
            check(a.enqueue(p,true,0)==BLOCKED);
            a.setMode(NEARBY_ONLY);
            check(a.enqueue(p,false,0)==BLOCKED);
            check(a.enqueue(p,true,0)==STORED);
            check(!a.canOffer(p,c,false,1));
            check(a.canOffer(p,c,true,1));
            check(!a.canOffer(p,bad,true,1));
            check(!a.canOffer(p,new Contact(link,OFF,true),true,1));
            a.setMode(CARRY);
            check(!a.canOffer(p,c,false,1)); check(a.enqueue(p,true,1)==STORED);
            check(a.canOffer(p,c,false,1));
            check(b.accept(p,bad,false,1)==BLOCKED);
            check(b.accept(p,c,false,1)==STORED);
            check(b.accept(p,c,false,2)==DUPLICATE);
            check(b.accept(packet(1,602),c,false,2)==CONFLICT);
            byte[] state=b.snapshot(2);
            b=restore(state,CARRY,30);
            check(!b.canOffer(p,c,false,30));
            check(b.canOffer(p,c,true,30));
            check(restore(state,OFF,30).size(30)==0);
            check(restore(state,NEARBY_ONLY,30).size(30)==0);
            check(restore(state,CARRY,600).size(600)==0);
            check(b.accept(p,c,true,600)==EXPIRED);
            check(!b.canOffer(p,c,true,600));
            check(a.size(31)==1);
            check(a.retireVerified(p.id) && !a.retireVerified(p.id));
            try { restore(Arrays.copyOf(state,state.length-1),CARRY,30); throw new AssertionError(); }
            catch(IOException ok) { checks++; }
            b=restore(state,CARRY,3); b.setMode(NEARBY_ONLY);
            check(b.size(4)==0);
        }
        OfflineConnectivity q=node(CARRY);
        for(int i=0;i<128;i++) check(q.enqueue(packet(i,100),true,1)==STORED);
        check(q.enqueue(packet(500,100),true,1)==FULL);
        check(q.enqueue(packet(500,200),true,100)==STORED);
        check(q.enqueue(packet(501,100000),true,100)==EXPIRED);
        q.cancel(packet(500,200).id); check(q.size(101)==0);
        try { new Packet(new UUID(0,1),new UUID(0,2),22,new byte[4097]); throw new AssertionError(); }
        catch(IllegalArgumentException ok) { checks++; }
        System.out.println(checks+" policy and snapshot assertions passed");
    }
    // 0 Alice, 1 courier, 2 Bob. Endpoint verification and dedupe are simulated here.
    static class Trial {
        final OfflineConnectivity[] q;
        final Mode mode;
        boolean suppress;
        int delivered=-1, confirmed=-1, duplicates, transfers;
        Trial(Mode m,int ttl) {
            mode=m; q=new OfflineConnectivity[]{node(m),node(m),node(m)};
            q[0].enqueue(packet(1,ttl),true,0);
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
                        q[2].enqueue(packet(2,now+3600),true,now);
                    } else duplicates++;
                } else if(confirmed<0) {
                    confirmed=now;
                    q[0].retireVerified(packet(1,1).id);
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
