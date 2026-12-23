package au.com.whiterabbit.secretsquirrels.mlsdev;

import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure policy/state machine for Secret Squirrel's four communication modes.
 *
 * <p>No Android, network, radio, storage, UI or cryptographic implementation lives here.
 * MLS end-to-end encryption is required in every mode; callers pass opaque sealed envelopes
 * only. Offline Connectivity is an independent, explicitly authorised mode using the lab
 * {@link OfflineConnectivity} v0.2 queue as its bounded store-carry-forward policy core.
 *
 * <p>See docs/adr/0002-communication-modes-and-offline-connectivity.md. Physical radio
 * transport remains experimental and disabled by default; this class adds no BLE, Wi-Fi,
 * permission, scanning, gateway or persistence adapter.
 */
public final class TransportModeStateMachine {
    /** v0.2 fixed the v0.1 consent-widening snapshot defect; persistence is refused before v2. */
    public static final int REQUIRED_OFFLINE_SNAPSHOT_VERSION = 2;
    public static final int MAX_OFFLINE_PACKETS = OfflineConnectivity.MAX_PACKETS;
    public static final int MAX_OFFLINE_PACKET_BYTES = OfflineConnectivity.MAX_BYTES;
    public static final long MAX_OFFLINE_TTL_SECONDS = OfflineConnectivity.MAX_TTL;
    public static final long MAX_OFFLINE_STORAGE_BYTES =
            (long) MAX_OFFLINE_PACKETS * MAX_OFFLINE_PACKET_BYTES;

    public enum Mode { STANDARD, SECRET, TOP_SECRET, OFFLINE }

    public enum Transport {
        DIRECT_WSS,
        DIRECT_WSS_METADATA_MINIMISED,
        TOR_ONION,
        BLE_LOCAL_OPPORTUNISTIC
    }

    public enum BackgroundPolicy {
        CONTENT_FREE_PUSH_OR_FOREGROUND,
        CONTENT_FREE_PUSH_METADATA_MINIMISED,
        FOREGROUND_OR_PERIODIC_NO_PUSH,
        OPPORTUNISTIC_BLE_BEST_EFFORT
    }

    /**
     * Delivery states. Courier acceptance can only move a packet to CARRIED; local transport
     * progress may move it to PENDING_ACK; neither is recipient DELIVERED. Only an authenticated
     * committed recipient receipt may reach DELIVERED (and optional READ).
     */
    public enum DeliveryState { QUEUED, CARRIED, PENDING_ACK, DELIVERED, READ }

    public enum QueueResult { QUEUED, DUPLICATE, CONFLICT, EXPIRED, FULL, BLOCKED }

    /** Result of queueing a return receipt that may have to wait for an authorised route. */
    public enum ReceiptQueueResult { QUEUED, DUPLICATE, CONFLICT, EXPIRED, BLOCKED }

    /** Result of attempting to hand a pending return receipt to an authorised transport. */
    public enum ReceiptSendResult {
        SENT,
        INTERRUPTED_REMAINS_PENDING,
        UNKNOWN_CAPACITY,
        TOO_LARGE,
        UNAUTHORISED_ROUTE,
        EXPIRED,
        NOT_PENDING
    }

    /** Offline Connectivity settings shown in the design; all default to safe/off values. */
    public static final class OfflinePolicy {
        /** Enable offline messaging (master switch). */
        public boolean enabled;
        /** Allow nearby direct delivery to a verified endpoint. */
        public boolean allowNearbyDirect;
        /** Store and forward other people's encrypted packets; maps to OfflineConnectivity CARRY. */
        public boolean carryForOthers;
        /** Allow delivery through authorised gateways (internet optional). */
        public boolean allowAuthorisedGateways;
        /** Hint for future radio implementation; no radio exists in this state machine. */
        public boolean batterySaver;
        /** Maximum storage allocation, in packets (1..128). */
        public int maxPackets = MAX_OFFLINE_PACKETS;
        /** Maximum storage allocation, in sealed packet bytes (<= 128 * 4096). */
        public long maxStorageBytes = MAX_OFFLINE_STORAGE_BYTES;
        /** Configurable message lifetime, in seconds (1..86400). */
        public long messageExpirySeconds = MAX_OFFLINE_TTL_SECONDS;

        public OfflinePolicy copy() {
            OfflinePolicy out = new OfflinePolicy();
            out.enabled = enabled;
            out.allowNearbyDirect = allowNearbyDirect;
            out.carryForOthers = carryForOthers;
            out.allowAuthorisedGateways = allowAuthorisedGateways;
            out.batterySaver = batterySaver;
            out.maxPackets = maxPackets;
            out.maxStorageBytes = maxStorageBytes;
            out.messageExpirySeconds = messageExpirySeconds;
            return out;
        }

        public void validate() {
            if (maxPackets < 1 || maxPackets > MAX_OFFLINE_PACKETS) {
                throw new IllegalArgumentException("Invalid offline maxPackets");
            }
            if (maxStorageBytes < 1 || maxStorageBytes > MAX_OFFLINE_STORAGE_BYTES) {
                throw new IllegalArgumentException("Invalid offline maxStorageBytes");
            }
            if (messageExpirySeconds < 1 || messageExpirySeconds > MAX_OFFLINE_TTL_SECONDS) {
                throw new IllegalArgumentException("Invalid offline messageExpirySeconds");
            }
        }
    }

