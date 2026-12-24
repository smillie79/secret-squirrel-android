package au.com.whiterabbit.secretsquirrels.mlsdev.intl;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.*;

/** Host tests for the 7E.9 International Emergency Support core. */
public final class IntlEmergencyTest {
    static int checks;

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    interface Try { void run() throws Exception; }

    static void reject(Try action, String message) throws Exception {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            checks++;
            return;
        }
        throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        check(InternationalEmergency.GSM_112_REQUIRES_TERRESTRIAL_COVERAGE,
                "112 is terrestrial, not satellite");
        check(InternationalEmergency.SATELLITE_SOS_IS_SEPARATE_FROM_112,
                "native satellite SOS is separate");
        check(!InternationalEmergency.ROUTINE_GPS_TRACKING_REQUIRED,
                "no continuous GPS tracking");
        check(!InternationalEmergency.WHITE_RABBIT_LOCATION_DATABASE,
                "no White Rabbit location database");
        check(!InternationalEmergency.CALL_DELAY_FOR_GPS_OR_DELIVERY,
                "never delay emergency calling");

        InternationalEmergency.Directory bundled = InternationalEmergency.Directory.bundled();
        check(bundled.version == 1, "bundled directory version");
        InternationalEmergency.CountryRule au = bundled.country("au");
        check(au != null && au.iso.equals("AU") && au.name.equals("Australia")
                && au.languages.equals(Collections.singletonList("en")),
                "Australia bundled entry");
        check(au.numbers.get(0).number.equals("000") && au.numbers.get(0).primary,
                "Australia primary number 000");
        check(bundled.countriesNear(-33.8688, 151.2093).equals(
                Collections.singletonList("AU")), "Sydney offline boundary");
        List<String> border = bundled.countriesNear(48.5, 7.5);
        check(border.contains("DE") && border.contains("FR") && border.size() >= 2,
                "DE/FR border ambiguity from offline boundaries");
        reject(() -> new InternationalEmergency.EmergencyNumber("", "Emergency", true),
                "empty number rejected");
        reject(() -> new InternationalEmergency.EmergencyNumber("000;", "Emergency", true),
                "delimiter in number rejected");
        reject(() -> new InternationalEmergency.CountryRule("AUS", "Australia",
                Collections.singletonList("en"), au.numbers, -44, -10, 112, 154),
                "invalid ISO rejected");
        reject(() -> new InternationalEmergency.CountryRule("AU", "Australia",
                Collections.emptyList(), au.numbers, -44, -10, 112, 154),
                "empty language list rejected");
        reject(() -> new InternationalEmergency.CountryRule("AU", "Australia",
                Collections.singletonList("en"), au.numbers, -10, -44, 112, 154),
                "reversed coordinates rejected");

