package au.com.whiterabbit.secretsquirrels.mlsdev;

import static au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.BackgroundPolicy.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.Mode.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.QueueResult.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.Transport.*;

import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.UUID;

/** Host regression test for ADR-0002 and the four-mode transport state machine. */
public class TransportModeStateMachineTest {
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void throwsType(Class<? extends Throwable> type, Runnable action, String message) {
        try {
            action.run();
        } catch (Throwable error) {
            if (type.isInstance(error)) return;
            throw new AssertionError(message + " (wrong error: " + error + ")", error);
        }
        throw new AssertionError(message + " (no error)");
    }

    static TransportModeStateMachine.OfflinePolicy offlinePolicy(
            boolean carryForOthers, boolean nearbyDirect) {
        TransportModeStateMachine.OfflinePolicy policy =
                new TransportModeStateMachine.OfflinePolicy();
        policy.enabled = true;
        policy.allowNearbyDirect = nearbyDirect;
        policy.carryForOthers = carryForOthers;
        policy.allowAuthorisedGateways = true;
        return policy;
    }

    static byte[] bytes(int size, int fill) {
        byte[] out = new byte[size];
        java.util.Arrays.fill(out, (byte) fill);
        return out;
    }

    static void modeProfiles() {
        check(TransportModeStateMachine.transport(STANDARD)
                == TransportModeStateMachine.Transport.DIRECT_WSS, "standard transport");
        check(TransportModeStateMachine.transport(SECRET)
                == TransportModeStateMachine.Transport.DIRECT_WSS_METADATA_MINIMISED,
                "secret transport");
        check(TransportModeStateMachine.transport(TOP_SECRET)
                == TransportModeStateMachine.Transport.TOR_ONION, "top secret transport");
        check(TransportModeStateMachine.transport(OFFLINE)
                == TransportModeStateMachine.Transport.BLE_LOCAL_OPPORTUNISTIC,
                "offline transport");
        check(TransportModeStateMachine.requiresInternet(STANDARD), "standard internet");
        check(TransportModeStateMachine.requiresInternet(SECRET), "secret internet");
        check(TransportModeStateMachine.requiresInternet(TOP_SECRET), "top secret internet");
        check(!TransportModeStateMachine.requiresInternet(OFFLINE), "offline internet optional");
        check(TransportModeStateMachine.internetOptional(OFFLINE), "offline internet optional flag");
        for (TransportModeStateMachine.Mode mode : TransportModeStateMachine.Mode.values()) {
            check(TransportModeStateMachine.usesMlsE2ee(mode), "MLS E2EE every mode: " + mode);
        }
        check(TransportModeStateMachine.relaySeesIp(STANDARD), "standard relay sees IP");
        check(TransportModeStateMachine.relaySeesIp(SECRET), "secret relay sees IP");
        check(!TransportModeStateMachine.relaySeesIp(TOP_SECRET), "Tor hides IP from relay");
        check(!TransportModeStateMachine.relaySeesIp(OFFLINE), "offline local has no relay IP");
        check(TransportModeStateMachine.backgroundPolicy(STANDARD)
                == CONTENT_FREE_PUSH_OR_FOREGROUND, "standard background");
        check(TransportModeStateMachine.backgroundPolicy(SECRET)
                == CONTENT_FREE_PUSH_METADATA_MINIMISED, "secret background");
        check(TransportModeStateMachine.backgroundPolicy(TOP_SECRET)
                == FOREGROUND_OR_PERIODIC_NO_PUSH, "top secret background");
        check(TransportModeStateMachine.backgroundPolicy(OFFLINE)
                == OPPORTUNISTIC_BLE_BEST_EFFORT, "offline background");
        for (TransportModeStateMachine.Mode from : TransportModeStateMachine.Mode.values()) {
            for (TransportModeStateMachine.Mode to : TransportModeStateMachine.Mode.values()) {
                check(!TransportModeStateMachine.automaticFallbackAllowed(from, to),
                        "no automatic transition " + from + " -> " + to);
            }
        }
        check(TransportModeStateMachine.offlineSnapshotVersion() == 2,
                "v0.2 snapshot format required");
        check(TransportModeStateMachine.offlinePersistenceGatePassed(),
                "v0.1 consent defect must be fixed before persistence");
        TransportModeStateMachine state = new TransportModeStateMachine();
        for (TransportModeStateMachine.Mode mode : TransportModeStateMachine.Mode.values()) {
            check(!state.hasConsent(mode), "consent default off: " + mode);
        }
        check(!state.offlinePolicy().enabled, "offline default disabled");
    }

