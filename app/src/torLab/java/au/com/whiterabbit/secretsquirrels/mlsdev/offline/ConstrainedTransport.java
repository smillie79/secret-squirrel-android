package au.com.whiterabbit.secretsquirrels.mlsdev.offline;

/**
 * Pure sizing policy for constrained transports (7E.5 corrective verification). No radio,
 * fragmentation or cryptographic implementation lives here.
 *
 * <p>Complete application framing model:
 * <ul>
 *   <li>17-byte outer transport hint: format version (1) + opaque destination token (16).
 *       This is a routing hint only and is never trusted for policy or delivery status.</li>
 *   <li>21-byte authenticated metadata inside MLS AAD: version/kind (1) + message id (16)
 *       + expiry seconds (4). OpenMLS carries AAD in the serialized MLS envelope and
 *       authenticates it in AEAD; measured overhead is one envelope byte per AAD byte at
 *       the existing 64-byte padding.</li>
 *   <li>the MLS-sealed payload or compact receipt.</li>
 * </ul>
 *
 * <p><strong>Privacy note:</strong> MLS {@code authenticated_data} is integrity-protected but
 * is observable outside the encrypted content (RFC 9420 PrivateMessage). The version/kind,
 * message id and expiry metadata in AAD, and the outer destination hint, are visible to
 * transports, couriers and observers. Use a fresh random 128-bit message id per envelope,
 * never reuse identifiers across routes/transports, and treat expiry/kind as metadata leaks;
 * see ADR-0004's privacy assessment.
 *
 * <p>Therefore {@code completeFrameBytes(baseMlsEnvelopeBytes)} adds 38 bytes. The sealed
 * MLS envelope itself remains capped at 4,096 bytes; budgets are evaluated against the
 * actual complete framed size. Unknown/non-positive capacity is unavailable and never
 * treated as a fit.
 */
public final class ConstrainedTransport {
    public static final int SEALED_ENVELOPE_CAP = OfflineConnectivity.MAX_BYTES;
    public static final int OUTER_VERSION_BYTES = 1;
    public static final int OUTER_DESTINATION_TOKEN_BYTES = 16;
    /** Format version (1) + opaque destination routing hint (16). */
    public static final int OUTER_HINT_BYTES =
            OUTER_VERSION_BYTES + OUTER_DESTINATION_TOKEN_BYTES;
    public static final int AUTH_VERSION_KIND_BYTES = 1;
    public static final int AUTH_MESSAGE_ID_BYTES = 16;
    public static final int AUTH_EXPIRY_BYTES = 4;
    /**
     * Version/kind (1) + message id (16) + expiry seconds (4), carried as MLS AAD.
     * These bytes are integrity-protected but externally observable on the wire.
     */
    public static final int AUTH_METADATA_BYTES =
            AUTH_VERSION_KIND_BYTES + AUTH_MESSAGE_ID_BYTES + AUTH_EXPIRY_BYTES;
    public static final int COMPLETE_OVERHEAD_BYTES = OUTER_HINT_BYTES + AUTH_METADATA_BYTES;
    /** Legacy CompactTrial 41-byte unauthenticated header model, retained for comparison. */
    public static final int LEGACY_OUTER_HEADER_BYTES = 41;
    /** Measured effective payload budgets under review. */
    public static final int[] EFFECTIVE_BUDGETS = {180, 200, 220, 230, 233};

    public enum BudgetVerdict { INVALID, UNKNOWN_CAPACITY, TOO_LARGE, FITS_MODEL }

    public enum SessionVerdict {
        INVALID,
        UNKNOWN_CAPACITY,
        MESSAGE_TOO_LARGE,
        MESSAGE_FITS_RECEIPT_PENDING,
        MESSAGE_AND_RECEIPT_FIT
    }

    private ConstrainedTransport() {}

    public static int[] effectiveBudgets() {
        return EFFECTIVE_BUDGETS.clone();
    }

    public static boolean isKnownCapacity(int usableBytes) {
        return usableBytes > 0;
    }

    /** Complete framed size for a measured base MLS envelope (without AAD). */
    public static int completeFrameBytes(int baseMlsEnvelopeBytes) {
        if (baseMlsEnvelopeBytes < 1 || baseMlsEnvelopeBytes > SEALED_ENVELOPE_CAP) {
            throw new IllegalArgumentException("Base MLS envelope must be 1..4096 bytes");
        }
        return baseMlsEnvelopeBytes + COMPLETE_OVERHEAD_BYTES;
    }

    /** Legacy unauthenticated 41-byte header comparison size. */
    public static int legacyFramedBytes(int baseMlsEnvelopeBytes) {
        if (baseMlsEnvelopeBytes < 1 || baseMlsEnvelopeBytes > SEALED_ENVELOPE_CAP) {
            throw new IllegalArgumentException("Base MLS envelope must be 1..4096 bytes");
        }
        return baseMlsEnvelopeBytes + LEGACY_OUTER_HEADER_BYTES;
    }

    public static BudgetVerdict assessComplete(int baseMlsEnvelopeBytes, int usableBytes) {
        if (baseMlsEnvelopeBytes < 1 || baseMlsEnvelopeBytes > SEALED_ENVELOPE_CAP) {
            return BudgetVerdict.INVALID;
        }
        if (usableBytes <= 0) return BudgetVerdict.UNKNOWN_CAPACITY;
        return completeFrameBytes(baseMlsEnvelopeBytes) <= usableBytes
                ? BudgetVerdict.FITS_MODEL : BudgetVerdict.TOO_LARGE;
    }

    /**
     * Asymmetric delivery decision: a message that fits is deliverable even when its return
     * receipt cannot fit the same budget; the receipt remains pending. An oversized message
     * is rejected; unknown capacity is unavailable. FITS_MODEL grants no authorisation.
     */
    public static SessionVerdict assessAsymmetricDelivery(int messageCompleteBytes,
                                                           int receiptCompleteBytes,
                                                           int usableBytes) {
        if (messageCompleteBytes <= 0 || receiptCompleteBytes <= 0) {
            return SessionVerdict.INVALID;
        }
        if (usableBytes <= 0) return SessionVerdict.UNKNOWN_CAPACITY;
        if (messageCompleteBytes > usableBytes) return SessionVerdict.MESSAGE_TOO_LARGE;
        return receiptCompleteBytes <= usableBytes
                ? SessionVerdict.MESSAGE_AND_RECEIPT_FIT
                : SessionVerdict.MESSAGE_FITS_RECEIPT_PENDING;
    }
}
