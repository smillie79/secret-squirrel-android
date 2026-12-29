"""Scheduled notice only. Never change or extend trust automatically."""
from datetime import datetime, timezone
from pathlib import Path
import re
import xml.etree.ElementTree as ET

main = Path(__file__).resolve().parents[1] / "app/src/main"
xml = ET.parse(main / "res/xml/network_security_config.xml")
pins = [group.find("pin-set") for group in xml.iter("domain-config")
        if any(d.text == "secret.comsend.com.au" for d in group.findall("domain"))]
if len(pins) != 1 or pins[0] is None:
    raise SystemExit("Expected one explicit relay pin set")
expiry = datetime.strptime(pins[0].attrib["expiration"], "%Y-%m-%d").replace(tzinfo=timezone.utc)
found = [value for source in (main / "java").rglob("CertificatePinner.kt")
         for value in re.findall(r"const val RELAY_PIN_SET_EXPIRY_MILLIS\s*=\s*([0-9_]+)L", source.read_text())]
if len(found) != 1:
    raise SystemExit(f"::error::Expected one Kotlin pin deadline, found {len(found)}")
if int(found[0]) != int(expiry.timestamp()) * 1000:
    raise SystemExit("::error::Android XML and Kotlin relay pin deadlines differ")
days = (expiry - datetime.now(timezone.utc)).days
print(f"Relay pin deadline {expiry.isoformat()} ({days} whole days remaining)")
if days < 90:
    raise SystemExit("::error::Relay pins expire within 90 days or have expired. Review rotation and rollout.")
if days < 180:
    print("::warning::Confirm replacement pins and rollout plan within the next 90 days.")
