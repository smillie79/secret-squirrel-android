#!/usr/bin/env python3
"""Two independent OpenMLS peers (host and/or Android devices) via the temporary relay.

Each peer process owns one synthetic identity and makes its own HTTP requests to the
temporary relay. For Android devices the relay port is exposed with
`adb reverse tcp:PORT tcp:PORT`, and the peer binary is pushed and driven over
`adb shell` JSON lines. Supports host+emulator, host+phone, or two physical phones.
Synthetic identities and plaintext only; no app data is touched.
"""
from __future__ import annotations

import argparse
import json
import select
import subprocess
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from run_relay_spike import (  # noqa: E402
    RelayProcess,
    b64,
    b64d,
    free_port,
    sha256_file,
)

ROOT = Path(__file__).resolve().parents[3]
DEFAULT_HOST_PEER = ROOT / "spike/openmls/rust/target/release/ss_mls_peer"
DEFAULT_RELAY = ROOT / "spike/openmls/relay/relay.py"
CANARY = "SS-PLAINTEXT-CANARY-device-relay-3b7f2e19"
ABI_TO_TARGET = {
    "arm64-v8a": "aarch64-linux-android",
    "x86_64": "x86_64-linux-android",
}


def adb(serial: str, *args: str, check: bool = True) -> str:
    proc = subprocess.run(
        ["adb", "-s", serial, *args], text=True, capture_output=True
    )
    if check and proc.returncode != 0:
        raise RuntimeError(
            f"adb -s {serial} {' '.join(args)} failed: {proc.stderr.strip()}"
        )
    return proc.stdout.strip()


class Peer:
    def __init__(
        self,
        spec: str,
        name: str,
        host_peer: Path,
        relay_port: int,
        log_dir: Path,
    ) -> None:
        self.name = name
        self.reverse_port: int | None = None
        self.serial: str | None = None
        self.stderr_path = log_dir / f"peer-{name}.stderr.log"
        self._stderr = self.stderr_path.open("wb")
        if spec == "host":
            if not host_peer.is_file():
                raise RuntimeError(f"host peer binary not found: {host_peer}")
            command = [str(host_peer)]
            self.info = {
                "role": name,
                "transport": "host",
                "binary": str(host_peer.relative_to(ROOT)),
                "binary_sha256": sha256_file(host_peer),
            }
        else:
            serial = spec
            self.serial = serial
            abi = adb(serial, "shell", "getprop", "ro.product.cpu.abi")
            if abi not in ABI_TO_TARGET:
                raise RuntimeError(f"unsupported device ABI {abi!r} on {serial}")
            target = ABI_TO_TARGET[abi]
            binary = (
                ROOT
                / f"spike/openmls/rust/target/{target}/release/ss_mls_peer"
            )
            if not binary.is_file():
                raise RuntimeError(
                    f"Android peer binary not found: {binary}; run "
                    "spike/openmls/scripts/build-android.sh first"
                )
            model = adb(serial, "shell", "getprop", "ro.product.model")
            android = adb(serial, "shell", "getprop", "ro.build.version.release")
            remote_path = f"/data/local/tmp/ss_mls_peer_{abi.replace('-', '_')}"
            adb(serial, "push", str(binary), remote_path)
            adb(serial, "shell", "chmod", "755", remote_path)
            adb(serial, "reverse", f"tcp:{relay_port}", f"tcp:{relay_port}")
            self.reverse_port = relay_port
            command = ["adb", "-s", serial, "shell", remote_path]
            self.info = {
                "role": name,
                "transport": "adb",
                "model": model,
                "android": android,
                "abi": abi,
                "binary_sha256": sha256_file(binary),
            }
        self.proc = subprocess.Popen(
            command,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=self._stderr,
            text=True,
            bufsize=1,
        )

    def call(self, request: dict, expect_ok: bool = True, timeout: float = 15.0) -> dict:
        assert self.proc.stdin is not None and self.proc.stdout is not None
        self.proc.stdin.write(json.dumps(request, separators=(",", ":")) + "\n")
        self.proc.stdin.flush()
        ready, _, _ = select.select([self.proc.stdout], [], [], timeout)
        if not ready:
            raise RuntimeError(
                f"peer {self.name} timed out answering {request.get('cmd')}"
            )
        line = self.proc.stdout.readline()
        if not line:
            raise RuntimeError(f"peer {self.name} closed stdout")
        response = json.loads(line.strip())
        if expect_ok and not response.get("ok"):
            raise RuntimeError(
                f"peer {self.name} error: {response.get('error', response)}"
            )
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
        if self.serial is not None and self.reverse_port is not None:
            adb(
                self.serial,
                "reverse",
                "--remove",
                f"tcp:{self.reverse_port}",
                check=False,
            )


