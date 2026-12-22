//! Native probe for the OpenMLS evaluation spike.
//!
//! Runs entirely on synthetic in-memory identities and plaintext. It prints only
//! pass/fail results and public protocol metadata; it never prints keys, message
//! plaintext or ciphertext bytes.

use ss_mls::{
    inspect_key_package, protocol_info, safety_number, verify_key_package_identity, MlsClient,
    PublicIdentity,
};
use std::process::ExitCode;

const CANARY: &str = "SS-PLAINTEXT-CANARY-probe-4c1f";

fn canary_absent(bytes: &[u8]) -> bool {
    !bytes
        .windows(CANARY.len())
        .any(|window| window == CANARY.as_bytes())
}

fn run() -> Result<bool, Box<dyn std::error::Error>> {
    let mut alice = MlsClient::new("#probe-alice")?;
    let mut bob = MlsClient::new("#probe-bob")?;
    let bob_kp = bob.create_key_package()?;

    let inspected = inspect_key_package(&bob_kp)?;
    let key_package_identity_matches = inspected == *bob.identity();
    let identity_binding_passes = verify_key_package_identity(&bob_kp, bob.identity()).is_ok();
    let wrong_identity = PublicIdentity {
        handle: "#probe-bob".into(),
        fingerprint: "00".repeat(32),
        signature_public_key: vec![0u8; 32],
    };
    let identity_mismatch_rejected = verify_key_package_identity(&bob_kp, &wrong_identity).is_err();

    let start = alice.create_group(&bob_kp)?;
    let bob_snapshot = bob.join_group(&start.welcome, alice.identity())?;
    let alice_snapshot = alice.snapshot()?;
    let group_established = alice_snapshot.group_id == bob_snapshot.group_id
        && alice_snapshot.members.len() == 2
        && bob_snapshot.members.len() == 2;
    let epochs_match = alice_snapshot.epoch == bob_snapshot.epoch;

    let alice_safety = safety_number(alice.identity(), bob.identity())?;
    let bob_safety = safety_number(bob.identity(), alice.identity())?;
    let safety_numbers_equal = alice_safety == bob_safety
        && alice_safety.len() == 60
        && alice_safety.chars().all(|c| c.is_ascii_digit());

    let message = format!("probe application message {CANARY}");
    let ciphertext = alice.encrypt(message.as_bytes())?;
    let ciphertext_contains_no_plaintext = canary_absent(&ciphertext);
    let decrypted = bob.decrypt(&ciphertext)?;
    let alice_to_bob = decrypted == message.as_bytes();

    let reply = format!("probe reply {CANARY}");
    let reply_ciphertext = bob.encrypt(reply.as_bytes())?;
    let reply_ciphertext_contains_no_plaintext = canary_absent(&reply_ciphertext);
    let reply_decrypted = alice.decrypt(&reply_ciphertext)?;
    let bob_to_alice = reply_decrypted == reply.as_bytes();

    let mut tampered = ciphertext.clone();
    let last = tampered.len() - 1;
    tampered[last] ^= 0x01;
    let tamper_rejected = bob.decrypt(&tampered).is_err();
    let replay_rejected = bob.decrypt(&ciphertext).is_err();

    let mut charlie = MlsClient::new("#probe-charlie")?;
    let mut dave = MlsClient::new("#probe-dave")?;
    let dave_kp = dave.create_key_package()?;
    let charlie_group = charlie.create_group(&dave_kp)?;
    dave.join_group(&charlie_group.welcome, charlie.identity())?;
    let other_group_message = charlie.encrypt(b"wrong group message")?;
    let wrong_group_rejected = alice.decrypt(&other_group_message).is_err();

    let reloaded = bob.reload_group_from_storage()?;
    let state_reload = reloaded.epoch == bob_snapshot.epoch && reloaded.members.len() == 2;
    let after_reload = alice.encrypt(b"after reload")?;
    let after_reload_decrypts = bob.decrypt(&after_reload)? == b"after reload";

    let checks = [
        ("key_package_identity_matches", key_package_identity_matches),
        ("identity_binding_passes", identity_binding_passes),
        ("identity_mismatch_rejected", identity_mismatch_rejected),
        ("group_established", group_established),
        ("epochs_match", epochs_match),
        ("safety_numbers_equal", safety_numbers_equal),
        ("alice_to_bob_decrypts", alice_to_bob),
        ("bob_to_alice_decrypts", bob_to_alice),
        (
            "ciphertext_contains_no_plaintext",
            ciphertext_contains_no_plaintext,
        ),
        (
            "reply_ciphertext_contains_no_plaintext",
            reply_ciphertext_contains_no_plaintext,
        ),
        ("tamper_rejected", tamper_rejected),
        ("replay_rejected", replay_rejected),
        ("wrong_group_rejected", wrong_group_rejected),
        (
            "state_reload_continues",
            state_reload && after_reload_decrypts,
        ),
    ];

    let all_pass = checks.iter().all(|(_, ok)| *ok);
    println!(
        "{{\"protocol\":\"ss-mls-spike-v1\",\"info\":{:?},\"checks\":{{{}}},\"result\":{:?}}}",
        protocol_info(),
        checks
            .iter()
            .map(|(name, ok)| format!("\"{name}\":{ok}"))
            .collect::<Vec<_>>()
            .join(","),
        if all_pass { "PASS" } else { "FAIL" }
    );
    Ok(all_pass)
}

fn main() -> ExitCode {
    match run() {
        Ok(true) => ExitCode::SUCCESS,
        Ok(false) => ExitCode::from(1),
        Err(error) => {
            eprintln!("probe error: {error}");
            ExitCode::from(1)
        }
    }
}