        // Signed directory updates: roundtrip, signature requirement, rollback guard.
        String exported = bundled.exportPayload();
        InternationalEmergency.Directory roundtrip =
            InternationalEmergency.Directory.fromPayload(1, exported);
        check(roundtrip.exportPayload().equals(exported),
                "directory payload roundtrip");
        check(roundtrip.country("AU").name.equals("Australia"), "roundtrip country");
        check(roundtrip.country("JP").name.equals("Japan"), "roundtrip Japan");
        reject(() -> InternationalEmergency.Directory.fromPayload(1, "bad-header\n"),
                "malformed directory header rejected");
        reject(() -> InternationalEmergency.Directory.fromPayload(1,
                "ss-intl-directory-v1\nCOUNTRY|AU|Australia|en|-44|-10|112|154|000~Emergency~1\n"
                    + "COUNTRY|AU|Duplicate|en|-44|-10|112|154|000~Emergency~1\n"),
                "duplicate country rejected");
        reject(() -> InternationalEmergency.Directory.fromPayload(1,
                "ss-intl-directory-v1\nCOUNTRY|AU|Australia|en|-44|-10|112|154|000~Emergency~2\n"),
                "invalid primary flag rejected");

        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        KeyPair keys = generator.generateKeyPair();
        KeyPair wrongKeys = generator.generateKeyPair();
        InternationalEmergency.EcdsaVerifier verifier =
            new InternationalEmergency.EcdsaVerifier(keys.getPublic());
        String updatedPayload = "ss-intl-directory-v1\n"
            + "COUNTRY|AU|Australia Updated|en|-44.0|-10.0|112.0|154.0|"
            + "000~Emergency~1;112~Mobile emergency~0\n"
            + "COUNTRY|NZ|New Zealand|en,mi|-48.0|-33.0|165.0|180.0|111~Emergency~1\n";
        byte[] payloadBytes = updatedPayload.getBytes(StandardCharsets.US_ASCII);
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(keys.getPrivate());
        signer.update(payloadBytes);
        byte[] signature = signer.sign();
        InternationalEmergency.Directory updated =
            bundled.applySignedUpdate(2, payloadBytes, signature, verifier);
        check(updated.version == 2 && updated.country("AU").name.equals("Australia Updated"),
                "valid signed update applied");
        check(bundled.version == 1 && bundled.country("AU").name.equals("Australia"),
                "original directory unchanged");
        reject(() -> bundled.applySignedUpdate(1, payloadBytes, signature, verifier),
                "directory rollback rejected");
        byte[] tamperedPayload = updatedPayload.replace("Updated", "Tampered")
            .getBytes(StandardCharsets.US_ASCII);
        reject(() -> bundled.applySignedUpdate(2, tamperedPayload, signature, verifier),
                "tampered payload rejected");
        reject(() -> bundled.applySignedUpdate(2, payloadBytes, signature,
                new InternationalEmergency.EcdsaVerifier(wrongKeys.getPublic())),
                "wrong signing key rejected");
        byte[] badSignature = signature.clone();
        badSignature[badSignature.length - 1] ^= 1;
        reject(() -> bundled.applySignedUpdate(2, payloadBytes, badSignature, verifier),
                "corrupted signature rejected");
        reject(() -> bundled.applySignedUpdate(2, payloadBytes, signature,
                (payload, sig) -> false), "failed verifier rejected");

        // Country resolution source precedence and uncertainty.
        InternationalEmergency.NetworkInfo noNetwork =
            new InternationalEmergency.NetworkInfo(null, null, false);
        InternationalEmergency.Resolution manual = InternationalEmergency.resolve(
            bundled, "fr", Collections.emptyList(), noNetwork, null, false);
        check(manual.unambiguous && manual.primaryIso.equals("FR")
                && manual.primaryNumber().equals("112"),
                "manual country selection resolves border uncertainty");
        check(manual.numbers.size() >= 4
                && manual.sources.contains("manual country selection"),
                "manual selection numbers from bundled directory");
        reject(() -> InternationalEmergency.resolve(
            bundled, "ZZ", Collections.emptyList(), noNetwork, null, false),
            "unknown manual country rejected");

        List<InternationalEmergency.AndroidNumber> androidAu = Arrays.asList(
            new InternationalEmergency.AndroidNumber("AU", "000", "Emergency", true),
            new InternationalEmergency.AndroidNumber("AU", "112", "Mobile emergency", false));
        InternationalEmergency.Resolution fromAndroid = InternationalEmergency.resolve(
            bundled, null, androidAu, noNetwork, null, false);
        check(fromAndroid.unambiguous && fromAndroid.primaryIso.equals("AU")
                && fromAndroid.primaryNumber().equals("000"),
                "Android emergency database identifies country and primary number");
        long count000 = fromAndroid.numbers.stream()
            .filter(n -> n.number.equals("000") && n.countryIso.equals("AU")).count();
        check(count000 == 1, "deduplicated Android/bundled number");
        check(fromAndroid.numbers.stream().anyMatch(n ->
                n.number.equals("106") && n.source.equals("bundled offline directory")),
                "bundled directory supplements Android database");
        check(fromAndroid.numbers.stream().filter(n -> n.number.equals("000"))
                .allMatch(n -> n.source.equals("Android emergency number database")),
                "Android database remains primary source for duplicate number");