def fetch_envelopes(peer: Peer) -> list[dict]:
    response = peer.call({"cmd": "relay_fetch_envelopes"})
    return response["envelopes"]


def post_envelope(peer: Peer, to: str, kind: str, ciphertext_b64: str) -> dict:
    return peer.call(
        {
            "cmd": "relay_post_envelope",
            "to": to,
            "kind": kind,
            "ciphertext_b64": ciphertext_b64,
        }
    )


def encrypt(peer: Peer, plaintext: bytes) -> str:
    return peer.call({"cmd": "encrypt", "plaintext_b64": b64(plaintext)})[
        "ciphertext_b64"
    ]


def decrypt(peer: Peer, ciphertext_b64: str) -> bytes:
    return b64d(
        peer.call({"cmd": "decrypt", "ciphertext_b64": ciphertext_b64})[
            "plaintext_b64"
        ]
    )


def ack(peer: Peer, envelope_id: str) -> None:
    response = peer.call({"cmd": "relay_ack", "id": envelope_id})
    if not response.get("acked"):
        raise RuntimeError(f"ack not confirmed: {response}")


def state_path(spec: str, name: str, tmpdir: Path) -> str:
    if spec == "host":
        return str(tmpdir / f"{name}-state.json")
    return f"/data/local/tmp/ss_mls_state_{name}.json"


def remove_state_file(spec: str, path: str, tmpdir: Path) -> None:
    if spec == "host":
        try:
            Path(path).unlink()
        except FileNotFoundError:
            pass
    else:
        adb(spec, "shell", "rm", "-f", path, check=False)


