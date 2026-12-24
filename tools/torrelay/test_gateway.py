#!/usr/bin/env python3
"""Host tests for the Tor secure-text candidate relay (no network listener needed)."""
from __future__ import annotations

import base64
import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from gateway import Gateway, load_config


def token_hash(token: str) -> str:
    return hashlib.sha256(token.encode("ascii")).hexdigest()


class GatewayTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.token_a = "a" * 64
        self.token_b = "b" * 64
        self.config_path = Path(self.tmp.name) / "tokens.json"
        self.config_path.write_text(
            json.dumps({
                "#alpha": token_hash(self.token_a),
                "#beta": token_hash(self.token_b),
            }),
            encoding="utf-8",
        )
        self.gateway = Gateway(
            str(Path(self.tmp.name) / "relay.db"),
            3600,
            load_config(str(self.config_path)),
            303,
        )
        self.addCleanup(self.gateway.close)

    def request(self, op: str, body: dict | None = None, epoch: int = 303) -> dict:
        return {"epoch": epoch, "op": op, "body": body or {}}

    def test_auth_requires_tor_handle_and_token_hash(self):
        self.assertEqual(
            "#alpha",
            self.gateway.authorize("TOR", "#alpha", "Bearer " + self.token_a),
        )
        self.assertIsNone(self.gateway.authorize("DIRECT", "#alpha", "Bearer " + self.token_a))
        self.assertIsNone(self.gateway.authorize("TOR", "#alpha", "Bearer " + self.token_b))
        self.assertIsNone(self.gateway.authorize("TOR", "#missing", "Bearer " + self.token_a))
        self.assertIsNone(self.gateway.authorize("TOR", "#alpha", "Basic " + self.token_a))
        self.assertIsNone(self.gateway.authorize("TOR", "#alpha", "Bearer short"))

    def test_epoch_and_shape_are_enforced(self):
        with self.assertRaises(ValueError):
            self.gateway.execute("#alpha", self.request("health", epoch=304))
        with self.assertRaises(ValueError):
            self.gateway.execute("#alpha", {"op": "health", "body": {}, "epoch": 303, "x": 1})
        self.assertEqual({}, self.gateway.execute("#alpha", self.request("health")))

    def test_key_package_envelope_ack_flow(self):
        key_package = base64.b64encode(b"opaque-key-package").decode()
        publish = self.gateway.execute(
            "#beta",
            self.request("publish", {
                "identity_fingerprint": "1" * 64,
                "key_package_b64": key_package,
            }),
        )
        self.assertIn("id", publish)
        taken = self.gateway.execute("#alpha", self.request("take", {"handle": "#beta"}))
        self.assertEqual("#beta", taken["handle"])
        self.assertEqual("1" * 64, taken["identity_fingerprint"])
        self.assertEqual(key_package, taken["key_package_b64"])
        with self.assertRaises(ValueError):
            self.gateway.execute("#alpha", self.request("take", {"handle": "#beta"}))

        ciphertext = base64.b64encode(b"opaque-ciphertext").decode()
        sent = self.gateway.execute(
            "#alpha",
            self.request("send", {
                "to": "#beta",
                "kind": "application",
                "ciphertext_b64": ciphertext,
            }),
        )
        self.assertEqual(32, len(sent["id"]))
        inbox = self.gateway.execute("#beta", self.request("inbox"))
        self.assertEqual(1, len(inbox["envelopes"]))
        row = inbox["envelopes"][0]
        self.assertEqual("#alpha", row["sender"])
        self.assertEqual("application", row["kind"])
        self.assertEqual(ciphertext, row["ciphertext_b64"])
        self.assertEqual({"acked": True}, self.gateway.execute(
            "#beta", self.request("ack", {"id": sent["id"]})
        ))
        self.assertEqual([], self.gateway.execute("#beta", self.request("inbox"))["envelopes"])
        # ACK is idempotent so a client can safely retry after a lost response.
        self.assertEqual(
            {"acked": True},
            self.gateway.execute("#beta", self.request("ack", {"id": sent["id"]})),
        )

    def test_rejects_bad_inputs_and_does_not_store_cleartext(self):
        with self.assertRaises(ValueError):
            self.gateway.execute("#alpha", self.request("send", {
                "to": "#alpha", "kind": "application", "ciphertext_b64": "YQ=="
            }))
        with self.assertRaises(ValueError):
            self.gateway.execute("#alpha", self.request("send", {
                "to": "#beta", "kind": "bogus", "ciphertext_b64": "YQ=="
            }))
        with self.assertRaises(ValueError):
            self.gateway.execute("#alpha", self.request("send", {
                "to": "#beta", "kind": "application", "ciphertext_b64": "not base64!"
            }))
        with self.assertRaises(ValueError):
            self.gateway.execute("#alpha", self.request("publish", {
                "identity_fingerprint": "xyz", "key_package_b64": "YQ=="
            }))
        # Source/config never contains raw tokens; only their SHA-256 hashes.
        config_text = self.config_path.read_text()
        self.assertNotIn(self.token_a, config_text)
        self.assertNotIn(self.token_b, config_text)

    def test_wildcard_token_is_explicit_test_only_fallback(self):
        wildcard = Path(self.tmp.name) / "wildcard.json"
        wildcard.write_text(
            json.dumps({"*": token_hash(self.token_a)}), encoding="utf-8"
        )
        gateway = Gateway(
            str(Path(self.tmp.name) / "wildcard.db"),
            3600,
            load_config(str(wildcard)),
            303,
        )
        self.addCleanup(gateway.close)
        self.assertEqual(
            "#anyhandle",
            gateway.authorize("TOR", "#anyhandle", "Bearer " + self.token_a),
        )
        self.assertIsNone(gateway.authorize("TOR", "bad handle", "Bearer " + self.token_a))
        self.assertIsNone(gateway.authorize("TOR", "#anyhandle", "Bearer " + self.token_b))
        self.assertEqual({}, gateway.execute("#anyhandle", self.request("health")))

    def test_config_validation(self):
        bad = Path(self.tmp.name) / "bad.json"
        bad.write_text(json.dumps({"#alpha": "not-a-hash"}), encoding="utf-8")
        with self.assertRaises(ValueError):
            load_config(str(bad))
        bad.write_text(json.dumps({"": token_hash(self.token_a)}), encoding="utf-8")
        with self.assertRaises(ValueError):
            load_config(str(bad))


if __name__ == "__main__":
    unittest.main()
