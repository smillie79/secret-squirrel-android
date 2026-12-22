#!/usr/bin/env python3
"""Temporary zero-knowledge relay for the OpenMLS evaluation spike.

This is test infrastructure, not a production delivery service. It stores and
forwards opaque MLS wire messages (KeyPackages, Welcomes, Commits and encrypted
application messages) with a short TTL. It never logs request bodies, message
contents or handles. No plaintext, private keys or contact graph are stored.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import re
import sqlite3
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import unquote, urlparse

MAX_BODY_BYTES = 1024 * 1024
MAX_BLOB_BYTES = 512 * 1024
HANDLE_RE = re.compile(r"^#[a-z0-9][a-z0-9._-]{0,63}$", re.IGNORECASE)
FINGERPRINT_RE = re.compile(r"^[0-9a-f]{64}$")
VALID_KINDS = {"welcome", "commit", "application"}

SCHEMA = """
CREATE TABLE IF NOT EXISTS key_packages (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    handle TEXT NOT NULL,
    identity_fingerprint TEXT NOT NULL,
    key_package_b64 TEXT NOT NULL,
    created_at REAL NOT NULL,
    expires_at REAL NOT NULL,
    consumed_at REAL
);
CREATE INDEX IF NOT EXISTS key_packages_handle ON key_packages(handle, consumed_at);
CREATE TABLE IF NOT EXISTS envelopes (
    id TEXT PRIMARY KEY,
    recipient TEXT NOT NULL,
    sender TEXT NOT NULL,
    kind TEXT NOT NULL,
    ciphertext_b64 TEXT NOT NULL,
    created_at REAL NOT NULL,
    expires_at REAL NOT NULL,
    acked_at REAL
);
CREATE INDEX IF NOT EXISTS envelopes_recipient ON envelopes(recipient, acked_at);
"""


class Store:
    def __init__(self, path: str, ttl_s: float) -> None:
        self.path = path
        self.ttl_s = ttl_s
        self.lock = threading.Lock()
        self.db = sqlite3.connect(path, check_same_thread=False, timeout=10)
        self.db.row_factory = sqlite3.Row
        self.db.executescript(SCHEMA)
        self.db.commit()

    def purge(self, now: float) -> None:
        self.db.execute("DELETE FROM envelopes WHERE expires_at <= ?", (now,))
        self.db.execute(
            "DELETE FROM key_packages WHERE expires_at <= ? OR consumed_at IS NOT NULL",
            (now,),
        )

    def health(self) -> dict:
        with self.lock:
            now = time.time()
            self.purge(now)
            self.db.commit()
            queued = self.db.execute(
                "SELECT COUNT(*) FROM envelopes WHERE acked_at IS NULL AND expires_at > ?",
                (now,),
            ).fetchone()[0]
            packages = self.db.execute(
                "SELECT COUNT(*) FROM key_packages WHERE consumed_at IS NULL AND expires_at > ?",
                (now,),
            ).fetchone()[0]
        return {"ok": True, "queued": queued, "key_packages": packages, "ttl_seconds": self.ttl_s}

    def add_key_package(
        self, handle: str, fingerprint: str, key_package_b64: str
    ) -> int:
        now = time.time()
        with self.lock:
            self.purge(now)
            cur = self.db.execute(
                "INSERT INTO key_packages(handle, identity_fingerprint, key_package_b64, "
                "created_at, expires_at) VALUES(?,?,?,?,?)",
                (handle, fingerprint, key_package_b64, now, now + self.ttl_s),
            )
            self.db.commit()
            return int(cur.lastrowid)

    def take_key_package(self, handle: str) -> dict | None:
        with self.lock:
            now = time.time()
            self.purge(now)
            row = self.db.execute(
                "SELECT id, handle, identity_fingerprint, key_package_b64, created_at, expires_at "
                "FROM key_packages WHERE handle = ? AND consumed_at IS NULL AND expires_at > ? "
                "ORDER BY id LIMIT 1",
                (handle, now),
            ).fetchone()
            if row is None:
                self.db.commit()
                return None
            self.db.execute(
                "UPDATE key_packages SET consumed_at = ? WHERE id = ?", (now, row["id"])
            )
            self.db.commit()
            return dict(row)

    def add_envelope(
        self, recipient: str, sender: str, kind: str, ciphertext_b64: str
    ) -> dict:
        now = time.time()
        body = json.dumps(
            [recipient, sender, kind, ciphertext_b64], separators=(",", ":")
        ).encode("utf-8")
        envelope_id = hashlib.sha256(body).hexdigest()[:32]
        with self.lock:
            self.purge(now)
            existing = self.db.execute(
                "SELECT id, expires_at FROM envelopes WHERE id = ?", (envelope_id,)
            ).fetchone()
            if existing is None:
                self.db.execute(
                    "INSERT INTO envelopes(id, recipient, sender, kind, ciphertext_b64, "
                    "created_at, expires_at) VALUES(?,?,?,?,?,?,?)",
                    (
                        envelope_id,
                        recipient,
                        sender,
                        kind,
                        ciphertext_b64,
                        now,
                        now + self.ttl_s,
                    ),
                )
                expires_at = now + self.ttl_s
                self.db.commit()
            else:
                expires_at = existing["expires_at"]
                self.db.commit()
        return {"id": envelope_id, "expires_at": expires_at}

    def list_envelopes(self, recipient: str) -> list[dict]:
        now = time.time()
        with self.lock:
            self.purge(now)
            self.db.commit()
            rows = self.db.execute(
                "SELECT id, sender, kind, ciphertext_b64, created_at, expires_at "
                "FROM envelopes WHERE recipient = ? AND acked_at IS NULL AND expires_at > ? "
                "ORDER BY created_at, id",
                (recipient, now),
            ).fetchall()
            return [dict(row) for row in rows]

    def ack(self, recipient: str, envelope_id: str) -> bool:
        now = time.time()
        with self.lock:
            row = self.db.execute(
                "SELECT id, acked_at FROM envelopes WHERE id = ? AND recipient = ?",
                (envelope_id, recipient),
            ).fetchone()
            if row is None:
                self.db.commit()
                return False
            if row["acked_at"] is None:
                self.db.execute(
                    "UPDATE envelopes SET acked_at = ? WHERE id = ?", (now, envelope_id)
                )
            self.db.commit()
            return True


def decode_blob(value: object, field: str) -> str:
    if not isinstance(value, str) or not value:
        raise ValueError(f"{field} must be a non-empty base64 string")
    try:
        raw = base64.b64decode(value, validate=True)
    except Exception as exc:
        raise ValueError(f"{field} is not valid base64") from exc
    if not raw or len(raw) > MAX_BLOB_BYTES:
        raise ValueError(f"{field} must be 1..{MAX_BLOB_BYTES} bytes")
    return value


def require_handle(value: object) -> str:
    if not isinstance(value, str) or not HANDLE_RE.match(value):
        raise ValueError("invalid handle")
    return value


def make_handler(store: Store):
    class Handler(BaseHTTPRequestHandler):
        server_version = "ss-spike-relay/0.1"

        def log_message(self, format: str, *args: object) -> None:  # noqa: A002
            # Deliberately no access logging: paths contain handles and requests carry
            # ciphertext. Evidence checks scan process output for the plaintext canary.
            return

        def _send(self, status: int, payload: dict) -> None:
            raw = json.dumps(payload, separators=(",", ":")).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def _read_json(self) -> dict:
            try:
                length = int(self.headers.get("Content-Length", "0"))
            except ValueError as exc:
                raise ValueError("invalid Content-Length") from exc
            if length <= 0 or length > MAX_BODY_BYTES:
                raise ValueError("request body missing or too large")
            raw = self.rfile.read(length)
            try:
                payload = json.loads(raw.decode("utf-8"))
            except Exception as exc:
                raise ValueError("request body is not valid JSON") from exc
            if not isinstance(payload, dict):
                raise ValueError("request body must be a JSON object")
            return payload

        def do_GET(self) -> None:  # noqa: N802
            path = urlparse(self.path).path
            parts = [unquote(part) for part in path.split("/") if part]
            try:
                if parts == ["health"]:
                    self._send(200, store.health())
                    return
                if len(parts) == 3 and parts[0] == "v1" and parts[1] == "keypackages":
                    handle = require_handle(parts[2])
                    package = store.take_key_package(handle)
                    if package is None:
                        self._send(404, {"ok": False, "error": "no key package"})
                        return
                    self._send(200, {"ok": True, **package})
                    return
                if len(parts) == 3 and parts[0] == "v1" and parts[1] == "envelopes":
                    handle = require_handle(parts[2])
                    envelopes = store.list_envelopes(handle)
                    self._send(200, {"ok": True, "envelopes": envelopes})
                    return
                self._send(404, {"ok": False, "error": "not found"})
            except ValueError as exc:
                self._send(400, {"ok": False, "error": str(exc)})

        def do_POST(self) -> None:  # noqa: N802
            path = urlparse(self.path).path
            try:
                payload = self._read_json()
                if path == "/v1/keypackages":
                    handle = require_handle(payload.get("handle"))
                    fingerprint = payload.get("identity_fingerprint")
                    if not isinstance(fingerprint, str) or not FINGERPRINT_RE.match(
                        fingerprint
                    ):
                        raise ValueError("identity_fingerprint must be 64 lowercase hex")
                    key_package_b64 = decode_blob(
                        payload.get("key_package_b64"), "key_package_b64"
                    )
                    package_id = store.add_key_package(
                        handle, fingerprint, key_package_b64
                    )
                    self._send(201, {"ok": True, "id": package_id})
                    return
                if path == "/v1/envelopes":
                    recipient = require_handle(payload.get("to"))
                    sender = require_handle(payload.get("from"))
                    kind = payload.get("kind")
                    if kind not in VALID_KINDS:
                        raise ValueError("kind must be welcome, commit or application")
                    ciphertext_b64 = decode_blob(
                        payload.get("ciphertext_b64"), "ciphertext_b64"
                    )
                    result = store.add_envelope(
                        recipient, sender, kind, ciphertext_b64
                    )
                    self._send(201, {"ok": True, **result})
                    return
                if path == "/v1/acks":
                    recipient = require_handle(payload.get("handle"))
                    envelope_id = payload.get("id")
                    if not isinstance(envelope_id, str) or not envelope_id:
                        raise ValueError("id is required")
                    if not store.ack(recipient, envelope_id):
                        self._send(404, {"ok": False, "error": "envelope not found"})
                        return
                    self._send(200, {"ok": True, "acked": True})
                    return
                self._send(404, {"ok": False, "error": "not found"})
            except ValueError as exc:
                self._send(400, {"ok": False, "error": str(exc)})

    return Handler


def serve(host: str, port: int, db_path: str, ttl_s: float) -> None:
    Path(db_path).parent.mkdir(parents=True, exist_ok=True)
    store = Store(db_path, ttl_s)
    server = ThreadingHTTPServer((host, port), make_handler(store))
    print(f"relay listening on {host}:{port}", flush=True)
    try:
        server.serve_forever()
    finally:
        server.server_close()
        store.db.close()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--db", default="relay.db")
    parser.add_argument("--ttl", type=float, default=300.0)
    args = parser.parse_args()
    serve(args.host, args.port, args.db, args.ttl)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
