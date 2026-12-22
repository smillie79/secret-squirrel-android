use ss_mls::{
    inspect_key_package, party_digits, protocol_info, safety_number, verify_key_package_identity,
    MlsClient, PublicIdentity,
};

const CANARY: &str = "SS-PLAINTEXT-CANARY-7f3a9d2e";

#[test]
fn two_clients_establish_group_and_exchange_encrypted_messages() {
    let mut alice = MlsClient::new("#alice").expect("alice identity");
    let mut bob = MlsClient::new("#bob").expect("bob identity");

    let bob_kp = bob.create_key_package().expect("bob key package");
    let inspected = inspect_key_package(&bob_kp).expect("inspect key package");
    assert_eq!(inspected, *bob.identity());
    verify_key_package_identity(&bob_kp, bob.identity()).expect("key package identity");

    let start = alice.create_group(&bob_kp).expect("create group");
    assert!(!start.commit.is_empty());
    assert!(!start.welcome.is_empty());

    let bob_snapshot = bob
        .join_group(&start.welcome, alice.identity())
        .expect("join group");
    let alice_snapshot = alice.snapshot().expect("alice snapshot");
    assert_eq!(alice_snapshot.group_id, bob_snapshot.group_id);
    assert_eq!(alice_snapshot.epoch, bob_snapshot.epoch);
    assert_eq!(alice_snapshot.members.len(), 2);
    assert_eq!(bob_snapshot.members.len(), 2);

    let alice_safety = safety_number(alice.identity(), bob.identity()).expect("safety number");
    let bob_safety = safety_number(bob.identity(), alice.identity()).expect("safety number");
    assert_eq!(alice_safety, bob_safety);
    assert_eq!(alice_safety.len(), 60);
    assert!(alice_safety.chars().all(|c| c.is_ascii_digit()));

    let plaintext = format!("hello bob — {CANARY}");
    let ciphertext = alice.encrypt(plaintext.as_bytes()).expect("encrypt");
    assert!(
        !ciphertext
            .windows(CANARY.len())
            .any(|window| window == CANARY.as_bytes()),
        "ciphertext must not contain plaintext"
    );
    let decrypted = bob.decrypt(&ciphertext).expect("decrypt");
    assert_eq!(decrypted, plaintext.as_bytes());

    let reply = format!("hello alice — {CANARY}");
    let reply_ciphertext = bob.encrypt(reply.as_bytes()).expect("reply encrypt");
    assert!(
        !reply_ciphertext
            .windows(CANARY.len())
            .any(|window| window == CANARY.as_bytes()),
        "reply ciphertext must not contain plaintext"
    );
    let reply_decrypted = alice.decrypt(&reply_ciphertext).expect("reply decrypt");
    assert_eq!(reply_decrypted, reply.as_bytes());
}

#[test]
fn tampered_replayed_and_wrong_group_messages_are_rejected() {
    let mut alice = MlsClient::new("#alice").expect("alice");
    let mut bob = MlsClient::new("#bob").expect("bob");
    let bob_kp = bob.create_key_package().expect("kp");
    let start = alice.create_group(&bob_kp).expect("group");
    bob.join_group(&start.welcome, alice.identity())
        .expect("join");

    let ciphertext = alice.encrypt(b"first message").expect("encrypt");

    let mut tampered = ciphertext.clone();
    let last = tampered.len() - 1;
    tampered[last] ^= 0x01;
    assert!(
        bob.decrypt(&tampered).is_err(),
        "tampered message must fail"
    );

    let decrypted = bob.decrypt(&ciphertext).expect("authentic decrypt");
    assert_eq!(decrypted, b"first message");
    assert!(
        bob.decrypt(&ciphertext).is_err(),
        "replayed message must fail"
    );

    let mut charlie = MlsClient::new("#charlie").expect("charlie");
    let mut dave = MlsClient::new("#dave").expect("dave");
    let dave_kp = dave.create_key_package().expect("dave kp");
    let charlie_group = charlie.create_group(&dave_kp).expect("charlie group");
    dave.join_group(&charlie_group.welcome, charlie.identity())
        .expect("dave join");
    let other_group_message = charlie.encrypt(b"wrong group").expect("charlie encrypt");
    assert!(
        alice.decrypt(&other_group_message).is_err(),
        "wrong-group message must fail"
    );
}

