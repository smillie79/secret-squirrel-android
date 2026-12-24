"""Verify production APK exclusion and Tor lab APK isolation properties."""
import argparse, hashlib, json, os, re, shutil, subprocess, sys, zipfile
from pathlib import Path

DEFAULT_PACKAGE = "au.com.whiterabbit.secretsquirrels"
LAB_PACKAGE = "au.com.whiterabbit.secretsquirrels.mlsdev.torlab"
MAIN_ACTIVITY = "au.com.whiterabbit.secretsquirrels.MainActivity"
LAB_ACTIVITY = "au.com.whiterabbit.secretsquirrels.mlsdev.TextLab"
ASSIST_ACTIVITY = "au.com.whiterabbit.secretsquirrels.mlsdev.assist.AssistLabActivity"
TRANSPARENCY_ACTIVITY = "au.com.whiterabbit.secretsquirrels.mlsdev.transparency.TransparencyActivity"
MLSDEV_DEX_MARKER = b"Lau/com/whiterabbit/secretsquirrels/mlsdev/"
OFFLINE_DEX_MARKER = b"Lau/com/whiterabbit/secretsquirrels/mlsdev/offline/"
COMPACT_TRIAL_DEX_MARKER = b"Lau/com/whiterabbit/secretsquirrels/mlsdev/offline/CompactTrial;"
READINESS_DEX_MARKERS = (
    b"Lau/com/whiterabbit/secretsquirrels/mlsdev/offline/CompactReceipt;",
    b"Lau/com/whiterabbit/secretsquirrels/mlsdev/offline/ConstrainedTransport;",
    b"Lau/com/whiterabbit/secretsquirrels/mlsdev/offline/EmergencyComms;",
)
ASSIST_DEX_MARKERS = (
    b"Lau/com/whiterabbit/secretsquirrels/mlsdev/assist/Assist;",
    b"Lau/com/whiterabbit/secretsquirrels/mlsdev/assist/AssistLabActivity;",
    b"Lau/com/whiterabbit/secretsquirrels/mlsdev/assist/Fanout;",
    b"Lau/com/whiterabbit/secretsquirrels/mlsdev/assist/Pickup;",
    b"Lau/com/whiterabbit/secretsquirrels/mlsdev/assist/ProfileStore;",
    b"Lau/com/whiterabbit/secretsquirrels/mlsdev/assist/PublicTest;",
)
ASSIST_LOCATION_PERMISSIONS = (
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_FINE_LOCATION",
)
WEARABLE_DEX_MARKER = b"Lau/com/whiterabbit/secretsquirrels/mlsdev/wearable/Wearable;"
ALONE_DEX_MARKER = b"Lau/com/whiterabbit/secretsquirrels/mlsdev/alone/WorkingAlone;"
INTL_DEX_MARKER = b"Lau/com/whiterabbit/secretsquirrels/mlsdev/intl/InternationalEmergency;"


def find_build_tool(name):
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
    candidates = []
    if sdk:
        root = Path(sdk) / "build-tools"
        if root.is_dir():
            candidates = sorted(root.glob("*/" + name), reverse=True)
    if candidates:
        return str(candidates[0])
    found = shutil.which(name)
    if found:
        return found
    raise RuntimeError("Android build tool not found: " + name)


def parse_badging(apk):
    aapt2 = find_build_tool("aapt2")
    text = subprocess.check_output([aapt2, "dump", "badging", str(apk)], text=True)
    pkg_line = re.search(r"^package: .*$", text, re.M)
    if not pkg_line:
        raise RuntimeError("could not parse APK package/version")
    name = re.search(r"name='([^']+)'", pkg_line.group(0))
    version = re.search(r"versionName='([^']*)'", pkg_line.group(0))
    if not name or not version:
        raise RuntimeError("could not parse APK package/version")
    activities = re.findall(r"^launchable-activity: name='([^']+)'", text, re.M)
    permissions = sorted(set(re.findall(
        r"^uses-permission(?:-sdk-\d+)?: name='([^']+)'", text, re.M
    )))
    return name.group(1), version.group(1), activities, permissions


def manifest_contains(apk, needle):
    aapt2 = find_build_tool("aapt2")
    text = subprocess.check_output(
        [aapt2, "dump", "xmltree", str(apk), "--file", "AndroidManifest.xml"],
        text=True,
    )
    return needle in text