        InternationalEmergency.NetworkInfo auNetwork =
            new InternationalEmergency.NetworkInfo(null, "AU", false);
        InternationalEmergency.Resolution fromNetwork = InternationalEmergency.resolve(
            bundled, null, Collections.emptyList(), auNetwork, null, false);
        check(fromNetwork.unambiguous && fromNetwork.primaryIso.equals("AU")
                && fromNetwork.primaryNumber().equals("000"),
                "serving mobile network identifies country");
        InternationalEmergency.Resolution fromGps = InternationalEmergency.resolve(
            bundled, null, Collections.emptyList(), noNetwork,
            new InternationalEmergency.LocationFix(-33.8688, 151.2093, 12, 1800000000L),
            true);
        check(fromGps.unambiguous && fromGps.primaryIso.equals("AU")
                && fromGps.sources.contains("offline country boundaries (activated GPS)"),
                "activated GPS + offline boundaries identify country");
        InternationalEmergency.Resolution gpsNotActivated = InternationalEmergency.resolve(
            bundled, null, Collections.emptyList(), noNetwork,
            new InternationalEmergency.LocationFix(-33.8688, 151.2093, 12, 1800000000L),
            false);
        check(!gpsNotActivated.unambiguous && gpsNotActivated.manualSelectionRequired
                && gpsNotActivated.primaryNumber() == null,
                "GPS ignored unless activated; no passive tracking");
        check(gpsNotActivated.sources.contains("no country source; manual selection required"),
                "unresolved source explicitly reported");

        InternationalEmergency.Resolution conflict = InternationalEmergency.resolve(
            bundled, null, Collections.emptyList(),
            new InternationalEmergency.NetworkInfo(null, "US", true),
            new InternationalEmergency.LocationFix(-33.8688, 151.2093, 12, 1800000000L),
            true);
        check(!conflict.unambiguous && conflict.manualSelectionRequired
                && conflict.candidateIsos.contains("US")
                && conflict.candidateIsos.contains("AU")
                && conflict.primaryNumber() == null,
                "network/GPS disagreement remains ambiguous for manual selection");
        check(conflict.numbers.stream().anyMatch(n -> n.number.equals("911"))
                && conflict.numbers.stream().anyMatch(n -> n.number.equals("000")),
                "ambiguous resolution still presents candidate numbers");

        InternationalEmergency.Resolution borderResolution = InternationalEmergency.resolve(
            bundled, null, Collections.emptyList(),
            new InternationalEmergency.NetworkInfo("DE", "DE", true),
            new InternationalEmergency.LocationFix(48.5, 7.5, 20, 1800000000L), true);
        check(!borderResolution.unambiguous && borderResolution.manualSelectionRequired
                && borderResolution.candidateIsos.contains("DE")
                && borderResolution.candidateIsos.contains("FR")
                && borderResolution.primaryNumber() == null,
                "border GPS candidates require manual resolution");
        check(borderResolution.numbers.stream().anyMatch(n -> n.number.equals("110"))
                && borderResolution.numbers.stream().anyMatch(n -> n.number.equals("15")),
                "border candidates include both countries' numbers");

        InternationalEmergency.Resolution roaming = InternationalEmergency.resolve(
            bundled, null, Collections.emptyList(),
            new InternationalEmergency.NetworkInfo("DE", "FR", true), null, false);
        check(!roaming.unambiguous && roaming.candidateIsos.contains("DE")
                && roaming.candidateIsos.contains("FR"),
                "SIM/serving network disagreement is ambiguous");
        InternationalEmergency.Resolution manualResolved = InternationalEmergency.resolve(
            bundled, "DE", Collections.emptyList(),
            new InternationalEmergency.NetworkInfo("DE", "FR", true), null, false);
        check(manualResolved.unambiguous && manualResolved.primaryIso.equals("DE")
                && manualResolved.primaryNumber().equals("112"),
                "manual country selection resolves SIM/network roaming ambiguity");
        InternationalEmergency.Resolution confirmed = InternationalEmergency.resolve(
            bundled, null, Collections.emptyList(),
            new InternationalEmergency.NetworkInfo("AU", "AU", false),
            new InternationalEmergency.LocationFix(-33.8688, 151.2093, 12, 1800000000L),
            true);
        check(confirmed.unambiguous && confirmed.primaryIso.equals("AU"),
                "GPS confirms network country when unambiguous");