    /** Immutable conversation-level pin; mode changes require an explicit new session epoch. */
    public static final class SessionPin {
        public final String conversationId;
        public final Mode mode;
        public final long sessionEpoch;

        private SessionPin(String conversationId, Mode mode, long sessionEpoch) {
            this.conversationId = conversationId;
            this.mode = mode;
            this.sessionEpoch = sessionEpoch;
        }
    }

    private static final class Record {
        final UUID id;
        final String conversationId;
        final Mode mode;
        final UUID destination;
        final byte[] sealed;
        final long expiresAt;
        final boolean attachments;
        final boolean courierCargo;
        DeliveryState state;

        Record(UUID id, String conversationId, Mode mode, UUID destination, byte[] sealed,
               long expiresAt, boolean attachments, boolean courierCargo, DeliveryState state) {
            this.id = id;
            this.conversationId = conversationId;
            this.mode = mode;
            this.destination = destination;
            this.sealed = sealed.clone();
            this.expiresAt = expiresAt;
            this.attachments = attachments;
            this.courierCargo = courierCargo;
            this.state = state;
        }

        boolean sameContent(UUID destination, Mode mode, String conversationId,
                            long expiresAt, byte[] sealed) {
            return mode == this.mode
                    && expiresAt == this.expiresAt
                    && Objects.equals(destination, this.destination)
                    && Objects.equals(conversationId, this.conversationId)
                    && Arrays.equals(sealed, this.sealed);
        }
    }

    private static final class PendingReceipt {
        final UUID targetId;
        final String conversationId;
        final boolean readReceipt;
        final long expiresAt;

        PendingReceipt(UUID targetId, String conversationId, boolean readReceipt, long expiresAt) {
            this.targetId = targetId;
            this.conversationId = conversationId;
            this.readReceipt = readReceipt;
            this.expiresAt = expiresAt;
        }
    }

    private final EnumMap<Mode, Boolean> consent = new EnumMap<>(Mode.class);
    private final Map<String, SessionPin> pins = new LinkedHashMap<>();
    private final Map<String, EnumSet<Mode>> receiptRoutes = new LinkedHashMap<>();
    private final Map<String, PendingReceipt> pendingReceipts = new LinkedHashMap<>();
    private final Map<UUID, Record> records = new LinkedHashMap<>();
    private final Map<UUID, OfflineConnectivity.Packet> offlinePackets = new LinkedHashMap<>();
    private final OfflineConnectivity offline = new OfflineConnectivity();
    private OfflinePolicy offlinePolicy = new OfflinePolicy();

    public TransportModeStateMachine() {
        if (OfflineConnectivity.SNAPSHOT_VERSION < REQUIRED_OFFLINE_SNAPSHOT_VERSION) {
            throw new IllegalStateException(
                    "Offline snapshot consent fix (v2) required before enabling persistence");
        }
        for (Mode mode : Mode.values()) consent.put(mode, false);
    }

    public static int offlineSnapshotVersion() {
        return OfflineConnectivity.SNAPSHOT_VERSION;
    }

    public static boolean offlinePersistenceGatePassed() {
        return OfflineConnectivity.SNAPSHOT_VERSION >= REQUIRED_OFFLINE_SNAPSHOT_VERSION;
    }

    public static Transport transport(Mode mode) {
        Objects.requireNonNull(mode, "mode");
        switch (mode) {
            case STANDARD: return Transport.DIRECT_WSS;
            case SECRET: return Transport.DIRECT_WSS_METADATA_MINIMISED;
            case TOP_SECRET: return Transport.TOR_ONION;
            case OFFLINE: return Transport.BLE_LOCAL_OPPORTUNISTIC;
            default: throw new IllegalArgumentException("Unknown mode");
        }
    }

    /** Internet is required for the three relay modes; optional for Offline Connectivity. */
    public static boolean requiresInternet(Mode mode) {
        Objects.requireNonNull(mode, "mode");
        return mode != Mode.OFFLINE;
    }

    public static boolean internetOptional(Mode mode) {
        Objects.requireNonNull(mode, "mode");
        return mode == Mode.OFFLINE;
    }

    /** Every mode uses MLS end-to-end encryption; transport never weakens content protection. */
    public static boolean usesMlsE2ee(Mode mode) {
        Objects.requireNonNull(mode, "mode");
        return true;
    }

    /** Whether the direct relay/network can observe the user's IP in this mode. */
    public static boolean relaySeesIp(Mode mode) {
        Objects.requireNonNull(mode, "mode");
        return mode == Mode.STANDARD || mode == Mode.SECRET;
    }

