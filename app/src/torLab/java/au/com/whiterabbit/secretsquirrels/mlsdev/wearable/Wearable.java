package au.com.whiterabbit.secretsquirrels.mlsdev.wearable;

import au.com.whiterabbit.secretsquirrels.mlsdev.assist.Assist;
import java.io.*;
import java.util.*;

/** Hardware-independent 7E.7 wearable observation, corroboration and packet profile.
 *
 * <p>No sensor driver, Health Connect, BLE, Garmin or network code is included. The
 * model holds observations only in volatile memory during an authorised emergency
 * activation and never persists routine location or health history. Wearable data
 * informs an assessment and never suppresses a distress alert.</p>
 */
public final class Wearable {
    private Wearable() {}

    static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid wearable field");
    }

    /** Provenance of an observation; not serialized on the wire. */
    public enum Source { HEALTH_CONNECT, BLE_HEART_RATE, CONNECT_IQ, SYNTHETIC, UNKNOWN }

    /** Data classes covered by the 7E.7 retention policy. */
    public enum DataKind {
        ROUTINE_GPS, RAW_ACCELEROMETER, HEART_RATE, WEARABLE_MOVEMENT,
        HISTORICAL_HEALTH_DATABASE, EMERGENCY_OBSERVATION, CENTRALISED_HEALTH_STORAGE
    }

    /** Retention policy values. */
    public enum Retention {
        NONE, PROCESS_AND_DISCARD, VOLATILE_MEMORY_ONLY, CAPTURE_ON_AUTHORISED_ACTIVATION
    }

    private static final EnumMap<DataKind,Retention> RETENTION = new EnumMap<>(DataKind.class);
    static {
        RETENTION.put(DataKind.ROUTINE_GPS, Retention.NONE);
        RETENTION.put(DataKind.RAW_ACCELEROMETER, Retention.PROCESS_AND_DISCARD);
        RETENTION.put(DataKind.HEART_RATE, Retention.VOLATILE_MEMORY_ONLY);
        RETENTION.put(DataKind.WEARABLE_MOVEMENT, Retention.VOLATILE_MEMORY_ONLY);
        RETENTION.put(DataKind.HISTORICAL_HEALTH_DATABASE, Retention.NONE);
        RETENTION.put(DataKind.EMERGENCY_OBSERVATION, Retention.CAPTURE_ON_AUTHORISED_ACTIVATION);
        RETENTION.put(DataKind.CENTRALISED_HEALTH_STORAGE, Retention.NONE);
    }

    public static Retention retention(DataKind kind) {
        require(kind != null);
        return RETENTION.get(kind);
    }

    /** No wearable/location/health class may be persisted by this model. */
    public static boolean mayPersist(DataKind kind) {
        retention(kind);
        return false;
    }

    /** Volatile capture is allowed only for an authorised emergency activation. */
    public static boolean mayCapture(DataKind kind, boolean authorisedEmergencyActivation) {
        retention(kind);
        if (!authorisedEmergencyActivation) return false;
        return kind == DataKind.EMERGENCY_OBSERVATION
            || kind == DataKind.HEART_RATE
            || kind == DataKind.WEARABLE_MOVEMENT;
    }

    /** Application-type discriminator occupying byte 0 of the 45-byte profile. */
    public static final int APPLICATION_TYPE = 0x57;
    public static final int APPLICATION_TYPE_BYTES = 1;
    public static final int WEARABLE_FIELDS_BYTES = 6;
    public static final int EXTENSION_BYTES = APPLICATION_TYPE_BYTES + WEARABLE_FIELDS_BYTES;
    public static final int MAX_ALERT_PAYLOAD_BYTES = 38;
    public static final int MAX_COMPLETE_BYTES = APPLICATION_TYPE_BYTES
        + MAX_ALERT_PAYLOAD_BYTES + WEARABLE_FIELDS_BYTES;
    public static final int MAX_READING_AGE_SECONDS = 120;

    public static final int AVAIL_HEART_RATE = 1;
    public static final int AVAIL_SPO2 = 2;
    public static final int AVAIL_WEAR = 4;
    public static final int AVAIL_MOVEMENT = 8;
    public static final int AVAIL_IMPACT = 16;
    public static final int AVAIL_CONNECTED = 32;
    public static final int AVAIL_MASK = 63;

    public static final int MOVE_WRIST_IMPACT = 1;
    public static final int MOVE_WRIST_MOVING = 2;
    public static final int MOVE_PHONE_IMPACT = 4;
    public static final int MOVE_PHONE_MOVING = 8;
    public static final int MOVE_MASK = 15;

    /** Normalised, volatile wearable observation. No field is persisted by this class. */
    public static final class Observation {
        public final Source source;
        public final int heartRateBpm;
        public final int spo2Percent;
        public final int availability;
        public final int movementImpact;
        public final int readingAgeSeconds;

        public Observation(Source source, int heartRateBpm, int spo2Percent,
                           int availability, int movementImpact, int readingAgeSeconds) {
            require(source != null);
            require(heartRateBpm >= 0 && heartRateBpm <= 255);
            require(spo2Percent == 0 || (spo2Percent >= 1 && spo2Percent <= 100));
            require((availability & ~AVAIL_MASK) == 0);
            require((movementImpact & ~MOVE_MASK) == 0);
            require(readingAgeSeconds >= 0 && readingAgeSeconds <= 65535);
            require((availability & AVAIL_HEART_RATE) == 0
                ? heartRateBpm == 0 : (heartRateBpm >= 30 && heartRateBpm <= 250));
            require((availability & AVAIL_SPO2) == 0 || spo2Percent > 0);
            require(spo2Percent == 0 || (availability & AVAIL_SPO2) != 0);
            this.source = source;
            this.heartRateBpm = heartRateBpm;
            this.spo2Percent = spo2Percent;
            this.availability = availability;
            this.movementImpact = movementImpact;
            this.readingAgeSeconds = readingAgeSeconds;
        }

        public boolean worn() { return (availability & AVAIL_WEAR) != 0; }
        public boolean connected() { return (availability & AVAIL_CONNECTED) != 0; }
        public boolean wristImpact() { return (movementImpact & MOVE_WRIST_IMPACT) != 0; }
        public boolean wristMoving() { return (movementImpact & MOVE_WRIST_MOVING) != 0; }
        public boolean phoneImpact() { return (movementImpact & MOVE_PHONE_IMPACT) != 0; }
        public boolean fresh() {
            return worn() && readingAgeSeconds > 0
                && readingAgeSeconds <= MAX_READING_AGE_SECONDS;
        }
    }

    /** Process a raw accelerometer sample and discard it; no sample array is stored. */
    public static int processAccelerometerSample(double x, double y, double z) {
        require(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z));
        double magnitude = Math.sqrt(x * x + y * y + z * z);
        int flags = 0;
        if (magnitude > 12.0) flags |= MOVE_WRIST_MOVING;
        if (magnitude >= 24.0) flags |= MOVE_WRIST_IMPACT;
        return flags;
    }

    /** One complete 45-byte maximum wearable emergency profile.
     *
     * <p>Wire layout: application type (1), existing Assist payload (16/24/30/38),
     * heart rate (1), SpO2 (1), availability flags (1), movement/impact flags (1),
     * reading age seconds big-endian (2). Maximum 1 + 38 + 6 = 45 bytes. The
     * wearable battery field is deliberately absent.</p>
     */
    public static final class Packet {
        private final Assist.Alert alert;
        private final Observation observation;

        private Packet(Assist.Alert alert, Observation observation) {
            require(alert != null && observation != null);
            require(alert.kind != Assist.Kind.PICKUP);
            this.alert = alert;
            this.observation = observation;
        }

        public Assist.Alert alert() { return alert; }
        public Observation observation() { return observation; }

        /** Capture and encode only after an authorised emergency activation. */
        public static Packet capture(Assist.Alert alert, Observation observation,
                                     boolean authorisedEmergencyActivation) throws IOException {
            require(authorisedEmergencyActivation);
            require(mayCapture(DataKind.EMERGENCY_OBSERVATION, true));
            Packet packet = new Packet(alert, observation);
            packet.validatePayloadLength();
            return packet;
        }

        private byte[] alertBytes() throws IOException {
            byte[] payload = alert.encode();
            require(payload.length >= 16 && payload.length <= MAX_ALERT_PAYLOAD_BYTES);
            require(payload.length == 16 || payload.length == 24
                || payload.length == 30 || payload.length == 38);
            return payload;
        }

        private void validatePayloadLength() throws IOException {
            alertBytes();
        }

        public byte[] encode() throws IOException {
            byte[] payload = alertBytes();
            ByteArrayOutputStream out = new ByteArrayOutputStream(payload.length + EXTENSION_BYTES);
            out.write(APPLICATION_TYPE);
            out.write(payload);
            out.write(observation.heartRateBpm & 0xff);
            out.write(observation.spo2Percent & 0xff);
            out.write(observation.availability & 0xff);
            out.write(observation.movementImpact & 0xff);
            out.write((observation.readingAgeSeconds >>> 8) & 0xff);
            out.write(observation.readingAgeSeconds & 0xff);
            byte[] bytes = out.toByteArray();
            require(bytes.length <= MAX_COMPLETE_BYTES);
            return bytes;
        }

        /** Decode only after host authentication and application-type dispatch. */
        public static Packet decode(byte[] bytes) throws IOException {
            require(bytes != null);
            int payloadLength = bytes.length - EXTENSION_BYTES;
            require(payloadLength == 16 || payloadLength == 24
                || payloadLength == 30 || payloadLength == 38);
            require(bytes.length <= MAX_COMPLETE_BYTES);
            require((bytes[0] & 0xff) == APPLICATION_TYPE);
            byte[] payload = Arrays.copyOfRange(bytes, 1, 1 + payloadLength);
            Assist.Alert alert = Assist.decode(payload);
            int offset = 1 + payloadLength;
            int heartRate = bytes[offset] & 0xff;
            int spo2 = bytes[offset + 1] & 0xff;
            int availability = bytes[offset + 2] & 0xff;
            int movement = bytes[offset + 3] & 0xff;
            int age = ((bytes[offset + 4] & 0xff) << 8) | (bytes[offset + 5] & 0xff);
            Observation observation = new Observation(
                Source.UNKNOWN, heartRate, spo2, availability, movement, age);
            return new Packet(alert, observation);
        }
    }

    public enum PhoneState { UNKNOWN, IMPACT, MOVING, STATIONARY }

    public enum Assessment {
        INSUFFICIENT_INFORMATION, WEARABLE_NOT_WORN, POSSIBLE_DROPPED_PHONE,
        CORROBORATED_INCIDENT, PHONE_LEFT_BEHIND, RESOLVE_CHECK_IN
    }

    /** Assessment outcome that informs, but never suppresses, authorised escalation. */
    public static final class Corroboration {
        public final Assessment assessment;
        public final boolean distressSuppressionAllowed;
        public final boolean authorisedEscalationStillRequired;

        private Corroboration(Assessment assessment, boolean escalation) {
            this.assessment = assessment;
            this.distressSuppressionAllowed = false;
            this.authorisedEscalationStillRequired = escalation;
        }
    }

    /** Corroborate phone and wearable observations. A normal heart rate never suppresses. */
    public static Corroboration assess(PhoneState phone, Observation watch,
                                       boolean userConfirmedSafe, boolean possibleFall,
                                       boolean userResponded) {
        require(phone != null);
        boolean escalation = possibleFall && !userResponded && !userConfirmedSafe;
        Assessment result;
        if (userConfirmedSafe && phone == PhoneState.STATIONARY
            && watch != null && watch.fresh()
            && !watch.wristMoving() && !watch.wristImpact()) {
            result = Assessment.RESOLVE_CHECK_IN;
        } else if (watch == null) {
            result = Assessment.INSUFFICIENT_INFORMATION;
        } else if (!watch.worn()) {
            result = Assessment.WEARABLE_NOT_WORN;
        } else if (!watch.fresh()) {
            result = Assessment.INSUFFICIENT_INFORMATION;
        } else if (phone == PhoneState.IMPACT && watch.wristImpact()) {
            result = Assessment.CORROBORATED_INCIDENT;
        } else if (phone == PhoneState.IMPACT && watch.wristMoving()) {
            result = Assessment.POSSIBLE_DROPPED_PHONE;
        } else if (phone == PhoneState.STATIONARY && watch.wristMoving()) {
            result = Assessment.PHONE_LEFT_BEHIND;
        } else {
            result = Assessment.INSUFFICIENT_INFORMATION;
        }
        return new Corroboration(result, escalation);
    }
}
