package au.com.whiterabbit.secretsquirrels.mlsdev;

import static au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.DeliveryState.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.Mode.*;

import au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.DeliveryState;
import au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.Mode;
import au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.QueueResult;
import au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.ReceiptQueueResult;
import au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachine.ReceiptSendResult;
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity;
import java.util.EnumSet;
import java.util.UUID;

/** Host regression for 7E.5 pending acknowledgement and delayed receipt reconciliation. */
public final class ConstrainedDeliveryTest {
    static int checks;

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    static void throwsType(Class<? extends Throwable> type, Runnable action, String message) {
        try {
            action.run();
        } catch (Throwable error) {
            if (type.isInstance(error)) {
                checks++;
                return;
            }
            throw new AssertionError(message + " (wrong error: " + error + ")", error);
        }
        throw new AssertionError(message + " (no error)");
    }

    static byte[] bytes(int size, int fill) {
        byte[] out = new byte[size];
        java.util.Arrays.fill(out, (byte) fill);
        return out;
    }

    static TransportModeStateMachine offlineMachine(boolean carry) {
        TransportModeStateMachine state = new TransportModeStateMachine();
        state.setConsent(OFFLINE, true);
        TransportModeStateMachine.OfflinePolicy policy =
                new TransportModeStateMachine.OfflinePolicy();
        policy.enabled = true;
        policy.allowNearbyDirect = true;
        policy.carryForOthers = carry;
        policy.allowAuthorisedGateways = true;
        state.configureOffline(policy);
        return state;
    }

    static void pendingAckIsNotDelivery() {
        TransportModeStateMachine state = offlineMachine(true);
        state.pinConversation("c", OFFLINE, 1, true);
        UUID id = UUID.randomUUID();
        check(state.queueOfflineMessage(id, "c", UUID.randomUUID(), bytes(16, 4),
                100, 700, false) == QueueResult.QUEUED, "offline message queued");
        check(state.offlineStoredCount() == 1, "offline packet held before transmit");

        // Interrupted send keeps the original state and queued packet.
        check(!state.markTransmitted(id, false, 101), "interrupted transport progress rejected");
        check(state.deliveryState(id) == QUEUED, "interrupted delivery remains QUEUED");
        check(state.offlineStoredCount() == 1, "packet retained after interrupted send");

        // Radio/local transport ACK moves only to PENDING_ACK.
        check(state.markTransmitted(id, true, 101), "local transport progress");
        check(state.deliveryState(id) == PENDING_ACK, "radio ACK gives PENDING_ACK");
        check(state.deliveryState(id) != DELIVERED, "radio ACK is not recipient delivery");
        check(state.offlineStoredCount() == 0, "transmitted packet leaves offline queue");
        check(!state.markTransmitted(id, true, 102), "duplicate local progress no-op");

        check(!state.applyDeliveryReceipt(id, false, true, 103), "unauthenticated receipt");
        check(!state.applyDeliveryReceipt(id, true, false, 103), "uncommitted receipt");
        check(!state.applyReadReceipt(id, true, true, 104), "pending ack cannot become READ");
        check(state.deliveryState(id) == PENDING_ACK, "still pending ack after rejected receipts");

        // STANDARD is not a previously authorised return route for this conversation.
        check(!state.applyDeliveryReceipt(id, true, true, STANDARD, 105),
                "unauthorised return route rejected");
        check(state.deliveryState(id) == PENDING_ACK, "state unchanged after unauthorised route");

        check(state.applyDeliveryReceipt(id, true, true, OFFLINE, 106),
                "authenticated receipt over default authorised route");
        check(state.deliveryState(id) == DELIVERED, "only authenticated receipt delivers");
        check(state.applyDeliveryReceipt(id, true, true, OFFLINE, 107),
                "duplicate receipt idempotent");
        check(state.deliveryState(id) == DELIVERED, "duplicate receipt does not regress");
        check(state.applyReadReceipt(id, true, true, OFFLINE, 108), "read receipt after display");
        check(state.deliveryState(id) == READ, "read state");
        check(state.applyReadReceipt(id, true, true, OFFLINE, 109),
                "duplicate read receipt idempotent");
        check(state.deliveryState(id) == READ, "read stays read");
    }