    public static BackgroundPolicy backgroundPolicy(Mode mode) {
        Objects.requireNonNull(mode, "mode");
        switch (mode) {
            case STANDARD: return BackgroundPolicy.CONTENT_FREE_PUSH_OR_FOREGROUND;
            case SECRET: return BackgroundPolicy.CONTENT_FREE_PUSH_METADATA_MINIMISED;
            case TOP_SECRET: return BackgroundPolicy.FOREGROUND_OR_PERIODIC_NO_PUSH;
            case OFFLINE: return BackgroundPolicy.OPPORTUNISTIC_BLE_BEST_EFFORT;
            default: throw new IllegalArgumentException("Unknown mode");
        }
    }

    /**
     * No automatic fallback or route change is allowed. Switching modes requires an
     * explicit user decision, a fresh session epoch and re-pairing.
     */
    public static boolean automaticFallbackAllowed(Mode from, Mode to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        return false;
    }

    public synchronized void setConsent(Mode mode, boolean granted) {
        Objects.requireNonNull(mode, "mode");
        consent.put(mode, granted);
        if (!granted) revokeMode(mode);
    }

    public synchronized boolean hasConsent(Mode mode) {
        Objects.requireNonNull(mode, "mode");
        return Boolean.TRUE.equals(consent.get(mode));
    }

    private void revokeMode(Mode mode) {
        pins.entrySet().removeIf(entry -> entry.getValue().mode == mode);
        for (EnumSet<Mode> routes : receiptRoutes.values()) routes.remove(mode);
        pruneReceiptRoutesAndPending();
        List<UUID> purge = new ArrayList<>();
        for (Record record : records.values()) {
            if (record.mode == mode) purge.add(record.id);
        }
        for (UUID id : purge) {
            if (offlinePackets.containsKey(id)) offline.cancel(id);
            offlinePackets.remove(id);
            records.remove(id);
        }
        if (mode == Mode.OFFLINE) {
            OfflinePolicy disabled = offlinePolicy.copy();
            disabled.enabled = false;
            offlinePolicy = disabled;
            offline.setMode(OfflineConnectivity.Mode.OFF);
            offlinePackets.clear();
        }
    }

    /** Remove receipt metadata for any conversation whose pin was removed or changed. */
    private void pruneReceiptRoutesAndPending() {
        receiptRoutes.keySet().removeIf(cid -> !pins.containsKey(cid));
        pendingReceipts.values().removeIf(p -> !pins.containsKey(p.conversationId));
    }

    public synchronized void configureOffline(OfflinePolicy policy) {
        Objects.requireNonNull(policy, "policy").validate();
        OfflinePolicy next = policy.copy();
        OfflineConnectivity.Mode current = offline.mode();
        OfflineConnectivity.Mode target = !next.enabled
                ? OfflineConnectivity.Mode.OFF
                : (next.carryForOthers
                        ? OfflineConnectivity.Mode.CARRY
                        : OfflineConnectivity.Mode.NEARBY_ONLY);
        if (target == OfflineConnectivity.Mode.OFF) {
            purgeOfflineRecords(null);
            pins.entrySet().removeIf(entry -> entry.getValue().mode == Mode.OFFLINE);
            for (EnumSet<Mode> routes : receiptRoutes.values()) routes.remove(Mode.OFFLINE);
            pruneReceiptRoutesAndPending();
            offline.setMode(OfflineConnectivity.Mode.OFF);
            offlinePackets.clear();
        } else {
            if (current == OfflineConnectivity.Mode.NEARBY_ONLY
                    && target == OfflineConnectivity.Mode.CARRY) {
                // OfflineConnectivity.setMode clears own packets when widening; require requeue.
                purgeOfflineRecords(Boolean.FALSE);
            } else if (current == OfflineConnectivity.Mode.CARRY
                    && target == OfflineConnectivity.Mode.NEARBY_ONLY) {
                // setMode clears cargo when narrowing.
                purgeOfflineRecords(Boolean.TRUE);
            }
            offline.setMode(target);
        }
        offlinePolicy = next;
    }

    /** Remove offline records: null = all, FALSE = own, TRUE = courier cargo. */
    private void purgeOfflineRecords(Boolean courierCargoOnly) {
        List<UUID> purge = new ArrayList<>();
        for (Record record : records.values()) {
            if (record.mode != Mode.OFFLINE) continue;
            if (courierCargoOnly == null || record.courierCargo == courierCargoOnly) {
                purge.add(record.id);
            }
        }
        for (UUID id : purge) {
            if (offlinePackets.containsKey(id)) offline.cancel(id);
            offlinePackets.remove(id);
            records.remove(id);
        }
    }

    public synchronized OfflinePolicy offlinePolicy() {
        return offlinePolicy.copy();
    }

    public synchronized int offlineStoredCount() {
        return offlinePackets.size();
    }

    public synchronized long offlineStoredBytes() {
        long total = 0;
        for (OfflineConnectivity.Packet packet : offlinePackets.values()) {
            total += packet.payload().length;
        }
        return total;
    }