    static void consentPinningAndNoAutomaticProximityTransition() {
        TransportModeStateMachine state = new TransportModeStateMachine();
        throwsType(IllegalStateException.class,
                () -> state.pinConversation("tor", TOP_SECRET, 1, true),
                "mode consent required before pinning");
        state.setConsent(TOP_SECRET, true);
        throwsType(IllegalStateException.class,
                () -> state.pinConversation("tor", TOP_SECRET, 1, false),
                "explicit user consent required");
        TransportModeStateMachine.SessionPin pin =
                state.pinConversation("tor", TOP_SECRET, 1, true);
        check(pin.mode == TOP_SECRET && pin.sessionEpoch == 1, "pinned to top secret");
        throwsType(IllegalStateException.class,
                () -> state.pinConversation("tor", TOP_SECRET, 2, true),
                "existing conversation must not be silently re-pinned");
        UUID id = UUID.randomUUID();
        throwsType(IllegalStateException.class,
                () -> state.queueOfflineMessage(id, "tor", UUID.randomUUID(), bytes(16, 1),
                        100, 200, false),
                "Tor-only conversation cannot queue offline");
        check(!state.canOfferOffline(id, OfflineConnectivity.Link.BLUETOOTH, true,
                OfflineConnectivity.Mode.NEARBY_ONLY, true, 100),
                "Tor-only message cannot be offered over proximity");
        check(state.modeAfterTransportUnavailable("tor") == TOP_SECRET,
                "Tor outage never changes pinned mode or falls back to offline");
        check(state.deliveryState(id) == null, "no offline record created for Tor-only message");

        state.setConsent(OFFLINE, true);
        state.configureOffline(offlinePolicy(true, true));
        throwsType(IllegalStateException.class,
                () -> state.switchConversationMode("tor", OFFLINE, 2, false),
                "mode change needs explicit user consent");
        throwsType(IllegalArgumentException.class,
                () -> state.switchConversationMode("tor", OFFLINE, 1, true),
                "mode change needs a new session epoch");
        check(state.pinFor("tor").mode == TOP_SECRET, "failed switch leaves pin unchanged");
        TransportModeStateMachine.SessionPin switched =
                state.switchConversationMode("tor", OFFLINE, 2, true);
        check(switched.mode == OFFLINE && switched.sessionEpoch == 2,
                "explicit mode switch starts new session");

        state.setConsent(OFFLINE, false);
        check(!state.hasConsent(OFFLINE), "offline consent revoked independently");
        check(state.hasConsent(TOP_SECRET), "other mode consent remains independent");
    }

    static void onlineDeliveryStatesAndReplay() {
        TransportModeStateMachine state = new TransportModeStateMachine();
        state.setConsent(STANDARD, true);
        state.pinConversation("std", STANDARD, 1, true);
        UUID id = UUID.randomUUID();
        byte[] sealed = bytes(24, 7);
        check(state.queueOnlineMessage(id, "std", sealed, 100, 700, false) == QUEUED,
                "standard message queued");
        check(state.deliveryState(id) == TransportModeStateMachine.DeliveryState.QUEUED,
                "starts queued");
        check(state.queueOnlineMessage(id, "std", sealed, 100, 700, false) == DUPLICATE,
                "idempotent duplicate");
        check(state.queueOnlineMessage(id, "std", bytes(24, 8), 100, 700, false) == CONFLICT,
                "same id different envelope conflicts");
        check(state.queueOnlineMessage(UUID.randomUUID(), "std", sealed, 100, 100, false)
                == EXPIRED, "expired at enqueue");
        check(!state.applyDeliveryReceipt(id, false, true, 101),
                "unauthenticated receipt rejected");
        check(!state.applyDeliveryReceipt(id, true, false, 101),
                "uncommitted receipt rejected");
        check(state.deliveryState(id) == TransportModeStateMachine.DeliveryState.QUEUED,
                "invalid receipt leaves queued");
        check(!state.applyReadReceipt(id, true, true, 102),
                "read cannot precede delivery");
        check(state.applyDeliveryReceipt(id, true, true, 103), "authenticated delivery receipt");
        check(state.deliveryState(id) == TransportModeStateMachine.DeliveryState.DELIVERED,
                "delivered");
        check(!state.applyReadReceipt(id, false, true, 104), "unauthenticated read rejected");
        check(!state.applyReadReceipt(id, true, false, 104), "read needs display");
        check(state.applyReadReceipt(id, true, true, 105), "authenticated read receipt");
        check(state.deliveryState(id) == TransportModeStateMachine.DeliveryState.READ, "read");
        check(state.applyDeliveryReceipt(id, true, true, 106), "duplicate receipt idempotent");
        check(state.deliveryState(id) == TransportModeStateMachine.DeliveryState.READ,
                "receipt does not regress read");

        UUID expiry = UUID.randomUUID();
        check(state.queueOnlineMessage(expiry, "std", sealed, 100, 200, false) == QUEUED,
                "queued for expiry test");
        check(state.expire(200) >= 1, "expired record purged");
        check(state.deliveryState(expiry) == null, "expired record gone");
        check(!state.applyDeliveryReceipt(expiry, true, true, 201),
                "expired message cannot be delivered");
    }

