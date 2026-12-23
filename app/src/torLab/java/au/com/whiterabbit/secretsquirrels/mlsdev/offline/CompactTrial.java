package au.com.whiterabbit.secretsquirrels.mlsdev.offline;

import java.nio.ByteBuffer;
import java.util.UUID;
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Packet;

/**
 * Size experiment only. No transport, route selection, new MLS operation or receipt.
 * Input must be an already sealed private packet. Caller owns all authorisation.
 * Never transmit the sample representation. Outer metadata is unauthenticated.
 */
public final class CompactTrial {
    private CompactTrial() {}
    public static final int HEADER = 1 + 16 + 16 + 8;
    public static final int CAP = 4096;
    public enum Verdict { INVALID, EXPIRED, UNKNOWN_LIMIT, TOO_LARGE, FITS_MODEL }

    // Budget is the adapter's actual usable binary payload, excluding any other
    // overhead charged within that payload. A nonpositive budget means unknown.
    public static Verdict assess(Packet p, long nowSeconds, int usableBytes) {
        if (p == null || nowSeconds < 0) return Verdict.INVALID;
        if (p.expires <= nowSeconds) return Verdict.EXPIRED;
        if (p.expires - nowSeconds > OfflineConnectivity.MAX_TTL) return Verdict.INVALID;
        int size = p.payload().length;
        if (size < 1 || size > CAP) return Verdict.INVALID;
        if (usableBytes <= 0) return Verdict.UNKNOWN_LIMIT;
        return HEADER + size <= usableBytes ? Verdict.FITS_MODEL : Verdict.TOO_LARGE;
    }
    private static void put(ByteBuffer b, UUID u) {
        b.putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits());
    }
    // Package private for byte-count validation. This is not a radio codec.
    static byte[] fixture(Packet p) {
        byte[] sealed = p.payload();
        ByteBuffer b = ByteBuffer.allocate(HEADER + sealed.length);
        b.put((byte)1);
        put(b,p.id);
        put(b,p.destination);
        return b.putLong(p.expires).put(sealed).array();
    }
}
