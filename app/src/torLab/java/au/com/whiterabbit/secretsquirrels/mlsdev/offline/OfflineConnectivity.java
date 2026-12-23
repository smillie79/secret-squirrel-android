package au.com.whiterabbit.secretsquirrels.mlsdev.offline;

import java.io.*;
import java.util.*;

/** Single-owner offline queue. All times are epoch seconds. No network or crypto implementation here. */
public final class OfflineConnectivity {
    public static final String TITLE = "Offline Connectivity";
    public static final int MAX_BYTES = 4096, MAX_PACKETS = 128, MAX_TTL = 86400;
    /** Snapshot format version. Version 1 (0x53434f31) lacked mode/consent and is rejected. */
    public static final int SNAPSHOT_VERSION = 2;
    private static final int V1_SNAPSHOT_HEADER = 0x53434f31;
    public enum Mode { OFF, NEARBY_ONLY, CARRY }
    public enum Link { LAN, HOTSPOT, WIFI_DIRECT, BLUETOOTH }
    public enum Result { STORED, DUPLICATE, CONFLICT, EXPIRED, FULL, BLOCKED, ENDPOINT }

    /**
     * One opaque, random, per-envelope destination token. Never use an account ID here.
     * [consent] is the transport mode under which the message was originally created and
     * is retained across snapshots/restores; restoring under a broader mode must never
     * widen it. Use NEARBY_ONLY or CARRY; OFF is not a valid packet consent.
     */
    public static final class Packet {
        public final UUID id, destination;
        public final Mode consent;
        public final long expires;
        private final byte[] sealed;

        public Packet(UUID id, UUID destination, Mode consent, long expires, byte[] sealed) {
            if (sealed == null || sealed.length < 1 || sealed.length > MAX_BYTES)
                throw new IllegalArgumentException("size");
            if (consent == null || consent == Mode.OFF)
                throw new IllegalArgumentException("consent");
            this.id = Objects.requireNonNull(id);
            this.destination = Objects.requireNonNull(destination);
            this.consent = consent;
            this.expires = expires;
            this.sealed = sealed.clone();
        }

        /** Legacy v0.1 constructor: defaults to the most restrictive originating consent. */
        public Packet(UUID id, UUID destination, long expires, byte[] sealed) {
            this(id, destination, Mode.NEARBY_ONLY, expires, sealed);
        }

        public byte[] payload() { return sealed.clone(); }

        /** Returns a copy with a new explicit consent; this packet is not mutated. */
        public Packet withConsent(Mode next) {
            return new Packet(id, destination, next, expires, sealed);
        }

        boolean same(Packet p) {
            return p != null && id.equals(p.id) && consent == p.consent
                && destination.equals(p.destination) && expires == p.expires
                && Arrays.equals(sealed, p.sealed);
        }
    }

    /** Supplied by an authenticated session. Peer policy must be refreshed on each contact. */
    public static final class Contact {
        public final Link link;
        public final Mode peer;
        public final boolean verified;
        public Contact(Link link, Mode peer, boolean verified) {
            this.link = Objects.requireNonNull(link);
            this.peer = Objects.requireNonNull(peer);
            this.verified = verified;
        }
    }

    private final Map<UUID, Packet> own = new LinkedHashMap<>(), cargo = new LinkedHashMap<>();
    private Mode mode = Mode.OFF;

    public synchronized Mode mode() { return mode; }

    public synchronized void setMode(Mode next) {
        Objects.requireNonNull(next);
        if (mode == Mode.NEARBY_ONLY && next == Mode.CARRY) own.clear(); // explicit requeue required
        mode = next;
        if (next != Mode.CARRY) cargo.clear();
        if (next == Mode.OFF) own.clear(); // offline copies only. App outbox is authoritative.
    }

    public synchronized int size(long now) {
        if (now < 0) throw new IllegalArgumentException("clock");
        for (Map<UUID, Packet> q : Arrays.asList(own, cargo))
            q.values().removeIf(p -> p.expires <= now || p.expires - now > MAX_TTL);
        return own.size() + cargo.size();
    }

