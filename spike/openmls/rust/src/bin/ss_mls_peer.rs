//! Line-delimited JSON peer for the temporary relay integration spike.
//!
//! One process owns one synthetic OpenMLS client. It reads JSON commands on stdin
//! and writes JSON responses on stdout. It never logs keys or plaintext.
//! Local crypto commands and relay HTTP commands are both available so the same
//! binary can run on the host, an emulator or a physical Android device.

use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine as _;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use ss_mls::{protocol_info, verify_key_package_identity, MlsClient, PublicIdentity};
use std::fs::{self, OpenOptions};
use std::io::{self, BufRead, Read, Write};
use std::net::TcpStream;
use std::os::unix::fs::OpenOptionsExt;
use std::time::Duration;

const MAX_STATE_FILE_BYTES: u64 = 8 * 1024 * 1024;

fn identity_json(identity: &PublicIdentity) -> Value {
    json!({
        "handle": identity.handle,
        "fingerprint": identity.fingerprint,
        "signature_public_key_b64": B64.encode(&identity.signature_public_key),
    })
}

fn expected_peer(handle: &str, fingerprint: &str) -> PublicIdentity {
    PublicIdentity {
        handle: handle.to_string(),
        fingerprint: fingerprint.to_string(),
        signature_public_key: Vec::new(),
    }
}

struct State {
    client: Option<MlsClient>,
    handle: Option<String>,
    relay: Option<String>,
}

impl State {
    fn new() -> Self {
        Self {
            client: None,
            handle: None,
            relay: None,
        }
    }

    fn client(&self) -> Result<&MlsClient, String> {
        self.client
            .as_ref()
            .ok_or_else(|| "client not initialised".to_string())
    }

    fn client_mut(&mut self) -> Result<&mut MlsClient, String> {
        self.client
            .as_mut()
            .ok_or_else(|| "client not initialised".to_string())
    }

    fn handle(&self) -> Result<&str, String> {
        self.handle
            .as_deref()
            .ok_or_else(|| "handle not initialised".to_string())
    }

    fn relay(&self) -> Result<&str, String> {
        self.relay
            .as_deref()
            .ok_or_else(|| "relay URL not configured; pass relay in init".to_string())
    }
}

fn parse_relay(url: &str) -> Result<(String, u16, String), String> {
    let rest = url
        .strip_prefix("http://")
        .ok_or_else(|| "relay URL must start with http://".to_string())?;
    let (authority, base_path) = match rest.split_once('/') {
        Some((authority, path)) => (authority, format!("/{}", path.trim_end_matches('/'))),
        None => (rest, String::new()),
    };
    let (host, port) = match authority.rsplit_once(':') {
        Some((host, port)) => (
            host.to_string(),
            port.parse::<u16>()
                .map_err(|_| format!("invalid relay port in {url:?}"))?,
        ),
        None => (authority.to_string(), 80),
    };
    if host.is_empty() {
        return Err("relay URL has no host".to_string());
    }
    Ok((host, port, base_path))
}

fn http_request(
    relay: &str,
    method: &str,
    path: &str,
    body: Option<&str>,
) -> Result<(u16, String), String> {
    let (host, port, base_path) = parse_relay(relay)?;
    let mut stream = TcpStream::connect((host.as_str(), port))
        .map_err(|e| format!("relay connect {host}:{port}: {e}"))?;
    let timeout = Some(Duration::from_secs(10));
    stream
        .set_read_timeout(timeout)
        .map_err(|e| e.to_string())?;
    stream
        .set_write_timeout(timeout)
        .map_err(|e| e.to_string())?;
    let payload = body.unwrap_or("");
    let request = format!(
        "{method} {base_path}{path} HTTP/1.1\r\nHost: {host}:{port}\r\nConnection: close\r\nContent-Type: application/json\r\nContent-Length: {}\r\n\r\n{payload}",
        payload.len()
    );
    stream
        .write_all(request.as_bytes())
        .map_err(|e| format!("relay write: {e}"))?;
    stream.flush().map_err(|e| format!("relay flush: {e}"))?;
    let mut raw = Vec::new();
    stream
        .read_to_end(&mut raw)
        .map_err(|e| format!("relay read: {e}"))?;
    let text = String::from_utf8_lossy(&raw).to_string();
    let (headers, response_body) = text
        .split_once("\r\n\r\n")
        .ok_or_else(|| "malformed relay HTTP response".to_string())?;
    let status = headers
        .lines()
        .next()
        .and_then(|line| line.split_whitespace().nth(1))
        .and_then(|code| code.parse::<u16>().ok())
        .ok_or_else(|| "missing relay HTTP status".to_string())?;
    Ok((status, response_body.to_string()))
}

