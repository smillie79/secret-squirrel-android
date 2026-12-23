package au.com.whiterabbit.secretsquirrels.mlsdev.offline;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Synthetic Emergency Comms sizing model. Design-only: no UI, radio, public broadcasting
 * or automatic downgrade exists here. Public functionality is disabled.
 *
 * <p>Private emergency and public emergency are separate functions. A private emergency
 * message is always an MLS-sealed application message (same complete framing and receipt
 * rules as ordinary private messages). A public alert is a separately constructed
 * plaintext frame that never accepts or derives from private MLS/chat state.
 */
public final class EmergencyComms {
    public static final boolean PUBLIC_BROADCAST_ENABLED = false;
    public static final boolean PRIVATE_EMERGENCY_ENABLED_BY_DEFAULT = false;
    public static final boolean AUTOMATIC_PRIVACY_DOWNGRADE_ALLOWED = false;
    public static final int PUBLIC_HEADER_BYTES = 7; // version/kind(1)+preset(1)+flags(1)+expiry(4)
    public static final int PUBLIC_LOCATION_BYTES = 8; // two 32-bit microdegree coordinates
    public static final int PUBLIC_VERSION = 1;
    public static final int PUBLIC_KIND_ALERT = 0;

    public enum Function { PRIVATE_MLS, PUBLIC_PLAINTEXT }

    public enum PublicPreset { SOS, MEDICAL, FIRE, STRANDED, WATER, SAFE, CUSTOM }

    public static final class PrivateSizing {
        public final Function function = Function.PRIVATE_MLS;
        public final boolean usesMlsE2ee = true;
        public final int completeFramedBytes;
        public final int compactReceiptCompleteFramedBytes;
        public final ConstrainedTransport.SessionVerdict sessionVerdict;

        private PrivateSizing(int completeFramedBytes, int compactReceiptCompleteFramedBytes,
                              ConstrainedTransport.SessionVerdict sessionVerdict) {
            this.completeFramedBytes = completeFramedBytes;
            this.compactReceiptCompleteFramedBytes = compactReceiptCompleteFramedBytes;
            this.sessionVerdict = sessionVerdict;
        }
    }

    private EmergencyComms() {}

    public static boolean publicBroadcastEnabled() {
        return PUBLIC_BROADCAST_ENABLED;
    }

    public static boolean automaticPrivacyDowngradeAllowed() {
        return AUTOMATIC_PRIVACY_DOWNGRADE_ALLOWED;
    }

    /** Size a private MLS emergency message and its compact return receipt. */
    public static PrivateSizing sizePrivateEmergency(int baseMlsEnvelopeBytes,
                                                     int compactReceiptBaseMlsEnvelopeBytes,
                                                     int usableBudgetBytes) {
        int complete = ConstrainedTransport.completeFrameBytes(baseMlsEnvelopeBytes);
        int receipt = ConstrainedTransport.completeFrameBytes(
                compactReceiptBaseMlsEnvelopeBytes);
        return new PrivateSizing(complete, receipt,
                ConstrainedTransport.assessAsymmetricDelivery(complete, receipt,
                        usableBudgetBytes));
    }

    /**
     * Public alert frame size, separate from MLS. Presets carry no custom payload; CUSTOM
     * requires 1..64 bytes. Location is separate and off by default at call sites.
     */
    public static int publicAlertFrameBytes(PublicPreset preset, int customPayloadBytes,
                                            boolean includeLocation) {
        Objects.requireNonNull(preset, "preset");
        if (preset != PublicPreset.CUSTOM && customPayloadBytes != 0) {
            throw new IllegalArgumentException("only CUSTOM preset accepts a payload");
        }
        if (preset == PublicPreset.CUSTOM && (customPayloadBytes < 1 || customPayloadBytes > 64)) {
            throw new IllegalArgumentException("custom public alert must be 1..64 bytes");
        }
        return PUBLIC_HEADER_BYTES
                + (includeLocation ? PUBLIC_LOCATION_BYTES : 0)
                + (preset == PublicPreset.CUSTOM ? customPayloadBytes : 0);
    }

    /**
     * Build a synthetic public alert plaintext frame for sizing tests. This never accepts
     * an MLS envelope, conversation id, contact id or private message; public transmission
     * remains disabled. Location values are included only when includeLocation is true.
     */
    public static byte[] encodePublicAlert(PublicPreset preset, byte[] customPayload,
                                           boolean includeLocation, int latitudeMicrodegrees,
                                           int longitudeMicrodegrees, long expiryEpochSeconds) {
        Objects.requireNonNull(preset, "preset");
        if (expiryEpochSeconds <= 0 || expiryEpochSeconds > 0xffff_ffffL) {
            throw new IllegalArgumentException("expiry must fit unsigned 32-bit epoch seconds");
        }
        byte[] payload = customPayload == null ? new byte[0] : customPayload.clone();
        int frameBytes = publicAlertFrameBytes(preset, payload.length, includeLocation);
        if (includeLocation) {
            if (latitudeMicrodegrees < -90_000_000 || latitudeMicrodegrees > 90_000_000
                    || longitudeMicrodegrees < -180_000_000
                    || longitudeMicrodegrees > 180_000_000) {
                throw new IllegalArgumentException("invalid microdegree coordinate");
            }
        }
        ByteBuffer out = ByteBuffer.allocate(frameBytes);
        out.put((byte) ((PUBLIC_VERSION << 4) | PUBLIC_KIND_ALERT));
        out.put((byte) preset.ordinal());
        out.put((byte) (includeLocation ? 1 : 0));
        out.putInt((int) expiryEpochSeconds);
        if (includeLocation) {
            out.putInt(latitudeMicrodegrees);
            out.putInt(longitudeMicrodegrees);
        }
        if (preset == PublicPreset.CUSTOM) out.put(payload);
        return out.array();
    }
}
