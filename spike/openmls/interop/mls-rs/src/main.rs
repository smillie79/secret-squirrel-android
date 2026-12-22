//! Cross-implementation RFC 9420 interoperability check:
//! OpenMLS 0.9.2 (`ss_mls`) <-> mls-rs 0.58.2 with the RustCrypto provider.
//!
//! This is an evaluation-only host binary. It prints one JSON evidence object
//! and exits non-zero if any check fails. No keys or plaintext are printed.

use mls_rs::{
    group::ReceivedMessage,
    identity::{
        basic::{BasicCredential, BasicIdentityProvider},
        SigningIdentity,
    },
    mls_rs_codec::MlsEncode,
    CipherSuite, CipherSuiteProvider, Client, CryptoProvider, MlsMessage,
};
use mls_rs_crypto_rustcrypto::RustCryptoProvider;
use serde_json::json;
use ss_mls::MlsClient;
use std::collections::BTreeMap;
use std::time::{SystemTime, UNIX_EPOCH};

const CIPHERSUITE: CipherSuite = CipherSuite::CURVE25519_AES128;
const ALICE_HANDLE: &str = "#interop-openmls-alice";
const BOB_HANDLE: &str = "#interop-mlsrs-bob";
const CANARY: &[u8] = b"SS-INTEROP-CANARY-7d2a";

fn has_canary(bytes: &[u8]) -> bool {
    bytes.windows(CANARY.len()).any(|window| window == CANARY)
}