    static void offlineQueuePolicyAndDelivery() {
        TransportModeStateMachine state = new TransportModeStateMachine();
        state.setConsent(OFFLINE, true);
        TransportModeStateMachine.OfflinePolicy policy = offlinePolicy(true, true);
        policy.maxPackets = 2;
        policy.maxStorageBytes = 300;
        policy.messageExpirySeconds = 3600;
        state.configureOffline(policy);
        check(state.offlinePolicy().maxPackets == 2, "policy copy");
        check(state.offlinePolicy().messageExpirySeconds == 3600, "policy expiry");

        final TransportModeStateMachine.OfflinePolicy badPackets = offlinePolicy(true, true);
        badPackets.maxPackets = 129;
        throwsType(IllegalArgumentException.class, () -> state.configureOffline(badPackets),
                "packet cap bounded");
        final TransportModeStateMachine.OfflinePolicy badBytes = offlinePolicy(true, true);
        badBytes.maxStorageBytes = TransportModeStateMachine.MAX_OFFLINE_STORAGE_BYTES + 1;
        throwsType(IllegalArgumentException.class, () -> state.configureOffline(badBytes),
                "storage byte cap bounded");
        final TransportModeStateMachine.OfflinePolicy badTtl = offlinePolicy(true, true);
        badTtl.messageExpirySeconds = 86401;
        throwsType(IllegalArgumentException.class, () -> state.configureOffline(badTtl),
                "TTL bounded to 24h");

        state.pinConversation("off", OFFLINE, 1, true);
        UUID id = UUID.randomUUID();
        UUID dest = UUID.randomUUID();
        throwsType(IllegalArgumentException.class,
                () -> state.queueOfflineMessage(id, "off", dest, bytes(16, 1), 100, 200, true),
                "offline attachments disabled initially");
        throwsType(IllegalArgumentException.class,
                () -> state.queueOfflineMessage(id, "off", dest, bytes(4097, 1), 100, 200, false),
                "offline sealed envelope max 4 KiB");
        check(state.queueOfflineMessage(id, "off", dest, bytes(16, 1), 100, 3701, false)
                == EXPIRED, "configured shorter TTL enforced");
        check(state.queueOfflineMessage(id, "off", dest, bytes(100, 1), 100, 700, false)
                == QUEUED, "offline message queued");
        check(state.offlineStoredCount() == 1 && state.offlineStoredBytes() == 100,
                "bounded offline storage accounting");
        check(state.queueOfflineMessage(id, "off", dest, bytes(100, 1), 100, 700, false)
                == DUPLICATE, "offline duplicate idempotent");
        check(state.queueOfflineMessage(id, "off", dest, bytes(100, 2), 100, 700, false)
                == CONFLICT, "offline conflict detected");

        UUID second = UUID.randomUUID();
        check(state.queueOfflineMessage(second, "off", UUID.randomUUID(), bytes(100, 3),
                100, 700, false) == QUEUED, "second offline packet queued");
        UUID third = UUID.randomUUID();
        check(state.queueOfflineMessage(third, "off", UUID.randomUUID(), bytes(16, 4),
                100, 700, false) == FULL, "custom packet allocation enforced");
        check(state.queueOfflineMessage(UUID.randomUUID(), "off", UUID.randomUUID(),
                bytes(101, 5), 100, 700, false) == FULL, "byte allocation and packet cap enforced");

        // Byte allocation is independently enforced when packet count allows, and expiry
        // releases bounded storage.
        TransportModeStateMachine byteCap = new TransportModeStateMachine();
        byteCap.setConsent(OFFLINE, true);
        TransportModeStateMachine.OfflinePolicy bytePolicy = offlinePolicy(false, true);
        bytePolicy.maxPackets = 10;
        bytePolicy.maxStorageBytes = 150;
        byteCap.configureOffline(bytePolicy);
        byteCap.pinConversation("cap", OFFLINE, 1, true);
        check(byteCap.queueOfflineMessage(UUID.randomUUID(), "cap", UUID.randomUUID(),
                bytes(100, 1), 100, 700, false) == QUEUED, "under byte cap");
        check(byteCap.queueOfflineMessage(UUID.randomUUID(), "cap", UUID.randomUUID(),
                bytes(60, 2), 100, 700, false) == FULL, "byte cap enforced independently");
        check(byteCap.expire(700) == 1, "expired packet purged");
        check(byteCap.queueOfflineMessage(UUID.randomUUID(), "cap", UUID.randomUUID(),
                bytes(100, 3), 700, 1400, false) == QUEUED, "expiry frees bounded storage");

        check(state.canOfferOffline(id, OfflineConnectivity.Link.BLUETOOTH, true,
                OfflineConnectivity.Mode.CARRY, true, 101), "verified direct offer");
        check(!state.canOfferOffline(id, OfflineConnectivity.Link.BLUETOOTH, false,
                OfflineConnectivity.Mode.CARRY, true, 101), "unverified contact rejected");
        check(state.canOfferOffline(id, OfflineConnectivity.Link.BLUETOOTH, true,
                OfflineConnectivity.Mode.CARRY, false, 101), "CARRY courier offer");
        check(!state.canOfferOffline(id, OfflineConnectivity.Link.BLUETOOTH, true,
                OfflineConnectivity.Mode.NEARBY_ONLY, false, 101),
                "non-CARRY peer cannot accept courier offer");

        check(!state.markCarried(id, false, 101), "unauthenticated courier handoff rejected");
        check(state.markCarried(id, true, 101), "authenticated courier handoff");
        check(state.deliveryState(id) == TransportModeStateMachine.DeliveryState.CARRIED,
                "courier acceptance gives carried, not delivered");
        check(!state.markCarried(id, true, 102), "carried is not re-applied");
        check(!state.applyReadReceipt(id, true, true, 102), "carried cannot become read");
        check(state.deliveryState(id) == TransportModeStateMachine.DeliveryState.CARRIED,
                "state remains carried before recipient receipt");
        check(state.applyDeliveryReceipt(id, true, true, 103), "authenticated delivery receipt");
        check(state.deliveryState(id) == TransportModeStateMachine.DeliveryState.DELIVERED,
                "delivered after authenticated receipt");
        check(state.offlineStoredCount() == 1, "verified delivery retires own offline packet");
        check(state.applyReadReceipt(id, true, true, 104), "optional authenticated read receipt");
        check(state.deliveryState(id) == TransportModeStateMachine.DeliveryState.READ, "read");

        // Revocation purges offline state and disables the master policy.
        state.setConsent(OFFLINE, false);
        check(state.pinFor("off") == null, "offline consent revocation clears pins");
        check(state.offlineStoredCount() == 0, "offline consent revocation purges queue");
        check(!state.offlinePolicy().enabled, "offline master switch disabled on revocation");
    }