    private Result insert(Packet p, long now, boolean local) {
        if (p == null) return Result.BLOCKED;
        size(now);
        if (p.expires <= now || p.expires - now > MAX_TTL) return Result.EXPIRED;
        if (!local && p.consent != Mode.CARRY) return Result.BLOCKED;
        Packet old = own.get(p.id);
        if (old == null) old = cargo.get(p.id);
        if (old != null) return old.same(p) ? Result.DUPLICATE : Result.CONFLICT;
        Map<UUID, Packet> q = local ? own : cargo;
        if (q.size() >= MAX_PACKETS) return Result.FULL;
        q.put(p.id, p);
        return Result.STORED;
    }

    /**
     * Explicit offline permission per item. Never import Tor-only work by default.
     * The packet's originating consent must match the current mode; a Nearby-only packet
     * cannot be enqueued into Carry mode without explicit renewal.
     */
    public synchronized Result enqueue(Packet p, boolean permitted, long now) {
        if (!permitted || mode == Mode.OFF) return Result.BLOCKED;
        if (p == null || p.consent != mode) return Result.BLOCKED;
        return insert(p, now, true);
    }

    private boolean allowed(Contact c) {
        return c != null && mode != Mode.OFF && c.verified && c.peer != Mode.OFF;
    }

    /**
     * For each packet, recipientProven must come from a verified, scoped match.
     * Application protocol must bind that proof to the established session.
     * Cargo may go only to its destination. A courier cannot create a second hop.
     * Unproven courier forwarding requires the packet's originating consent to be CARRY
     * as well as current mode CARRY; restoring a Nearby-only packet into Carry mode
     * never enables this until renewForCarry() is called with explicit approval.
     */
    public synchronized boolean canOffer(Packet p, Contact c, boolean recipientProven, long now) {
        size(now);
        if (p == null || !allowed(c)) return false;
        boolean local = p.same(own.get(p.id));
        if (recipientProven) return local || p.same(cargo.get(p.id));
        return local && mode == Mode.CARRY && c.peer == Mode.CARRY && p.consent == Mode.CARRY;
    }

    /** Receiver-side check. Keep the full inventory private. */
    public synchronized boolean alreadyQueued(Packet p, long now) {
        size(now);
        return p != null && (p.same(own.get(p.id)) || p.same(cargo.get(p.id)));
    }

    public synchronized List<Packet> pending(long now) {
        size(now);
        List<Packet> all = new ArrayList<>(own.values());
        all.addAll(cargo.values());
        return all;
    }

    /**
     * ENDPOINT means pass to authenticated endpoint processing, never show or ACK yet.
     * Couriers accept cargo only when both sides are in CARRY mode and the packet's
     * originating consent is CARRY.
     */
    public synchronized Result accept(Packet p, Contact c, boolean forMe, long now) {
        if (p == null || !allowed(c)) return Result.BLOCKED;
        size(now);
        if (p.expires <= now || p.expires - now > MAX_TTL) return Result.EXPIRED;
        if (forMe) return Result.ENDPOINT;
        if (mode != Mode.CARRY || c.peer != Mode.CARRY) return Result.BLOCKED;
        if (p.consent != Mode.CARRY) return Result.BLOCKED;
        return insert(p, now, false);
    }

    /**
     * Cleanup after the app validates and commits an authenticated end-to-end delivery
     * receipt for this packet id. Removes a locally pending original and/or a courier
     * cargo copy. Never call this from an unauthenticated wire message or a read receipt.
     */
    public synchronized boolean retireVerified(UUID id) {
        if (id == null) return false;
        boolean removed = own.remove(id) != null;
        removed |= cargo.remove(id) != null;
        return removed;
    }

    public synchronized void cancel(UUID id) {
        if (id == null) return;
        own.remove(id);
        cargo.remove(id);
    }

