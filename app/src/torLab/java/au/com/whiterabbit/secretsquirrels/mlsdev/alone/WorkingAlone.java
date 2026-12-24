package au.com.whiterabbit.secretsquirrels.mlsdev.alone;

import java.util.*;

/** Hardware/transport-independent 7E.8 Working Alone core.
 *
 * <p>Pre-departure registration, independent recipient acknowledgements, expected return
 * plus configurable grace, recipient-side overdue timers that need no owner device or
 * connectivity, and a local voice-assisted welfare check. No routine location tracking,
 * continuous connectivity, network calls or public dispatch are implemented.</p>
 */
public final class WorkingAlone {
    private WorkingAlone() {}

    static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid working-alone field");
    }

    public static final int MAX_CONTACTS = 8;
    public static final int MIN_GRACE_SECONDS = 60;
    public static final int MAX_GRACE_SECONDS = 86400;
    public static final int WELFARE_PROMPT_SECONDS = 60;
    public static final boolean ROUTINE_LOCATION_TRACKING_ALLOWED = false;
    public static final boolean REQUIRES_CONTINUOUS_CONNECTIVITY = false;
    public static final boolean OWNER_DEVICE_REQUIRED_FOR_RECIPIENT_TIMER = false;

    private static String label(String value, String field) {
        require(value != null);
        String trimmed = value.trim();
        require(!trimmed.isEmpty() && trimmed.length() <= 64);
        return trimmed;
    }

    public enum Ack { PENDING, ACKNOWLEDGED, DECLINED }

    /** Immutable pre-departure check-in registration (no location field exists). */
    public static final class Plan {
        public final String id;
        public final String owner;
        public final long registeredAt;
        public final long expectedReturn;
        public final int graceSeconds;
        private final List<String> contacts;

        private Plan(String id, String owner, long registeredAt, long expectedReturn,
                     int graceSeconds, List<String> contacts) {
            this.id = id;
            this.owner = owner;
            this.registeredAt = registeredAt;
            this.expectedReturn = expectedReturn;
            this.graceSeconds = graceSeconds;
            this.contacts = Collections.unmodifiableList(new ArrayList<>(contacts));
        }

        public static Plan register(String id, String owner, long expectedReturn,
                                    int graceSeconds, List<String> contacts, long now) {
            String planId = label(id, "id");
            String ownerLabel = label(owner, "owner");
            require(now > 0);
            require(expectedReturn > now);
            require(graceSeconds >= MIN_GRACE_SECONDS
                && graceSeconds <= MAX_GRACE_SECONDS);
            require(expectedReturn <= Long.MAX_VALUE - graceSeconds);
            require(contacts != null && !contacts.isEmpty()
                && contacts.size() <= MAX_CONTACTS);
            List<String> cleaned = new ArrayList<>();
            Set<String> distinct = new HashSet<>();
            for (String contact : contacts) {
                String name = label(contact, "contact");
                require(distinct.add(name.toLowerCase(Locale.ROOT)));
                cleaned.add(name);
            }
            return new Plan(planId, ownerLabel, now, expectedReturn, graceSeconds, cleaned);
        }

        public List<String> contacts() { return contacts; }

        public long deadline() { return expectedReturn + graceSeconds; }

        /** Per-recipient copy contains no list of the other nominated contacts. */
        public RecipientTimer recipientCopy(String contact, long receivedAt) {
            require(contact != null && receivedAt > 0);
            String matched = null;
            for (String candidate : contacts) {
                if (candidate.equals(contact)) {
                    matched = candidate;
                    break;
                }
            }
            require(matched != null);
            return new RecipientTimer(id, owner, matched, expectedReturn, graceSeconds,
                receivedAt);
        }
    }

    /** Independent recipient-side timer; works after the owner device is gone. */
    public static final class RecipientTimer {
        public final String planId;
        public final String owner;
        public final String recipient;
        public final long expectedReturn;
        public final int graceSeconds;
        public final long receivedAt;
        private Ack acknowledgement = Ack.PENDING;
        private boolean ownerCancelled;
        private boolean safe;
        private long safeAt;

        private RecipientTimer(String planId, String owner, String recipient,
                               long expectedReturn, int graceSeconds, long receivedAt) {
            this.planId = planId;
            this.owner = owner;
            this.recipient = recipient;
            this.expectedReturn = expectedReturn;
            this.graceSeconds = graceSeconds;
            this.receivedAt = receivedAt;
        }

        public long deadline() { return expectedReturn + graceSeconds; }
        public Ack acknowledgement() { return acknowledgement; }
        public boolean ownerCancelled() { return ownerCancelled; }
        public boolean safeConfirmed() { return safe; }
        public long safeAt() { return safeAt; }

        /** Explicit recipient acknowledgement of the arrangement. */
        public void acknowledge(long now) {
            require(now > 0 && !ownerCancelled);
            require(acknowledgement != Ack.DECLINED);
            acknowledgement = Ack.ACKNOWLEDGED;
        }

        public void decline(long now) {
            require(now > 0 && !ownerCancelled);
            require(acknowledgement != Ack.ACKNOWLEDGED);
            acknowledgement = Ack.DECLINED;
        }

        /** Only an authenticated owner cancellation may stop this local timer. */
        public void applyOwnerCancel(boolean authenticatedOwnerAction) {
            require(authenticatedOwnerAction);
            ownerCancelled = true;
        }

        /** A welfare check resolved as safe clears this recipient's overdue state. */
        public void recordSafeCheckIn(long now) {
            require(now > 0 && !ownerCancelled);
            require(acknowledgement == Ack.ACKNOWLEDGED);
            safe = true;
            safeAt = now;
        }

        /** Pure local clock check; no owner device, network or connectivity required. */
        public boolean overdue(long now) {
            return acknowledgement == Ack.ACKNOWLEDGED
                && !ownerCancelled && !safe && now >= deadline();
        }

        public long overdueFor(long now) {
            return overdue(now) ? Math.max(0, now - deadline()) : 0;
        }

        public WelfareCheck beginWelfareCheck(long now) {
            require(overdue(now));
            WelfareCheck check = new WelfareCheck();
            check.begin(now);
            return check;
        }
    }

    /** Owner-side coordination of multiple independently acknowledged recipients. */
    public static final class Coordination {
        private final Plan plan;
        private final Map<String,RecipientTimer> recipients = new LinkedHashMap<>();

        public Coordination(Plan plan, long now) {
            require(plan != null);
            this.plan = plan;
            for (String contact : plan.contacts()) {
                recipients.put(contact, plan.recipientCopy(contact, now));
            }
        }

        public Plan plan() { return plan; }

        public RecipientTimer recipient(String contact) {
            RecipientTimer timer = recipients.get(contact);
            require(timer != null);
            return timer;
        }

        public void acknowledge(String contact, long now) {
            recipient(contact).acknowledge(now);
        }

        public void decline(String contact, long now) {
            recipient(contact).decline(now);
        }

        public Map<String,Ack> ackSnapshot() {
            Map<String,Ack> result = new LinkedHashMap<>();
            for (Map.Entry<String,RecipientTimer> entry : recipients.entrySet()) {
                result.put(entry.getKey(), entry.getValue().acknowledgement());
            }
            return result;
        }

        /** Each recipient timer is overdue independently. */
        public List<String> overdueRecipients(long now) {
            List<String> result = new ArrayList<>();
            for (Map.Entry<String,RecipientTimer> entry : recipients.entrySet()) {
                if (entry.getValue().overdue(now)) result.add(entry.getKey());
            }
            return result;
        }

        public void cancel(boolean explicitOwnerAction) {
            require(explicitOwnerAction);
            for (RecipientTimer timer : recipients.values()) {
                timer.applyOwnerCancel(true);
            }
        }
    }

    public enum WelfareStage { IDLE, PROMPT, SAFE, NEEDS_HELP, NO_RESPONSE, CANCELLED }

    /** Local voice/TTS welfare-check state machine; no automatic public dispatch. */
    public static final class WelfareCheck {
        private WelfareStage stage = WelfareStage.IDLE;
        private long deadline;

        public WelfareStage stage() { return stage; }
        public boolean active() { return stage == WelfareStage.PROMPT; }
        public long remaining(long now) { return Math.max(0, deadline - now); }

        public String prompt() {
            return "Are you okay? Say I'm safe or need help.";
        }

        public void begin(long now) {
            require(now > 0 && stage == WelfareStage.IDLE);
            stage = WelfareStage.PROMPT;
            deadline = now + WELFARE_PROMPT_SECONDS;
        }

        public void cancel() {
            if (stage == WelfareStage.PROMPT) stage = WelfareStage.CANCELLED;
        }

        public void tick(long now) {
            if (stage == WelfareStage.PROMPT && now >= deadline) {
                stage = WelfareStage.NO_RESPONSE;
            }
        }

        /** Voice/touch answers; unrecognised input stays active until timeout. */
        public boolean answer(String input, long now) {
            if (stage != WelfareStage.PROMPT || input == null) return false;
            String s = input.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[.!?]+$", "");
            if (s.isEmpty()) return false;
            if (s.equals("i am safe") || s.equals("i'm safe") || s.equals("safe")) {
                stage = WelfareStage.SAFE;
                return true;
            }
            if (s.equals("help") || s.equals("need help") || s.equals("i need help")
                || s.equals("assistance") || s.equals("need assistance")) {
                stage = WelfareStage.NEEDS_HELP;
                return true;
            }
            if (s.equals("cancel") || s.equals("no")) {
                stage = WelfareStage.CANCELLED;
                return true;
            }
            tick(now);
            return false;
        }

        /** Immediate assistance option when voice recognition is unavailable/fails. */
        public void helpNow() {
            if (stage == WelfareStage.PROMPT) stage = WelfareStage.NEEDS_HELP;
        }
    }
}