def inspect(apk):
    pkg, version, activities, permissions = parse_badging(apk)
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        native = sorted(n for n in names if re.match(r"^lib/[^/]+/lib(ss_mls|jnidispatch)\.so$", n))
        has_mlsdev_dex = False
        has_offline_dex = False
        has_compact_trial_dex = False
        has_readiness_dex = False
        dex_data = []
        for name in names:
            if re.match(r"^classes[0-9]*\.dex$", name):
                data = z.read(name)
                dex_data.append(data)
                if MLSDEV_DEX_MARKER in data:
                    has_mlsdev_dex = True
                if OFFLINE_DEX_MARKER in data:
                    has_offline_dex = True
                if COMPACT_TRIAL_DEX_MARKER in data:
                    has_compact_trial_dex = True
        has_readiness_dex = all(
            any(marker in data for data in dex_data) for marker in READINESS_DEX_MARKERS
        )
        has_assist_dex = all(
            any(marker in data for data in dex_data) for marker in ASSIST_DEX_MARKERS
        )
        has_wearable_dex = any(WEARABLE_DEX_MARKER in data for data in dex_data)
        has_alone_dex = any(ALONE_DEX_MARKER in data for data in dex_data)
        has_intl_dex = any(INTL_DEX_MARKER in data for data in dex_data)
        has_transparency_dex = any(
            b"Lau/com/whiterabbit/secretsquirrels/mlsdev/transparency/Transparency;"
                in data for data in dex_data)
    return {
        "package": pkg,
        "version_name": version,
        "launchable_activities": sorted(activities),
        "permissions": permissions,
        "native_dev_libs": native,
        "manifest_has_assist_activity": manifest_contains(apk, ASSIST_ACTIVITY),
        "manifest_has_transparency_activity": manifest_contains(apk, TRANSPARENCY_ACTIVITY),
        "has_mlsdev_dex": has_mlsdev_dex,
        "has_offline_dex": has_offline_dex,
        "has_compact_trial_dex": has_compact_trial_dex,
        "has_readiness_dex": has_readiness_dex,
        "has_assist_dex": has_assist_dex,
        "has_wearable_dex": has_wearable_dex,
        "has_alone_dex": has_alone_dex,
        "has_intl_dex": has_intl_dex,
        "has_transparency_dex": has_transparency_dex,
    }


def check_default(info):
    failures = []
    if info["package"] != DEFAULT_PACKAGE:
        failures.append("unexpected default package: " + info["package"])
    if info["launchable_activities"] != [MAIN_ACTIVITY]:
        failures.append("default launchable activities changed: " + repr(info["launchable_activities"]))
    if info["native_dev_libs"]:
        failures.append("default APK contains dev native libraries: " + repr(info["native_dev_libs"]))
    if info["has_mlsdev_dex"]:
        failures.append("default APK contains mlsdev/Tor lab classes")
    if info["has_offline_dex"]:
        failures.append("default APK contains offline connectivity classes")
    if info.get("has_compact_trial_dex"):
        failures.append("default APK contains CompactTrial classes")
    if info.get("has_readiness_dex"):
        failures.append("default APK contains 7E.5 constrained transport classes")
    if info.get("has_assist_dex"):
        failures.append("default APK contains 7E.6 assistance lab classes")
    if info.get("has_wearable_dex"):
        failures.append("default APK contains 7E.7 wearable lab classes")
    if info.get("has_alone_dex"):
        failures.append("default APK contains 7E.8 working-alone lab classes")
    if info.get("has_intl_dex"):
        failures.append("default APK contains 7E.9 international emergency lab classes")
    if info.get("has_transparency_dex"):
        failures.append("default APK contains 7E.10 transparency lab classes")
    if info.get("manifest_has_assist_activity"):
        failures.append("default manifest contains AssistLabActivity component")
    if info.get("manifest_has_transparency_activity"):
        failures.append("default manifest contains TransparencyActivity component")
    for permission in ASSIST_LOCATION_PERMISSIONS:
        if permission in info.get("permissions", []):
            failures.append("default APK added assistance permission: " + permission)
    return failures


