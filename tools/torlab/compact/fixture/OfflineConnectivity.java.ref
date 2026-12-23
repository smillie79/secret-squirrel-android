package au.com.whiterabbit.secretsquirrels.mlsdev.offline;

import java.io.*;
import java.util.*;

/** Single-owner offline queue. All times are epoch seconds. No network or crypto implementation here. */
public final class OfflineConnectivity {
    public static final String TITLE = "Offline Connectivity";
    public static final int MAX_BYTES = 4096, MAX_PACKETS = 128, MAX_TTL = 86400;
    private static final int VERSION = 0x53434f31;
    public enum Mode { OFF, NEARBY_ONLY, CARRY }
    public enum Link { LAN, HOTSPOT, WIFI_DIRECT, BLUETOOTH }
    public enum Result { STORED, DUPLICATE, CONFLICT, EXPIRED, FULL, BLOCKED, ENDPOINT }
    /** One opaque, random, per-envelope destination token. Never use an account ID here. */
    public static final class Packet {
        public final UUID id, destination;
        public final long expires;
        private final byte[] sealed;
        public Packet(UUID id, UUID destination, long expires, byte[] sealed) {
            if (sealed.length < 1 || sealed.length > MAX_BYTES) throw new IllegalArgumentException("size");
            this.id = Objects.requireNonNull(id);
            this.destination = Objects.requireNonNull(destination);
            this.expires = expires;
            this.sealed = sealed.clone();
        }
        public byte[] payload() { return sealed.clone(); }
        boolean same(Packet p) {
            return p != null && destination.equals(p.destination) && expires == p.expires && Arrays.equals(sealed,p.sealed);
        }
    }
    /** Supplied by an authenticated session. Peer policy must be refreshed on each contact. */
    public static final class Contact {
        public final Link link;
        public final Mode peer;
        public final boolean verified;
        public Contact(Link link, Mode peer, boolean verified) {
            this.link=Objects.requireNonNull(link);
            this.peer=Objects.requireNonNull(peer);
            this.verified=verified;
        }
    }
    private final Map<UUID,Packet> own = new LinkedHashMap<>(), cargo = new LinkedHashMap<>();
    private Mode mode = Mode.OFF;
    public synchronized void setMode(Mode next) {
        if (mode == Mode.NEARBY_ONLY && next == Mode.CARRY) own.clear(); // require explicit requeue
        mode = Objects.requireNonNull(next);
        if (next != Mode.CARRY) cargo.clear();
        if (next == Mode.OFF) own.clear(); // offline copies only. App outbox is authoritative.
    }
    public synchronized int size(long now) {
        if (now < 0) throw new IllegalArgumentException("clock");
        for (Map<UUID,Packet> q : Arrays.asList(own,cargo))
            q.values().removeIf(p -> p.expires <= now || p.expires - now > MAX_TTL);
        return own.size()+cargo.size();
    }
    private Result insert(Packet p, long now, boolean local) {
        size(now);
        if (p.expires <= now || p.expires-now > MAX_TTL) return Result.EXPIRED;
        Packet old = own.get(p.id);
        if (old == null) old = cargo.get(p.id);
        if (old != null) return old.same(p) ? Result.DUPLICATE : Result.CONFLICT;
        Map<UUID,Packet> q = local ? own : cargo;
        if (q.size() >= MAX_PACKETS) return Result.FULL;
        q.put(p.id,p);
        return Result.STORED;
    }
    /** Explicit offline permission per item. Never import Tor-only work by default. */
    public synchronized Result enqueue(Packet p, boolean permitted, long now) {
        if (!permitted || mode == Mode.OFF) return Result.BLOCKED;
        return insert(p,now,true);
    }
    private boolean allowed(Contact c) {
        return mode!=Mode.OFF && c.verified && c.peer!=Mode.OFF;
    }
    /** For each packet, recipientProven must come from a verified, scoped match.
     * Application protocol must bind that proof to the established session.
     * Cargo may go only to its destination. A courier cannot create a second hop. */
    public synchronized boolean canOffer(Packet p, Contact c, boolean recipientProven, long now) {
        size(now);
        if (!allowed(c)) return false;
        boolean local = p.same(own.get(p.id));
        if (recipientProven) return local || p.same(cargo.get(p.id));
        return local && mode==Mode.CARRY && c.peer==Mode.CARRY;
    }
    /** Receiver-side check. Keep the full inventory private. */
    public synchronized boolean alreadyQueued(Packet p,long now) {
        size(now);
        return p.same(own.get(p.id)) || p.same(cargo.get(p.id));
    }
    public synchronized List<Packet> pending(long now) {
        size(now);
        List<Packet> all = new ArrayList<>(own.values());
        all.addAll(cargo.values());
        return all;
    }
    /** ENDPOINT means pass to authenticated endpoint processing, never show or ACK yet. */
    public synchronized Result accept(Packet p, Contact c, boolean forMe, long now) {
        if (!allowed(c)) return Result.BLOCKED;
        size(now);
        if (p.expires <= now || p.expires-now > MAX_TTL) return Result.EXPIRED;
        if (forMe) return Result.ENDPOINT;
        if (mode!=Mode.CARRY || c.peer!=Mode.CARRY) return Result.BLOCKED;
        return insert(p,now,false);
    }
    /** Invoke only after the app has validated and committed an end-to-end delivery receipt. */
    public synchronized boolean retireVerified(UUID id) { return own.remove(id)!=null; }
    public synchronized void cancel(UUID id) { own.remove(id); cargo.remove(id); }

    // Private state format, never a peer protocol. Authenticate and encrypt the whole snapshot externally.
    private static void writeId(DataOutputStream d, UUID id) throws IOException {
        d.writeLong(id.getMostSignificantBits()); d.writeLong(id.getLeastSignificantBits());
    }
    private static UUID readId(DataInputStream d) throws IOException { return new UUID(d.readLong(), d.readLong()); }
    public synchronized byte[] snapshot(long now) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        DataOutputStream d=new DataOutputStream(out);
        d.writeInt(VERSION); d.writeInt(size(now));
        for (Packet p: pending(now)) {
            d.writeBoolean(own.containsKey(p.id));
            writeId(d,p.id); writeId(d,p.destination); d.writeLong(p.expires);
            d.writeInt(p.sealed.length); d.write(p.sealed);
        }
        return out.toByteArray();
    }
    public static OfflineConnectivity restore(byte[] state, Mode current, long now) throws IOException {
        OfflineConnectivity q=new OfflineConnectivity();
        q.setMode(current);
        DataInputStream d=new DataInputStream(new ByteArrayInputStream(state));
        if (d.readInt()!=VERSION) throw new IOException("snapshot version");
        int count=d.readInt();
        if (count<0 || count>2*MAX_PACKETS) throw new IOException("count");
        for (int i=0;i<count;i++) {
            int local=d.readUnsignedByte();
            UUID id=readId(d), dest=readId(d);
            long expiry=d.readLong(); int n=d.readInt();
            if (local>1 || n<1 || n>MAX_BYTES) throw new IOException("record");
            byte[] buf=new byte[n]; d.readFully(buf);
            if (current==Mode.OFF || (local==0 && current!=Mode.CARRY)) continue;
            Result r=q.insert(new Packet(id,dest,expiry,buf),now,local==1);
            if (r!=Result.STORED && r!=Result.EXPIRED) throw new IOException("duplicate or full");
        }
        if (d.read()!=-1) throw new IOException("trailing data");
        return q;
    }
}
