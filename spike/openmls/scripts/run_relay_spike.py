#!/usr/bin/env python3
"""Two-process OpenMLS relay spike: encrypted delivery, offline recovery and expiry.

Starts the temporary relay and two independent Rust peer processes (one client
identity per process), exchanges MLS messages over HTTP, restarts the relay while
envelopes are queued, verifies recovery and TTL expiry, and scans relay files and
logs for a plaintext canary. Synthetic identities and messages only.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import select
import signal
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
DEFAULT_PEER = ROOT / "spike/openmls/rust/target/release/ss_mls_peer"
DEFAULT_RELAY = ROOT / "spike/openmls/relay/relay.py"
CANARY = "SS-PLAINTEXT-CANARY-relay-9f2c7d41"


def b64(value: bytes) -> str:
    return base64.b64encode(value).decode("ascii")


def b64d(value: str) -> bytes:
    return base64.b64decode(value)


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


def http_json(
    method: str, url: str, body: dict | None = None
) -> tuple[int, dict]:
    data = None if body is None else json.dumps(body).encode("utf-8")
    request = urllib.request.Request(
        url,
        data=data,
        method=method,
        headers={"Content-Type": "application/json"},
    )
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return response.status, json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as error:
        payload = error.read().decode("utf-8")
        return error.code, json.loads(payload) if payload else {}


class RelayProcess:
    def __init__(
        self,
        relay_script: Path,
        db_path: Path,
        ttl: float,
        log_path: Path,
        port: int | None = None,
    ) -> None:
        self.port = port if port is not None else free_port()
        self.base_url = f"http://127.0.0.1:{self.port}"
        self.log_path = log_path
        self._log = log_path.open("ab")
        self.proc = subprocess.Popen(
            [
                sys.executable,
                str(relay_script),
                "--host",
                "127.0.0.1",
                "--port",
                str(self.port),
                "--db",
                str(db_path),
                "--ttl",
                str(ttl),
            ],
            stdout=self._log,
            stderr=subprocess.STDOUT,
        )

    def wait_ready(self, timeout: float = 10.0) -> None:
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.proc.poll() is not None:
                raise RuntimeError(f"relay exited early with {self.proc.returncode}")
            try:
                status, _ = http_json("GET", self.base_url + "/health")
                if status == 200:
                    return
            except Exception:
                time.sleep(0.1)
        raise RuntimeError("relay did not become ready")

    def stop(self) -> None:
        if self.proc.poll() is None:
            self.proc.send_signal(signal.SIGTERM)
            try:
                self.proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait(timeout=5)
        self._log.close()


class PeerProcess:
    def __init__(self, binary: Path, name: str, log_dir: Path) -> None:
        self.name = name
        self.stderr_path = log_dir / f"peer-{name}.stderr.log"
        self._stderr = self.stderr_path.open("wb")
        self.proc = subprocess.Popen(
            [str(binary)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=self._stderr,
            text=True,
            bufsize=1,
        )

    def call(self, request: dict, expect_ok: bool = True) -> dict:
        assert self.proc.stdin is not None and self.proc.stdout is not None
        self.proc.stdin.write(json.dumps(request, separators=(",", ":")) + "\n")
        self.proc.stdin.flush()
        ready, _, _ = select.select([self.proc.stdout], [], [], 10)
        if not ready:
            raise RuntimeError(f"peer {self.name} timed out answering {request.get('cmd')}")
        line = self.proc.stdout.readline()
        if not line:
            raise RuntimeError(f"peer {self.name} closed stdout")
        response = json.loads(line)
        if expect_ok and not response.get("ok"):
            raise RuntimeError(f"peer {self.name} error: {response.get('error')}")
        return response

    def close(self) -> None:
        try:
            if self.proc.poll() is None:
                self.call({"cmd": "quit"}, expect_ok=False)
        except Exception:
            pass
        try:
            self.proc.wait(timeout=3)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            self.proc.wait(timeout=3)
        self._stderr.close()


def encoded_handle(handle: str) -> str:
    return urllib.parse.quote(handle, safe="")


def post_envelope(
    base_url: str, recipient: str, sender: str, kind: str, ciphertext_b64: str
) -> dict:
    status, payload = http_json(
        "POST",
        base_url + "/v1/envelopes",
        {
            "to": recipient,
            "from": sender,
            "kind": kind,
            "ciphertext_b64": ciphertext_b64,
        },
    )
    if status != 201:
        raise RuntimeError(f"envelope post failed: {status} {payload}")
    return payload


def fetch_envelopes(base_url: str, handle: str) -> list[dict]:
    status, payload = http_json(
        "GET", base_url + f"/v1/envelopes/{encoded_handle(handle)}"
    )
    if status != 200:
        raise RuntimeError(f"envelope fetch failed: {status} {payload}")
    return payload["envelopes"]


def ack_envelope(base_url: str, handle: str, envelope_id: str) -> None:
    status, payload = http_json(
        "POST", base_url + "/v1/acks", {"handle": handle, "id": envelope_id}
    )
    if status != 200 or not payload.get("acked"):
        raise RuntimeError(f"ack failed: {status} {payload}")


def run(peer: Path, relay_script: Path, evidence_path: Path | None) -> int:
    checks: dict[str, bool] = {}
    started_at = datetime.now(timezone.utc).isoformat()
    with tempfile.TemporaryDirectory(prefix="ss-openmls-relay-") as tmp:
        tmpdir = Path(tmp)
        main_db = tmpdir / "relay-main.db"
        main_log = tmpdir / "relay-main.log"
        expiry_db = tmpdir / "relay-expiry.db"
        expiry_log = tmpdir / "relay-expiry.log"

        ttl_s = 120.0
        relay = RelayProcess(relay_script, main_db, ttl_s, main_log)
        relay.wait_ready()
        alice = PeerProcess(peer, "alice", tmpdir)
        bob = PeerProcess(peer, "bob", tmpdir)
        expiry_relay: RelayProcess | None = None
        try:
            alice_init = alice.call({"cmd": "init", "handle": "#alice"})
            bob_init = bob.call({"cmd": "init", "handle": "#bob"})
            alice_identity = alice_init["identity"]
            bob_identity = bob_init["identity"]

            bob_kp = bob.call({"cmd": "key_package"})["key_package_b64"]
            status, posted = http_json(
                "POST",
                relay.base_url + "/v1/keypackages",
                {
                    "handle": "#bob",
                    "identity_fingerprint": bob_identity["fingerprint"],
                    "key_package_b64": bob_kp,
                },
            )
            if status != 201:
                raise RuntimeError(f"key package upload failed: {status} {posted}")

            status, fetched = http_json(
                "GET", relay.base_url + f"/v1/keypackages/{encoded_handle('#bob')}"
            )
            if status != 200:
                raise RuntimeError(f"key package fetch failed: {status} {fetched}")
            checks["key_package_fetched"] = (
                fetched["key_package_b64"] == bob_kp
                and fetched["identity_fingerprint"] == bob_identity["fingerprint"]
            )

            start = alice.call(
                {
                    "cmd": "create_group",
                    "peer_key_package_b64": fetched["key_package_b64"],
                    "peer_handle": bob_identity["handle"],
                    "peer_fingerprint": bob_identity["fingerprint"],
                }
            )
            post_envelope(
                relay.base_url, "#bob", "#alice", "welcome", start["welcome_b64"]
            )
            bob_envelopes = fetch_envelopes(relay.base_url, "#bob")
            checks["welcome_envelope_delivered"] = (
                len(bob_envelopes) == 1 and bob_envelopes[0]["kind"] == "welcome"
            )
            welcome = bob_envelopes[0]
            bob_join = bob.call(
                {
                    "cmd": "join_group",
                    "welcome_b64": welcome["ciphertext_b64"],
                    "peer_handle": alice_identity["handle"],
                    "peer_fingerprint": alice_identity["fingerprint"],
                }
            )
            ack_envelope(relay.base_url, "#bob", welcome["id"])
            alice_snapshot = alice.call({"cmd": "snapshot"})
            checks["group_established"] = (
                alice_snapshot["group_id"] == bob_join["group_id"]
                and alice_snapshot["epoch"] == bob_join["epoch"]
                and len(alice_snapshot["members"]) == 2
                and len(bob_join["members"]) == 2
            )

            # Bidirectional encrypted text over the relay.
            plaintext_one = f"hello bob from alice {CANARY}".encode("utf-8")
            encrypted_one = alice.call(
                {"cmd": "encrypt", "plaintext_b64": b64(plaintext_one)}
            )["ciphertext_b64"]
            checks["relay_ciphertext_has_no_plaintext_marker"] = (
                CANARY.encode("utf-8") not in b64d(encrypted_one)
            )
            post_envelope(
                relay.base_url, "#bob", "#alice", "application", encrypted_one
            )
            delivered = fetch_envelopes(relay.base_url, "#bob")
            decrypted_one = bob.call(
                {"cmd": "decrypt", "ciphertext_b64": delivered[0]["ciphertext_b64"]}
            )
            checks["alice_to_bob_decrypts"] = (
                b64d(decrypted_one["plaintext_b64"]) == plaintext_one
            )
            ack_envelope(relay.base_url, "#bob", delivered[0]["id"])

            reply = f"hello alice from bob {CANARY}".encode("utf-8")
            encrypted_reply = bob.call(
                {"cmd": "encrypt", "plaintext_b64": b64(reply)}
            )["ciphertext_b64"]
            post_envelope(
                relay.base_url, "#alice", "#bob", "application", encrypted_reply
            )
            alice_inbox = fetch_envelopes(relay.base_url, "#alice")
            decrypted_reply = alice.call(
                {"cmd": "decrypt", "ciphertext_b64": alice_inbox[0]["ciphertext_b64"]}
            )
            checks["bob_to_alice_decrypts"] = (
                b64d(decrypted_reply["plaintext_b64"]) == reply
            )
            ack_envelope(relay.base_url, "#alice", alice_inbox[0]["id"])

            # Offline delivery: bob does not fetch while three messages are queued.
            offline_plaintexts = []
            offline_ciphertexts = []
            for index in range(3):
                text = f"offline message {index + 1} {CANARY}".encode("utf-8")
                ciphertext = alice.call(
                    {"cmd": "encrypt", "plaintext_b64": b64(text)}
                )["ciphertext_b64"]
                post_envelope(
                    relay.base_url, "#bob", "#alice", "application", ciphertext
                )
                offline_plaintexts.append(text)
                offline_ciphertexts.append(ciphertext)

            status, health_before = http_json("GET", relay.base_url + "/health")
            checks["offline_messages_queued"] = (
                status == 200 and health_before["queued"] == 3
            )

            # Restart the relay with the same database while messages are queued.
            relay.stop()
            relay = RelayProcess(relay_script, main_db, ttl_s, main_log)
            relay.wait_ready()
            status, health_after = http_json("GET", relay.base_url + "/health")
            checks["queued_envelopes_survive_relay_restart"] = (
                status == 200 and health_after["queued"] == 3
            )

            first_fetch = fetch_envelopes(relay.base_url, "#bob")
            second_fetch = fetch_envelopes(relay.base_url, "#bob")
            checks["fetch_is_repeatable_until_ack"] = (
                len(first_fetch) == 3
                and [item["id"] for item in first_fetch]
                == [item["id"] for item in second_fetch]
            )
            recovered = []
            for envelope in first_fetch:
                decrypted = bob.call(
                    {"cmd": "decrypt", "ciphertext_b64": envelope["ciphertext_b64"]}
                )
                recovered.append(b64d(decrypted["plaintext_b64"]))
                ack_envelope(relay.base_url, "#bob", envelope["id"])
            checks["offline_messages_recovered_in_order"] = (
                recovered == offline_plaintexts
            )
            checks["queue_drains_after_ack"] = (
                fetch_envelopes(relay.base_url, "#bob") == []
            )

            # MLS replay rejection after the app saw the message once.
            replayed = bob.call(
                {"cmd": "decrypt", "ciphertext_b64": offline_ciphertexts[0]},
                expect_ok=False,
            )
            checks["mls_replay_rejected"] = replayed.get("ok") is False

            # Duplicate envelope submission is idempotent at the relay.
            duplicate = post_envelope(
                relay.base_url, "#bob", "#alice", "application", offline_ciphertexts[0]
            )
            checks["duplicate_envelope_idempotent"] = (
                duplicate["id"] == first_fetch[0]["id"]
            )

            # TTL expiry on a separate short-lived relay.
            expiry_relay = RelayProcess(relay_script, expiry_db, 1.0, expiry_log)
            expiry_relay.wait_ready()
            expiring = alice.call(
                {
                    "cmd": "encrypt",
                    "plaintext_b64": b64(f"expires {CANARY}".encode("utf-8")),
                }
            )["ciphertext_b64"]
            post_envelope(
                expiry_relay.base_url, "#bob", "#alice", "application", expiring
            )
            time.sleep(1.4)
            checks["expired_envelope_is_purged"] = (
                fetch_envelopes(expiry_relay.base_url, "#bob") == []
            )

            # Scan relay files and logs for the plaintext canary marker.
            scan_files = [
                main_db,
                main_log,
                expiry_db,
                expiry_log,
                tmpdir / "peer-alice.stderr.log",
                tmpdir / "peer-bob.stderr.log",
            ]
            canary_hits = 0
            for path in scan_files:
                if path.exists():
                    canary_hits += path.read_bytes().count(CANARY.encode("utf-8"))
            checks["plaintext_canary_absent_from_relay_files_and_logs"] = canary_hits == 0
        finally:
            alice.close()
            bob.close()
            relay.stop()
            if expiry_relay is not None:
                expiry_relay.stop()

    result_pass = all(checks.values())

    def display_path(path: Path) -> str:
        try:
            return str(path.relative_to(ROOT))
        except ValueError:
            return str(path)

    evidence = {
        "schema": "secret-squirrel-openmls-relay-spike-v1",
        "generated_at": started_at,
        "protocol": "ss-mls-spike-v1",
        "openmls": "0.10.0",
        "peer_binary": display_path(peer),
        "peer_binary_sha256": sha256_file(peer),
        "relay_script": display_path(relay_script),
        "relay_script_sha256": sha256_file(relay_script),
        "checks": checks,
        "result": "PASS" if result_pass else "FAIL",
    }
    text = json.dumps(evidence, indent=2) + "\n"
    if evidence_path is not None:
        evidence_path.write_text(text, encoding="utf-8")
    print(text, end="")
    return 0 if result_pass else 1


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--peer", type=Path, default=DEFAULT_PEER)
    parser.add_argument("--relay", type=Path, default=DEFAULT_RELAY)
    parser.add_argument("--evidence", type=Path)
    args = parser.parse_args()
    if not args.peer.is_file():
        parser.error(f"peer binary not found: {args.peer}")
    if not args.relay.is_file():
        parser.error(f"relay script not found: {args.relay}")
    return run(args.peer.resolve(), args.relay.resolve(), args.evidence)


if __name__ == "__main__":
    raise SystemExit(main())