fn relay_json(
    state: &State,
    method: &str,
    path: &str,
    body: Option<&Value>,
) -> Result<Value, String> {
    let relay = state.relay()?;
    let serialized = match body {
        Some(value) => Some(serde_json::to_string(value).map_err(|e| e.to_string())?),
        None => None,
    };
    let mut last_error = String::new();
    for attempt in 0..5 {
        match http_request(relay, method, path, serialized.as_deref()) {
            Ok((status, body_text)) => {
                if !(200..300).contains(&status) {
                    return Err(format!("relay {method} {path} -> {status}: {body_text}"));
                }
                let parsed: Value = serde_json::from_str(&body_text)
                    .map_err(|e| format!("relay returned invalid JSON: {e}"))?;
                return Ok(parsed);
            }
            Err(error) => {
                last_error = error;
                if attempt < 4 {
                    std::thread::sleep(Duration::from_millis(200 * (attempt as u64 + 1)));
                }
            }
        }
    }
    Err(last_error)
}

fn encode_handle(handle: &str) -> String {
    let mut encoded = String::new();
    for ch in handle.chars() {
        match ch {
            'A'..='Z' | 'a'..='z' | '0'..='9' | '.' | '_' | '-' => encoded.push(ch),
            '#' => encoded.push_str("%23"),
            other => {
                let mut buf = [0u8; 4];
                for byte in other.encode_utf8(&mut buf).bytes() {
                    encoded.push_str(&format!("%{byte:02X}"));
                }
            }
        }
    }
    encoded
}

fn required_str<'a>(request: &'a Value, field: &str) -> Result<&'a str, String> {
    request
        .get(field)
        .and_then(Value::as_str)
        .ok_or_else(|| format!("missing {field}"))
}