    public synchronized SessionPin pinConversation(String conversationId, Mode mode,
                                                   long sessionEpoch, boolean explicitUserConsent) {
        requireConversation(conversationId);
        Objects.requireNonNull(mode, "mode");
        if (sessionEpoch <= 0) throw new IllegalArgumentException("Invalid session epoch");
        if (!explicitUserConsent) {
            throw new IllegalStateException("Explicit user consent required to select a mode");
        }
        if (!hasConsent(mode)) {
            throw new IllegalStateException("Mode consent has not been granted: " + mode);
        }
        if (pins.containsKey(conversationId)) {
            throw new IllegalStateException("Conversation already pinned to a session");
        }
        if (mode == Mode.OFFLINE && !offlineAuthorised()) {
            throw new IllegalStateException("Offline Connectivity is not enabled or authorised");
        }
        SessionPin pin = new SessionPin(conversationId, mode, sessionEpoch);
        pins.put(conversationId, pin);
        receiptRoutes.put(conversationId, EnumSet.of(mode));
        return pin;
    }

    public synchronized SessionPin pinFor(String conversationId) {
        requireConversation(conversationId);
        return pins.get(conversationId);
    }

    public synchronized SessionPin requirePin(String conversationId) {
        SessionPin pin = pinFor(conversationId);
        if (pin == null) throw new IllegalStateException("Conversation is not pinned");
        return pin;
    }

    /**
     * Explicit mode change = new session. Purges old queued/cached records; no automatic
     * path calls this. TOP_SECRET can never silently become OFFLINE/proximity delivery.
     */
    public synchronized SessionPin switchConversationMode(String conversationId, Mode mode,
                                                           long newSessionEpoch,
                                                           boolean explicitUserConsent) {
        SessionPin old = requirePin(conversationId);
        Objects.requireNonNull(mode, "mode");
        if (!explicitUserConsent) {
            throw new IllegalStateException("Explicit user consent required to change mode");
        }
        if (newSessionEpoch <= old.sessionEpoch) {
            throw new IllegalArgumentException("Mode change requires a new session epoch");
        }
        if (!hasConsent(mode)) {
            throw new IllegalStateException("Mode consent has not been granted: " + mode);
        }
        if (mode == Mode.OFFLINE && !offlineAuthorised()) {
            throw new IllegalStateException("Offline Connectivity is not enabled or authorised");
        }
        purgeConversation(conversationId);
        SessionPin pin = new SessionPin(conversationId, mode, newSessionEpoch);
        pins.put(conversationId, pin);
        receiptRoutes.put(conversationId, EnumSet.of(mode));
        return pin;
    }

    /**
     * Allow delayed receipt reconciliation over an additional conversation route. Requires
     * explicit user consent and mode consent; it never changes the conversation's pinned
     * message mode or session epoch. TOP_SECRET receipts remain Tor-only.
     */
    public synchronized boolean authoriseReceiptRoute(String conversationId, Mode returnMode,
                                                      boolean explicitUserConsent) {
        SessionPin pin = requirePin(conversationId);
        Objects.requireNonNull(returnMode, "returnMode");
        if (!explicitUserConsent) {
            throw new IllegalStateException(
                    "Explicit user consent required to authorise a receipt route");
        }
        if (!hasConsent(returnMode)) {
            throw new IllegalStateException(
                    "Mode consent has not been granted: " + returnMode);
        }
        if (returnMode == Mode.OFFLINE && !offlineAuthorised()) {
            throw new IllegalStateException("Offline Connectivity is not enabled or authorised");
        }
        if (pin.mode == Mode.TOP_SECRET && returnMode != Mode.TOP_SECRET) {
            throw new IllegalStateException("Top Secret receipts must use the pinned Tor route");
        }
        receiptRoutes.computeIfAbsent(conversationId, k -> EnumSet.noneOf(Mode.class))
                .add(returnMode);
        return true;
    }

    public synchronized Set<Mode> authorisedReceiptRoutes(String conversationId) {
        requireConversation(conversationId);
        EnumSet<Mode> routes = receiptRoutes.get(conversationId);
        return routes == null || routes.isEmpty()
                ? EnumSet.noneOf(Mode.class) : EnumSet.copyOf(routes);
    }

    public synchronized void endConversationSession(String conversationId,
                                                    boolean explicitUserConsent) {
        requirePin(conversationId);
        if (!explicitUserConsent) {
            throw new IllegalStateException("Explicit user consent required to end a session");
        }
        purgeConversation(conversationId);
        pins.remove(conversationId);
        receiptRoutes.remove(conversationId);
        pendingReceipts.values().removeIf(p -> conversationId.equals(p.conversationId));
    }

    /**
     * Failure/outage behaviour: stay on the pinned route and queue there. This method never
     * changes mode and never starts Offline Connectivity for a Tor-only conversation.
     */
    public synchronized Mode modeAfterTransportUnavailable(String conversationId) {
        return requirePin(conversationId).mode;
    }

    private void purgeConversation(String conversationId) {
        List<UUID> ids = new ArrayList<>();
        for (Record record : records.values()) {
            if (Objects.equals(conversationId, record.conversationId)) ids.add(record.id);
        }
        for (UUID id : ids) {
            if (offlinePackets.containsKey(id)) offline.cancel(id);
            offlinePackets.remove(id);
            records.remove(id);
        }
        pendingReceipts.values().removeIf(p -> conversationId.equals(p.conversationId));
    }

