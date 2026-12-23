package au.com.whiterabbit.secretsquirrels.mlsdev.offline;

import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.ConstrainedTransport.SessionVerdict.*;

/** Synthetic sizing tests for private encrypted emergency and separate public alerts. */
public final class EmergencyCommsTest {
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

    public static void main(String[] args) {
        // Public broadcasting is disabled and no automatic downgrade exists.
        check(!EmergencyComms.PUBLIC_BROADCAST_ENABLED, "public broadcast constant disabled");
        check(!EmergencyComms.publicBroadcastEnabled(), "public broadcast disabled");
        check(!EmergencyComms.PRIVATE_EMERGENCY_ENABLED_BY_DEFAULT,
                "private emergency disabled by default");
        check(!EmergencyComms.automaticPrivacyDowngradeAllowed(),
                "no automatic privacy downgrade");
        check(EmergencyComms.Function.PRIVATE_MLS != EmergencyComms.Function.PUBLIC_PLAINTEXT,
                "private/public functions are distinct");

        // Private emergency at padding 64 uses MLS + complete authenticated framing.
        EmergencyComms.PrivateSizing private233 =
                EmergencyComms.sizePrivateEmergency(190, 190, 233);
        check(private233.function == EmergencyComms.Function.PRIVATE_MLS,
                "private emergency function");
        check(private233.usesMlsE2ee, "private emergency uses MLS E2EE");
        check(private233.completeFramedBytes == 228, "private complete 228");
        check(private233.compactReceiptCompleteFramedBytes == 228, "compact receipt 228");
        check(private233.sessionVerdict == MESSAGE_AND_RECEIPT_FIT,
                "private emergency + compact receipt fit 233");
        check(EmergencyComms.sizePrivateEmergency(190, 190, 230).sessionVerdict
                == MESSAGE_AND_RECEIPT_FIT, "fits 230");
        for (int budget : new int[] {180, 200, 220}) {
            check(EmergencyComms.sizePrivateEmergency(190, 190, budget).sessionVerdict
                    == MESSAGE_TOO_LARGE, "private emergency does not fit " + budget);
        }
        // Legacy receipt does not fit; message may still proceed with pending ack.
        EmergencyComms.PrivateSizing pending =
                EmergencyComms.sizePrivateEmergency(190, 254, 233);
        check(pending.sessionVerdict == MESSAGE_FITS_RECEIPT_PENDING,
                "legacy receipt pending, private message accepted");
        check(pending.completeFramedBytes == 228 && pending.compactReceiptCompleteFramedBytes == 292,
                "pending sizes");
        check(EmergencyComms.sizePrivateEmergency(190, 254, 230).sessionVerdict
                == MESSAGE_FITS_RECEIPT_PENDING, "legacy receipt pending at 230");
        check(EmergencyComms.sizePrivateEmergency(190, 254, 220).sessionVerdict
                == MESSAGE_TOO_LARGE, "message itself over 220");

        // Separately constructed public alert frames (no MLS/private state inputs).
        check(EmergencyComms.PublicPreset.values().length == 7, "seven public presets");
        for (EmergencyComms.PublicPreset preset : EmergencyComms.PublicPreset.values()) {
            if (preset != EmergencyComms.PublicPreset.CUSTOM) {
                check(EmergencyComms.publicAlertFrameBytes(preset, 0, false) == 7,
                        "public preset frame without location " + preset);
                check(EmergencyComms.publicAlertFrameBytes(preset, 0, true) == 15,
                        "public preset frame with location " + preset);
            }
        }
        check(EmergencyComms.publicAlertFrameBytes(EmergencyComms.PublicPreset.CUSTOM, 8, false)
                == 15, "custom public alert frame");
        check(EmergencyComms.publicAlertFrameBytes(EmergencyComms.PublicPreset.CUSTOM, 8, true)
                == 23, "custom public alert with location");
        throwsIae(() -> EmergencyComms.publicAlertFrameBytes(
                EmergencyComms.PublicPreset.SOS, 1, false), "preset rejects custom payload");
        throwsIae(() -> EmergencyComms.publicAlertFrameBytes(
                EmergencyComms.PublicPreset.CUSTOM, 0, false), "custom requires payload");
        throwsIae(() -> EmergencyComms.publicAlertFrameBytes(
                EmergencyComms.PublicPreset.CUSTOM, 65, false), "custom payload bounded");

        byte[] sos = EmergencyComms.encodePublicAlert(
                EmergencyComms.PublicPreset.SOS, null, false, 0, 0, 1_700_000_000L);
        check(sos.length == 7, "public SOS frame length");
        check(sos[0] == 0x10, "public version/kind byte");
        check(sos[1] == (byte) EmergencyComms.PublicPreset.SOS.ordinal(),
                "public preset byte");
        check(sos[2] == 0, "location off by default");
        byte[] located = EmergencyComms.encodePublicAlert(
                EmergencyComms.PublicPreset.MEDICAL, null, true,
                -27_469_000, 153_025_000, 1_700_000_000L);
        check(located.length == 15, "located public frame length");
        check(located[2] == 1, "explicit location flag");
        byte[] custom = EmergencyComms.encodePublicAlert(
                EmergencyComms.PublicPreset.CUSTOM, new byte[] {1, 2, 3, 4}, false,
                0, 0, 1_700_000_000L);
        check(custom.length == 11, "custom public frame length");
        byte[] payload = java.util.Arrays.copyOfRange(custom, 7, custom.length);
        check(java.util.Arrays.equals(payload, new byte[] {1, 2, 3, 4}),
                "custom public payload preserved without encryption");
        throwsIae(() -> EmergencyComms.encodePublicAlert(
                EmergencyComms.PublicPreset.SOS, null, false, 0, 0, 0),
                "invalid public expiry rejected");
        throwsIae(() -> EmergencyComms.encodePublicAlert(
                EmergencyComms.PublicPreset.SOS, null, true, 91_000_000, 0, 1_700_000_000L),
                "invalid public coordinate rejected");

        // Public alert frame is independently sized, never an MLS downgrade.
        check(ConstrainedTransport.completeFrameBytes(190) == 228,
                "private MLS framing remains complete/authenticated");
        check(sos.length != 228, "public frame is separately constructed");
        check(!EmergencyComms.automaticPrivacyDowngradeAllowed(),
                "private cannot auto-downgrade to public");

        System.out.println("PASS emergency comms sizing: " + checks
                + " assertions (private MLS complete framing + public presets separately "
                + "constructed; public disabled; no automatic downgrade)");
    }
}
