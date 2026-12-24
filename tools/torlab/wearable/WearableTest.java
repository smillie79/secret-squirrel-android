package au.com.whiterabbit.secretsquirrels.mlsdev.wearable;

import au.com.whiterabbit.secretsquirrels.mlsdev.assist.Assist;
import java.util.Arrays;

/** Host tests for the hardware-independent 7E.7 wearable core. */
public final class WearableTest {
    static int checks;

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    interface Try { void run() throws Exception; }

    static void reject(Try action, String message) throws Exception {
        try {
            action.run();
        } catch (IllegalArgumentException | java.io.IOException expected) {
            checks++;
            return;
        }
        throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        // Exact retention policy: no routine location, no health history/central store.
        check(Wearable.retention(Wearable.DataKind.ROUTINE_GPS)
                == Wearable.Retention.NONE, "routine GPS none");
        check(Wearable.retention(Wearable.DataKind.RAW_ACCELEROMETER)
                == Wearable.Retention.PROCESS_AND_DISCARD, "raw accel discard");
        check(Wearable.retention(Wearable.DataKind.HEART_RATE)
                == Wearable.Retention.VOLATILE_MEMORY_ONLY, "HR volatile");
        check(Wearable.retention(Wearable.DataKind.WEARABLE_MOVEMENT)
                == Wearable.Retention.VOLATILE_MEMORY_ONLY, "movement volatile");
        check(Wearable.retention(Wearable.DataKind.HISTORICAL_HEALTH_DATABASE)
                == Wearable.Retention.NONE, "no historical health DB");
        check(Wearable.retention(Wearable.DataKind.EMERGENCY_OBSERVATION)
                == Wearable.Retention.CAPTURE_ON_AUTHORISED_ACTIVATION,
                "emergency capture on activation");
        check(Wearable.retention(Wearable.DataKind.CENTRALISED_HEALTH_STORAGE)
                == Wearable.Retention.NONE, "no centralised health storage");
        for (Wearable.DataKind kind : Wearable.DataKind.values()) {
            check(!Wearable.mayPersist(kind), "no persistence: " + kind);
            check(!Wearable.mayCapture(kind, false), "no capture without activation: " + kind);
        }
        check(Wearable.mayCapture(Wearable.DataKind.EMERGENCY_OBSERVATION, true),
                "emergency observation capture");
        check(Wearable.mayCapture(Wearable.DataKind.HEART_RATE, true), "volatile HR");
        check(Wearable.mayCapture(Wearable.DataKind.WEARABLE_MOVEMENT, true),
                "volatile movement");
        check(!Wearable.mayCapture(Wearable.DataKind.ROUTINE_GPS, true),
                "routine GPS never captured");
        check(!Wearable.mayCapture(Wearable.DataKind.RAW_ACCELEROMETER, true),
                "raw accelerometer discard only");
        check(!Wearable.mayCapture(Wearable.DataKind.HISTORICAL_HEALTH_DATABASE, true),
                "historical DB prohibited");
        check(!Wearable.mayCapture(Wearable.DataKind.CENTRALISED_HEALTH_STORAGE, true),
                "central storage prohibited");

        long t = 1800000000L;
        Assist.Fix point = new Assist.Fix(-27.4698, 153.0251, 12, t - 20);
        String phone = "+61400000000";
        Assist.Alert base = new Assist.Alert(Assist.Kind.SOS, 2, 3, true, 42L, t, null, "");
        Assist.Alert callback = new Assist.Alert(Assist.Kind.SOS, 2, 3, true, 42L, t, null,
                phone);
        Assist.Alert location = new Assist.Alert(Assist.Kind.SOS, 2, 3, true, 42L, t,
                point, "");
        Assist.Alert both = new Assist.Alert(Assist.Kind.SOS, 2, 3, true, 42L, t, point,
                phone);
        Assist.Alert pickup = new Assist.Alert(Assist.Kind.PICKUP, 0, 0, true, 42L, t,
                point, "");
        int avail = Wearable.AVAIL_HEART_RATE | Wearable.AVAIL_SPO2 | Wearable.AVAIL_WEAR
                | Wearable.AVAIL_CONNECTED | Wearable.AVAIL_MOVEMENT | Wearable.AVAIL_IMPACT;
        int move = Wearable.MOVE_WRIST_IMPACT | Wearable.MOVE_WRIST_MOVING
                | Wearable.MOVE_PHONE_IMPACT | Wearable.MOVE_PHONE_MOVING;
        Wearable.Observation full = new Wearable.Observation(
                Wearable.Source.SYNTHETIC, 96, 98, avail, move, 12);
        check(full.worn() && full.connected() && full.fresh(), "observation availability");
        check(full.wristImpact() && full.wristMoving() && full.phoneImpact(),
                "movement/impact flags");
        check(Wearable.MAX_COMPLETE_BYTES == 45, "maximum profile is 45 bytes");
        check(Wearable.EXTENSION_BYTES == 7, "app type + wearable fields = 7 bytes");
        check(Wearable.WEARABLE_FIELDS_BYTES == 6, "wearable fields exclude battery");
        check(Assist.fit(211, 17, 228) == Assist.Fit.FITS,
                "45-byte profile expected complete frame 228");

        reject(() -> Wearable.Packet.capture(both, full, false),
                "capture requires authorised activation");
        reject(() -> Wearable.Packet.capture(pickup, full, true),
                "pickup is not a wearable emergency profile");
        Wearable.Packet packet = Wearable.Packet.capture(both, full, true);
        byte[] wire = packet.encode();
        check(wire.length == 45, "full payload + app type + 6 fields = 45");
        check((wire[0] & 0xff) == Wearable.APPLICATION_TYPE,
                "distinct application type discriminator");
        check((wire[39] & 0xff) == 96, "heart rate at extension offset");
        check((wire[40] & 0xff) == 98, "SpO2 at extension offset");
        check((wire[41] & 0xff) == avail, "availability flags at extension offset");
        check((wire[42] & 0xff) == move, "movement/impact flags at extension offset");
        check(((wire[43] & 0xff) << 8 | (wire[44] & 0xff)) == 12,
                "reading age big-endian 2 bytes");
        Wearable.Packet decoded = Wearable.Packet.decode(wire);
        check(Arrays.equals(decoded.alert().encode(), both.encode()),
                "full packet alert roundtrip");
        check(decoded.observation().heartRateBpm == 96
                && decoded.observation().spo2Percent == 98
                && decoded.observation().availability == avail
                && decoded.observation().movementImpact == move
                && decoded.observation().readingAgeSeconds == 12,
                "full packet observation roundtrip");
        check(decoded.observation().source == Wearable.Source.UNKNOWN,
                "source is local provenance only");
        for (Assist.Alert a : new Assist.Alert[] {base, callback, location, both}) {
            Wearable.Packet p = Wearable.Packet.capture(a, full, true);
            byte[] w = p.encode();
            check(w.length == a.encode().length + 7, "payload length + 7: " + w.length);
            Wearable.Packet d = Wearable.Packet.decode(w);
            check(Arrays.equals(d.alert().encode(), a.encode()),
                    "roundtrip length " + w.length);
            check(d.observation().readingAgeSeconds == 12, "roundtrip age " + w.length);
        }
        reject(() -> Wearable.Packet.decode(Arrays.copyOf(wire, wire.length - 1)),
                "truncated packet rejected");
        reject(() -> Wearable.Packet.decode(Arrays.copyOf(wire, wire.length + 1)),
                "trailing byte rejected");
        byte[] wrongType = wire.clone();
        wrongType[0] = 1;
        reject(() -> Wearable.Packet.decode(wrongType), "wrong application type rejected");
        reject(() -> new Wearable.Observation(null, 0, 0, 0, 0, 12),
                "null source rejected");
        reject(() -> new Wearable.Observation(Wearable.Source.SYNTHETIC, 96, 0,
                Wearable.AVAIL_WEAR, 0, 12), "HR without HR flag rejected");
        reject(() -> new Wearable.Observation(Wearable.Source.SYNTHETIC, 0, 0,
                Wearable.AVAIL_WEAR | 64, 0, 12), "high availability bit rejected");
        reject(() -> new Wearable.Observation(Wearable.Source.SYNTHETIC, 0, 0,
                Wearable.AVAIL_WEAR, 16, 12), "high movement bit rejected");
        reject(() -> new Wearable.Observation(Wearable.Source.SYNTHETIC, 0, 0,
                Wearable.AVAIL_WEAR, 0, 65536), "reading age overflow rejected");

        // Raw accelerometer is processed to flags and discarded; no sample storage.
        check(Wearable.processAccelerometerSample(0, 0, 9.8) == 0,
                "steady gravity has no movement/impact flags");
        check(Wearable.processAccelerometerSample(20, 0, 0) == Wearable.MOVE_WRIST_MOVING,
                "movement flag");
        check(Wearable.processAccelerometerSample(30, 0, 0)
                == (Wearable.MOVE_WRIST_MOVING | Wearable.MOVE_WRIST_IMPACT),
                "impact plus movement flag");
        reject(() -> Wearable.processAccelerometerSample(Double.NaN, 0, 0),
                "non-finite accelerometer rejected");

        // Corroboration table: informs, never suppresses.
        Wearable.Observation normal = new Wearable.Observation(Wearable.Source.SYNTHETIC,
                68, 0, Wearable.AVAIL_HEART_RATE | Wearable.AVAIL_WEAR
                    | Wearable.AVAIL_CONNECTED | Wearable.AVAIL_MOVEMENT,
                Wearable.MOVE_WRIST_MOVING, 8);
        Wearable.Observation wristImpact = new Wearable.Observation(
                Wearable.Source.SYNTHETIC, 96, 0, Wearable.AVAIL_HEART_RATE
                    | Wearable.AVAIL_WEAR | Wearable.AVAIL_CONNECTED
                    | Wearable.AVAIL_MOVEMENT | Wearable.AVAIL_IMPACT,
                Wearable.MOVE_WRIST_IMPACT, 5);
        Wearable.Observation still = new Wearable.Observation(Wearable.Source.SYNTHETIC,
                72, 0, Wearable.AVAIL_HEART_RATE | Wearable.AVAIL_WEAR
                    | Wearable.AVAIL_CONNECTED | Wearable.AVAIL_MOVEMENT,
                0, 10);
        Wearable.Observation stale = new Wearable.Observation(Wearable.Source.SYNTHETIC,
                70, 0, Wearable.AVAIL_HEART_RATE | Wearable.AVAIL_WEAR
                    | Wearable.AVAIL_CONNECTED | Wearable.AVAIL_MOVEMENT,
                Wearable.MOVE_WRIST_MOVING, 121);
        Wearable.Observation bedside = new Wearable.Observation(Wearable.Source.SYNTHETIC,
                0, 0, Wearable.AVAIL_CONNECTED, 0, 0);

        check(normal.fresh(), "normal observation fresh");
        Wearable.Corroboration dropped = Wearable.assess(
                Wearable.PhoneState.IMPACT, normal, false, true, false);
        check(dropped.assessment == Wearable.Assessment.POSSIBLE_DROPPED_PHONE,
                "impact + continued wrist movement = possible dropped phone");
        check(!dropped.distressSuppressionAllowed && dropped.authorisedEscalationStillRequired,
                "dropped-phone interpretation never suppresses distress");
        Wearable.Corroboration corroborated = Wearable.assess(
                Wearable.PhoneState.IMPACT, wristImpact, false, true, false);
        check(corroborated.assessment == Wearable.Assessment.CORROBORATED_INCIDENT,
                "simultaneous phone/wrist impact corroborated");
        Wearable.Corroboration behind = Wearable.assess(
                Wearable.PhoneState.STATIONARY, normal, false, false, false);
        check(behind.assessment == Wearable.Assessment.PHONE_LEFT_BEHIND,
                "phone stationary + watch moving = phone left behind");
        Wearable.Corroboration insufficient = Wearable.assess(
                Wearable.PhoneState.IMPACT, stale, false, true, false);
        check(insufficient.assessment == Wearable.Assessment.INSUFFICIENT_INFORMATION
                && insufficient.authorisedEscalationStillRequired,
                "stale watch data insufficient; escalation unchanged");
        Wearable.Corroboration noWatch = Wearable.assess(
                Wearable.PhoneState.IMPACT, null, false, true, false);
        check(noWatch.assessment == Wearable.Assessment.INSUFFICIENT_INFORMATION,
                "missing wearable insufficient");
        Wearable.Corroboration notWorn = Wearable.assess(
                Wearable.PhoneState.STATIONARY, bedside, false, false, false);
        check(notWorn.assessment == Wearable.Assessment.WEARABLE_NOT_WORN,
                "bedside table watch distinguished from worn inactivity");
        Wearable.Corroboration safe = Wearable.assess(
                Wearable.PhoneState.STATIONARY, still, true, false, false);
        check(safe.assessment == Wearable.Assessment.RESOLVE_CHECK_IN
                && !safe.authorisedEscalationStillRequired
                && !safe.distressSuppressionAllowed,
                "explicit user safe resolves check-in without suppression flag");
        for (Wearable.PhoneState phoneState : Wearable.PhoneState.values()) {
            for (Wearable.Observation obs : new Wearable.Observation[] {
                    null, normal, wristImpact, still, stale, bedside}) {
                Wearable.Corroboration c = Wearable.assess(
                        phoneState, obs, false, true, false);
                check(!c.distressSuppressionAllowed
                        && c.authorisedEscalationStillRequired,
                        "possible fall with no response always requires escalation");
            }
        }
        System.out.println("PASS wearable core: " + checks
                + " assertions (retention policy, 45B profile, corroboration, never suppress)");
    }
}
