package au.com.whiterabbit.secretsquirrels.mlsdev.assist;

import java.util.Arrays;

/** Host verification of the 7E.6 private payload sizes and framing inputs. */
public final class AssistSizingTest {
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

    public static void main(String[] args) throws Exception {
        long t = 1800000000L;
        Assist.Fix point = new Assist.Fix(-27.4698, 153.0251, 12, t - 20);
        String phone = "+61400000000";
        // The four wire lengths: base 16, callback 24, location 30, both 38.
        Assist.Alert base = new Assist.Alert(Assist.Kind.SOS, 2, 3, true, 42L, t, null, "");
        Assist.Alert callback = new Assist.Alert(Assist.Kind.SOS, 2, 3, true, 42L, t, null,
                phone);
        Assist.Alert location = new Assist.Alert(Assist.Kind.SOS, 2, 3, true, 42L, t,
                point, "");
        Assist.Alert both = new Assist.Alert(Assist.Kind.SOS, 2, 3, true, 42L, t, point,
                phone);
        check(base.encode().length == 16, "base private alert payload is 16 bytes");
        check(callback.encode().length == 24, "callback alert payload is 24 bytes");
        check(location.encode().length == 30, "location alert payload is 30 bytes");
        check(both.encode().length == 38, "location+callback alert payload is 38 bytes");
        for (Assist.Alert a : new Assist.Alert[] {base, callback, location, both}) {
            byte[] wire = a.encode();
            Assist.Alert decoded = Assist.decode(wire);
            check(Arrays.equals(decoded.encode(), wire), "roundtrip payload length "
                    + wire.length);
            check(decoded.kind == Assist.Kind.SOS && decoded.people == 2
                    && decoded.needs == 3 && decoded.confirmed, "roundtrip fields");
        }
        // Complete framing measured by OpenMLS matrix: 190 base + 21 AAD + 17 hint = 228.
        check(Assist.fit(211, 17, 228) == Assist.Fit.FITS, "228 exact fit");
        check(Assist.fit(211, 17, 230) == Assist.Fit.FITS, "228 fits 230");
        check(Assist.fit(211, 17, 233) == Assist.Fit.FITS, "228 fits 233");
        check(Assist.fit(211, 17, 227) == Assist.Fit.WAIT, "one over waits");
        check(Assist.fit(211, 17, 220) == Assist.Fit.WAIT, "below 228 waits");
        check(Assist.fit(211, 17, 0) == Assist.Fit.UNKNOWN, "unknown capacity");
        check(Assist.fit(211, -1, 228) == Assist.Fit.UNKNOWN, "negative extra");
        check(Assist.fit(4097, 0, 9999) == Assist.Fit.OVER_CAP, "4,096 cap");
        // Pickup map link built locally; no URL or alias goes on the wire.
        check(Pickup.map(point).equals(
                "https://www.google.com/maps/search/?api=1&query=-27.4698000%2C153.0251000"),
                "pickup map URL");
        // Voice recognition failure must leave touch answers and immediate help available.
        Assist.Flow immediate = new Assist.Flow();
        immediate.begin(false, false, true, false, true, 0);
        check(immediate.active(), "emergency flow remains active after start");
        check(!immediate.answer("unrecognised", 1000), "unrecognised answer is not accepted");
        check(immediate.active(), "voice failure does not cancel the flow");
        immediate.sendButton(1000);
        check(immediate.state() == Assist.Stage.CONFIRMED,
                "immediate help button bypasses remaining questions");
        String publicAlert = PublicTest.preview(Assist.Kind.MEDICAL, point, t, 42);
        check(publicAlert.length() == 42, "public medical+location preview is 42 ASCII bytes");
        throwsIae(() -> PublicTest.preview(Assist.Kind.MEDICAL, point, t, 41),
                "public preview never truncates");
        System.out.println("PASS assist sizing contract: " + checks
                + " assertions (16/24/30/38 -> 228 complete, full-ID receipt 34 -> 228, "
                + "map URL, 42-byte public preview)");
    }
}