def check_lab(apk, info, zipalign=True):
    failures = []
    if info["package"] != LAB_PACKAGE:
        failures.append("unexpected lab package: " + info["package"])
    if sorted(info["launchable_activities"]) != sorted([MAIN_ACTIVITY, LAB_ACTIVITY]):
        failures.append("unexpected lab launchable activities: " + repr(info["launchable_activities"]))
    expected_libs = {
        "lib/arm64-v8a/libss_mls.so", "lib/arm64-v8a/libjnidispatch.so",
        "lib/x86_64/libss_mls.so", "lib/x86_64/libjnidispatch.so",
    }
    if set(info["native_dev_libs"]) != expected_libs:
        failures.append("unexpected lab native libraries: " + repr(info["native_dev_libs"]))
    if not info["has_mlsdev_dex"]:
        failures.append("lab APK is missing mlsdev/Tor lab classes")
    if not info["has_offline_dex"]:
        failures.append("lab APK is missing offline connectivity classes")
    if not info.get("has_compact_trial_dex"):
        failures.append("lab APK is missing CompactTrial class")
    if not info.get("has_readiness_dex"):
        failures.append("lab APK is missing 7E.5 constrained transport classes")
    if not info.get("has_assist_dex"):
        failures.append("lab APK is missing 7E.6 assistance lab classes")
    if not info.get("has_wearable_dex"):
        failures.append("lab APK is missing 7E.7 wearable lab classes")
    if not info.get("has_alone_dex"):
        failures.append("lab APK is missing 7E.8 working-alone lab classes")
    if not info.get("has_intl_dex"):
        failures.append("lab APK is missing 7E.9 international emergency lab classes")
    if not info.get("has_transparency_dex"):
        failures.append("lab APK is missing 7E.10 transparency lab classes")
    if not info.get("manifest_has_assist_activity"):
        failures.append("lab manifest is missing export-false AssistLabActivity component")
    if not info.get("manifest_has_transparency_activity"):
        failures.append("lab manifest is missing export-false TransparencyActivity component")
    for permission in ASSIST_LOCATION_PERMISSIONS:
        if permission not in info.get("permissions", []):
            failures.append("lab APK is missing assistance location permission: " + permission)
    if zipalign:
        tool = find_build_tool("zipalign")
        result = subprocess.run([tool, "-c", "-P", "16", "-v", "4", str(apk)],
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if result.returncode != 0:
            failures.append("APK failed 16 KB zipalign check")
    return failures


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mode", choices=("default", "lab"), required=True)
    parser.add_argument("--apk", required=True)
    parser.add_argument("--json-out")
    args = parser.parse_args()
    apk = Path(args.apk)
    if not apk.is_file():
        raise SystemExit("APK not found: " + str(apk))
    info = inspect(apk)
    failures = check_default(info) if args.mode == "default" else check_lab(apk, info)
    sha = hashlib.sha256(apk.read_bytes()).hexdigest()
    record = {
        "check": "apk_" + args.mode,
        "result": "PASS" if not failures else "FAIL",
        "file": apk.name,
        "sha256": sha,
        "package": info["package"],
        "version_name": info["version_name"],
        "launchable_activities": info["launchable_activities"],
        "permissions": info["permissions"],
        "native_dev_libs": info["native_dev_libs"],
        "manifest_has_assist_activity": info.get("manifest_has_assist_activity", False),
        "manifest_has_transparency_activity": info.get("manifest_has_transparency_activity", False),
        "has_mlsdev_dex": info["has_mlsdev_dex"],
        "has_offline_dex": info["has_offline_dex"],
        "has_compact_trial_dex": info.get("has_compact_trial_dex", False),
        "has_readiness_dex": info.get("has_readiness_dex", False),
        "has_assist_dex": info.get("has_assist_dex", False),
        "has_wearable_dex": info.get("has_wearable_dex", False),
        "has_alone_dex": info.get("has_alone_dex", False),
        "has_intl_dex": info.get("has_intl_dex", False),
        "has_transparency_dex": info.get("has_transparency_dex", False),
        "failures": failures,
    }
    if args.json_out:
        out = Path(args.json_out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(record, indent=2) + "\n")
    if failures:
        for item in failures:
            print("FAIL: " + item, file=sys.stderr)
        raise SystemExit(1)
    print("PASS", args.mode, "APK exclusion/isolation:", info["package"], apk.name)


if __name__ == "__main__":
    main()
