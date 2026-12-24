package au.com.whiterabbit.secretsquirrels.mlsdev.assist;
import java.util.*;
import java.io.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.assist.Assist.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.assist.Fanout.State.*;
class Lab {
 static int checks;
 static void ok(boolean b){if(!b)throw new AssertionError("check "+checks);checks++;}
 interface Try { void run() throws Exception;}
 static void reject(Try t)throws Exception{try{t.run();throw new AssertionError("accepted");}catch(IllegalArgumentException|IOException e){checks++;}}
 static boolean motion(Motion m,boolean hit,boolean rest){
    boolean yes=false;
    for(int i=0;i<140;i++)yes|=m.sample(i*50,i<4?2:i==4&&hit?30:rest?9.8:16);
    return yes;
 }
 public static void main(String[] args)throws Exception{
    long t=1800000000;
    Fix pt=new Fix(-27.4698,153.0251,12,t-20);
    try(PrintWriter out=new PrintWriter(args[0])){
      for(Kind k:Kind.values())for(int mask=0;mask<8;mask++){
        if(k==Kind.PICKUP && mask!=3)continue;
        boolean pick=k==Kind.PICKUP;
        Alert a=new Alert(k,pick?0:2,pick?0:3,(mask&1)!=0,42,t,(mask&2)!=0?pt:null,(mask&4)!=0?"+61400000000":"");
        byte[] b=a.encode();
        ok(b.length==16+((mask&2)!=0?14:0)+((mask&4)!=0?8:0));
        ok(Arrays.equals(decode(b).encode(),b));
        reject(()->decode(Arrays.copyOf(b,b.length-1)));
        reject(()->decode(Arrays.copyOf(b,b.length+1)));
        out.print(k+" "+mask+" ");for(byte v:b)out.printf("%02x",v);out.println();
      }
    }
    reject(()->new Fix(91,0,1,t));reject(()->new Fix(0,Double.NaN,1,t));
    reject(()->new Alert(Kind.PICKUP,0,0,false,42,t,pt,""));
    reject(()->new Alert(Kind.SOS,1,0,true,42,t+101,pt,""));
    ok(fit(211,17,228)==Fit.FITS && fit(211,17,227)==Fit.WAIT);
    ok(fit(211,17,0)==Fit.UNKNOWN && fit(4097,0,9000)==Fit.OVER_CAP);
    for(int mask=0;mask<8;mask++){
        boolean fall=(mask&1)!=0,manual=(mask&2)!=0,automatic=(mask&4)!=0;
        Flow x=new Flow();x.begin(fall,true,manual,automatic,true,0);
        ok(!x.answer("television",2));x.tick(59999);ok(!x.ready());
        x.tick(60000);ok(x.state()==((fall?automatic:manual)?Stage.UNCONFIRMED:Stage.TIMED_OUT));
        Flow y=new Flow();y.begin(fall,true,manual,automatic,true,0);y.cancel();y.tick(90000);ok(y.state()==Stage.CANCELLED);
    }
    Flow f=new Flow();reject(()->f.begin(true,false,true,true,true,0));reject(()->f.begin(false,false,true,true,false,0));
    f.begin(false,false,true,false,true,0);ok(f.answer("yes",1));ok(f.answer("medical",2));
    ok(f.answer("two",3));ok(!f.answer("yes",4));ok(f.answer("send alert",5));
    ok(f.kind()==Kind.MEDICAL && f.people()==2 && f.state()==Stage.CONFIRMED);
    Flow stop=new Flow();stop.begin(false,false,true,false,true,0);stop.answer("yes",2);stop.tick(70000);ok(!stop.ready());
    Motion m=new Motion();ok(!motion(m,true,true));m.enable(true);ok(!motion(m,false,true));
    m.enable(true);ok(!motion(m,true,false));m.enable(true);ok(motion(m,true,true));
    m.enable(false);ok(!motion(m,true,true));
    List<String> names=Arrays.asList("Dad","Mum","Alex");
    Pickup l=new Pickup(names);ok(l.answer("lift",null,t));ok(!l.answer("day",null,t));ok(l.answer("Dad",null,t));
    ok(!l.answer("use this point",null,t));ok(l.answer("use this point",pt,t));ok(!l.answer("send pickup",pt,t+150));
    ok(l.step==Pickup.Step.POINT);
    Fix newer=new Fix(0,0,20,t+150);ok(l.answer("use this point",newer,t+151));ok(l.answer("send pickup",pt,t+152));
    ok(l.fix==newer && l.to.equals("Dad") && l.step==Pickup.Step.READY);
    ok(Pickup.map(pt).endsWith("-27.4698000%2C153.0251000"));
    Alert a=new Alert(Kind.SOS,0,0,false,42,t,null,"");
    Fanout g=new Fanout(a,names,t+900);
    g.localResult("Dad",t,false,Fit.FITS,false);g.localResult("Mum",t,true,Fit.FITS,true);
    g.localResult("Alex",t,true,Fit.FITS,true);
    ok(!g.verified("Mum",43,t,DELIVERED));ok(!g.verified("Dad",42,t,DELIVERED));
    ok(g.verified("Mum",42,t,DELIVERED));ok(!g.verified("Mum",42,t,DELIVERED));
    ok(g.verified("Alex",42,t,RESPONDING));
    Map<String,Fanout.State> rows=g.snapshot(t);
    ok(rows.get("Dad")==WAIT_ROUTE && rows.get("Mum")==DELIVERED && rows.get("Alex")==RESPONDING);
    System.out.println("Synthetic contacts "+rows);
    g.localResult("Dad",t,true,Fit.WAIT,false);ok(g.snapshot(t).get("Dad")==WAIT_CAPACITY);
    ok(g.snapshot(t+900).get("Dad")==EXPIRED);
    Fanout other=new Fanout(a,names,t+900);other.revoke("Dad");
    ok(other.authSnapshot().get("Dad")==Fanout.Auth.REVOKED && other.authorisation("Dad")==Fanout.Auth.REVOKED);
    other.localResult("Dad",t,true,Fit.FITS,true);
    ok(other.snapshot(t).get("Dad")==QUEUED);
    other.localResult("Dad",t,false,Fit.FITS,true);
    ok(other.snapshot(t).get("Dad")==QUEUED);
    // Post-delivery revocation preserves historical delivery and responding outcomes.
    g.revoke("Mum");g.revoke("Alex");
    ok(g.authSnapshot().get("Mum")==Fanout.Auth.REVOKED && g.authSnapshot().get("Alex")==Fanout.Auth.REVOKED);
    ok(g.authSnapshot().get("Dad")==Fanout.Auth.ACTIVE);
    g.localResult("Mum",t,true,Fit.FITS,true);
    ok(g.snapshot(t).get("Mum")==DELIVERED && g.snapshot(t).get("Alex")==RESPONDING);
    // A late authenticated receipt for an earlier handoff remains historical evidence.
    Fanout late=new Fanout(a,names,t+900);late.localResult("Mum",t,true,Fit.FITS,true);late.revoke("Mum");
    ok(late.snapshot(t).get("Mum")==PENDING_ACK);
    ok(late.verified("Mum",42,t,DELIVERED));
    ok(late.snapshot(t).get("Mum")==DELIVERED && late.authorisation("Mum")==Fanout.Auth.REVOKED);
    reject(()->new Fanout(new Alert(Kind.PICKUP,0,0,true,42,t,pt,""),names,t+900));
    String s=PublicTest.preview(Kind.MEDICAL,pt,t,80);
    ok(s.length()==PublicTest.preview(Kind.MEDICAL,pt,t,s.length()).length());
    reject(()->PublicTest.preview(Kind.MEDICAL,pt,t,s.length()-1));
    reject(()->PublicTest.preview(Kind.PICKUP,pt,t,80));
    ok(PublicTest.preview(Kind.SOS,null,t,3).equals("SOS"));
    System.out.println("Test medical alert with location "+s.length()+" ASCII bytes excluding framing");
    System.out.println("PASS "+checks+" Java checks");
 }
}
