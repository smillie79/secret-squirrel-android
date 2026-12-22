//! Line-delimited JSON peer for the temporary relay integration spike.
//!
//! One process owns one synthetic OpenMLS client. It reads JSON commands on stdin
//! and writes JSON responses on stdout. It never logs keys or plaintext.

use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine as _;
use serde_json::{json, Value};
use ss_mls::{protocol_info, verify_key_package_identity, MlsClient, PublicIdentity};
use std::io::{self, BufRead, Write};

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

fn handle_command(client: &mut Option<MlsClient>, request: &Value) -> Result<Value, String> {
    let cmd = request
        .get("cmd")
        .and_then(Value::as_str)
        .ok_or_else(|| "missing cmd".to_string())?;
    match cmd {
        "init" => {
            let handle = request
                .get("handle")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing handle".to_string())?;
            let created = MlsClient::new(handle).map_err(|e| e.to_string())?;
            let response = json!({
                "ok": true,
                "identity": identity_json(created.identity()),
                "info": protocol_info(),
            });
            *client = Some(created);
            Ok(response)
        }
        "key_package" => {
            let client = client.as_ref().ok_or("client not initialised")?;
            let bytes = client.create_key_package().map_err(|e| e.to_string())?;
            Ok(json!({"ok": true, "key_package_b64": B64.encode(bytes)}))
        }
        "create_group" => {
            let client = client.as_mut().ok_or("client not initialised")?;
            let key_package_b64 = request
                .get("peer_key_package_b64")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing peer_key_package_b64".to_string())?;
            let peer_handle = request
                .get("peer_handle")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing peer_handle".to_string())?;
            let peer_fingerprint = request
                .get("peer_fingerprint")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing peer_fingerprint".to_string())?;
            let key_package = B64
                .decode(key_package_b64)
                .map_err(|e| format!("bad key_package_b64: {e}"))?;
            verify_key_package_identity(
                &key_package,
                &expected_peer(peer_handle, peer_fingerprint),
            )
            .map_err(|e| e.to_string())?;
            let start = client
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
            let client = client.as_mut().ok_or("client not initialised")?;
            let welcome_b64 = request
                .get("welcome_b64")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing welcome_b64".to_string())?;
            let peer_handle = request
                .get("peer_handle")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing peer_handle".to_string())?;
            let peer_fingerprint = request
                .get("peer_fingerprint")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing peer_fingerprint".to_string())?;
            let welcome = B64
                .decode(welcome_b64)
                .map_err(|e| format!("bad welcome_b64: {e}"))?;
            let snapshot = client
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
            let client = client.as_mut().ok_or("client not initialised")?;
            let plaintext_b64 = request
                .get("plaintext_b64")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing plaintext_b64".to_string())?;
            let plaintext = B64
                .decode(plaintext_b64)
                .map_err(|e| format!("bad plaintext_b64: {e}"))?;
            let ciphertext = client.encrypt(&plaintext).map_err(|e| e.to_string())?;
            Ok(json!({"ok": true, "ciphertext_b64": B64.encode(ciphertext)}))
        }
        "decrypt" => {
            let client = client.as_mut().ok_or("client not initialised")?;
            let ciphertext_b64 = request
                .get("ciphertext_b64")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing ciphertext_b64".to_string())?;
            let ciphertext = B64
                .decode(ciphertext_b64)
                .map_err(|e| format!("bad ciphertext_b64: {e}"))?;
            let plaintext = client.decrypt(&ciphertext).map_err(|e| e.to_string())?;
            Ok(json!({"ok": true, "plaintext_b64": B64.encode(plaintext)}))
        }
        "snapshot" => {
            let client = client.as_ref().ok_or("client not initialised")?;
            let snapshot = client.snapshot().map_err(|e| e.to_string())?;
            Ok(json!({
                "ok": true,
                "group_id": snapshot.group_id,
                "epoch": snapshot.epoch,
                "members": snapshot.members.iter().map(identity_json).collect::<Vec<_>>(),
            }))
        }
        "info" => Ok(json!({"ok": true, "info": protocol_info()})),
        "quit" => Ok(json!({"ok": true, "quit": true})),
        other => Err(format!("unknown command: {other}")),
    }
}

fn main() {
    let stdin = io::stdin();
    let mut stdout = io::stdout();
    let mut client: Option<MlsClient> = None;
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
            Ok(request) => match handle_command(&mut client, &request) {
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
