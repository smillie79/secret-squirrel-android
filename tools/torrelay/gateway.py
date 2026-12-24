#!/usr/bin/env python3
"""Tor-only candidate relay for Secret Squirrel secure text.

Protocol version 1 over a persistent WebSocket at /secure-text/v1:
  client -> {"epoch": <tor_epoch>, "op": <op>, "body": {...}}
  server -> {"ok": true, "handle": <handle>, "route": "TOR", "epoch": <tor_epoch>, ...}

Authentication uses per-handle bearer tokens configured by SHA-256 hash only:
  config JSON: {"#handle": "<64-hex sha256(token)>", ...}

The relay stores opaque OpenMLS KeyPackages/envelopes in SQLite with a short
TTL. It never sees plaintext, tokens in storage, or logs request bodies/handles.
This is a candidate service, not yet a production deployment: operational
rate limits, abuse handling, monitoring and a dedicated public endpoint remain
release gates.
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import logging
import os
import re
import ssl
import sys
import threading
import time
import base64
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "spike" / "openmls" / "relay"))
from relay import Store, decode_blob  # noqa: E402

HANDLE_RE = re.compile(r"^#[a-z0-9._-]{3,63}$")
TOKEN_RE = re.compile(r"^[a-f0-9]{64}$")
HASH_RE = re.compile(r"^[a-f0-9]{64}$")
RELAY_ID_RE = re.compile(r"^[0-9a-f]{32}$")
ROUTE = "TOR"
MAX_INBOX_BYTES = 3_000_000


def require(ok: bool) -> None:
    if not ok:
        raise ValueError("Request rejected")


def valid_handle(value: object) -> str:
    require(isinstance(value, str))
    handle = value.strip().lower()
    require(bool(HANDLE_RE.fullmatch(handle)))
    return handle


def load_config(path: str) -> dict[str, str]:
    raw = json.loads(Path(path).read_text(encoding="utf-8"))
    require(isinstance(raw, dict) and raw)
    tokens: dict[str, str] = {}
    for handle, token_hash in raw.items():
        # "*" is an explicit test-only shared token accepted for any valid
        # handle. Production deployments must use per-handle entries only.
        normalized = "*" if handle == "*" else valid_handle(handle)
        require(isinstance(token_hash, str) and bool(HASH_RE.fullmatch(token_hash.lower())))
        require(normalized not in tokens)
        tokens[normalized] = token_hash.lower()
    return tokens


class Gateway:
    def __init__(self, db_path: str, ttl_s: int, tokens: dict[str, str], tor_epoch: int):
        require(isinstance(ttl_s, int) and 1 <= ttl_s <= 604800)
        require(type(tor_epoch) is int and 0 < tor_epoch <= 2**53)
        require(isinstance(tokens, dict) and len(tokens) > 0)
        self.tokens = dict(tokens)
        self.epoch = tor_epoch
        self.store = Store(db_path, ttl_s)
        self.lock = threading.Lock()

    def close(self) -> None:
        self.store.db.close()

    def authorize(self, route_header: str | None, handle_header: str | None,
                  auth_header: str | None) -> str | None:
        if route_header != ROUTE or not handle_header or not auth_header:
            return None
        handle = handle_header.strip().lower()
        if not HANDLE_RE.fullmatch(handle):
            return None
        expected = self.tokens.get(handle) or self.tokens.get("*")
        if expected is None or not auth_header.startswith("Bearer "):
            return None
        token = auth_header[7:]
        if not TOKEN_RE.fullmatch(token):
            return None
        actual = hashlib.sha256(token.encode("ascii")).hexdigest()
        if not hmac.compare_digest(actual, expected):
            return None
        return handle

    def authorize_headers(self, headers) -> str | None:
        routes = headers.get_all("X-Relay-Route")
        handles = headers.get_all("X-Relay-Handle")
        auths = headers.get_all("Authorization")
        if routes is None or len(routes) != 1:
            return None
        if handles is None or len(handles) != 1:
            return None
        if auths is None or len(auths) != 1:
            return None
        return self.authorize(routes[0], handles[0], auths[0])

    def execute(self, handle: str, request: object) -> dict:
        handle = valid_handle(handle)
        require(handle in self.tokens or "*" in self.tokens)
        require(isinstance(request, dict) and set(request) == {"op", "body", "epoch"})
        require(type(request["epoch"]) is int and request["epoch"] == self.epoch)
        op, body = request["op"], request["body"]
        require(isinstance(op, str) and isinstance(body, dict))
        with self.lock:
            store = self.store
            store.health()
            if op == "health":
                require(not body)
                return {}
            if op == "publish":
                require(set(body) == {"identity_fingerprint", "key_package_b64"})
                fingerprint = body["identity_fingerprint"]
                require(isinstance(fingerprint, str) and bool(HASH_RE.fullmatch(fingerprint)))
                key_package = decode_blob(body["key_package_b64"], "key_package_b64")
                package_id = store.add_key_package(handle, fingerprint, key_package)
                return {"id": package_id}
            if op == "take":
                require(set(body) == {"handle"})
                peer = valid_handle(body["handle"])
                require(peer != handle)
                row = store.take_key_package(peer)
                require(row is not None)
                return dict(row)
            if op == "send":
                require(set(body) == {"to", "kind", "ciphertext_b64"})
                recipient = valid_handle(body["to"])
                require(recipient != handle)
                kind = body["kind"]
                require(kind in ("welcome", "application"))
                ciphertext = decode_blob(body["ciphertext_b64"], "ciphertext_b64")
                return store.add_envelope(recipient, handle, kind, ciphertext)
            if op == "inbox":
                require(not body)
                rows = []
                total = 0
                for row in store.list_envelopes(handle):
                    total += len(row["ciphertext_b64"]) + 512
                    if total > MAX_INBOX_BYTES:
                        break
                    rows.append(row)
                return {"envelopes": rows}
            if op == "ack":
                require(set(body) == {"id"})
                envelope_id = body["id"]
                require(isinstance(envelope_id, str) and bool(RELAY_ID_RE.fullmatch(envelope_id)))
                require(store.ack(handle, envelope_id))
                return {"acked": True}
            raise ValueError("Unknown operation")


def serve(gateway: Gateway, host: str, port: int, cert: str, key: str):
    from websockets.sync.server import serve as ws_serve

    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(cert, key)

    def verify(ws, req):
        if req.path != "/secure-text/v1" or gateway.authorize_headers(req.headers) is None:
            return ws.respond(403, "Denied")
        return None

    def handle_connection(ws):
        handle = gateway.authorize_headers(ws.request.headers)
        if handle is None:
            return
        try:
            while True:
                try:
                    raw = ws.recv(timeout=15)
                except TimeoutError:
                    break
                started = time.perf_counter()
                try:
                    request = json.loads(raw)
                    data = gateway.execute(handle, request)
                    result = dict(
                        data,
                        ok=True,
                        handle=handle,
                        route=ROUTE,
                        epoch=gateway.epoch,
                        processing_ms=round((time.perf_counter() - started) * 1000, 3),
                    )
                except Exception:
                    result = {"ok": False}
                ws.send(json.dumps(result, separators=(",", ":")))
        except Exception:
            return

    log = logging.getLogger("ss.torrelay.silent")
    log.propagate = False
    log.addHandler(logging.NullHandler())
    return ws_serve(
        handle_connection,
        host,
        port,
        ssl=context,
        process_request=verify,
        origins=[None],
        compression=None,
        open_timeout=15,
        close_timeout=3,
        max_size=1024**2,
        server_header=None,
        logger=log,
    )


def main() -> int:
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cert", required=True)
    parser.add_argument("--key", required=True)
    parser.add_argument("--db", required=True)
    parser.add_argument("--config", required=True)
    parser.add_argument("--tor-epoch", type=int, required=True)
    parser.add_argument("--ttl", type=int, default=604800)
    parser.add_argument("--port", type=int, default=9443)
    parser.add_argument("--host", default="127.0.0.1")
    args = parser.parse_args()
    gateway = Gateway(
        args.db,
        args.ttl,
        load_config(args.config),
        args.tor_epoch,
    )
    try:
        with serve(gateway, args.host, args.port, args.cert, args.key) as service:
            service.serve_forever()
    finally:
        gateway.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
