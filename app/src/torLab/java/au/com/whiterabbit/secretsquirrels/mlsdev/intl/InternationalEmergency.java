package au.com.whiterabbit.secretsquirrels.mlsdev.intl;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** 7E.9 International Emergency Support core.
 *
 * <p>Offline emergency directory resolution, signed directory updates, country/region
 * identification without continuous GPS tracking, immediate connectivity-option
 * presentation and bilingual emergency information. No network, telephony, satellite,
 * location-database persistence or live dispatch code is included. 112 is a terrestrial
 * mobile emergency number and is not a satellite service; native satellite SOS is a
 * separate capability on supported devices and regions.</p>
 */
public final class InternationalEmergency {
    private InternationalEmergency() {}

    static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid emergency input");
    }

    public static final boolean GSM_112_REQUIRES_TERRESTRIAL_COVERAGE = true;
    public static final boolean SATELLITE_SOS_IS_SEPARATE_FROM_112 = true;
    public static final boolean ROUTINE_GPS_TRACKING_REQUIRED = false;
    public static final boolean WHITE_RABBIT_LOCATION_DATABASE = false;
    public static final boolean CALL_DELAY_FOR_GPS_OR_DELIVERY = false;

    private static final String PAYLOAD_HEADER = "ss-intl-directory-v1";

    private static String normalizeIso(String iso) {
        require(iso != null);
        String value = iso.trim().toUpperCase(Locale.ROOT);
        require(value.matches("[A-Z]{2}"));
        return value;
    }

    private static void validatePlain(String value, String field, int maxLength) {
        require(value != null);
        String trimmed = value.trim();
        require(!trimmed.isEmpty() && trimmed.length() <= maxLength);
        require(trimmed.indexOf('|') < 0 && trimmed.indexOf('~') < 0
            && trimmed.indexOf(';') < 0 && trimmed.indexOf('\n') < 0
            && trimmed.indexOf('\r') < 0);
    }

    private static void validateNumber(String number) {
        require(number != null && number.length() >= 1 && number.length() <= 32);
        require(number.matches("[0-9+*#]+"));
    }

    public static final class EmergencyNumber {
        public final String number;
        public final String label;
        public final boolean primary;

        public EmergencyNumber(String number, String label, boolean primary) {
            validateNumber(number);
            validatePlain(label, "label", 80);
            this.number = number;
            this.label = label.trim();
            this.primary = primary;
        }
    }

    public static final class CountryRule {
        public final String iso;
        public final String name;
        public final List<String> languages;
        public final List<EmergencyNumber> numbers;
        public final double minLat, maxLat, minLon, maxLon;

        public CountryRule(String iso, String name, List<String> languages,
                           List<EmergencyNumber> numbers,
                           double minLat, double maxLat, double minLon, double maxLon) {
            this.iso = normalizeIso(iso);
            validatePlain(name, "name", 80);
            this.name = name.trim();
            require(languages != null && !languages.isEmpty());
            List<String> langs = new ArrayList<>();
            for (String language : languages) {
                require(language != null && language.matches("[a-z]{2,3}"));
                langs.add(language);
            }
            this.languages = Collections.unmodifiableList(langs);
            require(numbers != null && !numbers.isEmpty());
            this.numbers = Collections.unmodifiableList(new ArrayList<>(numbers));
            require(Double.isFinite(minLat) && Double.isFinite(maxLat)
                && Double.isFinite(minLon) && Double.isFinite(maxLon));
            require(minLat >= -90 && maxLat <= 90 && minLat < maxLat);
            require(minLon >= -180 && maxLon <= 180 && minLon < maxLon);
            this.minLat = minLat;
            this.maxLat = maxLat;
            this.minLon = minLon;
            this.maxLon = maxLon;
        }

        public boolean contains(double lat, double lon) {
            return lat >= minLat && lat <= maxLat && lon >= minLon && lon <= maxLon;
        }

        String exportLine() {
            StringBuilder out = new StringBuilder();
            out.append("COUNTRY|").append(iso).append('|').append(name).append('|');
            for (int i = 0; i < languages.size(); i++) {
                if (i > 0) out.append(',');
                out.append(languages.get(i));
            }
            out.append('|').append(Double.toString(minLat))
               .append('|').append(Double.toString(maxLat))
               .append('|').append(Double.toString(minLon))
               .append('|').append(Double.toString(maxLon)).append('|');
            for (int i = 0; i < numbers.size(); i++) {
                if (i > 0) out.append(';');
                EmergencyNumber n = numbers.get(i);
                out.append(n.number).append('~').append(n.label).append('~')
                   .append(n.primary ? '1' : '0');
            }
            return out.toString();
        }
    }

    /** Bundled offline directory; signed updates replace it when verified. */
    public static final class Directory {
        public final int version;
        private final Map<String,CountryRule> countries;

        private Directory(int version, List<CountryRule> entries) {
            require(version > 0 && entries != null && !entries.isEmpty());
            this.version = version;
            Map<String,CountryRule> map = new LinkedHashMap<>();
            for (CountryRule rule : entries) {
                require(rule != null && map.put(rule.iso, rule) == null);
            }
            this.countries = Collections.unmodifiableMap(map);
        }

        public static Directory bundled() {
            List<CountryRule> entries = new ArrayList<>();
            entries.add(new CountryRule("AU", "Australia", Arrays.asList("en"),
                Arrays.asList(new EmergencyNumber("000", "Emergency", true),
                    new EmergencyNumber("112", "Mobile emergency", false),
                    new EmergencyNumber("106", "Text emergency", false)),
                -44, -10, 112, 154));
            entries.add(new CountryRule("NZ", "New Zealand", Arrays.asList("en", "mi"),
                Collections.singletonList(new EmergencyNumber("111", "Emergency", true)),
                -48, -33, 165, 180));
            entries.add(new CountryRule("GB", "United Kingdom", Arrays.asList("en"),
                Arrays.asList(new EmergencyNumber("999", "Emergency", true),
                    new EmergencyNumber("112", "Emergency", false)),
                49, 61, -9, 2));
            entries.add(new CountryRule("DE", "Germany", Arrays.asList("de"),
                Arrays.asList(new EmergencyNumber("112", "Emergency", true),
                    new EmergencyNumber("110", "Police", false)),
                47, 55, 5, 16));
            entries.add(new CountryRule("FR", "France", Arrays.asList("fr"),
                Arrays.asList(new EmergencyNumber("112", "Emergency", true),
                    new EmergencyNumber("15", "Ambulance", false),
                    new EmergencyNumber("17", "Police", false),
                    new EmergencyNumber("18", "Fire", false)),
                41, 52, -6, 10));
            entries.add(new CountryRule("ES", "Spain", Arrays.asList("es"),
                Collections.singletonList(new EmergencyNumber("112", "Emergency", true)),
                35, 44, -10, 5));
            entries.add(new CountryRule("IT", "Italy", Arrays.asList("it"),
                Collections.singletonList(new EmergencyNumber("112", "Emergency", true)),
                35, 48, 6, 19));
            entries.add(new CountryRule("JP", "Japan", Arrays.asList("ja"),
                Arrays.asList(new EmergencyNumber("119", "Ambulance/fire", true),
                    new EmergencyNumber("110", "Police", false)),
                24, 46, 122, 146));
            entries.add(new CountryRule("US", "United States", Arrays.asList("en"),
                Collections.singletonList(new EmergencyNumber("911", "Emergency", true)),
                24, 50, -125, -66));
            entries.add(new CountryRule("CA", "Canada", Arrays.asList("en", "fr"),
                Collections.singletonList(new EmergencyNumber("911", "Emergency", true)),
                41, 84, -141, -52));
            return new Directory(1, entries);
        }

        public List<CountryRule> countries() {
            return Collections.unmodifiableList(new ArrayList<>(countries.values()));
        }

        public CountryRule country(String iso) {
            return countries.get(iso.toUpperCase(Locale.ROOT));
        }

        public List<String> countriesNear(double lat, double lon) {
            List<String> result = new ArrayList<>();
            for (CountryRule rule : countries.values()) {
                if (rule.contains(lat, lon)) result.add(rule.iso);
            }
            return result;
        }

        public String exportPayload() {
            StringBuilder out = new StringBuilder(PAYLOAD_HEADER).append('\n');
            for (CountryRule rule : countries.values()) {
                out.append(rule.exportLine()).append('\n');
            }
            return out.toString();
        }

        public static Directory fromPayload(int version, String payload) {
            require(version > 0 && payload != null);
            String[] lines = payload.split("\\r?\\n");
            List<String> nonEmpty = new ArrayList<>();
            for (String line : lines) {
                if (!line.trim().isEmpty()) nonEmpty.add(line.trim());
            }
            require(!nonEmpty.isEmpty() && nonEmpty.get(0).equals(PAYLOAD_HEADER));
            List<CountryRule> entries = new ArrayList<>();
            for (int i = 1; i < nonEmpty.size(); i++) {
                String[] parts = nonEmpty.get(i).split("\\|", -1);
                require(parts.length == 9 && parts[0].equals("COUNTRY"));
                String[] languages = parts[3].split(",", -1);
                List<String> langs = new ArrayList<>();
                for (String language : languages) {
                    require(language.matches("[a-z]{2,3}"));
                    langs.add(language);
                }
                double minLat = Double.parseDouble(parts[4]);
                double maxLat = Double.parseDouble(parts[5]);
                double minLon = Double.parseDouble(parts[6]);
                double maxLon = Double.parseDouble(parts[7]);
                String[] numberParts = parts[8].split(";", -1);
                List<EmergencyNumber> numbers = new ArrayList<>();
                for (String numberPart : numberParts) {
                    String[] fields = numberPart.split("~", -1);
                    require(fields.length == 3
                        && (fields[2].equals("0") || fields[2].equals("1")));
                    numbers.add(new EmergencyNumber(fields[0], fields[1],
                        fields[2].equals("1")));
                }
                entries.add(new CountryRule(parts[1], parts[2], langs, numbers,
                    minLat, maxLat, minLon, maxLon));
            }
            return new Directory(version, entries);
        }

        /** Accept only a valid signature over a strictly newer directory payload. */
        public Directory applySignedUpdate(int newVersion, byte[] payload,
                                           byte[] signature, UpdateVerifier verifier) {
            require(verifier != null && payload != null && signature != null);
            require(newVersion > version);
            require(verifier.verify(payload, signature));
            return fromPayload(newVersion, new String(payload, StandardCharsets.US_ASCII));
        }
    }

    public interface UpdateVerifier {
        boolean verify(byte[] payload, byte[] signature);
    }

    /** Standard JCA ECDSA verifier; trust key/pinning is supplied by the host. */
    public static final class EcdsaVerifier implements UpdateVerifier {
        private final PublicKey key;

        public EcdsaVerifier(PublicKey key) {
            require(key != null);
            this.key = key;
        }

        @Override
        public boolean verify(byte[] payload, byte[] signature) {
            try {
                Signature verifier = Signature.getInstance("SHA256withECDSA");
                verifier.initVerify(key);
                verifier.update(payload);
                return verifier.verify(signature);
            } catch (GeneralSecurityException | RuntimeException e) {
                return false;
            }
        }
    }

    public static final class AndroidNumber {
        public final String iso, number, label;
        public final boolean primary;

        public AndroidNumber(String iso, String number, String label, boolean primary) {
            this.iso = normalizeIso(iso);
            validateNumber(number);
            validatePlain(label, "label", 80);
            this.number = number;
            this.label = label.trim();
            this.primary = primary;
        }
    }

    public static final class NetworkInfo {
        public final String simIso;
        public final String servingIso;
        public final boolean mobileCoverageAvailable;

        public NetworkInfo(String simIso, String servingIso,
                           boolean mobileCoverageAvailable) {
            this.simIso = simIso == null ? null : normalizeIso(simIso);
            this.servingIso = servingIso == null ? null : normalizeIso(servingIso);
            this.mobileCoverageAvailable = mobileCoverageAvailable;
        }
    }

    public static final class LocationFix {
        public final double lat, lon;
        public final int accuracyMetres;
        public final long capturedAt;

        public LocationFix(double lat, double lon, int accuracyMetres, long capturedAt) {
            require(Double.isFinite(lat) && Double.isFinite(lon));
            require(Math.abs(lat) <= 90 && Math.abs(lon) <= 180);
            require(accuracyMetres > 0 && accuracyMetres <= 65535);
            require(capturedAt > 0);
            this.lat = lat;
            this.lon = lon;
            this.accuracyMetres = accuracyMetres;
            this.capturedAt = capturedAt;
        }
    }

    public static final class NumberOption {
        public final String number, countryIso, label, source;
        public final boolean primary;

        NumberOption(String number, String countryIso, String label,
                     boolean primary, String source) {
            this.number = number;
            this.countryIso = countryIso;
            this.label = label;
            this.primary = primary;
            this.source = source;
        }
    }

    public static final class Resolution {
        public final String primaryIso;
        public final List<String> candidateIsos;
        public final List<NumberOption> numbers;
        public final boolean unambiguous;
        public final boolean manualSelectionRequired;
        public final List<String> sources;

        Resolution(String primaryIso, List<String> candidateIsos,
                   List<NumberOption> numbers, boolean unambiguous,
                   boolean manualSelectionRequired, List<String> sources) {
            this.primaryIso = primaryIso;
            this.candidateIsos = Collections.unmodifiableList(candidateIsos);
            this.numbers = Collections.unmodifiableList(numbers);
            this.unambiguous = unambiguous;
            this.manualSelectionRequired = manualSelectionRequired;
            this.sources = Collections.unmodifiableList(sources);
        }

        public String primaryNumber() {
            if (!unambiguous) return null;
            for (NumberOption option : numbers) {
                if (option.primary && option.countryIso.equals(primaryIso)) {
                    return option.number;
                }
            }
            return numbers.isEmpty() ? null : numbers.get(0).number;
        }
    }

    private static void addNumber(Map<String,NumberOption> out, NumberOption option) {
        String key = option.countryIso + "|" + option.number;
        NumberOption existing = out.get(key);
        if (existing == null || (!existing.primary && option.primary)) {
            out.put(key, option);
        }
    }

    /** Resolve country and local emergency numbers from the supplied sources only. */
    public static Resolution resolve(Directory directory, String manualIso,
                                     List<AndroidNumber> androidNumbers,
                                     NetworkInfo network, LocationFix location,
                                     boolean locationActivated) {
        require(directory != null && network != null);
        List<AndroidNumber> android = androidNumbers == null
            ? Collections.emptyList() : androidNumbers;
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        List<String> sources = new ArrayList<>();
        boolean manual = manualIso != null && !manualIso.trim().isEmpty();
        if (manual) {
            String iso = normalizeIso(manualIso);
            require(directory.country(iso) != null);
            candidates.add(iso);
            sources.add("manual country selection");
        } else {
            boolean androidSource = false;
            for (AndroidNumber number : android) {
                require(number != null);
                if (!candidates.add(number.iso)) {
                    // already known
                }
                androidSource = true;
            }
            if (androidSource) sources.add("Android emergency number database");
            if (network.servingIso != null) {
                candidates.add(network.servingIso);
                sources.add("serving mobile network");
            }
            if (network.simIso != null) {
                candidates.add(network.simIso);
                sources.add("SIM country");
            }
            if (locationActivated && location != null) {
                List<String> gpsIsos = directory.countriesNear(location.lat, location.lon);
                if (!gpsIsos.isEmpty()) {
                    sources.add("offline country boundaries (activated GPS)");
                    if (candidates.isEmpty()) {
                        candidates.addAll(gpsIsos);
                    } else if (gpsIsos.size() > 1) {
                        // Border ambiguity: retain all candidates for manual resolution.
                        candidates.addAll(gpsIsos);
                    } else if (candidates.contains(gpsIsos.get(0))) {
                        candidates.retainAll(gpsIsos);
                    } else {
                        // Disagreement is uncertainty, not permission to discard a source.
                        candidates.addAll(gpsIsos);
                    }
                }
            }
        }
        if (candidates.isEmpty()) sources.add("no country source; manual selection required");
        List<String> candidatesList = new ArrayList<>(candidates);
        boolean unambiguous = candidatesList.size() == 1;
        String primaryIso = unambiguous ? candidatesList.get(0) : null;
        boolean manualRequired = !unambiguous;

        Map<String,NumberOption> numberMap = new LinkedHashMap<>();
        for (AndroidNumber number : android) {
            if (primaryIso != null && !number.iso.equals(primaryIso)) continue;
            if (primaryIso == null && !candidates.isEmpty()
                && !candidates.contains(number.iso)) continue;
            addNumber(numberMap, new NumberOption(number.number, number.iso,
                number.label, number.primary, "Android emergency number database"));
        }
        List<String> bundledIsos = primaryIso != null
            ? Collections.singletonList(primaryIso) : candidatesList;
        for (String iso : bundledIsos) {
            CountryRule rule = directory.country(iso);
            if (rule == null) continue;
            for (EmergencyNumber number : rule.numbers) {
                addNumber(numberMap, new NumberOption(number.number, rule.iso,
                    number.label, number.primary, "bundled offline directory"));
            }
        }
        return new Resolution(primaryIso, candidatesList,
            new ArrayList<>(numberMap.values()), unambiguous, manualRequired, sources);
    }

    public static final class Availability {
        public final boolean telephoneService;
        public final boolean nativeSatelliteSosSupported;
        public final boolean emergencyContactsAvailable;
        public final boolean bluetoothRelayAvailable;
        public final boolean loRaAvailable;
        public final boolean satelliteAccessoryAvailable;
        public final boolean offlineAssistanceRequestAvailable;
        public final boolean overdueWelfareAlertScheduled;

        public Availability(boolean telephoneService,
                            boolean nativeSatelliteSosSupported,
                            boolean emergencyContactsAvailable,
                            boolean bluetoothRelayAvailable,
                            boolean loRaAvailable,
                            boolean satelliteAccessoryAvailable,
                            boolean offlineAssistanceRequestAvailable,
                            boolean overdueWelfareAlertScheduled) {
            this.telephoneService = telephoneService;
            this.nativeSatelliteSosSupported = nativeSatelliteSosSupported;
            this.emergencyContactsAvailable = emergencyContactsAvailable;
            this.bluetoothRelayAvailable = bluetoothRelayAvailable;
            this.loRaAvailable = loRaAvailable;
            this.satelliteAccessoryAvailable = satelliteAccessoryAvailable;
            this.offlineAssistanceRequestAvailable = offlineAssistanceRequestAvailable;
            this.overdueWelfareAlertScheduled = overdueWelfareAlertScheduled;
        }
    }

    public enum Option {
        CALL_LOCAL, SATELLITE_SOS, NOTIFY_EMERGENCY_CONTACTS, BLUETOOTH_RELAY,
        LORA, SATELLITE_ACCESSORY, OFFLINE_ASSISTANCE_REQUEST,
        DISPLAY_COORDINATES, OVERDUE_WELFARE_ALERT
    }

    public static final class Action {
        public final Option option;
        public final boolean available;
        public final String label;

        Action(Option option, boolean available, String label) {
            this.option = option;
            this.available = available;
            this.label = label;
        }
    }

    public static final class Phrase {
        public final String key, preferredLanguage, preferredText, localLanguage, localText;

        Phrase(String key, String preferredLanguage, String preferredText,
               String localLanguage, String localText) {
            this.key = key;
            this.preferredLanguage = preferredLanguage;
            this.preferredText = preferredText;
            this.localLanguage = localLanguage;
            this.localText = localText;
        }
    }

    private static final Map<String,Map<String,String>> PHRASES = new HashMap<>();
    static {
        Map<String,String> en = new HashMap<>();
        en.put("emergency_assistance", "Emergency assistance");
        en.put("need_help", "I need help");
        en.put("injured", "I am injured");
        en.put("cannot_speak_local", "I cannot speak your language");
        PHRASES.put("en", en);
        Map<String,String> fr = new HashMap<>();
        fr.put("emergency_assistance", "Assistance d'urgence");
        fr.put("need_help", "J'ai besoin d'aide");
        fr.put("injured", "Je suis blessé");
        fr.put("cannot_speak_local", "Je ne parle pas votre langue");
        PHRASES.put("fr", fr);
        Map<String,String> de = new HashMap<>();
        de.put("emergency_assistance", "Notfallhilfe");
        de.put("need_help", "Ich brauche Hilfe");
        de.put("injured", "Ich bin verletzt");
        de.put("cannot_speak_local", "Ich spreche Ihre Sprache nicht");
        PHRASES.put("de", de);
        Map<String,String> es = new HashMap<>();
        es.put("emergency_assistance", "Asistencia de emergencia");
        es.put("need_help", "Necesito ayuda");
        es.put("injured", "Estoy herido");
        es.put("cannot_speak_local", "No hablo su idioma");
        PHRASES.put("es", es);
        Map<String,String> ja = new HashMap<>();
        ja.put("emergency_assistance", "緊急援助");
        ja.put("need_help", "助けが必要です");
        ja.put("injured", "怪我をしています");
        ja.put("cannot_speak_local", "あなたの言語を話せません");
        PHRASES.put("ja", ja);
        Map<String,String> mi = new HashMap<>();
        mi.put("emergency_assistance", "Āwhina ohotata");
        mi.put("need_help", "Kei te hiahia āwhina ahau");
        mi.put("injured", "Kua whara ahau");
        mi.put("cannot_speak_local", "Kāore au e mōhio ki te kōrero i tō reo");
        PHRASES.put("mi", mi);
        Map<String,String> it = new HashMap<>();
        it.put("emergency_assistance", "Assistenza di emergenza");
        it.put("need_help", "Ho bisogno di aiuto");
        it.put("injured", "Sono ferito");
        it.put("cannot_speak_local", "Non parlo la tua lingua");
        PHRASES.put("it", it);
    }

    private static String phrase(Map<String,Map<String,String>> downloaded,
                                 String language, String key) {
        if (downloaded != null) {
            Map<String,String> pack = downloaded.get(language);
            if (pack != null && pack.get(key) != null && !pack.get(key).trim().isEmpty()) {
                return pack.get(key).trim();
            }
        }
        Map<String,String> pack = PHRASES.get(language);
        if (pack != null && pack.get(key) != null) return pack.get(key);
        return PHRASES.get("en").get(key);
    }

    public static final class Screen {
        public final Resolution resolution;
        public final String countryIso;
        public final String countryName;
        public final boolean mobileCoverageAvailable;
        public final Integer gpsAccuracyMetres;
        public final int batteryPercent;
        public final String primaryNumber;
        public final List<Action> actions;
        public final List<Phrase> phrases;
        public final boolean emergencyCallingAvailableImmediately;

        Screen(Resolution resolution, String countryIso, String countryName,
               boolean mobileCoverageAvailable, Integer gpsAccuracyMetres,
               int batteryPercent, String primaryNumber, List<Action> actions,
               List<Phrase> phrases, boolean emergencyCallingAvailableImmediately) {
            this.resolution = resolution;
            this.countryIso = countryIso;
            this.countryName = countryName;
            this.mobileCoverageAvailable = mobileCoverageAvailable;
            this.gpsAccuracyMetres = gpsAccuracyMetres;
            this.batteryPercent = batteryPercent;
            this.primaryNumber = primaryNumber;
            this.actions = Collections.unmodifiableList(actions);
            this.phrases = Collections.unmodifiableList(phrases);
            this.emergencyCallingAvailableImmediately = emergencyCallingAvailableImmediately;
        }

        public Action action(Option option) {
            for (Action action : actions) {
                if (action.option == option) return action;
            }
            return null;
        }

        public List<String> lines() {
            List<String> out = new ArrayList<>();
            out.add("EMERGENCY ASSISTANCE");
            out.add("Country: " + countryName);
            out.add("Mobile coverage: " + (mobileCoverageAvailable
                ? "Available" : "Unavailable"));
            if (gpsAccuracyMetres != null) {
                out.add("GPS accuracy: " + gpsAccuracyMetres + " metres");
            }
            out.add("Battery: " + batteryPercent + "%");
            if (resolution.manualSelectionRequired) {
                out.add("Country uncertain - choose country manually");
            }
            Action call = action(Option.CALL_LOCAL);
            if (call != null && call.available) out.add(call.label);
            else out.add("Local emergency number: unavailable");
            Action satellite = action(Option.SATELLITE_SOS);
            if (satellite != null && satellite.available) {
                out.add(satellite.label);
            }
            for (Action action : actions) {
                if (action.option == Option.CALL_LOCAL
                    || action.option == Option.SATELLITE_SOS) continue;
                if (action.available) out.add(action.label);
            }
            for (Phrase phrase : phrases) out.add(phrase.preferredText + " / " + phrase.localText);
            return out;
        }
    }

    /** Build the complete emergency screen model immediately; never waits for GPS/delivery. */
    public static Screen screen(Directory directory, Resolution resolution,
                                NetworkInfo network, LocationFix location,
                                int batteryPercent, Availability availability,
                                String preferredLanguage,
                                Map<String,Map<String,String>> downloadedPacks) {
        require(directory != null && resolution != null && network != null
            && availability != null);
        require(batteryPercent >= 0 && batteryPercent <= 100);
        require(preferredLanguage != null && preferredLanguage.matches("[a-z]{2,3}"));
        String iso = resolution.primaryIso;
        CountryRule rule = iso == null ? null : directory.country(iso);
        String countryName = rule != null ? rule.name
            : (iso != null ? iso : "Unknown - choose country");
        String localLanguage = rule != null ? rule.languages.get(0) : preferredLanguage;
        boolean callAvailable = availability.telephoneService
            && !resolution.numbers.isEmpty();
        String primaryNumber = resolution.primaryNumber();
        String callLabel = primaryNumber != null ? "Call " + primaryNumber
            : "Call local emergency number";
        List<Action> actions = new ArrayList<>();
        actions.add(new Action(Option.CALL_LOCAL, callAvailable, callLabel));
        actions.add(new Action(Option.SATELLITE_SOS,
            availability.nativeSatelliteSosSupported,
            "Satellite SOS - supported device and region"));
        actions.add(new Action(Option.NOTIFY_EMERGENCY_CONTACTS,
            availability.emergencyContactsAvailable, "Notify emergency contacts"));
        actions.add(new Action(Option.BLUETOOTH_RELAY,
            availability.bluetoothRelayAvailable, "Bluetooth relay"));
        actions.add(new Action(Option.LORA, availability.loRaAvailable, "LoRa relay"));
        actions.add(new Action(Option.SATELLITE_ACCESSORY,
            availability.satelliteAccessoryAvailable, "Satellite accessory"));
        actions.add(new Action(Option.OFFLINE_ASSISTANCE_REQUEST,
            availability.offlineAssistanceRequestAvailable,
            "Offline assistance request"));
        actions.add(new Action(Option.DISPLAY_COORDINATES, location != null,
            "Display my coordinates"));
        actions.add(new Action(Option.OVERDUE_WELFARE_ALERT,
            availability.overdueWelfareAlertScheduled, "Overdue welfare alert"));
        List<Phrase> phrases = new ArrayList<>();
        for (String key : Arrays.asList("emergency_assistance", "need_help",
                "injured", "cannot_speak_local")) {
            phrases.add(new Phrase(key, preferredLanguage,
                phrase(downloadedPacks, preferredLanguage, key),
                localLanguage, phrase(downloadedPacks, localLanguage, key)));
        }
        return new Screen(resolution, iso, countryName,
            network.mobileCoverageAvailable,
            location == null ? null : location.accuracyMetres,
            batteryPercent, primaryNumber, actions, phrases, callAvailable);
    }
}
