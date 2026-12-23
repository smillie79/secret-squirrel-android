package au.com.whiterabbit.secretsquirrels.mlsdev.offline;

import java.util.Arrays;
import java.util.Objects;

/**
 * Synthetic compact receipt format for constrained transports.
 *
 * <p>This is a sizing/format model only; it does not send, transmit or authenticate anything
 * itself. A compact receipt is still carried as an MLS application message, so MLS supplies
 * encryption, integrity and sender authentication. The MLS ratchet and the state machine's
 * idempotent state transitions supply replay protection and duplicate suppression.
 *
 * <p>Legacy MlsDevReceipts layout (70 bytes): 5-byte magic/version (0x00 'S' 'S' 'R' 0x01),
 * 1-byte type (0 delivery, 1 read), 64-byte ASCII lowercase hex envelope id.
 *
 * <p>Compact layout (18 bytes): 1-byte magic 0x00, 1-byte version/type nibble
 * ((1 &lt;&lt; 4) | type), and the first 16 raw bytes (128 bits) of the 256-bit envelope id as
 * the association tag. The full envelope id remains in the sender's pending-message map; a
 * tag must resolve unambiguously to one pending id or the receipt is rejected.
 */
public final class CompactReceipt {
    public static final int LEGACY_FRAME_BYTES = 70;
    public static final int COMPACT_FRAME_BYTES = 18;
    public static final int TAG_BYTES = 16;
    public static final int VERSION = 1;
    private static final int MAGIC = 0;

    public enum Type { DELIVERY, READ }

    public static final class Receipt {
        public final Type type;
        private final byte[] tag;

        private Receipt(Type type, byte[] tag) {
            this.type = type;
            this.tag = tag.clone();
        }

        public byte[] tag() {
            return tag.clone();
        }
    }

    private CompactReceipt() {}

    /** Derive the 128-bit compact association tag from the first 32 lowercase hex chars. */
    public static byte[] associationTag(String envelopeId) {
        validateEnvelopeId(envelopeId);
        byte[] tag = new byte[TAG_BYTES];
        for (int i = 0; i < TAG_BYTES; i++) {
            int hi = Character.digit(envelopeId.charAt(i * 2), 16);
            int lo = Character.digit(envelopeId.charAt(i * 2 + 1), 16);
            tag[i] = (byte) ((hi << 4) | lo);
        }
        return tag;
    }

    public static byte[] encode(Type type, String envelopeId) {
        Objects.requireNonNull(type, "type");
        byte[] tag = associationTag(envelopeId);
        byte[] frame = new byte[COMPACT_FRAME_BYTES];
        frame[0] = (byte) MAGIC;
        frame[1] = (byte) ((VERSION << 4) | type.ordinal());
        System.arraycopy(tag, 0, frame, 2, TAG_BYTES);
        return frame;
    }

    /** Decode a compact frame; malformed frames, unknown versions/types and wrong lengths fail closed. */
    public static Receipt decode(byte[] frame) {
        if (frame == null || frame.length != COMPACT_FRAME_BYTES) return null;
        if (frame[0] != (byte) MAGIC) return null;
        int version = (frame[1] >> 4) & 0x0f;
        int typeOrdinal = frame[1] & 0x0f;
        if (version != VERSION || typeOrdinal > Type.READ.ordinal()) return null;
        return new Receipt(Type.values()[typeOrdinal],
                Arrays.copyOfRange(frame, 2, COMPACT_FRAME_BYTES));
    }

    public static boolean matchesEnvelopeId(Receipt receipt, String envelopeId) {
        return receipt != null && Arrays.equals(receipt.tag, associationTag(envelopeId));
    }

    private static void validateEnvelopeId(String envelopeId) {
        if (envelopeId == null || envelopeId.length() != 64) {
            throw new IllegalArgumentException("envelope id must be 64 lowercase hex chars");
        }
        for (int i = 0; i < envelopeId.length(); i++) {
            char c = envelopeId.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                throw new IllegalArgumentException("envelope id must be 64 lowercase hex chars");
            }
        }
    }
}
