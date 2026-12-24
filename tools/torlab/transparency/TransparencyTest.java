package au.com.whiterabbit.secretsquirrels.mlsdev.transparency;

import java.util.Arrays;
import java.util.List;

/** Host tests for 7E.10 Transparency disclosures, capability labels and enable gate. */
public final class TransparencyTest {
    static int checks;

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    static void reject(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            checks++;
            return;
        }
        throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check(Transparency.ENGINEERING_REQUIREMENT.equals(
                "Every user-visible safety or privacy claim must correspond to an implemented "
                    + "behaviour and a verifiable test."),
                "project-wide engineering requirement text");

        Transparency.validateClaims(Transparency.InstalledBuild.TOR_LAB);
        Transparency.validateClaims(Transparency.InstalledBuild.PRODUCTION);
        List<Transparency.Feature> expected = Arrays.asList(
            Transparency.Feature.EMERGENCY_ASSISTANCE,
            Transparency.Feature.FALL_DETECTION,
            Transparency.Feature.WEARABLES,
            Transparency.Feature.WORKING_ALONE,
            Transparency.Feature.OFFLINE_CONNECTIVITY,
            Transparency.Feature.LOCATION,
            Transparency.Feature.PUBLIC_EMERGENCY,
            Transparency.Feature.SATELLITE_AND_LORA);
        List<Transparency.Disclosure> lab = Transparency.all(
            Transparency.InstalledBuild.TOR_LAB);
        check(lab.size() == 8, "eight disclosures present");
        check(Transparency.Feature.values().length == 8, "eight feature enum values");
        check(lab.get(0).label.equals("Emergency assistance")
                && lab.get(0).text.equals(
                    "We will try to reach your nominated contacts. Assistance cannot be guaranteed."),
                "emergency assistance disclosure plain English");
        check(lab.get(1).label.equals("Fall detection")
                && lab.get(1).text.equals(
                    "Your phone may mistake a dropped device for a fall or miss a genuine fall."),
                "fall detection disclosure plain English");
        check(lab.get(2).label.equals("Wearables")
                && lab.get(2).text.equals(
                    "Selected readings can provide additional information during an emergency. "
                        + "Readings may be inaccurate."),
                "wearables disclosure plain English");
        check(lab.get(3).label.equals("Working Alone")
                && lab.get(3).text.equals(
                    "Your nominated contacts can receive an overdue reminder even when your phone "
                        + "loses coverage, once registration is confirmed."),
                "working alone disclosure plain English");
        check(lab.get(4).label.equals("Offline connectivity")
                && lab.get(4).text.equals(
                    "Messages may travel through participating devices. Delivery may be delayed or "
                        + "unsuccessful."),
                "offline connectivity disclosure plain English");
        check(lab.get(5).label.equals("Location")
                && lab.get(5).text.equals(
                    "Your location is used for the selected purpose. You control when it is shared."),
                "location disclosure plain English");
        check(lab.get(6).label.equals("Public emergency")
                && lab.get(6).text.equals(
                    "Anyone receiving this transmission may read, copy or imitate it."),
                "public emergency disclosure plain English");
        check(lab.get(7).label.equals("Satellite and LoRa")
                && lab.get(7).text.equals(
                    "Compatible equipment and available services are required. Additional charges "
                        + "may apply."),
                "satellite and LoRa disclosure plain English");
        for (int i = 0; i < lab.size(); i++) {
            Transparency.Disclosure d = lab.get(i);
            check(d.feature == expected.get(i), "ordered feature " + i);
            check(d.text.length() <= Transparency.MAX_DISCLOSURE_CHARS,
                "short disclosure " + d.feature);
            check(Transparency.sentenceCount(d.text) <= Transparency.MAX_DISCLOSURE_SENTENCES,
                "at most two sentences " + d.feature);
            check(!d.behaviourRef.trim().isEmpty() && !d.testRef.trim().isEmpty(),
                "claim has implemented behaviour and test references " + d.feature);
            check(d.dialogText().equals(d.text + "\n\n" + d.capabilityNote),
                "dialog text short claim plus capability note " + d.feature);
            check(!d.text.contains("100%") && !d.text.contains("always safe"),
                "no absolute safety assurance " + d.feature);
            if (d.feature != Transparency.Feature.EMERGENCY_ASSISTANCE) {
                check(!d.text.toLowerCase().contains("guaranteed"),
                    "no guarantee claim " + d.feature);
            }
        }
        check(Transparency.sentenceCount("One sentence.") == 1, "sentence count one");
        check(Transparency.sentenceCount("One. Two.") == 2, "sentence count two");
        check(Transparency.sentenceCount("") == 0, "sentence count empty");

