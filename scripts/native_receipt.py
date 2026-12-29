"""Bind release evidence to a local Rust build. This is not a signed attestation."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SPIKE = ROOT / "spike/openmls"
RECEIPT = SPIKE / "build/native-receipt.json"
ABIS = ("arm64-v8a", "x86_64")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def command(*args):
    return subprocess.check_output(args, cwd=ROOT, text=True).strip()


def inputs():
    paths = [SPIKE / "rust" / name for name in ("Cargo.toml", "Cargo.lock", "uniffi.toml")]
    paths += [SPIKE / "scripts/build-android.sh"]
    paths += sorted(p for p in (SPIKE / "rust/src").rglob("*") if p.is_file())
    bindings = sorted((SPIKE / "bindings/kotlin").rglob("*.kt"))
    if not bindings:
        raise ValueError("Missing Kotlin bindings")
    paths += bindings
    paths += [SPIKE / "jniLibs" / abi / "libss_mls.so" for abi in ABIS]
    return {p.relative_to(ROOT).as_posix(): sha(p.read_bytes()) for p in paths}


def record(ndk, strip_ndk):
    # AGP normally strips debug symbols. Record the alternate digest from
    # the NDK that Gradle is pinned to, without modifying either generated library.
    stripped = {}
    with tempfile.TemporaryDirectory() as tmp:
        for abi in ABIS:
            source = SPIKE / "jniLibs" / abi / "libss_mls.so"
            target = Path(tmp) / abi
            command(strip_ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip",
                    "--strip-unneeded", "-o", target, source)
            stripped[abi] = sha(target.read_bytes())
    data = {"built_at_commit": command("git", "rev-parse", "HEAD"),
            "rustc": command("rustc", "-Vv"), "cargo": command("cargo", "-V"),
            "ndk": (ndk / "source.properties").read_text().strip(),
            "strip_ndk": (strip_ndk / "source.properties").read_text().strip(),
            "sha256": inputs(), "stripped": stripped}
    RECEIPT.parent.mkdir(parents=True, exist_ok=True)
    RECEIPT.write_text(json.dumps(data, indent=2) + "\n")


def verify(apk, bundle):
    data = json.loads(RECEIPT.read_text())
    if data["sha256"] != inputs():
        raise ValueError("Rust sources, bindings or native outputs changed. Rebuild before signing.")
    data["packaged"] = {}
    for path, prefix in ((apk, "lib/"), (bundle, "base/lib/")):
        if path is None:
            continue
        with zipfile.ZipFile(path) as archive:
            expected = [f"{prefix}{abi}/libss_mls.so" for abi in ABIS]
            actual = [n for n in archive.namelist() if n.startswith(prefix) and n.endswith("/libss_mls.so")]
            if sorted(actual) != sorted(expected):
                raise ValueError(f"Unexpected MLS library set in {path.name}")
            for abi, name in zip(ABIS, expected):
                digest = sha(archive.read(name))
                raw = data["sha256"][f"spike/openmls/jniLibs/{abi}/libss_mls.so"]
                if digest not in (raw, data["stripped"][abi]):
                    raise ValueError(f"Unrecognised packaged library: {path.name} {abi}")
                data["packaged"][path.name + "/" + abi] = digest
    data["verified_at_commit"] = command("git", "rev-parse", "HEAD")
    print(json.dumps(data, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--record", type=Path)
    mode.add_argument("--apk", type=Path)
    parser.add_argument("--bundle", type=Path)
    parser.add_argument("--strip-ndk", type=Path)
    args = parser.parse_args()
    if args.record:
        record(args.record.resolve(), (args.strip_ndk or args.record).resolve())
    else:
        verify(args.apk, args.bundle)