    static void courierCargoNeverDelivered() {
        TransportModeStateMachine courier = new TransportModeStateMachine();
        courier.setConsent(OFFLINE, true);
        courier.configureOffline(offlinePolicy(true, false));
        UUID id = UUID.randomUUID();
        UUID dest = UUID.randomUUID();
        byte[] sealed = bytes(64, 9);
        long now = 100, expires = 700;
        check(courier.acceptOfflineCourier(id, dest, sealed, expires,
                OfflineConnectivity.Link.BLUETOOTH, false, OfflineConnectivity.Mode.CARRY, now)
                == OfflineConnectivity.Result.BLOCKED, "unverified peer cannot hand cargo");
        check(courier.acceptOfflineCourier(id, dest, sealed, expires,
                OfflineConnectivity.Link.BLUETOOTH, true, OfflineConnectivity.Mode.NEARBY_ONLY, now)
                == OfflineConnectivity.Result.BLOCKED, "nearby-only peer cannot hand cargo");
        check(courier.acceptOfflineCourier(id, dest, sealed, expires,
                OfflineConnectivity.Link.BLUETOOTH, true, OfflineConnectivity.Mode.CARRY, now)
                == OfflineConnectivity.Result.STORED, "verified CARRY cargo accepted");
        check(courier.acceptOfflineCourier(id, dest, sealed, expires,
                OfflineConnectivity.Link.BLUETOOTH, true, OfflineConnectivity.Mode.CARRY, now)
                == OfflineConnectivity.Result.DUPLICATE, "duplicate cargo replay idempotent");
        check(courier.acceptOfflineCourier(id, dest, bytes(64, 8), expires,
                OfflineConnectivity.Link.BLUETOOTH, true, OfflineConnectivity.Mode.CARRY, now)
                == OfflineConnectivity.Result.CONFLICT, "conflicting cargo replay rejected");
        check(courier.deliveryState(id) == TransportModeStateMachine.DeliveryState.CARRIED,
                "courier acceptance is carried");
        check(courier.isCourierCargo(id), "marked as courier cargo");
        check(!courier.applyDeliveryReceipt(id, true, true, 110),
                "courier acceptance/receipt cannot create delivered on cargo");
        check(!courier.applyReadReceipt(id, true, true, 111),
                "courier cargo cannot become read");
        check(courier.deliveryState(id) == TransportModeStateMachine.DeliveryState.CARRIED,
                "cargo stays carried");
        check(!courier.retireCourierCargo(id, false, true, 112),
                "unauthenticated return receipt cannot retire cargo");
        check(courier.retireCourierCargo(id, true, true, 112),
                "authenticated committed recipient receipt retires cargo");
        check(courier.deliveryState(id) == null && courier.offlineStoredCount() == 0,
                "retired cargo removed");
        check(courier.acceptOfflineCourier(id, dest, sealed, expires,
                OfflineConnectivity.Link.BLUETOOTH, true, OfflineConnectivity.Mode.CARRY, now)
                == OfflineConnectivity.Result.STORED, "fresh cargo accepted");
        check(courier.clearCarriedMessages() == 1, "clear carried messages action");
        check(courier.offlineStoredCount() == 0, "carried messages purged");

        TransportModeStateMachine noCarry = new TransportModeStateMachine();
        noCarry.setConsent(OFFLINE, true);
        noCarry.configureOffline(offlinePolicy(false, true));
        check(noCarry.acceptOfflineCourier(id, dest, sealed, expires,
                OfflineConnectivity.Link.BLUETOOTH, true, OfflineConnectivity.Mode.CARRY, now)
                == OfflineConnectivity.Result.BLOCKED, "carry consent required");
    }