fn contains_subslice(haystack: &[u8], needle: &[u8]) -> bool {
    haystack
        .windows(needle.len())
        .any(|window| window == needle)
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut checks: BTreeMap<String, bool> = BTreeMap::new();
    let generated_at_unix = SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs();

    // OpenMLS peer: Alice creates the group.
    let mut alice = MlsClient::new(ALICE_HANDLE)?;
    checks.insert(
        "alice_handle_matches".into(),
        alice.identity().handle == ALICE_HANDLE,
    );

    // mls-rs peer: Bob generates a KeyPackage and will join Alice's group.
    let provider = RustCryptoProvider::default();
    let suite_provider = provider
        .cipher_suite_provider(CIPHERSUITE)
        .ok_or("mls-rs RustCrypto provider lacks the cipher suite")?;
    let (secret_key, public_key) = suite_provider.signature_key_generate()?;
    let credential = BasicCredential::new(BOB_HANDLE.as_bytes().to_vec());
    let signing_identity = SigningIdentity::new(credential.into_credential(), public_key);
    let bob = Client::builder()
        .crypto_provider(provider)
        .identity_provider(BasicIdentityProvider)
        .signing_identity(signing_identity, secret_key, CIPHERSUITE)
        .build();

    let bob_kp_message =
        bob.generate_key_package_message(Default::default(), Default::default(), None)?;
    let bob_kp_raw = bob_kp_message
        .as_key_package()
        .ok_or("mls-rs did not produce a KeyPackage message")?
        .mls_encode_to_vec()?;

    // OpenMLS accepts the mls-rs KeyPackage and adds Bob.
    let start = alice.create_group(&bob_kp_raw)?;
    checks.insert("openmls_accepts_mlsrs_key_package".into(), true);

    // mls-rs consumes the OpenMLS Welcome (which carries the ratchet tree extension).
    let welcome = MlsMessage::from_bytes(&start.welcome)?;
    let (mut bob_group, _new_member_info) = bob.join_group(None, &welcome, None)?;
    checks.insert("mlsrs_accepts_openmls_welcome".into(), true);
    checks.insert(
        "group_id_matches".into(),
        hex::encode(bob_group.group_id()) == start.group_id,
    );
    checks.insert(
        "mlsrs_roster_has_two_members".into(),
        bob_group.roster().members().len() == 2,
    );

    // OpenMLS -> mls-rs application message.
    let first_plaintext = b"openmls to mls-rs: SS-INTEROP-CANARY-7d2a";
    let first_ciphertext = alice.encrypt(first_plaintext)?;
    let first_in = MlsMessage::from_bytes(&first_ciphertext)?;
    let first_received = bob_group.process_incoming_message(first_in)?;
    let first_decrypted = match first_received {
        ReceivedMessage::ApplicationMessage(message) => message.data().to_vec(),
        other => return Err(format!("mls-rs unexpected message: {other:?}").into()),
    };
    checks.insert(
        "openmls_to_mlsrs_decrypts".into(),
        first_decrypted == first_plaintext,
    );
    checks.insert(
        "openmls_ciphertext_hides_plaintext_canary".into(),
        !has_canary(&first_ciphertext)
            && !contains_subslice(&first_ciphertext, b"openmls to mls-rs"),
    );

    // mls-rs -> OpenMLS application message.
    let second_plaintext = b"mls-rs to openmls: SS-INTEROP-CANARY-7d2a";
    let second_out = bob_group.encrypt_application_message(second_plaintext, vec![])?;
    let second_bytes = second_out.to_bytes()?;
    let second_decrypted = alice.decrypt(&second_bytes)?;
    checks.insert(
        "mlsrs_to_openmls_decrypts".into(),
        second_decrypted == second_plaintext,
    );
    checks.insert(
        "mlsrs_ciphertext_hides_plaintext_canary".into(),
        !has_canary(&second_bytes) && !contains_subslice(&second_bytes, b"mls-rs to openmls"),
    );

    // Continue after the cross-implementation reply: OpenMLS -> mls-rs again.
    let third_plaintext = b"openmls follow-up after mls-rs reply: SS-INTEROP-CANARY-7d2a";
    let third_ciphertext = alice.encrypt(third_plaintext)?;
    let third_in = MlsMessage::from_bytes(&third_ciphertext)?;
    let third_received = bob_group.process_incoming_message(third_in)?;
    let third_decrypted = match third_received {
        ReceivedMessage::ApplicationMessage(message) => message.data().to_vec(),
        other => return Err(format!("mls-rs unexpected follow-up message: {other:?}").into()),
    };
    checks.insert(
        "openmls_followup_after_mlsrs_reply_decrypts".into(),
        third_decrypted == third_plaintext,
    );

    // Replay protections on both implementations.
    let replay_openmls = alice.decrypt(&second_bytes).is_err();
    let replay_mlsrs = bob_group
        .process_incoming_message(MlsMessage::from_bytes(&first_ciphertext)?)
        .is_err();
    checks.insert("openmls_rejects_mlsrs_replay".into(), replay_openmls);
    checks.insert("mlsrs_rejects_openmls_replay".into(), replay_mlsrs);

    // OpenMLS still holds the expected group members after interop.
    let snapshot = alice.snapshot()?;
    checks.insert(
        "openmls_snapshot_matches_group".into(),
        snapshot.group_id == start.group_id
            && snapshot.epoch == start.epoch
            && snapshot.members.len() == 2
            && snapshot
                .members
                .iter()
                .any(|member| member.handle == ALICE_HANDLE),
    );
    let passed = checks.values().all(|value| *value);
    let evidence = json!({
        "schema": "secret-squirrel-openmls-cross-impl-interop-v1",
        "generated_at_unix": generated_at_unix,
        "implementations": {
            "a": {
                "name": "OpenMLS",
                "version": "0.9.2",
                "crate": "ss_mls",
                "role": "alice",
                "handle": ALICE_HANDLE,
            },
            "b": {
                "name": "mls-rs",
                "version": "0.58.2",
                "crypto_provider": "mls-rs-crypto-rustcrypto 0.24.0",
                "role": "bob",
                "handle": BOB_HANDLE,
            },
        },
        "ciphersuite": "MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519",
        "checks": checks,
        "result": if passed { "PASS" } else { "FAIL" },
    });
    println!("{}", serde_json::to_string_pretty(&evidence)?);
    if passed {
        Ok(())
    } else {
        Err("one or more interoperability checks failed".into())
    }
}