    static void courierAcceptanceNeverDelivers() {
        TransportModeStateMachine sender = offlineMachine(true);
        sender.pinConversation("c", OFFLINE, 1, true);
        UUID id = UUID.randomUUID();
        UUID dest = UUID.randomUUID();
        byte[] sealed = bytes(32, 7);
        check(sender.queueOfflineMessage(id, "c", dest, sealed, 100, 700, false) == QueueResult.QUEUED,
                "message queued for courier test");
        check(sender.markCarried(id, true, 101), "authenticated courier acceptance");
        check(sender.deliveryState(id) == CARRIED, "courier acceptance is CARRIED");
        check(sender.deliveryState(id) != DELIVERED, "courier acceptance is not delivery");
        check(sender.markTransmitted(id, true, 102), "then local transport progress");
        check(sender.deliveryState(id) == PENDING_ACK, "pending ack after courier+radio");
        check(sender.applyDeliveryReceipt(id, true, true, OFFLINE, 103),
                "authenticated recipient receipt delivers");

        TransportModeStateMachine courier = offlineMachine(true);
        check(courier.acceptOfflineCourier(id, dest, sealed, 700,
                OfflineConnectivity.Link.BLUETOOTH, true,
                OfflineConnectivity.Mode.CARRY, 100) == OfflineConnectivity.Result.STORED,
                "courier accepts cargo");
        check(courier.deliveryState(id) == CARRIED, "courier cargo state CARRIED");
        check(!courier.applyDeliveryReceipt(id, true, true, OFFLINE, 101),
                "cargo never becomes DELIVERED");
        check(!courier.applyReadReceipt(id, true, true, OFFLINE, 102),
                "cargo never becomes READ");
        check(courier.retireCourierCargo(id, true, true, 103),
                "validated recipient receipt retires cargo");
        check(courier.deliveryState(id) == null, "cargo removed after retire");
    }

    static void delayedReceiptOnlyOverAuthorisedRoutes() {
        TransportModeStateMachine state = offlineMachine(true);
        state.setConsent(STANDARD, true);
        state.pinConversation("c", OFFLINE, 1, true);
        check(state.authorisedReceiptRoutes("c").equals(EnumSet.of(OFFLINE)),
                "default receipt route is pinned mode only");

        UUID first = UUID.randomUUID();
        check(state.queueOfflineMessage(first, "c", UUID.randomUUID(), bytes(16, 1),
                100, 700, false) == QueueResult.QUEUED, "first message queued");
        check(state.markTransmitted(first, true, 101), "first message pending ack");
        check(!state.applyDeliveryReceipt(first, true, true, STANDARD, 102),
                "STANDARD not authorised yet");
        check(state.deliveryState(first) == PENDING_ACK, "remains pending ack");
        throwsType(IllegalStateException.class,
                () -> state.authoriseReceiptRoute("c", STANDARD, false),
                "explicit consent required to authorise receipt route");
        check(state.authoriseReceiptRoute("c", STANDARD, true),
                "explicitly authorised STANDARD receipt route");
        check(state.authorisedReceiptRoutes("c").equals(EnumSet.of(OFFLINE, STANDARD)),
                "route added without changing message pin");
        check(state.pinFor("c").mode == OFFLINE, "conversation still pinned to OFFLINE");
        check(state.applyDeliveryReceipt(first, true, true, STANDARD, 103),
                "delayed receipt reconciles over authorised STANDARD route");
        check(state.deliveryState(first) == DELIVERED, "delivered after delayed receipt");

        UUID second = UUID.randomUUID();
        check(state.queueOfflineMessage(second, "c", UUID.randomUUID(), bytes(16, 2),
                100, 700, false) == QueueResult.QUEUED, "second message queued");
        check(state.markTransmitted(second, true, 101), "second pending ack");
        check(state.applyDeliveryReceipt(second, true, true, OFFLINE, 102),
                "second delivered over default route");
        check(state.applyReadReceipt(second, true, true, STANDARD, 103),
                "read receipt over authorised route");
        check(state.deliveryState(second) == READ, "read state");
        check(!state.applyReadReceipt(second, true, true, SECRET, 104),
                "read receipt over unauthorised route rejected");
        check(state.deliveryState(second) == READ, "read unchanged by rejected route");

        // TOP_SECRET must never downgrade receipts to proximity/direct routes.
        TransportModeStateMachine top = new TransportModeStateMachine();
        top.setConsent(TOP_SECRET, true);
        top.setConsent(OFFLINE, true);
        TransportModeStateMachine.OfflinePolicy policy =
                new TransportModeStateMachine.OfflinePolicy();
        policy.enabled = true;
        policy.allowNearbyDirect = true;
        top.configureOffline(policy);
        top.pinConversation("t", TOP_SECRET, 1, true);
        check(top.authorisedReceiptRoutes("t").equals(EnumSet.of(TOP_SECRET)),
                "top secret default receipt route is Tor only");
        throwsType(IllegalStateException.class,
                () -> top.authoriseReceiptRoute("t", OFFLINE, true),
                "top secret receipt route stays Tor-only");
        UUID topId = UUID.randomUUID();
        check(top.queueOnlineMessage(topId, "t", bytes(16, 3), 100, 700, false) == QueueResult.QUEUED,
                "top secret message queued");
        check(top.markTransmitted(topId, true, 101), "top secret pending ack");
        check(!top.applyDeliveryReceipt(topId, true, true, OFFLINE, 102),
                "top secret receipt cannot come from proximity");
        check(top.deliveryState(topId) == PENDING_ACK, "top secret remains pending");
        check(top.applyDeliveryReceipt(topId, true, true, TOP_SECRET, 103),
                "top secret receipt over Tor authorised route");
        check(top.deliveryState(topId) == DELIVERED, "top secret delivered");

        // Expiry discards pending acknowledgement state and rejects late receipt.
        UUID expired = UUID.randomUUID();
        check(state.queueOfflineMessage(expired, "c", UUID.randomUUID(), bytes(16, 9),
                100, 200, false) == QueueResult.QUEUED, "expiring message queued");
        check(state.markTransmitted(expired, true, 101), "expiring message pending ack");
        check(!state.applyDeliveryReceipt(expired, true, true, OFFLINE, 200),
                "receipt at expiry rejected");
        check(state.deliveryState(expired) == null, "expired pending message purged");
    }