def run(
    device_a: str,
    device_b: str,
    host_peer: Path,
    relay_script: Path,
    evidence_path: Path | None,
) -> int:
    checks: dict[str, bool] = {}
    state_info: dict = {}
    started_at = datetime.now(timezone.utc).isoformat()
    with tempfile.TemporaryDirectory(prefix="ss-openmls-device-relay-") as tmp:
        tmpdir = Path(tmp)
        main_db = tmpdir / "relay-main.db"
        main_log = tmpdir / "relay-main.log"
        relay_port = free_port()
        ttl_s = 120.0
        alice_state_path = state_path(device_a, "alice", tmpdir)
        bob_state_path = state_path(device_b, "bob", tmpdir)
        relay = RelayProcess(
            relay_script, main_db, ttl_s, main_log, port=relay_port
        )
        relay.wait_ready()
        alice = Peer(device_a, "alice", host_peer, relay_port, tmpdir)
        bob = Peer(device_b, "bob", host_peer, relay_port, tmpdir)
        try:
            relay_url = f"http://127.0.0.1:{relay_port}"
            alice_init = alice.call(
                {"cmd": "init", "handle": "#device-alice", "relay": relay_url}
            )
            bob_init = bob.call(
                {"cmd": "init", "handle": "#device-bob", "relay": relay_url}
            )
            alice_id = alice_init["identity"]
            bob_id = bob_init["identity"]
            checks["distinct_identities"] = (
                alice_id["fingerprint"] != bob_id["fingerprint"]
            )

            bob.call({"cmd": "relay_post_key_package"})
            fetched = alice.call(
                {
                    "cmd": "relay_fetch_key_package",
                    "handle": bob_id["handle"],
                }
            )
            checks["key_package_identity_matches"] = (
                fetched["identity_fingerprint"] == bob_id["fingerprint"]
            )

            start = alice.call(
                {
                    "cmd": "create_group",
                    "peer_key_package_b64": fetched["key_package_b64"],
                    "peer_handle": bob_id["handle"],
                    "peer_fingerprint": bob_id["fingerprint"],
                }
            )
            post_envelope(
                alice, bob_id["handle"], "welcome", start["welcome_b64"]
            )

            bob_envelopes = fetch_envelopes(bob)
            checks["welcome_envelope_delivered"] = (
                len(bob_envelopes) == 1
                and bob_envelopes[0]["kind"] == "welcome"
            )
            welcome = bob_envelopes[0]
            bob_join = bob.call(
                {
                    "cmd": "join_group",
                    "welcome_b64": welcome["ciphertext_b64"],
                    "peer_handle": alice_id["handle"],
                    "peer_fingerprint": alice_id["fingerprint"],
                }
            )
            ack(bob, welcome["id"])
            alice_snapshot = alice.call({"cmd": "snapshot"})
            checks["group_established"] = (
                alice_snapshot["group_id"] == bob_join["group_id"]
                and alice_snapshot["epoch"] == bob_join["epoch"]
                and len(alice_snapshot["members"]) == 2
                and len(bob_join["members"]) == 2
            )

            # Bidirectional encrypted text, each peer talking to the relay itself.
            plaintext_one = f"hello bob over device relay {CANARY}".encode("utf-8")
            encrypted_one = encrypt(alice, plaintext_one)
            checks["ciphertext_has_no_plaintext_marker"] = (
                CANARY.encode("utf-8") not in b64d(encrypted_one)
            )
            post_envelope(alice, bob_id["handle"], "application", encrypted_one)
            delivered = fetch_envelopes(bob)
            checks["alice_to_bob_decrypts"] = (
                decrypt(bob, delivered[0]["ciphertext_b64"]) == plaintext_one
            )
            ack(bob, delivered[0]["id"])

            reply = f"hello alice over device relay {CANARY}".encode("utf-8")
            encrypted_reply = encrypt(bob, reply)
            post_envelope(bob, alice_id["handle"], "application", encrypted_reply)
            alice_inbox = fetch_envelopes(alice)
            checks["bob_to_alice_decrypts"] = (
                decrypt(alice, alice_inbox[0]["ciphertext_b64"]) == reply
            )
            ack(alice, alice_inbox[0]["id"])

            # Offline delivery: bob does not fetch while three messages are queued.
            offline_plaintexts = []
            offline_ciphertexts = []
            for index in range(3):
                text = f"offline device message {index + 1} {CANARY}".encode(
                    "utf-8"
                )
                ciphertext = encrypt(alice, text)
                post_envelope(alice, bob_id["handle"], "application", ciphertext)
                offline_plaintexts.append(text)
                offline_ciphertexts.append(ciphertext)

            health_before = alice.call({"cmd": "relay_health"})
            checks["offline_messages_queued"] = health_before.get("queued") == 3

            relay.stop()
            relay = RelayProcess(
                relay_script, main_db, ttl_s, main_log, port=relay_port
            )
            relay.wait_ready()
            health_after = alice.call({"cmd": "relay_health"})
            checks["queued_envelopes_survive_relay_restart"] = (
                health_after.get("queued") == 3
            )

            first_fetch = fetch_envelopes(bob)
            second_fetch = fetch_envelopes(bob)
            checks["fetch_is_repeatable_until_ack"] = (
                len(first_fetch) == 3
                and [item["id"] for item in first_fetch]
                == [item["id"] for item in second_fetch]
            )
            recovered = []
            for envelope in first_fetch:
                recovered.append(decrypt(bob, envelope["ciphertext_b64"]))
                ack(bob, envelope["id"])
            checks["offline_messages_recovered_in_order"] = (
                recovered == offline_plaintexts
            )
            checks["queue_drains_after_ack"] = fetch_envelopes(bob) == []

            replayed = bob.call(
                {"cmd": "decrypt", "ciphertext_b64": offline_ciphertexts[0]},
                expect_ok=False,
            )
            checks["mls_replay_rejected"] = replayed.get("ok") is False

            duplicate = post_envelope(
                alice, bob_id["handle"], "application", offline_ciphertexts[0]
            )
            checks["duplicate_envelope_idempotent"] = (
                duplicate.get("id") == first_fetch[0]["id"]
            )

            # Reboot recovery: save both clients' state, terminate both peer
            # processes, start fresh processes on the same devices and continue
            # the same MLS group.
            pre_alice = alice.call({"cmd": "snapshot"})
            pre_bob = bob.call({"cmd": "snapshot"})
            saved_alice = alice.call(
                {"cmd": "save_state", "path": alice_state_path}
            )
            saved_bob = bob.call({"cmd": "save_state", "path": bob_state_path})
            state_info = {
                "alice_bytes": saved_alice.get("bytes"),
                "bob_bytes": saved_bob.get("bytes"),
            }
            checks["state_snapshots_saved"] = (
                int(saved_alice.get("bytes", 0)) > 0
                and int(saved_bob.get("bytes", 0)) > 0
            )

            alice.close()
            bob.close()
            alice = Peer(device_a, "alice", host_peer, relay_port, tmpdir)
            bob = Peer(device_b, "bob", host_peer, relay_port, tmpdir)
            alice_restored = alice.call(
                {
                    "cmd": "load_state",
                    "path": alice_state_path,
                    "relay": relay_url,
                }
            )
            bob_restored = bob.call(
                {
                    "cmd": "load_state",
                    "path": bob_state_path,
                    "relay": relay_url,
                }
            )
            checks["reboot_restored_identities"] = (
                alice_restored["identity"]["fingerprint"]
                == alice_id["fingerprint"]
                and bob_restored["identity"]["fingerprint"]
                == bob_id["fingerprint"]
            )
            alice_group = alice_restored.get("group") or {}
            bob_group = bob_restored.get("group") or {}
            checks["reboot_restored_groups"] = (
                alice_group.get("group_id") == pre_alice["group_id"]
                and bob_group.get("group_id") == pre_bob["group_id"]
                and alice_group.get("epoch") == pre_alice["epoch"]
                and bob_group.get("epoch") == pre_bob["epoch"]
                and len(alice_group.get("members", [])) == 2
                and len(bob_group.get("members", [])) == 2
            )

            post_reboot_text = f"after both devices reboot {CANARY}".encode(
                "utf-8"
            )
            post_reboot_ct = encrypt(alice, post_reboot_text)
            post_envelope(
                alice, bob_id["handle"], "application", post_reboot_ct
            )
            bob_after = fetch_envelopes(bob)
            checks["post_reboot_alice_to_bob_decrypts"] = (
                len(bob_after) == 1
                and decrypt(bob, bob_after[0]["ciphertext_b64"])
                == post_reboot_text
            )
            ack(bob, bob_after[0]["id"])

            post_reboot_reply = f"bob after both devices reboot {CANARY}".encode(
                "utf-8"
            )
            reply_after = encrypt(bob, post_reboot_reply)
            post_envelope(
                bob, alice_id["handle"], "application", reply_after
            )
            alice_after = fetch_envelopes(alice)
            checks["post_reboot_bob_to_alice_decrypts"] = (
                len(alice_after) == 1
                and decrypt(alice, alice_after[0]["ciphertext_b64"])
                == post_reboot_reply
            )
            ack(alice, alice_after[0]["id"])

            replayed_after = bob.call(
                {"cmd": "decrypt", "ciphertext_b64": post_reboot_ct},
                expect_ok=False,
            )
            checks["post_reboot_replay_rejected"] = (
                replayed_after.get("ok") is False
            )

            alice.call({"cmd": "delete_state", "path": alice_state_path})
            bob.call({"cmd": "delete_state", "path": bob_state_path})

            scan_files = [
                main_db,
                main_log,
                tmpdir / "peer-alice.stderr.log",
                tmpdir / "peer-bob.stderr.log",
            ]
            canary_hits = 0
            for path in scan_files:
                if path.exists():
                    canary_hits += path.read_bytes().count(CANARY.encode("utf-8"))
            checks["plaintext_canary_absent_from_relay_and_peer_logs"] = (
                canary_hits == 0
            )
        finally:
            alice.close()
            bob.close()
            relay.stop()
            remove_state_file(device_a, alice_state_path, tmpdir)
            remove_state_file(device_b, bob_state_path, tmpdir)

    result_pass = all(checks.values())
    evidence = {
        "schema": "secret-squirrel-openmls-device-relay-spike-v1",
        "generated_at": started_at,
        "protocol": "ss-mls-spike-v1",
        "openmls": "0.10.0",
        "peers": [alice.info, bob.info],
        "state_recovery": state_info,
        "relay_script": str(relay_script.relative_to(ROOT)),
        "relay_script_sha256": sha256_file(relay_script),
        "checks": checks,
        "result": "PASS" if result_pass else "FAIL",
    }
    text = json.dumps(evidence, indent=2) + "\n"
    if evidence_path is not None:
        evidence_path.parent.mkdir(parents=True, exist_ok=True)
        evidence_path.write_text(text, encoding="utf-8")
    print(text, end="")
    return 0 if result_pass else 1


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--device-a",
        default="host",
        help="'host' or adb serial for peer A (e.g. emulator-5554)",
    )
    parser.add_argument(
        "--device-b",
        default="host",
        help="'host' or adb serial for peer B (e.g. a second phone serial)",
    )
    parser.add_argument("--host-peer", type=Path, default=DEFAULT_HOST_PEER)
    parser.add_argument("--relay", type=Path, default=DEFAULT_RELAY)
    parser.add_argument("--evidence", type=Path)
    args = parser.parse_args()
    return run(
        args.device_a,
        args.device_b,
        args.host_peer.resolve(),
        args.relay.resolve(),
        args.evidence,
    )


if __name__ == "__main__":
    raise SystemExit(main())
