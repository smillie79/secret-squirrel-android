#!/usr/bin/env python3
"""Run the official RFC 9420 test vectors through OpenMLS v0.9.2's KAT suite.

Clones OpenMLS v0.9.2 (or reuses --repo-dir), replaces its test_vectors files with
the official IETF mls-implementations vectors at a pinned commit, verifies every
vector SHA-256, and runs the vector-reading KAT tests under RustCrypto.
Synthetic/test vectors only; no repository or user data is touched.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

OPENMLS_TAG = "v0.9.2"
OPENMLS_COMMIT = "8a8f83b4b61fc45f28facec25e914992b3465de6"
OPENMLS_REPO = "https://github.com/openmls/openmls.git"
IETF_COMMIT = "66e31c515528f7e69c4ad440fcedb733f4b0bf33"
VECTOR_URL = (
    "https://raw.githubusercontent.com/mlswg/mls-implementations/"
    f"{IETF_COMMIT}/test-vectors/"
)
VECTORS = {
    "crypto-basics.json": "17cfcf89af9f51d0f2aa7af77f6f9ec99376a039214b6d42a6f11646b83e8c29",
    "deserialization.json": "1e394706e79f77df71454e5970f2aa736d4ab8b6c7e3219dd5609992388a953e",
    "key-schedule.json": "05aa9a68bd2538ace72d8c53375984cc728ef62220ebf314df675708546d97a7",
    "message-protection.json": "f7c1ae62ce63c3003e526d539c99f2b1444f65ee0a487d3a5667d46867526c45",
    "messages.json": "b194abe1561995223482dbad51c180146920dc2f637e74d01e07a388308791fb",
    "passive-client-handling-commit.json": "b24949fdf857bf79d511f57504a8bdc7ce3247eb199684745e439c11b1a1da21",
    "passive-client-random.json": "0095d863e9d316872e237fc708debcd20ba2687ee905a3e831f97dd3e578d3c1",
    "passive-client-welcome.json": "92ebb04b67b1aca4290965ae363650921842ceebe275bd79a2733414078d849c",
    "psk_secret.json": "2b534969dba0b65a04b7d790496af5c0ccdb472b3fc4ca25c8c82df3e8523784",
    "secret-tree.json": "08f92e6272452e2c832e32d38e16cf0c4aa28967e47d3842c60bc354c6b67a94",
    "transcript-hashes.json": "58046b58fbd98519b4e60953a105f550e4b427e2b140ea67dedcb751260eecb8",
    "tree-math.json": "27f04891f56106593b74b674445f01b845e173953770c084deb2f8cf5592e2fc",
    "tree-operations.json": "9a25f8720714d1256ba2dad8d83a660ba0bae0d33ed15c682b9d74a5d67aad0a",
    "tree-validation.json": "b66a432d93b520623f0640835ed43b9dfc95e116b8be081d81581d7c11e67a37",
    "treekem.json": "d8bbdf78394797f21db7476fd286af6830ebcb18d2e3b2c839fecd4eb11056f8",
    "welcome.json": "06be9d5c99817ef2545e4b15b8e73fd9b604685a8e55b59ca168eda98e236502",
}
TEST_RUNS = [
    ("read_test_vectors", 13),
    ("test_read_vectors", 2),
]


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def run(cmd: list[str], cwd: Path, env: dict[str, str]) -> subprocess.CompletedProcess:
    return subprocess.run(cmd, cwd=cwd, env=env, text=True, capture_output=True)


def ensure_repo(repo_dir: Path) -> str:
    if not (repo_dir / ".git").exists():
        repo_dir.parent.mkdir(parents=True, exist_ok=True)
        proc = run(
            [
                "git",
                "clone",
                "--depth",
                "1",
                "--branch",
                OPENMLS_TAG,
                OPENMLS_REPO,
                str(repo_dir),
            ],
            cwd=repo_dir.parent,
            env=os.environ.copy(),
        )
        if proc.returncode != 0:
            raise RuntimeError(f"git clone failed: {proc.stderr[-1000:]}")
    head = subprocess.run(
        ["git", "rev-parse", "HEAD"],
        cwd=repo_dir,
        text=True,
        capture_output=True,
        check=True,
    ).stdout.strip()
    if head != OPENMLS_COMMIT:
        raise RuntimeError(
            f"{repo_dir} is at {head}, expected OpenMLS {OPENMLS_TAG} ({OPENMLS_COMMIT})"
        )
    return head


def fetch_vectors(target_dir: Path) -> dict[str, str]:
    target_dir.mkdir(parents=True, exist_ok=True)
    hashes: dict[str, str] = {}
    for name, expected in VECTORS.items():
        url = VECTOR_URL + name
        request = urllib.request.Request(
            url, headers={"User-Agent": "secret-squirrel-openmls-vector-runner/1"}
        )
        with urllib.request.urlopen(request, timeout=60) as response:
            data = response.read()
        actual = sha256_bytes(data)
        if actual != expected:
            raise RuntimeError(
                f"vector {name} hash mismatch: expected {expected}, got {actual}"
            )
        (target_dir / name).write_bytes(data)
        hashes[name] = actual
    return hashes


def parse_summary(output: str) -> dict:
    tests = []
    result_line = ""
    for line in output.splitlines():
        stripped = line.strip()
        if stripped.startswith("test ") and stripped.endswith("... ok"):
            tests.append(stripped[5 : -len("... ok")].strip())
        if stripped.startswith("test result:"):
            result_line = stripped
    passed = failed = 0
    # Parse counts explicitly from the standard libtest summary.
    match = re.search(r"(\d+) passed; (\d+) failed; (\d+) ignored", result_line)
    if match:
        passed, failed, _ignored = (int(value) for value in match.groups())
    return {
        "summary": result_line,
        "passed": passed,
        "failed": failed,
        "tests": tests,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo-dir", type=Path)
    parser.add_argument("--target-dir", type=Path)
    parser.add_argument("--evidence", type=Path)
    args = parser.parse_args()

    temp_root: Path | None = None
    if args.repo_dir is None:
        temp_root = Path(tempfile.mkdtemp(prefix="ss-openmls-vectors-"))
        repo_dir = temp_root / "openmls"
    else:
        repo_dir = args.repo_dir.resolve()
    target_dir = (
        args.target_dir.resolve()
        if args.target_dir
        else (temp_root / "target" if temp_root else repo_dir / "target")
    )

    started = datetime.now(timezone.utc).isoformat()
    try:
        openmls_commit = ensure_repo(repo_dir)
        vectors_dir = repo_dir / "openmls" / "test_vectors"
        vector_hashes = fetch_vectors(vectors_dir)

        env = os.environ.copy()
        env["CARGO_TARGET_DIR"] = str(target_dir)
        env.setdefault("CARGO_BUILD_JOBS", "4")
        env["CARGO_TERM_COLOR"] = "never"

        runs = []
        all_pass = True
        for filter_name, expected_count in TEST_RUNS:
            proc = run(
                [
                    "cargo",
                    "test",
                    "--no-default-features",
                    "-p",
                    "openmls",
                    "--lib",
                    filter_name,
                ],
                cwd=repo_dir,
                env=env,
            )
            parsed = parse_summary(proc.stdout)
            ok = (
                proc.returncode == 0
                and parsed["passed"] == expected_count
                and parsed["failed"] == 0
            )
            all_pass = all_pass and ok
            runs.append({
                "filter": filter_name,
                "returncode": proc.returncode,
                "expected_tests": expected_count,
                "passed": parsed["passed"],
                "failed": parsed["failed"],
                "summary": parsed["summary"],
                "tests": parsed["tests"],
                "stderr_tail": proc.stderr[-1000:],
            })

        evidence = {
            "schema": "secret-squirrel-openmls-rfc9420-vectors-v1",
            "generated_at": started,
            "openmls_tag": OPENMLS_TAG,
            "openmls_commit": openmls_commit,
            "ietf_mls_implementations_commit": IETF_COMMIT,
            "vector_sha256": vector_hashes,
            "runs": runs,
            "result": "PASS" if all_pass else "FAIL",
        }
        text = json.dumps(evidence, indent=2) + "\n"
        if args.evidence:
            args.evidence.parent.mkdir(parents=True, exist_ok=True)
            args.evidence.write_text(text, encoding="utf-8")
        print(text, end="")
        return 0 if all_pass else 1
    finally:
        if temp_root is not None:
            shutil.rmtree(temp_root, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