        // Example screen: Australia, no mobile coverage, GPS accuracy, battery, immediate call.
        InternationalEmergency.LocationFix sydney =
            new InternationalEmergency.LocationFix(-33.8688, 151.2093, 12, 1800000000L);
        InternationalEmergency.NetworkInfo noCoverage =
            new InternationalEmergency.NetworkInfo(null, "AU", false);
        InternationalEmergency.Availability auOptions =
            new InternationalEmergency.Availability(
                true, false, true, false, false, false, true, false);
        InternationalEmergency.Screen auScreen = InternationalEmergency.screen(
            bundled, fromNetwork, noCoverage, sydney, 23, auOptions, "en", null);
        check(auScreen.countryIso.equals("AU") && auScreen.countryName.equals("Australia"),
                "screen country Australia");
        check(!auScreen.mobileCoverageAvailable, "screen mobile coverage unavailable");
        check(auScreen.gpsAccuracyMetres != null && auScreen.gpsAccuracyMetres == 12,
                "screen shows GPS accuracy without acquiring location");
        check(auScreen.batteryPercent == 23, "screen battery percentage");
        check(auScreen.primaryNumber.equals("000"), "screen primary local number");
        check(auScreen.emergencyCallingAvailableImmediately,
                "emergency calling available immediately");
        check(auScreen.action(InternationalEmergency.Option.CALL_LOCAL).available
                && auScreen.action(InternationalEmergency.Option.CALL_LOCAL).label
                    .equals("Call 000"),
                "call option available immediately");
        check(!auScreen.action(InternationalEmergency.Option.SATELLITE_SOS).available,
                "satellite SOS unavailable when unsupported");
        check(auScreen.action(InternationalEmergency.Option.NOTIFY_EMERGENCY_CONTACTS).available,
                "notify contacts option available");
        check(auScreen.action(InternationalEmergency.Option.OFFLINE_ASSISTANCE_REQUEST).available,
                "offline assistance request available");
        check(auScreen.action(InternationalEmergency.Option.DISPLAY_COORDINATES).available,
                "display coordinates available when fix provided");
        check(auScreen.actions.size() == 9, "all connectivity options presented immediately");
        List<String> lines = auScreen.lines();
        check(lines.contains("Country: Australia"), "screen line country");
        check(lines.contains("Mobile coverage: Unavailable"), "screen line coverage");
        check(lines.contains("GPS accuracy: 12 metres"), "screen line accuracy");
        check(lines.contains("Battery: 23%"), "screen line battery");
        check(lines.contains("Call 000"), "screen line call");
        check(lines.contains("Notify emergency contacts"), "screen line contacts");
        check(lines.contains("Offline assistance request"), "screen line offline");
        check(lines.contains("Display my coordinates"), "screen line coordinates");
        check(lines.stream().noneMatch(line -> line.contains("Satellite SOS")),
                "unsupported satellite SOS not advertised");

        // Pixel-like supported native satellite SOS is independent of local calling.
        InternationalEmergency.Availability satelliteOptions =
            new InternationalEmergency.Availability(
                true, true, true, false, false, false, false, true);
        InternationalEmergency.Screen satelliteScreen = InternationalEmergency.screen(
            bundled, fromNetwork, noCoverage, null, 15, satelliteOptions, "en", null);
        check(satelliteScreen.emergencyCallingAvailableImmediately,
                "call still immediate when GPS absent");
        check(satelliteScreen.gpsAccuracyMetres == null,
                "no GPS accuracy without an activated fix");
        check(!satelliteScreen.action(InternationalEmergency.Option.DISPLAY_COORDINATES).available,
                "coordinate display unavailable without fix");
        check(satelliteScreen.action(InternationalEmergency.Option.SATELLITE_SOS).available
                && satelliteScreen.action(InternationalEmergency.Option.SATELLITE_SOS).label
                    .equals("Satellite SOS - supported device and region"),
                "native satellite SOS presented separately");
        check(!satelliteScreen.action(InternationalEmergency.Option.SATELLITE_SOS).label
                .contains("112"),
                "112 is never presented as satellite service");
        check(satelliteScreen.action(InternationalEmergency.Option.OVERDUE_WELFARE_ALERT).available,
                "overdue welfare alert option independent");
        check(satelliteScreen.lines().contains("Call 000"),
                "call remains on screen with satellite option");
        check(satelliteScreen.lines().contains("Satellite SOS - supported device and region"),
                "satellite SOS screen line when supported");