    private boolean offlineAuthorised() {
        return hasConsent(Mode.OFFLINE)
                && offlinePolicy.enabled
                && (offlinePolicy.allowNearbyDirect
                        || offlinePolicy.carryForOthers
                        || offlinePolicy.allowAuthorisedGateways);
    }

    private long offlineMaxTtl() {
        return Math.min(offlinePolicy.messageExpirySeconds, MAX_OFFLINE_TTL_SECONDS);
    }

    private boolean withinOfflineStorage(long addedBytes) {
        return offlinePackets.size() < offlinePolicy.maxPackets
                && offlineStoredBytes() + addedBytes <= offlinePolicy.maxStorageBytes;
    }

    private boolean receiptRouteAuthorised(Record record, Mode route) {
        return record != null && receiptRouteAuthorised(record.conversationId, route);
    }

    private boolean receiptRouteAuthorised(String conversationId, Mode route) {
        if (conversationId == null || route == null) return false;
        SessionPin pin = pins.get(conversationId);
        if (pin == null) return false;
        // Top Secret receipts must remain Tor-only; never downgrade to direct/proximity.
        if (pin.mode == Mode.TOP_SECRET && route != Mode.TOP_SECRET) return false;
        EnumSet<Mode> routes = receiptRoutes.get(conversationId);
        if (routes == null || !routes.contains(route)) return false;
        if (!hasConsent(route)) return false;
        return route != Mode.OFFLINE || offlineAuthorised();
    }

    private static String receiptKey(UUID targetId, boolean readReceipt) {
        return targetId.toString() + (readReceipt ? ":read" : ":delivery");
    }

    /**
     * Queue an encrypted envelope for Standard, Secret or Top Secret (relay) delivery.
     * The state starts at QUEUED; only an authenticated recipient receipt reaches DELIVERED.
     */
    public synchronized QueueResult queueOnlineMessage(UUID id, String conversationId,
                                                       byte[] sealed, long now, long expiresAt,
                                                       boolean hasAttachments) {
        Objects.requireNonNull(id, "id");
        requireConversation(conversationId);
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        expire(now);
        if (sealed == null || sealed.length < 1) {
            throw new IllegalArgumentException("Sealed envelope required");
        }
        SessionPin pin = requirePin(conversationId);
        if (pin.mode == Mode.OFFLINE) {
            throw new IllegalStateException("Offline conversation must use queueOfflineMessage");
        }
        if (!hasConsent(pin.mode)) {
            throw new IllegalStateException("Mode consent has been revoked");
        }
        if (expiresAt <= now) return QueueResult.EXPIRED;
        Record old = records.get(id);
        if (old != null) {
            return old.sameContent(null, pin.mode, conversationId, expiresAt, sealed)
                    ? QueueResult.DUPLICATE : QueueResult.CONFLICT;
        }
        records.put(id, new Record(id, conversationId, pin.mode, null, sealed, expiresAt,
                hasAttachments, false, DeliveryState.QUEUED));
        return QueueResult.QUEUED;
    }