#[test]
fn identity_binding_rejects_mismatched_key_package_and_welcome_sender() {
    let mut alice = MlsClient::new("#alice").expect("alice");
    let bob = MlsClient::new("#bob").expect("bob");
    let bob_kp = bob.create_key_package().expect("kp");

    let wrong = PublicIdentity {
        handle: "#bob".into(),
        fingerprint: "00".repeat(32),
        signature_public_key: vec![0u8; 32],
    };
    assert!(
        verify_key_package_identity(&bob_kp, &wrong).is_err(),
        "mismatched fingerprint must be rejected"
    );

    let start = alice.create_group(&bob_kp).expect("group");
    let mut impostor = MlsClient::new("#impostor").expect("impostor");
    assert!(
        impostor.join_group(&start.welcome, &wrong).is_err(),
        "welcome sender mismatch must be rejected"
    );
}

#[test]
fn group_state_reloads_from_provider_storage_and_continues() {
    let mut alice = MlsClient::new("#alice").expect("alice");
    let mut bob = MlsClient::new("#bob").expect("bob");
    let bob_kp = bob.create_key_package().expect("kp");
    let start = alice.create_group(&bob_kp).expect("group");
    bob.join_group(&start.welcome, alice.identity())
        .expect("join");

    let first = alice.encrypt(b"before reload").expect("encrypt");
    assert_eq!(bob.decrypt(&first).expect("decrypt"), b"before reload");

    let reloaded = bob.reload_group_from_storage().expect("reload bob");
    assert_eq!(reloaded.epoch, 1);
    assert_eq!(reloaded.members.len(), 2);

    let second = alice.encrypt(b"after reload").expect("encrypt");
    assert_eq!(bob.decrypt(&second).expect("decrypt"), b"after reload");
}

#[test]
fn protocol_and_safety_number_reporting_are_deterministic() {
    let info = protocol_info();
    assert!(info.contains("protocol=ss-mls-spike-v1"));
    assert!(info.contains("mls=0.9.2"));
    let a = party_digits(
        "0000000000000000000000000000000000000000000000000000000000000000",
        "#alice",
    )
    .expect("digits");
    let b = party_digits(
        "0000000000000000000000000000000000000000000000000000000000000000",
        "#alice",
    )
    .expect("digits");
    assert_eq!(a, b);
    assert_eq!(a.len(), 30);
}

#[test]
fn both_clients_recover_from_exported_state_after_restart() {
    let mut alice = MlsClient::new("#alice").expect("alice");
    let mut bob = MlsClient::new("#bob").expect("bob");
    let bob_kp = bob.create_key_package().expect("kp");
    let start = alice.create_group(&bob_kp).expect("group");
    bob.join_group(&start.welcome, alice.identity())
        .expect("join");

    let first = alice.encrypt(b"before reboot").expect("encrypt");
    assert_eq!(bob.decrypt(&first).expect("decrypt"), b"before reboot");
    let reply = bob.encrypt(b"bob before reboot").expect("reply");
    assert_eq!(
        alice.decrypt(&reply).expect("decrypt reply"),
        b"bob before reboot"
    );

    let alice_snapshot = alice.snapshot().expect("alice snapshot");
    let bob_snapshot = bob.snapshot().expect("bob snapshot");
    let alice_state = alice.export_state().expect("export alice");
    let bob_state = bob.export_state().expect("export bob");
    assert!(!alice_state.is_empty());
    assert!(!bob_state.is_empty());
    drop(alice);
    drop(bob);

    let mut alice = MlsClient::import_state(&alice_state).expect("import alice");
    let mut bob = MlsClient::import_state(&bob_state).expect("import bob");
    let restored_alice = alice.snapshot().expect("alice restored");
    let restored_bob = bob.snapshot().expect("bob restored");
    assert_eq!(restored_alice.group_id, alice_snapshot.group_id);
    assert_eq!(restored_alice.epoch, alice_snapshot.epoch);
    assert_eq!(restored_bob.group_id, bob_snapshot.group_id);
    assert_eq!(restored_bob.epoch, bob_snapshot.epoch);

    let after = alice
        .encrypt(b"after both reboot")
        .expect("encrypt after reboot");
    assert_eq!(
        bob.decrypt(&after).expect("decrypt after reboot"),
        b"after both reboot"
    );
    let after_reply = bob
        .encrypt(b"reply after reboot")
        .expect("reply after reboot");
    assert_eq!(
        alice
            .decrypt(&after_reply)
            .expect("decrypt reply after reboot"),
        b"reply after reboot"
    );

    assert!(
        bob.decrypt(&after).is_err(),
        "replay must fail after restore"
    );
    let mut tampered = after.clone();
    let last = tampered.len() - 1;
    tampered[last] ^= 0x01;
    assert!(
        bob.decrypt(&tampered).is_err(),
        "tampered message must fail after restore"
    );

    let bad_state = br##"{"schema":"ss-mls-spike-state-v1","handle":"#alice","fingerprint":"00","signature_public_key":"00","group_id":null,"storage":{}}"##;
    assert!(MlsClient::import_state(bad_state).is_err());
}
