#!/usr/bin/env python3
"""Unit tests for the temporary OpenMLS spike relay."""
from __future__ import annotations

import base64
import json
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

import relay


def b64(value: bytes) -> str:
    return base64.b64encode(value).decode("ascii")


class RelayServer:
    def __init__(self, ttl_s: float = 60.0) -> None:
        self.tmp = tempfile.TemporaryDirectory(prefix="ss-relay-test-")
        self.db_path = str(Path(self.tmp.name) / "relay.db")
        self.store = relay.Store(self.db_path, ttl_s)
        self.server = relay.ThreadingHTTPServer(
            ("127.0.0.1", 0), relay.make_handler(self.store)
        )
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    def __enter__(self) -> "RelayServer":
        self.thread.start()
        return self

    def __exit__(self, *args: object) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.store.db.close()
        self.tmp.cleanup()

    @property
    def base_url(self) -> str:
        return f"http://127.0.0.1:{self.port}"

    def request(
        self, method: str, path: str, body: dict | None = None
    ) -> tuple[int, dict]:
        data = None if body is None else json.dumps(body).encode("utf-8")
        req = urllib.request.Request(
            self.base_url + path,
            data=data,
            method=method,
            headers={"Content-Type": "application/json"},
        )
        try:
            with urllib.request.urlopen(req, timeout=5) as response:
                return response.status, json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            return error.code, json.loads(error.read().decode("utf-8"))


def encoded_handle(handle: str) -> str:
    return urllib.parse.quote(handle, safe="")


class RelayTests(unittest.TestCase):
    def test_key_package_consumed_once_and_validated(self) -> None:
        fingerprint = "ab" * 32
        key_package_b64 = b64(b"synthetic-key-package-bytes")
        with RelayServer() as server:
            status, body = server.request(
                "POST",
                "/v1/keypackages",
                {
                    "handle": "#bob",
                    "identity_fingerprint": fingerprint,
                    "key_package_b64": key_package_b64,
                },
            )
            self.assertEqual(status, 201)
            self.assertTrue(body["ok"])

            status, body = server.request(
                "GET", f"/v1/keypackages/{encoded_handle('#bob')}"
            )
            self.assertEqual(status, 200)
            self.assertEqual(body["key_package_b64"], key_package_b64)
            self.assertEqual(body["identity_fingerprint"], fingerprint)

            status, _ = server.request(
                "GET", f"/v1/keypackages/{encoded_handle('#bob')}"
            )
            self.assertEqual(status, 404)

            status, _ = server.request(
                "POST",
                "/v1/keypackages",
                {
                    "handle": "no-hash",
                    "identity_fingerprint": fingerprint,
                    "key_package_b64": key_package_b64,
                },
            )
            self.assertEqual(status, 400)

            status, _ = server.request(
                "POST",
                "/v1/keypackages",
                {
                    "handle": "#bob",
                    "identity_fingerprint": "not-hex",
                    "key_package_b64": key_package_b64,
                },
            )
            self.assertEqual(status, 400)

    def test_envelope_store_ack_idempotent_and_deduplicates(self) -> None:
        ciphertext_b64 = b64(b"opaque-mls-ciphertext")
        body = {
            "to": "#bob",
            "from": "#alice",
            "kind": "application",
            "ciphertext_b64": ciphertext_b64,
        }
        with RelayServer() as server:
            status, first = server.request("POST", "/v1/envelopes", body)
            self.assertEqual(status, 201)
            status, second = server.request("POST", "/v1/envelopes", body)
            self.assertEqual(status, 201)
            self.assertEqual(first["id"], second["id"])

            status, listed = server.request(
                "GET", f"/v1/envelopes/{encoded_handle('#bob')}"
            )
            self.assertEqual(status, 200)
            self.assertEqual(len(listed["envelopes"]), 1)
            envelope = listed["envelopes"][0]
            self.assertEqual(envelope["ciphertext_b64"], ciphertext_b64)
            self.assertEqual(envelope["sender"], "#alice")

            # Fetching does not delete: only an acknowledgement does.
            status, listed_again = server.request(
                "GET", f"/v1/envelopes/{encoded_handle('#bob')}"
            )
            self.assertEqual(status, 200)
            self.assertEqual(len(listed_again["envelopes"]), 1)

            ack_body = {"handle": "#bob", "id": envelope["id"]}
            status, ack = server.request("POST", "/v1/acks", ack_body)
            self.assertEqual(status, 200)
            self.assertTrue(ack["acked"])
            status, ack_again = server.request("POST", "/v1/acks", ack_body)
            self.assertEqual(status, 200)
            self.assertTrue(ack_again["acked"])

            status, empty = server.request(
                "GET", f"/v1/envelopes/{encoded_handle('#bob')}"
            )
            self.assertEqual(status, 200)
            self.assertEqual(empty["envelopes"], [])

            status, _ = server.request(
                "POST", "/v1/acks", {"handle": "#bob", "id": "missing"}
            )
            self.assertEqual(status, 404)

    def test_expired_envelope_is_purged(self) -> None:
        with RelayServer(ttl_s=0.3) as server:
            status, response = server.request(
                "POST",
                "/v1/envelopes",
                {
                    "to": "#bob",
                    "from": "#alice",
                    "kind": "application",
                    "ciphertext_b64": b64(b"expiring-ciphertext"),
                },
            )
            self.assertEqual(status, 201)
            self.assertTrue(response["id"])
            time.sleep(0.5)
            status, listed = server.request(
                "GET", f"/v1/envelopes/{encoded_handle('#bob')}"
            )
            self.assertEqual(status, 200)
            self.assertEqual(listed["envelopes"], [])
            status, health = server.request("GET", "/health")
            self.assertEqual(status, 200)
            self.assertEqual(health["queued"], 0)

    def test_health_reports_counts_and_validates_kind(self) -> None:
        with RelayServer() as server:
            status, health = server.request("GET", "/health")
            self.assertEqual(status, 200)
            self.assertTrue(health["ok"])
            status, _ = server.request(
                "POST",
                "/v1/envelopes",
                {
                    "to": "#bob",
                    "from": "#alice",
                    "kind": "not-a-kind",
                    "ciphertext_b64": b64(b"x"),
                },
            )
            self.assertEqual(status, 400)


if __name__ == "__main__":
    unittest.main()