    /**
     * Explicit renewed consent allowing a locally originated Nearby-only packet to be
     * offered for courier forwarding. Requires current CARRY mode, the explicitConsent
     * boolean from the user's approval, and an unexpired local packet that is not
     * already CARRY. Never applies to carried cargo or to removed/expired packets.
     */
    public synchronized boolean renewForCarry(UUID id, boolean explicitConsent, long now) {
        if (id == null || !explicitConsent || mode != Mode.CARRY) return false;
        size(now);
        Packet old = own.get(id);
        if (old == null || old.consent == Mode.CARRY) return false;
        own.put(id, old.withConsent(Mode.CARRY));
        return true;
    }

    // Private state format version 2, never a peer protocol. Authenticate and encrypt the
    // whole snapshot externally (OfflineSnapshotStore provides the lab Android adapter).
    // Format: int version=2; byte snapshotMode; int count; repeated:
    // byte local(0/1); byte consent; two UUIDs; long expiry; int length; byte[length].
    private static void writeId(DataOutputStream d, UUID id) throws IOException {
        d.writeLong(id.getMostSignificantBits());
        d.writeLong(id.getLeastSignificantBits());
    }
    private static UUID readId(DataInputStream d) throws IOException {
        return new UUID(d.readLong(), d.readLong());
    }

    public synchronized byte[] snapshot(long now) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(out);
        List<Packet> all = pending(now);
        d.writeInt(SNAPSHOT_VERSION);
        d.writeByte(mode.ordinal());
        d.writeInt(all.size());
        for (Packet p : all) {
            d.writeByte(own.containsKey(p.id) ? 1 : 0);
            d.writeByte(p.consent.ordinal());
            writeId(d, p.id);
            writeId(d, p.destination);
            d.writeLong(p.expires);
            d.writeInt(p.sealed.length);
            d.write(p.sealed);
        }
        return out.toByteArray();
    }

    public static OfflineConnectivity restore(byte[] state, Mode current, long now) throws IOException {
        if (state == null || current == null) throw new IOException("snapshot");
        OfflineConnectivity q = new OfflineConnectivity();
        q.setMode(current);
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(state));
        int version = d.readInt();
        if (version != SNAPSHOT_VERSION) {
            if (version == V1_SNAPSHOT_HEADER)
                throw new IOException("snapshot version 1 lacks consent; refusing restore");
            throw new IOException("snapshot version");
        }
        int modeOrdinal = d.readUnsignedByte();
        if (modeOrdinal >= Mode.values().length) throw new IOException("snapshot mode");
        Mode snapshotMode = Mode.values()[modeOrdinal];
        int count = d.readInt();
        if (count < 0 || count > 2 * MAX_PACKETS) throw new IOException("count");
        if (snapshotMode == Mode.OFF && count != 0) throw new IOException("snapshot mode");
        for (int i = 0; i < count; i++) {
            int local = d.readUnsignedByte();
            int consentOrdinal = d.readUnsignedByte();
            if (local > 1) throw new IOException("record");
            if (consentOrdinal < Mode.NEARBY_ONLY.ordinal() || consentOrdinal > Mode.CARRY.ordinal())
                throw new IOException("consent");
            Mode consent = Mode.values()[consentOrdinal];
            UUID id = readId(d), dest = readId(d);
            long expiry = d.readLong();
            int n = d.readInt();
            if (n < 1 || n > MAX_BYTES) throw new IOException("record");
            byte[] buf = new byte[n];
            d.readFully(buf);
            Packet p = new Packet(id, dest, consent, expiry, buf);
            if (local == 0 && (consent != Mode.CARRY || snapshotMode != Mode.CARRY))
                throw new IOException("cargo consent");
            if (current == Mode.OFF) continue;
            if (local == 0) {
                if (current != Mode.CARRY) continue; // no carrying under narrower modes
                Result r = q.insert(p, now, false);
                if (r != Result.STORED && r != Result.EXPIRED) throw new IOException("duplicate or full");
            } else {
                // Always keep the persisted originating consent. Current mode never widens it.
                Result r = q.insert(p, now, true);
                if (r != Result.STORED && r != Result.EXPIRED) throw new IOException("duplicate or full");
            }
        }
        if (d.read() != -1) throw new IOException("trailing data");
        return q;
    }
}
