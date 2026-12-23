package au.com.whiterabbit.secretsquirrels.mlsdev.offline;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.UUID;

/**
 * Focused regression for the previously reproduced v0.1 snapshot consent-widening defect.
 *
 * <p>The old snapshot had no per-packet consent, so restoring a NEARBY_ONLY queue under CARRY
 * allowed a courier to be offered the packet. v0.2 records originating consent in snapshot v2
 * and refuses to widen it during restore. This test reproduces that exact scenario against the
 * repository's current OfflineConnectivity.java rather than relying on aggregate assertion counts.
 */
public final class OfflineSnapshotConsentRegressionTest {
    static int checks;

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        UUID id = UUID.randomUUID();
        UUID destination = UUID.randomUUID();
        byte[] sealed = new byte[] {1, 2, 3, 4, 5};
        OfflineConnectivity queue = new OfflineConnectivity();
        queue.setMode(OfflineConnectivity.Mode.NEARBY_ONLY);
        OfflineConnectivity.Packet nearby = new OfflineConnectivity.Packet(
                id, destination, OfflineConnectivity.Mode.NEARBY_ONLY, 600, sealed);
        check(queue.enqueue(nearby, true, 1) == OfflineConnectivity.Result.STORED,
                "nearby packet queued");
        // Legacy constructor must default to the most restrictive consent on the current core.
        OfflineConnectivity.Packet legacy = new OfflineConnectivity.Packet(id, destination, 600, sealed);
        check(legacy.consent == OfflineConnectivity.Mode.NEARBY_ONLY,
                "legacy constructor defaults to NEARBY_ONLY");

        byte[] snapshot = queue.snapshot(2);
        OfflineConnectivity restored = OfflineConnectivity.restore(
                snapshot, OfflineConnectivity.Mode.CARRY, 3);
        check(restored.mode() == OfflineConnectivity.Mode.CARRY, "restored under CARRY");
        check(restored.size(3) == 1, "own packet retained");

        OfflineConnectivity.Contact courier = new OfflineConnectivity.Contact(
                OfflineConnectivity.Link.BLUETOOTH, OfflineConnectivity.Mode.CARRY, true);
        OfflineConnectivity.Contact unverified = new OfflineConnectivity.Contact(
                OfflineConnectivity.Link.BLUETOOTH, OfflineConnectivity.Mode.CARRY, false);
        OfflineConnectivity.Contact nearbyPeer = new OfflineConnectivity.Contact(
                OfflineConnectivity.Link.BLUETOOTH, OfflineConnectivity.Mode.NEARBY_ONLY, true);

        // The exact defect: restoring a NEARBY_ONLY snapshot under CARRY must not make
        // the packet courier-forwardable, even to a verified CARRY courier.
        check(!restored.canOffer(nearby, courier, false, 4),
                "v0.1 defect regression: courier forwarding denied after restore under CARRY");
        check(restored.canOffer(nearby, courier, true, 4),
                "verified direct delivery remains permitted");
        check(!restored.canOffer(nearby, unverified, false, 4),
                "unverified courier denied");
        check(!restored.canOffer(nearby, nearbyPeer, false, 4),
                "NEARBY_ONLY peer denied courier forwarding");

        // Re-saving the restored queue under CARRY must not launder the stored consent.
        byte[] resaved = restored.snapshot(5);
        OfflineConnectivity again = OfflineConnectivity.restore(
                resaved, OfflineConnectivity.Mode.CARRY, 6);
        check(!again.canOffer(nearby, courier, false, 7),
                "re-snapshot preserves originating consent restriction");

        // Widening requires explicit approval and produces a new CARRY packet.
        check(!restored.renewForCarry(id, false, 8),
                "renewForCarry rejects absent explicit consent");
        check(restored.renewForCarry(id, true, 8),
                "renewForCarry accepts explicit consent in CARRY mode");
        OfflineConnectivity.Packet renewed = nearby.withConsent(OfflineConnectivity.Mode.CARRY);
        check(restored.canOffer(renewed, courier, false, 8),
                "renewed packet may be offered to verified CARRY courier");
        check(!restored.canOffer(nearby, courier, false, 8),
                "original packet copy remains NEARBY_ONLY");

        // v1 snapshots (no consent) must fail closed before persistence integration.
        ByteArrayOutputStream v1 = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(v1)) {
            out.writeInt(0x53434f31);
        }
        boolean v1Rejected = false;
        try {
            OfflineConnectivity.restore(v1.toByteArray(), OfflineConnectivity.Mode.CARRY, 9);
        } catch (IOException expected) {
            v1Rejected = true;
        }
        check(v1Rejected, "v1 snapshot without consent rejected");
        check(OfflineConnectivity.SNAPSHOT_VERSION == 2, "snapshot v2 is current format");
        check(OfflineConnectivity.restore(snapshot, OfflineConnectivity.Mode.OFF, 10).size(10) == 0,
                "OFF restore keeps no offline copies");

        System.out.println("PASS offline snapshot consent-widening regression: "
                + checks + " focused assertions (NEARBY_ONLY restore under CARRY blocks courier; "
                + "explicit renewal required; v1 rejected)");
    }
}
