//! Host-side OpenMLS reliability assessment: 10,000 authenticated application
//! messages alternating between two clients, with sampled replay and tamper
//! rejection checks. Test-only evaluation binary; prints one JSON evidence
//! object and exits non-zero on any failure. No keys or plaintext are printed.

use serde_json::json;
use ss_mls::MlsClient;
use std::time::Instant;

const TARGET_MESSAGES: usize = 10_000;
const REJECTION_SAMPLE_EVERY: usize = 1_000;

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let started = Instant::now();
    let mut alice = MlsClient::new("#stress-openmls-alice")?;
    let mut bob = MlsClient::new("#stress-openmls-bob")?;
    let bob_key_package = bob.create_key_package()?;
    let start = alice.create_group(&bob_key_package)?;
    let initial_bob = bob.join_group(&start.welcome, alice.identity())?;
    let initial_alice = alice.snapshot()?;

    let mut sent = 0usize;
    let mut decrypted_matched = 0usize;
    let mut failures = 0usize;
    let mut replay_checks = 0usize;
    let mut replay_rejected = 0usize;
    let mut tamper_checks = 0usize;
    let mut tamper_rejected = 0usize;
    let mut payload_bytes_min = usize::MAX;
    let mut payload_bytes_max = 0usize;

    for index in 0..TARGET_MESSAGES {
        let payload_len = 64 + (index % 8) * 64;
        let mut plaintext = format!("ss-10k message {index:05} payload ").into_bytes();
        plaintext.resize(payload_len, b'a' + (index % 26) as u8);
        payload_bytes_min = payload_bytes_min.min(plaintext.len());
        payload_bytes_max = payload_bytes_max.max(plaintext.len());

        let (sender, receiver): (&mut MlsClient, &mut MlsClient) = if index % 2 == 0 {
            (&mut alice, &mut bob)
        } else {
            (&mut bob, &mut alice)
        };

        let ciphertext = match sender.encrypt(&plaintext) {
            Ok(ciphertext) => {
                sent += 1;
                ciphertext
            }
            Err(_) => {
                failures += 1;
                continue;
            }
        };

        match receiver.decrypt(&ciphertext) {
            Ok(decrypted) if decrypted == plaintext => decrypted_matched += 1,
            _ => failures += 1,
        }

        if index % REJECTION_SAMPLE_EVERY == 0 {
            replay_checks += 1;
            if receiver.decrypt(&ciphertext).is_err() {
                replay_rejected += 1;
            } else {
                failures += 1;
            }

            tamper_checks += 1;
            let mut tampered = ciphertext.clone();
            let middle = tampered.len() / 2;
            tampered[middle] ^= 0x01;
            if receiver.decrypt(&tampered).is_err() {
                tamper_rejected += 1;
            } else {
                failures += 1;
            }
        }
    }

    let final_alice = alice.snapshot()?;
    let final_bob = bob.snapshot()?;
    let elapsed = started.elapsed();
    let elapsed_ms = elapsed.as_millis() as u64;
    let messages_per_second = if elapsed.as_secs_f64() > 0.0 {
        (sent as f64 / elapsed.as_secs_f64()).round() as u64
    } else {
        0
    };

    let state_preserved = final_alice.group_id == initial_alice.group_id
        && final_bob.group_id == initial_bob.group_id
        && final_alice.epoch == initial_alice.epoch
        && final_bob.epoch == initial_bob.epoch
        && final_alice.members.len() == 2
        && final_bob.members.len() == 2;

    let passed = failures == 0
        && sent == TARGET_MESSAGES
        && decrypted_matched == TARGET_MESSAGES
        && replay_checks == tamper_checks
        && replay_rejected == replay_checks
        && tamper_rejected == tamper_checks
        && state_preserved;

    let evidence = json!({
        "schema": "secret-squirrel-openmls-10k-reliability-v1",
        "scope": "host protocol-level reliability assessment: two OpenMLS 0.9.2 clients in memory; not network/device delivery",
        "target_messages": TARGET_MESSAGES,
        "messages_sent": sent,
        "messages_decrypted_matched": decrypted_matched,
        "failures": failures,
        "direction": "alternating alice->bob and bob->alice",
        "payload_bytes_min": payload_bytes_min,
        "payload_bytes_max": payload_bytes_max,
        "rejection_samples": {
            "replay_checks": replay_checks,
            "replay_rejected": replay_rejected,
            "tamper_checks": tamper_checks,
            "tamper_rejected": tamper_rejected,
        },
        "elapsed_ms": elapsed_ms,
        "messages_per_second": messages_per_second,
        "state_preserved": state_preserved,
        "final_epoch": final_alice.epoch,
        "result": if passed { "PASS" } else { "FAIL" },
    });

    println!("{}", serde_json::to_string_pretty(&evidence)?);
    if passed {
        Ok(())
    } else {
        Err("10k reliability assessment failed".into())
    }
}