    /**
     * Queue an offline envelope into the v0.2 bounded OfflineConnectivity queue. Requires a
     * conversation pinned to OFFLINE, explicit offline consent/policy, <=4 KiB sealed bytes,
     * no attachments initially, TTL <= configured maximum (and <=24 h), and bounded storage.
     */
    public synchronized QueueResult queueOfflineMessage(UUID id, String conversationId,
                                                        UUID destination, byte[] sealed,
                                                        long now, long expiresAt,
                                                        boolean hasAttachments) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(destination, "destination");
        requireConversation(conversationId);
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        expire(now);
        SessionPin pin = requirePin(conversationId);
        if (pin.mode != Mode.OFFLINE) {
            throw new IllegalStateException("Conversation is not pinned to Offline Connectivity");
        }
        if (!offlineAuthorised()) {
            throw new IllegalStateException("Offline Connectivity is not enabled or authorised");
        }
        if (hasAttachments) {
            throw new IllegalArgumentException("Offline attachments are disabled initially");
        }
        if (sealed == null || sealed.length < 1 || sealed.length > MAX_OFFLINE_PACKET_BYTES) {
            throw new IllegalArgumentException("Offline sealed envelope must be 1..4096 bytes");
        }
        if (expiresAt <= now) return QueueResult.EXPIRED;
        if (expiresAt - now > offlineMaxTtl()) return QueueResult.EXPIRED;
        Record old = records.get(id);
        if (old != null) {
            return old.sameContent(destination, Mode.OFFLINE, conversationId, expiresAt, sealed)
                    ? QueueResult.DUPLICATE : QueueResult.CONFLICT;
        }
        if (offline.mode() == OfflineConnectivity.Mode.OFF) return QueueResult.BLOCKED;
        if (!withinOfflineStorage(sealed.length)) return QueueResult.FULL;
        OfflineConnectivity.Packet packet = new OfflineConnectivity.Packet(
                id, destination, offline.mode(), expiresAt, sealed);
        OfflineConnectivity.Result result = offline.enqueue(packet, true, now);
        if (result == OfflineConnectivity.Result.STORED) {
            offlinePackets.put(id, packet);
            records.put(id, new Record(id, conversationId, Mode.OFFLINE, destination, sealed,
                    expiresAt, false, false, DeliveryState.QUEUED));
            return QueueResult.QUEUED;
        }
        if (result == OfflineConnectivity.Result.ENDPOINT) {
            throw new IllegalStateException("Unexpected endpoint result from enqueue");
        }
        return mapResult(result);
    }

    private static QueueResult mapResult(OfflineConnectivity.Result result) {
        switch (result) {
            case STORED: return QueueResult.QUEUED;
            case DUPLICATE: return QueueResult.DUPLICATE;
            case CONFLICT: return QueueResult.CONFLICT;
            case EXPIRED: return QueueResult.EXPIRED;
            case FULL: return QueueResult.FULL;
            case BLOCKED: return QueueResult.BLOCKED;
            case ENDPOINT: return QueueResult.QUEUED;
            default: throw new IllegalArgumentException("Unknown offline result");
        }
    }

    /**
     * Whether a queued offline packet may be offered over a local link. A TOP_SECRET record
     * can never be offered by proximity; this method returns false without changing its pin.
     */
    public synchronized boolean canOfferOffline(UUID id, OfflineConnectivity.Link link,
                                                boolean peerVerified,
                                                OfflineConnectivity.Mode peerMode,
                                                boolean recipientProven, long now) {
        Objects.requireNonNull(link, "link");
        Objects.requireNonNull(peerMode, "peerMode");
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        Record record = records.get(id);
        if (record == null || record.mode != Mode.OFFLINE) return false;
        if (record.expiresAt <= now || record.courierCargo) return false;
        if (record.state == DeliveryState.PENDING_ACK
                || record.state == DeliveryState.DELIVERED
                || record.state == DeliveryState.READ) return false;
        if (!offlineAuthorised()) return false;
        if (recipientProven) {
            if (!offlinePolicy.allowNearbyDirect) return false;
        } else if (!offlinePolicy.carryForOthers) {
            return false;
        }
        OfflineConnectivity.Packet packet = offlinePackets.get(id);
        if (packet == null) return false;
        OfflineConnectivity.Contact contact =
                new OfflineConnectivity.Contact(link, peerMode, peerVerified);
        return offline.canOffer(packet, contact, recipientProven, now);
    }

    /**
     * Sender-side authenticated courier acceptance: QUEUED -> CARRIED only. Never marks
     * DELIVERED; an authenticated recipient delivery receipt is still required for that.
     */
    public synchronized boolean markCarried(UUID id, boolean authenticatedCourierAcceptance,
                                            long now) {
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        Record record = records.get(id);
        if (record == null || record.mode != Mode.OFFLINE || record.courierCargo) return false;
        if (!authenticatedCourierAcceptance) return false;
        if (record.expiresAt <= now) return false;
        if (record.state != DeliveryState.QUEUED) return false;
        if (!offlineAuthorised() || !offlinePolicy.carryForOthers) return false;
        if (!offlinePackets.containsKey(id)) return false;
        record.state = DeliveryState.CARRIED;
        return true;
    }

    /**
     * Local transport progress (for example a radio ACK or completed local send). Moves
     * QUEUED/CARRIED to PENDING_ACK and never to DELIVERED. If transmission was interrupted,
     * call with false (or do not call) to retain the previous state for retry.
     */
    public synchronized boolean markTransmitted(UUID id, boolean localTransportProgress,
                                                long now) {
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        Record record = records.get(id);
        if (record == null || record.courierCargo) return false;
        if (record.expiresAt <= now) {
            removeRecord(record);
            return false;
        }
        if (!localTransportProgress) return false;
        if (record.state != DeliveryState.QUEUED && record.state != DeliveryState.CARRIED) {
            return false;
        }
        if (record.mode == Mode.OFFLINE) {
            if (!offlineAuthorised()) return false;
            if (offlinePackets.containsKey(id)) offline.cancel(id);
            offlinePackets.remove(id);
        } else if (!hasConsent(record.mode)) {
            return false;
        }
        record.state = DeliveryState.PENDING_ACK;
        return true;
    }

    /**
     * Courier-side acceptance puts cargo in CARRIED. Acceptance can never create a DELIVERED
     * or READ state; only an authenticated end-to-end recipient receipt may retire cargo.
     */
    public synchronized OfflineConnectivity.Result acceptOfflineCourier(
            UUID id, UUID destination, byte[] sealed, long expiresAt,
            OfflineConnectivity.Link link, boolean peerVerified,
            OfflineConnectivity.Mode peerMode, long now) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(link, "link");
        Objects.requireNonNull(peerMode, "peerMode");
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        expire(now);
        if (!hasConsent(Mode.OFFLINE) || !offlinePolicy.enabled || !offlinePolicy.carryForOthers) {
            return OfflineConnectivity.Result.BLOCKED;
        }
        if (sealed == null || sealed.length < 1 || sealed.length > MAX_OFFLINE_PACKET_BYTES) {
            throw new IllegalArgumentException("Offline sealed envelope must be 1..4096 bytes");
        }
        if (expiresAt <= now || expiresAt - now > offlineMaxTtl()) {
            return OfflineConnectivity.Result.EXPIRED;
        }
        Record old = records.get(id);
        if (old != null) {
            boolean same = old.courierCargo && old.mode == Mode.OFFLINE
                    && old.sameContent(destination, Mode.OFFLINE, null, expiresAt, sealed);
            return same ? OfflineConnectivity.Result.DUPLICATE
                    : OfflineConnectivity.Result.CONFLICT;
        }
        if (!withinOfflineStorage(sealed.length)) return OfflineConnectivity.Result.FULL;
        OfflineConnectivity.Packet packet = new OfflineConnectivity.Packet(
                id, destination, OfflineConnectivity.Mode.CARRY, expiresAt, sealed);
        OfflineConnectivity.Contact contact =
                new OfflineConnectivity.Contact(link, peerMode, peerVerified);
        OfflineConnectivity.Result result = offline.accept(packet, contact, false, now);
        if (result == OfflineConnectivity.Result.STORED) {
            offlinePackets.put(id, packet);
            records.put(id, new Record(id, null, Mode.OFFLINE, destination, sealed, expiresAt,
                    false, true, DeliveryState.CARRIED));
        }
        return result;
    }

    /**
     * Authenticated, committed end-to-end recipient delivery receipt over the default
     * authorised route (the conversation's pinned mode). Kept for existing callers.
     */
    public synchronized boolean applyDeliveryReceipt(UUID id, boolean authenticated,
                                                     boolean committed, long now) {
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        Record record = records.get(id);
        if (record == null) return false;
        return applyDeliveryReceipt(id, authenticated, committed, record.mode, now);
    }

    /**
     * Authenticated, committed recipient delivery receipt reconciled over a previously
     * authorised return route. The route must be recorded for this conversation with active
     * consent; reconciliation never changes the conversation's pinned mode. Allowed from
     * QUEUED, CARRIED or PENDING_ACK. Courier cargo never becomes DELIVERED.
     */
    public synchronized boolean applyDeliveryReceipt(UUID id, boolean authenticated,
                                                     boolean committed, Mode receiptMode,
                                                     long now) {
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        Record record = records.get(id);
        if (record == null) return false;
        if (record.expiresAt <= now) {
            removeRecord(record);
            return false;
        }
        if (!authenticated || !committed || record.courierCargo) return false;
        if (!receiptRouteAuthorised(record, receiptMode)) return false;
        if (record.state == DeliveryState.DELIVERED || record.state == DeliveryState.READ) {
            return true;
        }
        if (record.state != DeliveryState.QUEUED && record.state != DeliveryState.CARRIED
                && record.state != DeliveryState.PENDING_ACK) {
            return false;
        }
        record.state = DeliveryState.DELIVERED;
        if (record.mode == Mode.OFFLINE) {
            offline.retireVerified(id);
            offlinePackets.remove(id);
        }
        return true;
    }

    /** Optional authenticated read receipt; only after display and only from DELIVERED. */
    public synchronized boolean applyReadReceipt(UUID id, boolean authenticated,
                                                 boolean displayed, long now) {
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        Record record = records.get(id);
        if (record == null) return false;
        return applyReadReceipt(id, authenticated, displayed, record.mode, now);
    }

    /** Optional authenticated read receipt over a previously authorised return route. */
    public synchronized boolean applyReadReceipt(UUID id, boolean authenticated,
                                                 boolean displayed, Mode receiptMode,
                                                 long now) {
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        Record record = records.get(id);
        if (record == null) return false;
        if (record.expiresAt <= now) {
            removeRecord(record);
            return false;
        }
        if (!authenticated || !displayed || record.courierCargo) return false;
        if (!receiptRouteAuthorised(record, receiptMode)) return false;
        if (record.state == DeliveryState.READ) return true;
        if (record.state != DeliveryState.DELIVERED) return false;
        record.state = DeliveryState.READ;
        return true;
    }

    /**
     * Queue an encrypted return receipt (delivery or optional read). The receipt may stay
     * pending when no authorised return transport is currently available or its capacity
     * cannot carry the receipt. Queueing never marks the sender's message delivered.
     */
    public synchronized ReceiptQueueResult queuePendingReceipt(UUID targetId,
                                                                String conversationId,
                                                                boolean readReceipt,
                                                                long now, long expiresAt) {
        Objects.requireNonNull(targetId, "targetId");
        requireConversation(conversationId);
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        expire(now);
        SessionPin pin = requirePin(conversationId);
        if (!hasConsent(pin.mode)) return ReceiptQueueResult.BLOCKED;
        if (pin.mode == Mode.OFFLINE && !offlineAuthorised()) {
            return ReceiptQueueResult.BLOCKED;
        }
        if (expiresAt <= now) return ReceiptQueueResult.EXPIRED;
        if (expiresAt - now > MAX_OFFLINE_TTL_SECONDS) return ReceiptQueueResult.EXPIRED;
        String key = receiptKey(targetId, readReceipt);
        PendingReceipt old = pendingReceipts.get(key);
        if (old != null) {
            return old.conversationId.equals(conversationId) && old.expiresAt == expiresAt
                    ? ReceiptQueueResult.DUPLICATE : ReceiptQueueResult.CONFLICT;
        }
        pendingReceipts.put(key, new PendingReceipt(
                targetId, conversationId, readReceipt, expiresAt));
        return ReceiptQueueResult.QUEUED;
    }

    /**
     * Attempt to hand a pending receipt to an authorised transport. Unknown capacity (<= 0)
     * is unavailable; oversized or interrupted attempts retain the pending receipt for a
     * later authorised route. SENT only means local transport handoff — never recipient
     * delivery; the sender still requires the authenticated receipt to reach DELIVERED.
     */
    public synchronized ReceiptSendResult sendPendingReceipt(UUID targetId, boolean readReceipt,
                                                             Mode route, int completeFramedBytes,
                                                             int usableBudgetBytes,
                                                             boolean transmissionCompleted,
                                                             long now) {
        Objects.requireNonNull(route, "route");
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        if (completeFramedBytes <= 0) {
            throw new IllegalArgumentException("completeFramedBytes must be positive");
        }
        String key = receiptKey(targetId, readReceipt);
        PendingReceipt pending = pendingReceipts.get(key);
        if (pending == null) return ReceiptSendResult.NOT_PENDING;
        if (pending.expiresAt <= now) {
            pendingReceipts.remove(key);
            return ReceiptSendResult.EXPIRED;
        }
        if (!receiptRouteAuthorised(pending.conversationId, route)) {
            return ReceiptSendResult.UNAUTHORISED_ROUTE;
        }
        if (usableBudgetBytes <= 0) return ReceiptSendResult.UNKNOWN_CAPACITY;
        if (completeFramedBytes > usableBudgetBytes) return ReceiptSendResult.TOO_LARGE;
        if (!transmissionCompleted) return ReceiptSendResult.INTERRUPTED_REMAINS_PENDING;
        pendingReceipts.remove(key);
        return ReceiptSendResult.SENT;
    }

    public synchronized boolean hasPendingReceipt(UUID targetId, boolean readReceipt) {
        Objects.requireNonNull(targetId, "targetId");
        return pendingReceipts.containsKey(receiptKey(targetId, readReceipt));
    }

    public synchronized int pendingReceiptCount() {
        return pendingReceipts.size();
    }

    /**
     * Retire courier cargo only after a validated and committed authenticated recipient
     * delivery receipt. Courier acceptance alone must never reach DELIVERED or READ.
     */
    public synchronized boolean retireCourierCargo(UUID id, boolean authenticated,
                                                   boolean committed, long now) {
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        Record record = records.get(id);
        if (record == null || !record.courierCargo || record.mode != Mode.OFFLINE) return false;
        if (record.expiresAt <= now) {
            removeRecord(record);
            return false;
        }
        if (!authenticated || !committed) return false;
        offline.retireVerified(id);
        offlinePackets.remove(id);
        records.remove(id);
        return true;
    }

    public synchronized void cancel(UUID id) {
        if (id == null) return;
        if (offlinePackets.containsKey(id)) offline.cancel(id);
        offlinePackets.remove(id);
        records.remove(id);
        pendingReceipts.remove(receiptKey(id, false));
        pendingReceipts.remove(receiptKey(id, true));
    }

    /** Settings action: clear carried encrypted messages for others; never touches own queue. */
    public synchronized int clearCarriedMessages() {
        List<UUID> carried = new ArrayList<>();
        for (Record record : records.values()) {
            if (record.courierCargo && record.mode == Mode.OFFLINE) carried.add(record.id);
        }
        for (UUID id : carried) {
            offline.cancel(id);
            offlinePackets.remove(id);
            records.remove(id);
        }
        return carried.size();
    }

    /**
     * Purge expired records, pending receipts and v0.2 offline queue entries. Returns the
     * number of expired message records plus expired pending receipts.
     */
    public synchronized int expire(long now) {
        if (now < 0) throw new IllegalArgumentException("Invalid clock");
        offline.size(now); // triggers OfflineConnectivity expiry cleanup
        List<Record> expired = new ArrayList<>();
        for (Record record : records.values()) {
            if (record.expiresAt <= now) expired.add(record);
        }
        for (Record record : expired) removeRecord(record);
        int before = pendingReceipts.size();
        pendingReceipts.values().removeIf(p -> p.expiresAt <= now);
        int expiredReceipts = before - pendingReceipts.size();
        return expired.size() + expiredReceipts;
    }

    private void removeRecord(Record record) {
        if (offlinePackets.containsKey(record.id)) offline.cancel(record.id);
        offlinePackets.remove(record.id);
        records.remove(record.id);
    }

    public synchronized DeliveryState deliveryState(UUID id) {
        Record record = records.get(id);
        return record == null ? null : record.state;
    }

    public synchronized boolean isCourierCargo(UUID id) {
        Record record = records.get(id);
        return record != null && record.courierCargo;
    }

    private static void requireConversation(String conversationId) {
        if (conversationId == null || conversationId.trim().isEmpty()) {
            throw new IllegalArgumentException("Missing conversation id");
        }
    }
}