        // Accurate installed-build capability labels (no feature claims more than it does).
        check(Transparency.capability(Transparency.Feature.EMERGENCY_ASSISTANCE,
                Transparency.InstalledBuild.TOR_LAB) == Transparency.Capability.LAB_DRY_RUN,
                "lab emergency dry run");
        check(Transparency.capability(Transparency.Feature.FALL_DETECTION,
                Transparency.InstalledBuild.TOR_LAB) == Transparency.Capability.LAB_DRY_RUN,
                "lab fall foreground dry run");
        check(Transparency.capability(Transparency.Feature.WEARABLES,
                Transparency.InstalledBuild.TOR_LAB) == Transparency.Capability.CORE_ONLY,
                "wearable core only");
        check(Transparency.capability(Transparency.Feature.WORKING_ALONE,
                Transparency.InstalledBuild.TOR_LAB) == Transparency.Capability.CORE_ONLY,
                "working alone core only");
        check(Transparency.capability(Transparency.Feature.OFFLINE_CONNECTIVITY,
                Transparency.InstalledBuild.TOR_LAB) == Transparency.Capability.CORE_ONLY,
                "offline core only");
        check(Transparency.capability(Transparency.Feature.LOCATION,
                Transparency.InstalledBuild.TOR_LAB) == Transparency.Capability.LAB_DRY_RUN,
                "location user-activated foreground only");
        check(Transparency.capability(Transparency.Feature.PUBLIC_EMERGENCY,
                Transparency.InstalledBuild.TOR_LAB) == Transparency.Capability.LAB_DRY_RUN,
                "public preview only");
        check(Transparency.capability(Transparency.Feature.SATELLITE_AND_LORA,
                Transparency.InstalledBuild.TOR_LAB) == Transparency.Capability.NOT_INCLUDED,
                "satellite/LoRa not included");
        for (Transparency.Feature feature : Transparency.Feature.values()) {
            Transparency.Disclosure prod = Transparency.info(feature,
                Transparency.InstalledBuild.PRODUCTION);
            check(prod.capability == Transparency.Capability.NOT_INCLUDED
                    && !prod.enablingAvailable()
                    && prod.capabilityNote.equals("Not included in this build."),
                "production labels feature not included: " + feature);
        }
        check(lab.get(0).capabilityNote.contains("No live messages are sent"),
                "emergency capability note discloses dry run");
        check(lab.get(1).capabilityNote.contains("No physical fall validation"),
                "fall capability note discloses experimental limits");
        check(lab.get(2).capabilityNote.contains("No sensor"),
                "wearable capability note discloses no sensor integration");
        check(lab.get(3).capabilityNote.contains("No live delivery"),
                "working alone capability note discloses no live delivery");
        check(lab.get(4).capabilityNote.contains("Disabled by default"),
                "offline capability note discloses default off");
        check(lab.get(5).capabilityNote.contains("No background"),
                "location capability note discloses no background tracking");
        check(lab.get(6).capabilityNote.contains("No public transmission"),
                "public emergency capability note discloses preview only");
        check(lab.get(7).capabilityNote.contains("Not included")
                && lab.get(7).capabilityNote.contains("compatible hardware"),
                "satellite/LoRa capability note accurate");
        check(!lab.get(7).enablingAvailable()
                && lab.get(0).enablingAvailable()
                && lab.get(3).enablingAvailable(),
                "enabling availability matches installed capability");

        // Disclosure must be shown and confirmed before enabling; info always accessible.
        Transparency.EnableGate gate = new Transparency.EnableGate(
            Transparency.InstalledBuild.TOR_LAB);
        for (Transparency.Feature feature : Transparency.Feature.values()) {
            check(!gate.isEnabled(feature), "starts disabled: " + feature);
            check(gate.information(feature).text.equals(feature.disclosure),
                "info always accessible: " + feature);
        }
        Transparency.Disclosure shown = gate.beforeEnable(
            Transparency.Feature.EMERGENCY_ASSISTANCE);
        check(shown.text.equals(lab.get(0).text), "beforeEnable returns exact disclosure");
        check(gate.wasDisclosed(Transparency.Feature.EMERGENCY_ASSISTANCE),
                "disclosure recorded as shown");
        check(!gate.isEnabled(Transparency.Feature.EMERGENCY_ASSISTANCE),
                "showing disclosure alone does not enable");
        check(!gate.confirmEnable(Transparency.Feature.EMERGENCY_ASSISTANCE, false, true),
                "enable rejected if disclosure not shown");
        check(!gate.confirmEnable(Transparency.Feature.EMERGENCY_ASSISTANCE, true, false),
                "enable rejected without explicit confirmation");
        check(!gate.isEnabled(Transparency.Feature.EMERGENCY_ASSISTANCE),
                "failed confirmation leaves feature disabled");
        check(gate.confirmEnable(Transparency.Feature.EMERGENCY_ASSISTANCE, true, true),
                "enable succeeds after shown and confirmed");
        check(gate.isEnabled(Transparency.Feature.EMERGENCY_ASSISTANCE),
                "feature enabled after confirmation");
        check(gate.enabledFeatures().size() == 1, "only confirmed feature enabled");
        gate.disable(Transparency.Feature.EMERGENCY_ASSISTANCE);
        check(!gate.isEnabled(Transparency.Feature.EMERGENCY_ASSISTANCE),
                "disable works");
        check(!gate.confirmEnable(Transparency.Feature.SATELLITE_AND_LORA, true, true),
                "not-included feature cannot be enabled");
        check(!gate.isEnabled(Transparency.Feature.SATELLITE_AND_LORA),
                "not-included remains disabled");
        check(gate.confirmEnable(Transparency.Feature.WORKING_ALONE, true, true)
                && gate.confirmEnable(Transparency.Feature.FALL_DETECTION, true, true),
                "independent features can be enabled after confirmation");
        check(gate.isEnabled(Transparency.Feature.WORKING_ALONE)
                && gate.isEnabled(Transparency.Feature.FALL_DETECTION)
                && gate.enabledFeatures().size() == 2,
                "independent enabled set");
        Transparency.EnableGate production = new Transparency.EnableGate(
            Transparency.InstalledBuild.PRODUCTION);
        for (Transparency.Feature feature : Transparency.Feature.values()) {
            check(!production.confirmEnable(feature, true, true),
                "production gate cannot enable absent feature: " + feature);
        }
        reject(() -> Transparency.info(null, Transparency.InstalledBuild.TOR_LAB),
                "null feature rejected");
        reject(() -> Transparency.all(null), "null build rejected");
        reject(() -> new Transparency.EnableGate(null), "null gate build rejected");
        System.out.println("PASS transparency core: " + checks
                + " assertions (short plain-English claims, build capability accuracy, "
                + "enable-after-disclosure, info always available, evidence mapping)");
    }
}
