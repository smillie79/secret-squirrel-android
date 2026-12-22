package au.com.whiterabbit.secretsquirrels.mlsdev;
import java.net.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.Arrays;
public final class Probe {
    static void need(boolean b) { if(!b) throw new AssertionError(); }
    static void denied(Runnable action) {
        try {action.run(); throw new AssertionError();} catch(IllegalStateException expected){}
    }
    public static void main(String[] args)throws Exception{
        Route r=new Route();
        Route.Ticket initial=r.ticket();
        initial.check("TOR");
        denied(()->initial.check("DIRECT"));
        r.confirmDirect();
        denied(()->initial.check("TOR"));
        Route.Ticket direct=r.ticket();
        direct.check("DIRECT");
        denied(()->direct.check("TOR"));
        r.selectTor();
        denied(()->direct.check("DIRECT"));
        new Route().ticket().check("TOR");
        System.out.println("PASS route default, consent, queue binding, reset and stale ticket rejection");
        need(TransportIsolation.routeHeader(Route.Mode.TOR).equals("TOR"));
        need(TransportIsolation.routeHeader(Route.Mode.DIRECT).equals("DIRECT"));
        need(!TransportIsolation.routeHeader(Route.Mode.TOR).equals(TransportIsolation.routeHeader(Route.Mode.DIRECT)));
        need(TransportIsolation.epochFor(Route.Mode.TOR,101,202)==101);
        need(TransportIsolation.epochFor(Route.Mode.DIRECT,101,202)==202);
        try{TransportIsolation.requireSeparateEpochs(101,101);throw new AssertionError();}catch(IllegalArgumentException expected){}
        try{TransportIsolation.requireSeparateCredentials("same","same");throw new AssertionError();}catch(IllegalArgumentException expected){}
        TransportIsolation.requireSeparateCredentials("tor","direct");
        System.out.println("PASS separate route header, transport epoch and credential policy");
        String name="a".repeat(56)+".onion";
        for(int i=0;i<5;i++){
            final int step=i;
            try(ServerSocket proxy=new ServerSocket(0,1,OnionSockets.SENTINEL)){
                proxy.setSoTimeout(2500);
                var mock=CompletableFuture.runAsync(()->{
                    try(Socket s=proxy.accept()){
                        s.setSoTimeout(2500);
                        DataInputStream in=new DataInputStream(s.getInputStream());
                        OutputStream out=s.getOutputStream();
                        need(Arrays.equals(in.readNBytes(3),new byte[]{5,1,0}));
                        out.write(new byte[]{5,(byte)(step==1?255:0)});
                        if(step==1)return;
                        need(in.readInt()==0x05010003);
                        need(new String(in.readNBytes(in.readUnsignedByte())).equals(name));
                        need(in.readUnsignedShort()==443);
                        if(step==2)return;
                        out.write(new byte[]{5,(byte)(step==3?5:0),0,(byte)(step==4?7:1),0,0,0,0,0,0});
                        if(step==0)out.write(42);
                    }catch(IOException ex){throw new RuntimeException(ex);}
                });
                try(Socket c=new OnionSockets(name,proxy.getLocalPort()).createSocket()){
                    c.connect(new InetSocketAddress(OnionSockets.SENTINEL,443),1000);
                    need(step==0 && c.getInputStream().read()==42);
                }catch(IOException ex){need(step!=0);}
                mock.get(5,TimeUnit.SECONDS);
            }
        }
        System.out.println("PASS SOCKS domain, port, payload, refused auth, disconnect, refused connect and malformed reply");
    }
}
