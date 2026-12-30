"""Run from a repository checkout. Read package metadata only. Never print Firebase values."""
import argparse
import json
from pathlib import Path
import sys

BASE = "au.com.whiterabbit.secretsquirrels"


def check(root, internal=False):
    package = BASE if internal else BASE + ".candidate"
    config = root / "app" / "google-services.json"
    print("Expected Android application ID", package)
    if not config.is_file():
        print("MISSING app/google-services.json. This checkout skips the Google services plugin.")
        return 2
    try:
        doc = json.loads(config.read_text(encoding="utf-8-sig"))
        matches = [c for c in doc["client"]
                   if c.get("client_info", {}).get("android_client_info", {}).get("package_name") == package]
    except (OSError, UnicodeError, ValueError, KeyError, AttributeError, TypeError):
        print("Unreadable or malformed Google services configuration.")
        return 3
    if not matches:
        print("NO MATCH. Register the expected package in the intended Firebase project and download its config.")
        return 4
    print("Package entry found. Still verify the variant build, relay registration and an actual locked-screen wake.")
    return 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--play-internal", action="store_true", help="Use the production app ID")
    sys.exit(check(Path(__file__).resolve().parents[1], parser.parse_args().play_internal))