    static void v01SnapshotConsentDefectResolved() throws Exception {
        OfflineConnectivity q = new OfflineConnectivity();
        q.setMode(OfflineConnectivity.Mode.NEARBY_ONLY);
        UUID id = UUID.randomUUID(), dest = UUID.randomUUID();
        OfflineConnectivity.Packet near = new OfflineConnectivity.Packet(
                id, dest, OfflineConnectivity.Mode.NEARBY_ONLY, 600, bytes(16, 3));
        check(q.enqueue(near, true, 1) == OfflineConnectivity.Result.STORED, "nearby queued");
        byte[] snapshot = q.snapshot(2);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(snapshot))) {
            check(in.readInt() == OfflineConnectivity.SNAPSHOT_VERSION,
                    "snapshot version 2 written first");
        }
        OfflineConnectivity restored = OfflineConnectivity.restore(
                snapshot, OfflineConnectivity.Mode.CARRY, 3);
        OfflineConnectivity.Contact courier = new OfflineConnectivity.Contact(
                OfflineConnectivity.Link.BLUETOOTH, OfflineConnectivity.Mode.CARRY, true);
        check(!restored.canOffer(near, courier, false, 4),
                "v0.1 defect: restored nearby-only packet must not become courier-forwardable");
        check(restored.canOffer(near, courier, true, 4),
                "verified direct endpoint delivery remains possible");
        check(!restored.renewForCarry(id, false, 4), "explicit renewal required");
        check(restored.renewForCarry(id, true, 4), "explicit renewed consent allows carry");
        check(restored.canOffer(near.withConsent(OfflineConnectivity.Mode.CARRY),
                courier, false, 5), "renewed packet eligible for carry");
    }

    public static void main(String[] args) throws Exception {
        modeProfiles();
        consentPinningAndNoAutomaticProximityTransition();
        onlineDeliveryStatesAndReplay();
        offlineQueuePolicyAndDelivery();
        courierCargoNeverDelivered();
        v01SnapshotConsentDefectResolved();
        System.out.println(
                "PASS transport mode state machine: four modes, MLS invariant, consent, pinning, "
                        + "no automatic Tor->offline, offline policy/limits, delivery states, "
                        + "courier cargo and v0.2 snapshot consent");
    }
}