fn handle_command(state: &mut State, request: &Value) -> Result<Value, String> {
    let cmd = required_str(request, "cmd")?;
    match cmd {
        "init" => {
            let handle = required_str(request, "handle")?;
            let created = MlsClient::new(handle).map_err(|e| e.to_string())?;
            let response = json!({
                "ok": true,
                "identity": identity_json(created.identity()),
                "info": protocol_info(),
            });
            state.client = Some(created);
            state.handle = Some(handle.to_string());
            state.relay = request
                .get("relay")
                .and_then(Value::as_str)
                .map(ToString::to_string);
            Ok(response)
        }
        "key_package" => {
            let bytes = state
                .client()?
                .create_key_package()
                .map_err(|e| e.to_string())?;
            Ok(json!({"ok": true, "key_package_b64": B64.encode(bytes)}))
        }
        "create_group" => {
            let key_package_b64 = required_str(request, "peer_key_package_b64")?;
            let peer_handle = required_str(request, "peer_handle")?;
            let peer_fingerprint = required_str(request, "peer_fingerprint")?;
            let key_package = B64
                .decode(key_package_b64)
                .map_err(|e| format!("bad key_package_b64: {e}"))?;
            verify_key_package_identity(
                &key_package,
                &expected_peer(peer_handle, peer_fingerprint),
            )
            .map_err(|e| e.to_string())?;
            let start = state
                .client_mut()?
                .create_group(&key_package)
                .map_err(|e| e.to_string())?;
            Ok(json!({
                "ok": true,
                "commit_b64": B64.encode(start.commit),
                "welcome_b64": B64.encode(start.welcome),
                "group_id": start.group_id,
                "epoch": start.epoch,
            }))
        }
        "join_group" => {
            let welcome_b64 = required_str(request, "welcome_b64")?;
            let peer_handle = required_str(request, "peer_handle")?;
            let peer_fingerprint = required_str(request, "peer_fingerprint")?;
            let welcome = B64
                .decode(welcome_b64)
                .map_err(|e| format!("bad welcome_b64: {e}"))?;
            let snapshot = state
                .client_mut()?
                .join_group(&welcome, &expected_peer(peer_handle, peer_fingerprint))
                .map_err(|e| e.to_string())?;
            Ok(json!({
                "ok": true,
                "group_id": snapshot.group_id,
                "epoch": snapshot.epoch,
                "members": snapshot.members.iter().map(identity_json).collect::<Vec<_>>(),
            }))
        }
        "encrypt" => {
            let plaintext_b64 = required_str(request, "plaintext_b64")?;
            let plaintext = B64
                .decode(plaintext_b64)
                .map_err(|e| format!("bad plaintext_b64: {e}"))?;
            let ciphertext = state
                .client_mut()?
                .encrypt(&plaintext)
                .map_err(|e| e.to_string())?;
            Ok(json!({"ok": true, "ciphertext_b64": B64.encode(ciphertext)}))
        }
        "decrypt" => {
            let ciphertext_b64 = required_str(request, "ciphertext_b64")?;
            let ciphertext = B64
                .decode(ciphertext_b64)
                .map_err(|e| format!("bad ciphertext_b64: {e}"))?;
            let plaintext = state
                .client_mut()?
                .decrypt(&ciphertext)
                .map_err(|e| e.to_string())?;
            Ok(json!({"ok": true, "plaintext_b64": B64.encode(plaintext)}))
        }
        "snapshot" => {
            let snapshot = state.client()?.snapshot().map_err(|e| e.to_string())?;
            Ok(json!({
                "ok": true,
                "group_id": snapshot.group_id,
                "epoch": snapshot.epoch,
                "members": snapshot.members.iter().map(identity_json).collect::<Vec<_>>(),
            }))
        }
        "relay_post_key_package" => {
            let client = state.client()?;
            let handle = state.handle()?;
            let key_package = client.create_key_package().map_err(|e| e.to_string())?;
            let body = json!({
                "handle": handle,
                "identity_fingerprint": client.identity().fingerprint,
                "key_package_b64": B64.encode(key_package),
            });
            relay_json(state, "POST", "/v1/keypackages", Some(&body))
        }
        "relay_fetch_key_package" => {
            let peer_handle = required_str(request, "handle")?;
            relay_json(
                state,
                "GET",
                &format!("/v1/keypackages/{}", encode_handle(peer_handle)),
                None,
            )
        }
        "relay_post_envelope" => {
            let recipient = required_str(request, "to")?;
            let kind = required_str(request, "kind")?;
            let ciphertext_b64 = required_str(request, "ciphertext_b64")?;
            let body = json!({
                "to": recipient,
                "from": state.handle()?,
                "kind": kind,
                "ciphertext_b64": ciphertext_b64,
            });
            relay_json(state, "POST", "/v1/envelopes", Some(&body))
        }
        "relay_fetch_envelopes" => {
            let handle = state.handle()?;
            relay_json(
                state,
                "GET",
                &format!("/v1/envelopes/{}", encode_handle(handle)),
                None,
            )
        }
        "relay_ack" => {
            let envelope_id = required_str(request, "id")?;
            let body = json!({"handle": state.handle()?, "id": envelope_id});
            relay_json(state, "POST", "/v1/acks", Some(&body))
        }
        "relay_health" => relay_json(state, "GET", "/health", None),
        "save_state" => {
            let path = required_str(request, "path")?;
            let bytes = state.client()?.export_state().map_err(|e| e.to_string())?;
            if let Some(parent) = std::path::Path::new(path).parent() {
                fs::create_dir_all(parent)
                    .map_err(|e| format!("state directory {parent:?}: {e}"))?;
            }
            let mut file = OpenOptions::new()
                .write(true)
                .create(true)
                .truncate(true)
                .mode(0o600)
                .open(path)
                .map_err(|e| format!("state save {path}: {e}"))?;
            file.write_all(&bytes)
                .map_err(|e| format!("state write {path}: {e}"))?;
            file.sync_all()
                .map_err(|e| format!("state sync {path}: {e}"))?;
            Ok(json!({
                "ok": true,
                "bytes": bytes.len(),
                "sha256": hex::encode(Sha256::digest(&bytes)),
            }))
        }
        "load_state" => {
            let path = required_str(request, "path")?;
            let metadata = fs::metadata(path).map_err(|e| format!("state stat {path}: {e}"))?;
            if metadata.len() == 0 || metadata.len() > MAX_STATE_FILE_BYTES {
                return Err(format!(
                    "state file size {} outside 1..={MAX_STATE_FILE_BYTES}",
                    metadata.len()
                ));
            }
            let bytes = fs::read(path).map_err(|e| format!("state read {path}: {e}"))?;
            let client = MlsClient::import_state(&bytes).map_err(|e| e.to_string())?;
            let identity = identity_json(client.identity());
            let handle = client.identity().handle.clone();
            let group = client.snapshot().ok().map(|snapshot| {
                json!({
                    "group_id": snapshot.group_id,
                    "epoch": snapshot.epoch,
                    "members": snapshot.members.iter().map(identity_json).collect::<Vec<_>>(),
                })
            });
            state.client = Some(client);
            state.handle = Some(handle);
            state.relay = request
                .get("relay")
                .and_then(Value::as_str)
                .map(ToString::to_string);
            Ok(json!({
                "ok": true,
                "identity": identity,
                "info": protocol_info(),
                "group": group,
                "bytes": bytes.len(),
            }))
        }
        "delete_state" => {
            let path = required_str(request, "path")?;
            match fs::remove_file(path) {
                Ok(()) => {}
                Err(error) if error.kind() == io::ErrorKind::NotFound => {}
                Err(error) => return Err(format!("state delete {path}: {error}")),
            }
            Ok(json!({"ok": true, "deleted": true}))
        }
        "info" => Ok(json!({"ok": true, "info": protocol_info()})),
        "quit" => Ok(json!({"ok": true, "quit": true})),
        other => Err(format!("unknown command: {other}")),
    }
}

fn main() {
    let stdin = io::stdin();
    let mut stdout = io::stdout();
    let mut state = State::new();
    for line in stdin.lock().lines() {
        let line = match line {
            Ok(line) => line,
            Err(error) => {
                eprintln!("stdin error: {error}");
                break;
            }
        };
        if line.trim().is_empty() {
            continue;
        }
        let response = match serde_json::from_str::<Value>(&line) {
            Ok(request) => match handle_command(&mut state, &request) {
                Ok(response) => response,
                Err(error) => json!({"ok": false, "error": error}),
            },
            Err(error) => json!({"ok": false, "error": format!("invalid JSON: {error}")}),
        };
        let quit = response
            .get("quit")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        if serde_json::to_writer(&mut stdout, &response).is_err()
            || writeln!(&mut stdout).is_err()
            || stdout.flush().is_err()
        {
            break;
        }
        if quit {
            break;
        }
    }
}
