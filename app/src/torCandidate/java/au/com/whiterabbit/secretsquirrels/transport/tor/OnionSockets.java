package au.com.whiterabbit.secretsquirrels.transport.tor;

import javax.net.SocketFactory;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;

/** The TLS hostname never participates in address selection on this route. */
public final class OnionSockets extends SocketFactory {
    public static final InetAddress SENTINEL;
    static {
        try { SENTINEL = InetAddress.getByAddress(new byte[]{127,0,0,1}); }
        catch (UnknownHostException impossible) { throw new AssertionError(impossible); }
    }
    private final byte[] onion;
    private final int socksPort;
    private final AtomicLong connectedAt;
    public OnionSockets(String host, int port) { this(host, port, null); }
    public OnionSockets(String host, int port, AtomicLong connectedAt) {
        if (!host.matches("[a-z2-7]{56}\\.onion") || port < 1 || port > 65535)
            throw new IllegalArgumentException("Invalid Tor configuration");
        onion = host.getBytes(StandardCharsets.US_ASCII);
        socksPort = port;
        this.connectedAt = connectedAt;
    }
    @Override public Socket createSocket() {
        return new Socket(Proxy.NO_PROXY) {
            @Override public void connect(SocketAddress dst) throws IOException { connect(dst, 30000); }
            @Override public void connect(SocketAddress dst, int timeout) throws IOException {
                if (!(dst instanceof InetSocketAddress)) throw new IOException("Route refused");
                InetSocketAddress target = (InetSocketAddress) dst;
                if (!SENTINEL.equals(target.getAddress()) || target.getPort()!=443)
                    throw new IOException("Unexpected address");
                try {
                    super.connect(new InetSocketAddress(SENTINEL, socksPort), 5000);
                    setSoTimeout(30000);
                    DataInputStream in = new DataInputStream(getInputStream());
                    DataOutputStream out = new DataOutputStream(getOutputStream());
                    out.write(new byte[]{5,1,0});
                    out.flush();
                    if (in.readUnsignedShort()!=0x0500) throw new IOException("SOCKS refused");
                    out.write(new byte[]{5,1,0,3});
                    out.writeByte(onion.length);
                    out.write(onion);
                    out.writeShort(443);
                    out.flush();
                    if (in.readUnsignedShort()!=0x0500 || in.readUnsignedByte()!=0)
                        throw new IOException("Onion connection unavailable");
                    int type = in.readUnsignedByte();
                    int n = type==1 ? 4 : type==4 ? 16 : type==3 ? in.readUnsignedByte() : 0;
                    if (n==0) throw new IOException("Bad SOCKS response");
                    in.readFully(new byte[n+2]);
                    if (connectedAt != null) connectedAt.set(System.nanoTime());
                } catch(IOException | RuntimeException error) {
                    close();
                    throw error;
                }
            }
        };
    }
    private Socket refused() throws IOException { throw new IOException("Unsupported socket path"); }
    @Override public Socket createSocket(String h,int p) throws IOException{return refused();}
    @Override public Socket createSocket(String h,int p,InetAddress a,int b) throws IOException{return refused();}
    @Override public Socket createSocket(InetAddress h,int p) throws IOException{return refused();}
    @Override public Socket createSocket(InetAddress h,int p,InetAddress a,int b) throws IOException{return refused();}
}