        InternationalEmergency.Availability noService =
            new InternationalEmergency.Availability(
                false, false, false, false, false, false, false, false);
        InternationalEmergency.Screen noServiceScreen = InternationalEmergency.screen(
            bundled, fromNetwork, noCoverage, null, 5, noService, "en", null);
        check(!noServiceScreen.emergencyCallingAvailableImmediately
                && noServiceScreen.lines().contains("Local emergency number: unavailable"),
                "unavailable local calling reported without blocking other options");
        check(noServiceScreen.actions.size() == 9
                && noServiceScreen.actions.stream().noneMatch(a -> a.available),
                "all options unavailable but still presented");

        // Bilingual emergency information + downloadable pack override.
        InternationalEmergency.NetworkInfo jpNetwork =
            new InternationalEmergency.NetworkInfo(null, "JP", true);
        InternationalEmergency.Resolution jp = InternationalEmergency.resolve(
            bundled, null, Collections.emptyList(), jpNetwork, null, false);
        InternationalEmergency.Availability jpOptions =
            new InternationalEmergency.Availability(
                true, false, true, false, false, false, false, false);
        InternationalEmergency.Screen jpScreen = InternationalEmergency.screen(
            bundled, jp, jpNetwork, null, 50, jpOptions, "en", null);
        check(jpScreen.countryName.equals("Japan") && jpScreen.primaryNumber.equals("119"),
                "Japan local primary number");
        InternationalEmergency.Phrase need = jpScreen.phrases.stream()
            .filter(p -> p.key.equals("need_help")).findFirst().orElse(null);
        check(need != null && need.preferredLanguage.equals("en")
                && need.localLanguage.equals("ja")
                && need.preferredText.equals("I need help")
                && need.localText.equals("助けが必要です"),
                "preferred and local language emergency phrase");
        check(jpScreen.phrases.size() == 4
                && jpScreen.lines().stream().anyMatch(line -> line.contains(" / ")),
                "bilingual phrases rendered on emergency screen");

        Map<String,Map<String,String>> packs = new HashMap<>();
        Map<String,String> customEn = new HashMap<>();
        customEn.put("need_help", "CUSTOM ENGLISH HELP");
        packs.put("en", customEn);
        InternationalEmergency.Screen customScreen = InternationalEmergency.screen(
            bundled, jp, jpNetwork, null, 50, jpOptions, "en", packs);
        InternationalEmergency.Phrase customNeed = customScreen.phrases.stream()
            .filter(p -> p.key.equals("need_help")).findFirst().orElse(null);
        check(customNeed != null && customNeed.preferredText.equals("CUSTOM ENGLISH HELP")
                && customNeed.localText.equals("助けが必要です"),
                "downloaded preferred-language pack override preserved with local language");
        InternationalEmergency.Screen fallbackScreen = InternationalEmergency.screen(
            bundled, fromNetwork, noCoverage, null, 50, auOptions, "xx", null);
        InternationalEmergency.Phrase fallback = fallbackScreen.phrases.stream()
            .filter(p -> p.key.equals("injured")).findFirst().orElse(null);
        check(fallback != null && fallback.preferredText.equals("I am injured"),
                "unknown preferred language falls back to bundled English");

        reject(() -> InternationalEmergency.screen(bundled, fromNetwork, noCoverage,
                null, 101, auOptions, "en", null), "battery bounds enforced");
        reject(() -> new InternationalEmergency.LocationFix(91, 0, 10, 1),
                "invalid latitude rejected");
        reject(() -> new InternationalEmergency.LocationFix(0, 0, 0, 1),
                "invalid accuracy rejected");
        reject(() -> InternationalEmergency.resolve(bundled, null, null,
                null, null, false), "null network rejected");

        System.out.println("PASS international emergency core: " + checks
                + " assertions (offline directory, signed updates, borders/manual, "
                + "immediate options, bilingual info, 112/satellite correction)");
    }
}
