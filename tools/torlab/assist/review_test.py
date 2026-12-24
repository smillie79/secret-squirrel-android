"""7E.6 review checks: Python/Android emergency escalation parity and pickup routing."""
from assistant import EmergencyFlow, OFFER_HELP, Point, pickup, run_emergency

checks = 0


def check(condition):
    global checks
    if not condition:
        raise AssertionError("check " + str(checks))
    checks += 1


def reject(action):
    global checks
    try:
        action()
    except ValueError:
        checks += 1
        return
    raise AssertionError("expected ValueError")


# Escalation matrix mirrors Assist.Flow: timeout fallback only for the separately
# opted-in mode, and only during the initial CHECK stage.
for mask in range(8):
    fall = bool(mask & 1)
    manual = bool(mask & 2)
    automatic = bool(mask & 4)
    flow = EmergencyFlow()
    flow.begin(fall, True, manual, automatic, True, 0)
    check(not flow.answer("television", 2))
    flow.tick(59999)
    check(not flow.ready())
    flow.tick(60000)
    expected = "UNCONFIRMED" if (automatic if fall else manual) else "TIMED_OUT"
    check(flow.state == expected)
    cancelled = EmergencyFlow()
    cancelled.begin(fall, True, manual, automatic, True, 0)
    cancelled.cancel()
    cancelled.tick(90000)
    check(cancelled.state == "CANCELLED")

reject(lambda: EmergencyFlow().begin(True, False, True, True, True, 0))
reject(lambda: EmergencyFlow().begin(False, False, True, True, False, 0))
flow = EmergencyFlow()
flow.begin(False, False, True, False, True, 0)
check(flow.answer("yes", 1))
check(flow.kind == "SOS")
check(not flow.auto)
check(flow.answer("medical", 2) and flow.state == "COUNT")
check(flow.answer("two", 3) and flow.state == "REVIEW")
check(not flow.answer("yes", 4))
check(flow.answer("send alert", 5) and flow.state == "CONFIRMED")
check(flow.kind == "MEDICAL" and flow.people == 2)
flow = EmergencyFlow()
flow.begin(False, False, True, False, True, 0)
flow.answer("yes", 1)
flow.tick(70000)
check(flow.state == "TIMED_OUT")
flow = EmergencyFlow()
flow.begin(False, False, True, False, True, 0)
check(not flow.answer("unrecognised", 1000))
check(flow.active())
flow.send_button(1000)
check(flow.state == "CONFIRMED")

# Pickup "emergency" exits to deliberate emergency handling at any active step.
point = Point(-27.4698, 153.0251, 12, 1799999980)
base = ["lift", "dad", "use this point", "send pickup"]
sequence = list(base)
result = pickup(lambda q: sequence.pop(0) if sequence else None, ["Dad", "Mum"], point, lambda: 1800000000)
check(result == ("Dad", point.map_url()))
for index in range(4):
    q = list(base[:index]) + ["emergency"]
    check(pickup(lambda prompt: q.pop(0) if q else None, ["Dad", "Mum"], point, lambda: 1800000000) == OFFER_HELP)

# CLI runner reconciliation: separate opt-ins, silence, immediate help and cancellation.
def run(choice, replies):
    queue = list(replies)
    emitted = []
    run_emergency(choice, point, 1800000000,
                  ask=lambda prompt: queue.pop(0) if queue else "", emit=emitted.append)
    return emitted

check(any("UNCONFIRMED" in line for line in run("emergency", ["enable", "simulate silence"])))
check(any("TIMED_OUT" in line for line in run("emergency", ["disable", "simulate silence"])))
check(any("UNCONFIRMED" in line for line in run("fall", ["enable", "enable", "simulate silence"])))
check(any("TIMED_OUT" in line for line in run("fall", ["enable", "disable", "simulate silence"])) )
check(any("Fall check off" in line for line in run("fall", ["disable"])))
confirmed = run("emergency", ["disable", "get help now"])
check(any("FITS_MODEL" in str(line) or "WAIT_CAPACITY" in str(line) for line in confirmed))
cancelled = run("emergency", ["disable", "cancel"])
check(cancelled == ["Test only. For an emergency in Australia call 000.", "Closed without an alert"])
structured = run("emergency", ["disable", "yes", "medical", "two", "send alert"])
check(any("FITS_MODEL" in str(line) or "WAIT_CAPACITY" in str(line) for line in structured))

print(f"PASS assistance review Python checks: {checks} (escalation parity, immediate help, pickup emergency)")
