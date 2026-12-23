package au.com.whiterabbit.secretsquirrels.mlsdev.offline;

import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.ConstrainedTransport.BudgetVerdict.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.ConstrainedTransport.SessionVerdict.*;

import java.util.Arrays;

/** Host sizing tests for compact receipts and complete authenticated transport framing. */
public final class ConstrainedTransportTest {
    static int checks;

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    static void throwsIae(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            checks++;
            return;
        }
        throw new AssertionError(message);
    }

    static int base64Bytes(int binaryBytes) {
        return 4 * ((binaryBytes + 2) / 3);
    }

    public static void main(String[] args) {
        String envelopeId =
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        check(envelopeId.length() == 64, "synthetic envelope id length");

        // Legacy and full-identifier compact receipt layout.
        check(CompactReceipt.LEGACY_FRAME_BYTES == 70, "legacy receipt layout is 70 bytes");
        check(CompactReceipt.COMPACT_FRAME_BYTES == 34,
                "compact receipt keeps full 256-bit identifier (34 bytes)");
        check(CompactReceipt.ASSOCIATION_ID_BYTES == 32,
                "full association id is 32 bytes");
        check(CompactReceipt.COMPACT_FRAME_BYTES <= 45,
                "34-byte receipt is inside padding-64 190-byte bucket (1..45)");
        byte[] delivery = CompactReceipt.encode(CompactReceipt.Type.DELIVERY, envelopeId);
        check(delivery.length == 34, "encoded full-id delivery receipt length");
        check(delivery[0] == 0, "compact receipt magic");
        check(delivery[1] == 0x10, "compact receipt version/type delivery");
        check(delivery[2] == 0x01, "full identifier first byte");
        check(delivery[18] == 0x01 && delivery[33] == (byte) 0xef,
                "full identifier retains all 32 bytes");
        CompactReceipt.Receipt decoded = CompactReceipt.decode(delivery);
        check(decoded != null && decoded.type == CompactReceipt.Type.DELIVERY,
                "compact delivery receipt decodes");
        check(decoded.associationId().length == 32, "decoded association id is 32 bytes");
        check(CompactReceipt.matchesEnvelopeId(decoded, envelopeId),
                "compact receipt associates full envelope id");
        byte[] read = CompactReceipt.encode(CompactReceipt.Type.READ, envelopeId);
        check(read[1] == 0x11, "compact receipt version/type read");
        check(CompactReceipt.decode(read).type == CompactReceipt.Type.READ, "read decodes");
        check(CompactReceipt.decode(null) == null, "null frame rejected");
        check(CompactReceipt.decode(Arrays.copyOf(delivery, 33)) == null,
                "33-byte frame rejected");
        check(CompactReceipt.decode(Arrays.copyOf(delivery, 35)) == null,
                "35-byte frame rejected");
        byte[] badMagic = delivery.clone();
        badMagic[0] = 1;
        check(CompactReceipt.decode(badMagic) == null, "wrong magic rejected");
        byte[] badVersion = delivery.clone();
        badVersion[1] = 0x20;
        check(CompactReceipt.decode(badVersion) == null, "wrong version rejected");
        byte[] badType = delivery.clone();
        badType[1] = 0x12;
        check(CompactReceipt.decode(badType) == null, "unknown receipt type rejected");
        throwsIae(() -> CompactReceipt.encode(CompactReceipt.Type.DELIVERY, "abc"),
                "short envelope id rejected");
        throwsIae(() -> CompactReceipt.encode(CompactReceipt.Type.DELIVERY,
                envelopeId.toUpperCase()), "uppercase envelope id rejected");

        // Full identifier is sensitive to the final byte; no truncation collision remains.
        String differentSuffix = envelopeId.substring(0, 63) + "e";
        check(!CompactReceipt.matchesEnvelopeId(decoded, differentSuffix),
                "full identifier distinguishes final byte");
        byte[] different = CompactReceipt.encode(CompactReceipt.Type.DELIVERY, differentSuffix);
        check(delivery[33] != different[33], "full identifier bytes differ at last byte");

        // Complete authenticated framing constants and measured padding-64 sizes.
        check(ConstrainedTransport.SEALED_ENVELOPE_CAP == 4096, "4,096 sealed cap retained");
        check(ConstrainedTransport.OUTER_VERSION_BYTES == 1, "outer version byte");
        check(ConstrainedTransport.OUTER_DESTINATION_TOKEN_BYTES == 16,
                "outer destination token 16 bytes");
        check(ConstrainedTransport.OUTER_HINT_BYTES == 17, "outer hint is 17 bytes");
        check(ConstrainedTransport.AUTH_VERSION_KIND_BYTES == 1, "AAD kind byte");
        check(ConstrainedTransport.AUTH_MESSAGE_ID_BYTES == 16, "AAD message id 16 bytes");
        check(ConstrainedTransport.AUTH_EXPIRY_BYTES == 4, "AAD expiry 4 bytes");
        check(ConstrainedTransport.AUTH_METADATA_BYTES == 21,
                "authenticated metadata is 21 bytes");
        check(ConstrainedTransport.COMPLETE_OVERHEAD_BYTES == 38,
                "complete overhead is 38 bytes");
        check(Arrays.equals(ConstrainedTransport.effectiveBudgets(),
                new int[] {180, 200, 220, 230, 233}), "effective budgets");
        check(ConstrainedTransport.completeFrameBytes(190) == 228,
                "padding-64 minimal MLS envelope complete frame");
        check(ConstrainedTransport.completeFrameBytes(254) == 292,
                "padding-64 64-byte/legacy-receipt complete frame");
        check(ConstrainedTransport.legacyFramedBytes(190) == 231,
                "legacy unauthenticated 41-byte model comparison");
        throwsIae(() -> ConstrainedTransport.completeFrameBytes(0),
                "zero envelope rejected");
        throwsIae(() -> ConstrainedTransport.completeFrameBytes(4097),
                "over-cap envelope rejected");

        // Corrected Base64 arithmetic: 211-byte AAD envelope -> 284 bytes, +17 -> 301.
        check(base64Bytes(211) == 284, "base64 of 211-byte envelope is 284 bytes");
        check(base64Bytes(211) + ConstrainedTransport.OUTER_HINT_BYTES == 301,
                "complete Base64 frame is 301 bytes");
        check(base64Bytes(211) + ConstrainedTransport.OUTER_HINT_BYTES != 297,
                "earlier 297 figure reconciled");

        // Exact-fit and one-byte-overflow policy checks for every effective budget.
        for (int budget : ConstrainedTransport.effectiveBudgets()) {
            int exactBase = budget - ConstrainedTransport.COMPLETE_OVERHEAD_BYTES;
            check(ConstrainedTransport.completeFrameBytes(exactBase) == budget,
                    "exact-fit base arithmetic " + budget);
            check(ConstrainedTransport.assessComplete(exactBase, budget) == FITS_MODEL,
                    "exact fit accepted " + budget);
            check(ConstrainedTransport.assessComplete(exactBase, budget - 1) == TOO_LARGE,
                    "one byte over rejected " + budget);
            check(ConstrainedTransport.assessComplete(exactBase + 1, budget) == TOO_LARGE,
                    "one base byte over rejected " + budget);
        }
        // Measured padding-64 frame 228 fits 230/233, not 180/200/220.
        check(ConstrainedTransport.assessComplete(190, 230) == FITS_MODEL,
                "228 fits 230");
        check(ConstrainedTransport.assessComplete(190, 233) == FITS_MODEL,
                "228 fits 233");
        for (int budget : new int[] {180, 200, 220}) {
            check(ConstrainedTransport.assessComplete(190, budget) == TOO_LARGE,
                    "228 does not fit " + budget);
        }
        check(ConstrainedTransport.assessComplete(254, 233) == TOO_LARGE,
                "292 does not fit 233");
        check(ConstrainedTransport.completeFrameBytes(146) == 184, "padding-0 minimum complete");
        check(ConstrainedTransport.assessComplete(146, 180) == TOO_LARGE,
                "184 does not fit 180");
        check(ConstrainedTransport.assessComplete(146, 200) == FITS_MODEL,
                "184 fits 200");

        // Unknown capacity is unavailable, never a fit.
        for (int unknown : new int[] {0, -1, Integer.MIN_VALUE}) {
            check(!ConstrainedTransport.isKnownCapacity(unknown), "unknown capacity");
            check(ConstrainedTransport.assessComplete(190, unknown)
                    == ConstrainedTransport.BudgetVerdict.UNKNOWN_CAPACITY,
                    "unknown capacity unavailable");
            check(ConstrainedTransport.assessAsymmetricDelivery(228, 228, unknown)
                    == ConstrainedTransport.SessionVerdict.UNKNOWN_CAPACITY,
                    "unknown capacity unavailable for session");
        }

        // Asymmetric delivery: message can proceed when receipt cannot fit; receipt pending.
        check(ConstrainedTransport.assessAsymmetricDelivery(228, 228, 230)
                == MESSAGE_AND_RECEIPT_FIT, "compact message + receipt fit 230");
        check(ConstrainedTransport.assessAsymmetricDelivery(228, 228, 233)
                == MESSAGE_AND_RECEIPT_FIT, "compact message + receipt fit 233");
        check(ConstrainedTransport.assessAsymmetricDelivery(228, 292, 230)
                == MESSAGE_FITS_RECEIPT_PENDING, "legacy receipt pending, message not rejected");
        check(ConstrainedTransport.assessAsymmetricDelivery(228, 292, 233)
                == MESSAGE_FITS_RECEIPT_PENDING, "legacy receipt pending at 233");
        check(ConstrainedTransport.assessAsymmetricDelivery(228, 292, 220)
                == MESSAGE_TOO_LARGE, "message itself over 220");
        check(ConstrainedTransport.assessAsymmetricDelivery(228, 228, 228)
                == MESSAGE_AND_RECEIPT_FIT, "exact fit session");
        check(ConstrainedTransport.assessAsymmetricDelivery(228, 229, 228)
                == MESSAGE_FITS_RECEIPT_PENDING, "receipt one over remains pending");
        check(ConstrainedTransport.assessAsymmetricDelivery(229, 228, 228)
                == MESSAGE_TOO_LARGE, "message one over rejected");
        check(ConstrainedTransport.assessAsymmetricDelivery(0, 228, 233)
                == ConstrainedTransport.SessionVerdict.INVALID,
                "invalid complete size rejected");
        check(ConstrainedTransport.assessAsymmetricDelivery(228, 228, 233)
                != MESSAGE_TOO_LARGE, "fits grants size result only");

        System.out.println("PASS constrained transport sizing: " + checks
                + " assertions (34B full-id receipt, 38B authenticated framing, "
                + "budgets 180/200/220/230/233 exact-fit/overflow, Base64 301, "
                + "unknown unavailable)");
    }
}
