package au.com.whiterabbit.secretsquirrels.mlsdev.transparency;

import java.util.*;

/** 7E.10 Transparency: short plain-English safety/privacy disclosures, accurate
 * installed-build capability labels and an enable-after-disclosure gate.
 *
 * <p>Every visible claim is paired with the implemented behaviour and verifiable test
 * that support it. This is a lab core only; the production APK excludes this code.</p>
 */
public final class Transparency {
    private Transparency() {}

    static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid transparency data");
    }

    public static final String ENGINEERING_REQUIREMENT =
        "Every user-visible safety or privacy claim must correspond to an implemented "
            + "behaviour and a verifiable test.";
    public static final int MAX_DISCLOSURE_CHARS = 200;
    public static final int MAX_DISCLOSURE_SENTENCES = 2;

    public enum InstalledBuild { TOR_LAB, PRODUCTION }

    public enum Capability { NOT_INCLUDED, CORE_ONLY, LAB_DRY_RUN }

    /** Exact short disclosures; labels match the feature names shown at enable time. */
    public enum Feature {
        EMERGENCY_ASSISTANCE(
            "Emergency assistance",
            "We will try to reach your nominated contacts. Assistance cannot be guaranteed.",
            "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/AssistLabActivity.java "
                + "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/Fanout.java",
            "tools/torlab/assist/Lab.java tools/torlab/assist/AssistSizingTest.java "
                + "tools/torlab/assist/review_test.py"),
        FALL_DETECTION(
            "Fall detection",
            "Your phone may mistake a dropped device for a fall or miss a genuine fall.",
            "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/Assist.java "
                + "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/AssistLabActivity.java",
            "tools/torlab/assist/Lab.java tools/torlab/assist/AssistSizingTest.java"),
        WEARABLES(
            "Wearables",
            "Selected readings can provide additional information during an emergency. "
                + "Readings may be inaccurate.",
            "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/wearable/Wearable.java",
            "tools/torlab/wearable/WearableTest.java"),
        WORKING_ALONE(
            "Working Alone",
            "Your nominated contacts can receive an overdue reminder even when your phone "
                + "loses coverage, once registration is confirmed.",
            "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/alone/WorkingAlone.java",
            "tools/torlab/alone/WorkingAloneTest.java"),
        OFFLINE_CONNECTIVITY(
            "Offline connectivity",
            "Messages may travel through participating devices. Delivery may be delayed or "
                + "unsuccessful.",
            "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/offline/OfflineConnectivity.java",
            "tools/torlab/offline/Lab.java"),
        LOCATION(
            "Location",
            "Your location is used for the selected purpose. You control when it is shared.",
            "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/AssistLabActivity.java",
            "app/src/torLabTest/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/AssistLabInstrumentedTest.kt"),
        PUBLIC_EMERGENCY(
            "Public emergency",
            "Anyone receiving this transmission may read, copy or imitate it.",
            "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/PublicTest.java",
            "tools/torlab/assist/Lab.java tools/torlab/assist/AssistSizingTest.java"),
        SATELLITE_AND_LORA(
            "Satellite and LoRa",
            "Compatible equipment and available services are required. Additional charges "
                + "may apply.",
            "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/intl/InternationalEmergency.java",
            "tools/torlab/intl/IntlEmergencyTest.java");

        public final String label;
        public final String disclosure;
        public final String behaviourRef;
        public final String testRef;

        Feature(String label, String disclosure, String behaviourRef, String testRef) {
            this.label = label;
            this.disclosure = disclosure;
            this.behaviourRef = behaviourRef;
            this.testRef = testRef;
        }
    }

    /** Accurate status of the installed build; never claims a capability not present. */
    public static Capability capability(Feature feature, InstalledBuild build) {
        require(feature != null && build != null);
        if (build == InstalledBuild.PRODUCTION) return Capability.NOT_INCLUDED;
        switch (feature) {
            case EMERGENCY_ASSISTANCE:
            case FALL_DETECTION:
            case LOCATION:
            case PUBLIC_EMERGENCY:
                return Capability.LAB_DRY_RUN;
            case WEARABLES:
            case WORKING_ALONE:
            case OFFLINE_CONNECTIVITY:
                return Capability.CORE_ONLY;
            case SATELLITE_AND_LORA:
                return Capability.NOT_INCLUDED;
            default:
                throw new AssertionError(feature);
        }
    }

    public static String capabilityNote(Feature feature, InstalledBuild build) {
        if (build == InstalledBuild.PRODUCTION) return "Not included in this build.";
        switch (feature) {
            case EMERGENCY_ASSISTANCE:
                return "Lab build: local dry-run preview only. No live messages are sent and "
                    + "no monitoring service exists.";
            case FALL_DETECTION:
                return "Lab build: foreground experimental test only. No physical fall "
                    + "validation or automatic emergency dispatch.";
            case WEARABLES:
                return "Lab build: experimental host model only. No sensor, Health Connect, "
                    + "BLE or watch integration.";
            case WORKING_ALONE:
                return "Lab build: experimental host model only. No live delivery or "
                    + "persistent recipient timer yet.";
            case OFFLINE_CONNECTIVITY:
                return "Lab build: experimental offline core only. Disabled by default; no "
                    + "radio transport.";
            case LOCATION:
                return "Lab build: optional foreground location only when you activate it. No "
                    + "background or routine tracking.";
            case PUBLIC_EMERGENCY:
                return "Lab build: preview and encoding only. No public transmission is "
                    + "implemented.";
            case SATELLITE_AND_LORA:
                return "Not included in this build. Native satellite SOS and LoRa require "
                    + "compatible hardware and available service.";
            default:
                throw new AssertionError(feature);
        }
    }

    public static final class Disclosure {
        public final Feature feature;
        public final String label;
        public final String text;
        public final Capability capability;
        public final String capabilityNote;
        public final String behaviourRef;
        public final String testRef;

        private Disclosure(Feature feature, InstalledBuild build) {
            this.feature = feature;
            this.label = feature.label;
            this.text = feature.disclosure;
            this.capability = capability(feature, build);
            this.capabilityNote = capabilityNote(feature, build);
            this.behaviourRef = feature.behaviourRef;
            this.testRef = feature.testRef;
        }

        public boolean enablingAvailable() {
            return capability != Capability.NOT_INCLUDED;
        }

        /** Short display text for a single info/enable dialog; no legal wall. */
        public String dialogText() {
            return text + "\n\n" + capabilityNote;
        }
    }

    public static Disclosure info(Feature feature, InstalledBuild build) {
        require(feature != null && build != null);
        return new Disclosure(feature, build);
    }

    public static List<Disclosure> all(InstalledBuild build) {
        require(build != null);
        List<Disclosure> result = new ArrayList<>();
        for (Feature feature : Feature.values()) result.add(info(feature, build));
        return Collections.unmodifiableList(result);
    }

    public static int sentenceCount(String text) {
        require(text != null);
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return 0;
        int count = 0;
        for (String part : trimmed.split("(?<=[.!?])\\s+")) {
            if (!part.trim().isEmpty()) count++;
        }
        return count;
    }

    /** Validate the project-wide claims rule for every feature. */
    public static void validateClaims(InstalledBuild build) {
        require(build != null);
        require(!ENGINEERING_REQUIREMENT.isEmpty());
        for (Disclosure d : all(build)) {
            require(d.label != null && !d.label.trim().isEmpty());
            require(d.text != null && !d.text.trim().isEmpty());
            require(d.text.length() <= MAX_DISCLOSURE_CHARS);
            require(sentenceCount(d.text) <= MAX_DISCLOSURE_SENTENCES);
            require(d.capabilityNote != null && !d.capabilityNote.trim().isEmpty());
            require(d.behaviourRef != null && !d.behaviourRef.trim().isEmpty());
            require(d.testRef != null && !d.testRef.trim().isEmpty());
        }
    }

    /** Enablement gate: disclosure must be shown and explicitly confirmed first. */
    public static final class EnableGate {
        private final InstalledBuild build;
        private final EnumSet<Feature> enabled = EnumSet.noneOf(Feature.class);
        private final EnumSet<Feature> disclosed = EnumSet.noneOf(Feature.class);

        public EnableGate(InstalledBuild build) {
            require(build != null);
            this.build = build;
        }

        public Disclosure information(Feature feature) {
            return info(feature, build);
        }

        /** First step of enabling: caller must display this short disclosure. */
        public Disclosure beforeEnable(Feature feature) {
            require(feature != null);
            Disclosure disclosure = info(feature, build);
            disclosed.add(feature);
            return disclosure;
        }

        /** Second step: requires the disclosure to have been shown and user confirmation. */
        public boolean confirmEnable(Feature feature, boolean disclosureShown,
                                     boolean userConfirmed) {
            require(feature != null);
            if (!disclosureShown || !userConfirmed) return false;
            Disclosure disclosure = info(feature, build);
            if (!disclosure.enablingAvailable()) return false;
            enabled.add(feature);
            return true;
        }

        public void disable(Feature feature) {
            require(feature != null);
            enabled.remove(feature);
        }

        public boolean isEnabled(Feature feature) {
            require(feature != null);
            return enabled.contains(feature);
        }

        public boolean wasDisclosed(Feature feature) {
            require(feature != null);
            return disclosed.contains(feature);
        }

        public Set<Feature> enabledFeatures() {
            return Collections.unmodifiableSet(EnumSet.copyOf(enabled));
        }
    }
}
