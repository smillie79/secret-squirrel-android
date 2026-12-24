package au.com.whiterabbit.secretsquirrels.mlsdev.alone;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Host tests for the hardware/transport-independent 7E.8 Working Alone core. */
public final class WorkingAloneTest {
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

    static void noLocationFields(Class<?> type) {
        for (Field field : type.getDeclaredFields()) {
            String name = field.getName().toLowerCase();
            check(!name.contains("location") && !name.contains("gps")
                && !name.contains("lat") && !name.contains("lon")
                && !name.contains("coordinate"),
                "no routine location field: " + type.getSimpleName() + "." + field.getName());
        }
    }

    public static void main(String[] args) throws Exception {
        check(WorkingAlone.MAX_CONTACTS == 8, "max contacts bound");
        check(WorkingAlone.MIN_GRACE_SECONDS == 60, "minimum grace");
        check(WorkingAlone.MAX_GRACE_SECONDS == 86400, "maximum grace");
        check(WorkingAlone.WELFARE_PROMPT_SECONDS == 60, "welfare prompt window");
        check(!WorkingAlone.ROUTINE_LOCATION_TRACKING_ALLOWED,
                "no routine location tracking");
        check(!WorkingAlone.REQUIRES_CONTINUOUS_CONNECTIVITY,
                "no continuous connectivity dependency");
        check(!WorkingAlone.OWNER_DEVICE_REQUIRED_FOR_RECIPIENT_TIMER,
                "recipient timer independent of owner device");
        noLocationFields(WorkingAlone.Plan.class);
        noLocationFields(WorkingAlone.RecipientTimer.class);
        noLocationFields(WorkingAlone.Coordination.class);

        long now = 1_800_000_000L;
        long expected = now + 3600;
        int grace = 300;
        List<String> contacts = Arrays.asList("Dad", "Mum", "Alex");
        WorkingAlone.Plan plan = WorkingAlone.Plan.register(
            "plan-1", "Ian", expected, grace, contacts, now);
        check(plan.id.equals("plan-1") && plan.owner.equals("Ian"), "registration labels");
        check(plan.registeredAt == now && plan.expectedReturn == expected,
                "pre-departure times");
        check(plan.graceSeconds == grace && plan.deadline() == expected + grace,
                "expected return plus grace deadline");
        check(plan.contacts().equals(contacts), "nominated contacts preserved");
        reject(() -> WorkingAlone.Plan.register(
            "p", "Ian", now, 300, contacts, now), "expected return must be future");
        reject(() -> WorkingAlone.Plan.register(
            "p", "Ian", expected, 59, contacts, now), "grace below minimum");
        reject(() -> WorkingAlone.Plan.register(
            "p", "Ian", expected, 86401, contacts, now), "grace above maximum");
        reject(() -> WorkingAlone.Plan.register(
            "p", "Ian", expected, 300, Collections.emptyList(), now),
            "at least one contact required");
        reject(() -> WorkingAlone.Plan.register(
            "p", "Ian", expected, 300,
            Arrays.asList("1", "2", "3", "4", "5", "6", "7", "8", "9"), now),
            "contact bound enforced");
        reject(() -> WorkingAlone.Plan.register(
            "p", "Ian", expected, 300, Arrays.asList("Dad", "dad"), now),
            "duplicate contacts rejected");
        reject(() -> WorkingAlone.Plan.register(
            "p", "Ian", expected, 300, Arrays.asList("Dad", " "), now),
            "blank contact rejected");
        reject(() -> WorkingAlone.Plan.register(
            " ", "Ian", expected, 300, contacts, now), "blank id rejected");
        reject(() -> WorkingAlone.Plan.register(
            "p", "Ian", Long.MAX_VALUE - 100, 300, contacts, now),
            "deadline overflow rejected");
        reject(() -> WorkingAlone.Plan.register(
            "p", "Ian", expected, 300, null, now), "null contacts rejected");

        // Per-recipient copy: no other contact list; independent ack/timer.
        WorkingAlone.RecipientTimer dad = plan.recipientCopy("Dad", now + 10);
        WorkingAlone.RecipientTimer mum = plan.recipientCopy("Mum", now + 11);
        check(dad.planId.equals("plan-1") && dad.owner.equals("Ian")
                && dad.recipient.equals("Dad"), "recipient copy identity");
        check(dad.expectedReturn == expected && dad.graceSeconds == grace
                && dad.deadline() == expected + grace, "recipient copy deadline");
        check(dad.receivedAt == now + 10 && dad.acknowledgement() == WorkingAlone.Ack.PENDING,
                "recipient starts pending");
        check(!dad.overdue(plan.deadline() + 1000),
                "pending recipient timer is not overdue");
        reject(() -> plan.recipientCopy("Unknown", now + 12),
                "unknown contact cannot receive timer");
        reject(() -> plan.recipientCopy("Dad", 0), "invalid receipt time");

        WorkingAlone.Coordination coordination = new WorkingAlone.Coordination(plan, now + 20);
        coordination.acknowledge("Mum", now + 30);
        coordination.decline("Alex", now + 31);
        check(coordination.ackSnapshot().equals(new java.util.LinkedHashMap<String,
                WorkingAlone.Ack>() {{
                    put("Dad", WorkingAlone.Ack.PENDING);
                    put("Mum", WorkingAlone.Ack.ACKNOWLEDGED);
                    put("Alex", WorkingAlone.Ack.DECLINED);
                }}), "independent recipient acknowledgement states");
        check(!coordination.recipient("Mum").overdue(plan.deadline() - 1),
                "recipient timer not overdue before deadline");
        check(coordination.recipient("Mum").overdue(plan.deadline()),
                "recipient timer overdue at deadline");
        check(coordination.recipient("Mum").overdueFor(plan.deadline() + 75) == 75,
                "overdue duration");
        check(coordination.overdueRecipients(plan.deadline() + 1)
                .equals(Collections.singletonList("Mum")),
                "only acknowledged recipient is overdue");
        reject(() -> coordination.acknowledge("Unknown", now + 40),
                "unknown contact ack rejected");
        reject(() -> new WorkingAlone.Coordination(null, now), "null plan rejected");

        // Recipient-side timer survives without owner device or connectivity.
        WorkingAlone.Plan orphanPlan = WorkingAlone.Plan.register(
            "plan-2", "Ian", expected, grace, contacts, now);
        WorkingAlone.RecipientTimer orphan = orphanPlan.recipientCopy("Dad", now + 5);
        orphan.acknowledge(now + 6);
        orphanPlan = null;
        long afterDeadline = expected + grace + 600;
        check(orphan.overdue(afterDeadline),
                "recipient timer continues after owner plan reference is gone");
        check(orphan.overdueFor(afterDeadline) == 600, "orphan overdue interval");
        orphan.applyOwnerCancel(true);
        check(!orphan.overdue(afterDeadline), "authenticated owner cancel stops timer");
        reject(() -> orphan.acknowledge(now + 7), "cancelled timer rejects ack");

        WorkingAlone.RecipientTimer unauth = plan.recipientCopy("Alex", now + 10);
        reject(() -> unauth.applyOwnerCancel(false),
                "unauthenticated cancellation rejected");
        check(unauth.overdue(now + 20) == false, "pending unauth timer not overdue");
        unauth.acknowledge(now + 11);
        check(unauth.overdue(plan.deadline()), "acknowledged timer overdue");
        reject(() -> unauth.decline(now + 12),
                "decline after acknowledge rejected");
        check(unauth.acknowledgement() == WorkingAlone.Ack.ACKNOWLEDGED,
                "acknowledged state preserved after rejected decline");
        WorkingAlone.RecipientTimer declined = plan.recipientCopy("Alex", now + 10);
        declined.decline(now + 11);
        check(declined.acknowledgement() == WorkingAlone.Ack.DECLINED
                && !declined.overdue(plan.deadline() + 10000),
                "declined recipient is never overdue");
        reject(() -> declined.acknowledge(now + 12),
                "declined recipient cannot later acknowledge");

        // Voice-assisted welfare check: local only, timeout and immediate help.
        WorkingAlone.RecipientTimer overdue = plan.recipientCopy("Mum", now + 10);
        overdue.acknowledge(now + 11);
        long overdueNow = plan.deadline() + 5;
        WorkingAlone.WelfareCheck welfare = overdue.beginWelfareCheck(overdueNow);
        check(welfare.active() && welfare.stage() == WorkingAlone.WelfareStage.PROMPT,
                "welfare check starts on overdue recipient");
        check(welfare.prompt().contains("Are you okay?"), "voice welfare prompt");
        check(welfare.remaining(overdueNow + 1) == 59, "welfare prompt timer");
        WorkingAlone.WelfareCheck safeCheck = overdue.beginWelfareCheck(overdueNow);
        check(!safeCheck.answer("unrecognised", overdueNow + 1),
                "unrecognised answer stays active");
        check(safeCheck.answer("I'm safe!", overdueNow + 2),
                "safe answer accepted");
        check(safeCheck.stage() == WorkingAlone.WelfareStage.SAFE,
                "safe welfare outcome");
        overdue.recordSafeCheckIn(overdueNow + 3);
        check(!overdue.overdue(overdueNow + 3) && overdue.safeConfirmed(),
                "safe welfare check clears recipient overdue state");
        reject(() -> overdue.beginWelfareCheck(overdueNow + 3),
                "welfare check only starts when overdue");
        WorkingAlone.RecipientTimer overdueHelp = plan.recipientCopy("Dad", now + 10);
        overdueHelp.acknowledge(now + 11);
        WorkingAlone.WelfareCheck helps = overdueHelp.beginWelfareCheck(overdueNow);
        check(helps.answer("I need help!", overdueNow + 1)
                && helps.stage() == WorkingAlone.WelfareStage.NEEDS_HELP,
                "help answer accepted");
        WorkingAlone.RecipientTimer overdueCancel = plan.recipientCopy("Dad", now + 10);
        overdueCancel.acknowledge(now + 11);
        WorkingAlone.WelfareCheck cancels = overdueCancel.beginWelfareCheck(overdueNow);
        check(cancels.answer("cancel", overdueNow + 1)
                && cancels.stage() == WorkingAlone.WelfareStage.CANCELLED,
                "welfare check cancellation");
        WorkingAlone.RecipientTimer overdueTimeout = plan.recipientCopy("Dad", now + 10);
        overdueTimeout.acknowledge(now + 11);
        WorkingAlone.WelfareCheck timeout = overdueTimeout.beginWelfareCheck(overdueNow);
        timeout.tick(overdueNow + 59);
        check(timeout.active(), "welfare check active before timeout");
        timeout.tick(overdueNow + 60);
        check(timeout.stage() == WorkingAlone.WelfareStage.NO_RESPONSE,
                "welfare timeout becomes no response");
        WorkingAlone.RecipientTimer overdueTouch = plan.recipientCopy("Dad", now + 10);
        overdueTouch.acknowledge(now + 11);
        WorkingAlone.WelfareCheck touch = overdueTouch.beginWelfareCheck(overdueNow);
        touch.helpNow();
        check(touch.stage() == WorkingAlone.WelfareStage.NEEDS_HELP,
                "immediate help option works without voice");
        WorkingAlone.WelfareCheck manual = new WorkingAlone.WelfareCheck();
        manual.begin(now);
        reject(() -> manual.begin(now + 1), "welfare check cannot start twice");
        manual.cancel();
        check(manual.stage() == WorkingAlone.WelfareStage.CANCELLED,
                "manual welfare cancel");

        // Owner cancellation and independent multi-recipient timers.
        WorkingAlone.Coordination group = new WorkingAlone.Coordination(plan, now + 20);
        group.acknowledge("Dad", now + 21);
        group.acknowledge("Mum", now + 22);
        group.decline("Alex", now + 23);
        check(group.overdueRecipients(plan.deadline())
                .equals(Arrays.asList("Dad", "Mum")),
                "two independent recipients overdue");
        group.recipient("Mum").recordSafeCheckIn(plan.deadline());
        check(group.overdueRecipients(plan.deadline() + 10)
                .equals(Collections.singletonList("Dad")),
                "one safe recipient does not clear another");
        reject(() -> group.cancel(false), "explicit owner cancel required");
        group.cancel(true);
        check(group.overdueRecipients(plan.deadline() + 1000).isEmpty(),
                "owner cancel clears all recipient timers");
        check(group.recipient("Dad").ownerCancelled()
                && group.recipient("Mum").ownerCancelled(), "cancel applied independently");

        System.out.println("PASS working-alone core: " + checks
                + " assertions (registration, independent recipient timers, welfare check, "
                + "no location/continuous connectivity)");
    }
}