    static void pendingReceiptsBudgetsInterruptionsExpiryAndRevocation() {
        TransportModeStateMachine recipient = offlineMachine(false);
        recipient.setConsent(STANDARD, true);
        recipient.pinConversation("c", OFFLINE, 1, true);
        UUID msg = UUID.randomUUID();
        check(recipient.queuePendingReceipt(msg, "c", false, 100, 700)
                == ReceiptQueueResult.QUEUED, "pending delivery receipt queued");
        check(recipient.queuePendingReceipt(msg, "c", false, 100, 700)
                == ReceiptQueueResult.DUPLICATE, "duplicate pending receipt suppressed");
        check(recipient.queuePendingReceipt(msg, "c", false, 100, 701)
                == ReceiptQueueResult.CONFLICT, "conflicting pending receipt rejected");
        check(recipient.queuePendingReceipt(msg, "c", true, 100, 700)
                == ReceiptQueueResult.QUEUED, "separate pending read receipt queued");
        check(recipient.pendingReceiptCount() == 2, "two pending receipts");

        // Unknown capacity is unavailable and retains pending receipt.
        for (int bad : new int[] {0, -1}) {
            check(recipient.sendPendingReceipt(msg, false, OFFLINE, 228, bad, true, 101)
                    == ReceiptSendResult.UNKNOWN_CAPACITY,
                    "unknown capacity unavailable " + bad);
            check(recipient.hasPendingReceipt(msg, false), "pending retained after unknown");
        }
        // Legacy receipt frame (70B -> framed 292) does not fit 233; pending remains.
        check(recipient.sendPendingReceipt(msg, false, OFFLINE, 292, 233, true, 102)
                == ReceiptSendResult.TOO_LARGE, "legacy receipt too large");
        check(recipient.hasPendingReceipt(msg, false), "pending retained after too large");
        // Interrupted handoff keeps pending receipt.
        check(recipient.sendPendingReceipt(msg, false, OFFLINE, 228, 233, false, 103)
                == ReceiptSendResult.INTERRUPTED_REMAINS_PENDING,
                "interrupted receipt handoff remains pending");
        check(recipient.hasPendingReceipt(msg, false), "pending retained after interruption");
        // STANDARD not yet authorised for receipts.
        check(recipient.sendPendingReceipt(msg, false, STANDARD, 228, 233, true, 104)
                == ReceiptSendResult.UNAUTHORISED_ROUTE, "unauthorised route rejected");
        check(recipient.hasPendingReceipt(msg, false), "pending retained after bad route");

        // Authorise STANDARD explicitly; delayed receipt can now go.
        check(recipient.authoriseReceiptRoute("c", STANDARD, true),
                "authorise STANDARD receipt route");
        check(recipient.sendPendingReceipt(msg, false, STANDARD, 228, 233, true, 105)
                == ReceiptSendResult.SENT, "delayed compact receipt sent over STANDARD");
        check(!recipient.hasPendingReceipt(msg, false), "sent delivery receipt removed");
        check(recipient.hasPendingReceipt(msg, true), "read receipt still pending");
        check(recipient.sendPendingReceipt(msg, false, STANDARD, 228, 233, true, 106)
                == ReceiptSendResult.NOT_PENDING, "duplicate send rejected");

        // Exact-fit and one-byte overflow for the read receipt.
        check(recipient.sendPendingReceipt(msg, true, OFFLINE, 228, 227, true, 106)
                == ReceiptSendResult.TOO_LARGE, "receipt one byte over rejected");
        check(recipient.hasPendingReceipt(msg, true), "read pending after overflow");
        check(recipient.sendPendingReceipt(msg, true, OFFLINE, 228, 228, true, 107)
                == ReceiptSendResult.SENT, "exact-fit receipt sent");
        check(!recipient.hasPendingReceipt(msg, true), "read receipt removed after send");

        // Pending receipt expiry.
        UUID expiring = UUID.randomUUID();
        check(recipient.queuePendingReceipt(expiring, "c", false, 100, 200)
                == ReceiptQueueResult.QUEUED, "expiring pending receipt queued");
        check(recipient.sendPendingReceipt(expiring, false, OFFLINE, 228, 233, true, 200)
                == ReceiptSendResult.EXPIRED, "expired pending receipt rejected");
        check(!recipient.hasPendingReceipt(expiring, false), "expired pending receipt purged");
        check(recipient.queuePendingReceipt(expiring, "c", false, 210, 300)
                == ReceiptQueueResult.QUEUED, "second expiring receipt queued");
        check(recipient.expire(300) >= 1, "expire purges pending receipt");
        check(!recipient.hasPendingReceipt(expiring, false), "pending receipt expired by sweep");

        // Consent revocation removes the route; delayed send is rejected. Revoking the
        // conversation's pinned mode removes the pin and purges pending receipts.
        UUID msg2 = UUID.randomUUID();
        check(recipient.queuePendingReceipt(msg2, "c", false, 400, 700)
                == ReceiptQueueResult.QUEUED, "pending receipt before revocation");
        recipient.setConsent(STANDARD, false);
        check(!recipient.authorisedReceiptRoutes("c").contains(STANDARD),
                "revoked route removed from authorised routes");
        check(recipient.sendPendingReceipt(msg2, false, STANDARD, 228, 233, true, 401)
                == ReceiptSendResult.UNAUTHORISED_ROUTE,
                "revoked route cannot reconcile");
        check(recipient.hasPendingReceipt(msg2, false), "pending retained while offline pin lives");
        recipient.setConsent(OFFLINE, false);
        check(recipient.pinFor("c") == null, "offline consent revocation removes pin");
        check(recipient.pendingReceiptCount() == 0, "revocation purges pending receipts");
        throwsType(IllegalStateException.class,
                () -> recipient.queuePendingReceipt(UUID.randomUUID(), "c", false, 500, 700),
                "revoked conversation cannot queue receipts");

        // Sender-side consent revocation purges pending acknowledgement state.
        TransportModeStateMachine sender = offlineMachine(true);
        sender.pinConversation("s", OFFLINE, 1, true);
        UUID sid = UUID.randomUUID();
        check(sender.queueOfflineMessage(sid, "s", UUID.randomUUID(), bytes(16, 6),
                100, 700, false) == QueueResult.QUEUED, "sender message queued");
        check(sender.markTransmitted(sid, true, 101), "sender pending ack");
        sender.setConsent(OFFLINE, false);
        check(sender.deliveryState(sid) == null, "revocation purges sender pending record");
        check(!sender.applyDeliveryReceipt(sid, true, true, OFFLINE, 102),
                "revoked sender rejects receipt");

        // Authorising a receipt route does not survive revocation of that mode alone on
        // an OFFLINE conversation; default OFFLINE route remains usable.
        TransportModeStateMachine routeState = offlineMachine(false);
        routeState.setConsent(STANDARD, true);
        routeState.pinConversation("r", OFFLINE, 1, true);
        UUID rid = UUID.randomUUID();
        check(routeState.queueOfflineMessage(rid, "r", UUID.randomUUID(), bytes(16, 8),
                100, 700, false) == QueueResult.QUEUED, "route message queued");
        check(routeState.markTransmitted(rid, true, 101), "route message pending ack");
        check(routeState.authoriseReceiptRoute("r", STANDARD, true), "authorise STANDARD");
        routeState.setConsent(STANDARD, false);
        check(!routeState.applyDeliveryReceipt(rid, true, true, STANDARD, 102),
                "revoked route receipt rejected");
        check(routeState.deliveryState(rid) == PENDING_ACK, "pending ack retained");
        check(routeState.applyDeliveryReceipt(rid, true, true, OFFLINE, 103),
                "default OFFLINE route still reconciles");
        check(routeState.deliveryState(rid) == DELIVERED, "delivered over default route");
    }

    public static void main(String[] args) {
        pendingAckIsNotDelivery();
        courierAcceptanceNeverDelivers();
        delayedReceiptOnlyOverAuthorisedRoutes();
        pendingReceiptsBudgetsInterruptionsExpiryAndRevocation();
        System.out.println("PASS constrained delivery semantics: " + checks
                + " assertions (pending ack, delayed authorised-route receipt, "
                + "unknown/unavailable capacity, interruption, duplicates, expiry, revocation)");
    }
}
