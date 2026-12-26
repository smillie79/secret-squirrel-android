//! Stage A (0.4.0) multi-group tests: multi-member groups, add/remove/leave,
//! ownership/unknown-group guards, multi-group export/import and legacy v1 import.

use ss_mls::MlsClient;

#[test]
fn three_member_group_messages_and_membership_changes() {
    let mut alice = MlsClient::new("#alice").unwrap();
    let mut bob = MlsClient::new("#bob").unwrap();
    let mut carol = MlsClient::new("#carol").unwrap();
    let mut dave = MlsClient::new("#dave").unwrap();

    let bob_kp = bob.create_key_package().unwrap();
    let carol_kp = carol.create_key_package().unwrap();
    let dave_kp = dave.create_key_package().unwrap();

    let start = alice.create_group_multi(&[bob_kp, carol_kp]).unwrap();
    let gid = start.group_id.clone();
    assert_eq!(alice.list_groups().len(), 1);

    // Bob and Carol join via the Welcome.
    let bob_welcome = bob.process_incoming(&start.welcome).unwrap();
    assert_eq!(bob_welcome.kind, "welcome");
    assert_eq!(bob_welcome.group_id, gid);
    let carol_welcome = carol.process_incoming(&start.welcome).unwrap();
    assert_eq!(carol_welcome.kind, "welcome");
    assert_eq!(bob.snapshot_group(&gid).unwrap().members.len(), 3);
    assert_eq!(carol.snapshot_group(&gid).unwrap().members.len(), 3);

    // Group message from Alice.
    let ct = alice.encrypt_for(&gid, b"hello team").unwrap();
    for member in [&mut bob, &mut carol] {
        let r = member.process_incoming(&ct).unwrap();
        assert_eq!(r.kind, "application");
        assert_eq!(r.plaintext, b"hello team");
    }

    // Add Dave: Commit to existing members, Welcome to Dave.
    let change = alice.add_members(&gid, &[dave_kp]).unwrap();
    assert!(!change.welcome.is_empty());
    assert_eq!(bob.process_incoming(&change.commit).unwrap().kind, "commit");
    assert_eq!(carol.process_incoming(&change.commit).unwrap().kind, "commit");
    let dave_welcome = dave.process_incoming(&change.welcome).unwrap();
    assert_eq!(dave_welcome.kind, "welcome");
    assert_eq!(dave_welcome.group_id, gid);
    assert_eq!(alice.snapshot_group(&gid).unwrap().members.len(), 4);
    assert_eq!(bob.snapshot_group(&gid).unwrap().members.len(), 4);

    // Message from Bob reaches Alice, Carol and Dave at the new epoch.
    let ct2 = bob.encrypt_for(&gid, b"welcome dave").unwrap();
    for member in [&mut alice, &mut carol, &mut dave] {
        let r = member.process_incoming(&ct2).unwrap();
        assert_eq!(r.kind, "application");
        assert_eq!(r.plaintext, b"welcome dave");
    }

    // Remove Dave (owner only).
    let dave_fp = dave.identity().fingerprint.clone();
    let rm = alice.remove_member(&gid, &dave_fp).unwrap();
    assert_eq!(bob.process_incoming(&rm.commit).unwrap().kind, "commit");
    assert_eq!(carol.process_incoming(&rm.commit).unwrap().kind, "commit");
    assert_eq!(bob.snapshot_group(&gid).unwrap().members.len(), 3);

    // After removal Dave cannot decrypt new-epoch messages.
    let ct3 = alice.encrypt_for(&gid, b"after remove").unwrap();
    assert_eq!(bob.process_incoming(&ct3).unwrap().plaintext, b"after remove");
    assert_eq!(carol.process_incoming(&ct3).unwrap().plaintext, b"after remove");
    assert!(dave.process_incoming(&ct3).is_err());

    // Bob leaves: OpenMLS returns a Remove proposal; the owner (Alice) commits it.
    let leave = bob.leave_group(&gid).unwrap();
    assert_eq!(bob.list_groups().len(), 0);
    assert_eq!(alice.process_incoming(&leave.commit).unwrap().kind, "proposal");
    assert_eq!(carol.process_incoming(&leave.commit).unwrap().kind, "proposal");
    let committed = alice.commit_pending(&gid).unwrap();
    assert_eq!(carol.process_incoming(&committed.commit).unwrap().kind, "commit");
    let remaining = alice.snapshot_group(&gid).unwrap();
    assert_eq!(remaining.members.len(), 2);
    let ct4 = alice.encrypt_for(&gid, b"last two").unwrap();
    assert_eq!(carol.process_incoming(&ct4).unwrap().plaintext, b"last two");
}

#[test]
fn authenticated_sender_is_returned_and_removed_member_cannot_decrypt() {
    let mut alice = MlsClient::new("#alice").unwrap();
    let mut bob = MlsClient::new("#bob").unwrap();
    let mut carol = MlsClient::new("#carol").unwrap();
    let bob_fp = bob.identity().fingerprint.clone();
    let carol_fp = carol.identity().fingerprint.clone();
    let start = alice
        .create_group_multi(&[
            bob.create_key_package().unwrap(),
            carol.create_key_package().unwrap(),
        ])
        .unwrap();
    let gid = start.group_id.clone();

    let bob_welcome = bob.process_incoming(&start.welcome).unwrap();
    assert_eq!(bob_welcome.sender_handle, "#alice");
    assert_eq!(bob_welcome.sender_fingerprint, alice.identity().fingerprint);
    carol.process_incoming(&start.welcome).unwrap();

    let bob_msg = bob.encrypt_for(&gid, b"from bob").unwrap();
    let alice_seen = alice.process_incoming(&bob_msg).unwrap();
    assert_eq!(alice_seen.sender_handle, "#bob");
    assert_eq!(alice_seen.sender_fingerprint, bob_fp);

    let rm = alice.remove_member(&gid, &carol_fp).unwrap();
    let bob_commit = bob.process_incoming(&rm.commit).unwrap();
    assert_eq!(bob_commit.kind, "commit");
    assert_eq!(bob_commit.sender_handle, "#alice");
    // The removed member processes the Commit and loses access to the new epoch.
    let carol_commit = carol.process_incoming(&rm.commit).unwrap();
    assert_eq!(carol_commit.kind, "commit");
    assert_eq!(carol_commit.sender_handle, "#alice");
    assert_eq!(bob.snapshot_group(&gid).unwrap().members.len(), 2);
    let next = bob.encrypt_for(&gid, b"after remove").unwrap();
    assert!(carol.process_incoming(&next).is_err());
    assert_eq!(alice.process_incoming(&next).unwrap().sender_handle, "#bob");

    // Local state can be dropped without sending any protocol message.
    bob.drop_group(&gid).unwrap();
    assert!(bob.snapshot_group(&gid).is_err());
}

#[test]
fn ownership_and_unknown_group_guards() {
    let mut alice = MlsClient::new("#alice").unwrap();
    let mut bob = MlsClient::new("#bob").unwrap();
    let mut carol = MlsClient::new("#carol").unwrap();
    let mut dave = MlsClient::new("#dave").unwrap();

    let bob_kp = bob.create_key_package().unwrap();
    let carol_kp = carol.create_key_package().unwrap();
    let dave_kp = dave.create_key_package().unwrap();
    let start = alice.create_group_multi(&[bob_kp, carol_kp]).unwrap();
    let gid = start.group_id.clone();
    bob.process_incoming(&start.welcome).unwrap();
    carol.process_incoming(&start.welcome).unwrap();

    // A non-owner cannot add or remove members.
    assert!(bob.add_members(&gid, &[dave_kp]).is_err());
    let alice_fp = alice.identity().fingerprint.clone();
    assert!(bob.remove_member(&gid, &alice_fp).is_err());

    // Unknown group ids are rejected.
    assert!(alice.snapshot_group("deadbeef").is_err());
    assert!(alice.encrypt_for("deadbeef", b"x").is_err());
    assert!(alice.add_members("deadbeef", &[]).is_err());

    // A group is capped at MAX_MEMBERS (16): adding members past the cap fails.
    let mut extra_packages = Vec::new();
    let mut extras = Vec::new();
    for i in 0..14 {
        let mut client = MlsClient::new(&format!("#extra{i}")).unwrap();
        extra_packages.push(client.create_key_package().unwrap());
        extras.push(client);
    }
    // 3 existing members + 13 new = 16 (allowed); the 14th new member would exceed 16.
    let allowed = alice.add_members(&gid, &extra_packages[..13]).unwrap();
    assert!(!allowed.commit.is_empty());
    let mut bob = bob;
    bob.process_incoming(&allowed.commit).unwrap();
    assert!(alice.add_members(&gid, &extra_packages[13..]).is_err());
}

#[test]
fn multi_group_export_import_roundtrip() {
    let mut alice = MlsClient::new("#alice").unwrap();
    let mut bob = MlsClient::new("#bob").unwrap();
    let mut carol = MlsClient::new("#carol").unwrap();

    let bob_kp = bob.create_key_package().unwrap();
    let carol_kp = carol.create_key_package().unwrap();
    let group = alice.create_group_multi(&[bob_kp, carol_kp]).unwrap();
    bob.process_incoming(&group.welcome).unwrap();
    carol.process_incoming(&group.welcome).unwrap();

    // Second group: legacy 1:1 create_group with Bob.
    let bob_kp2 = bob.create_key_package().unwrap();
    let pair = alice.create_group(&bob_kp2).unwrap();
    bob.process_incoming(&pair.welcome).unwrap();
    assert_eq!(alice.list_groups().len(), 2);

    let blob = alice.export_state().unwrap();
    let mut restored = MlsClient::import_state(&blob).unwrap();
    assert_eq!(restored.list_groups().len(), 2);

    // The restored client still encrypts for the multi-member group.
    let ct = restored.encrypt_for(&group.group_id, b"after import").unwrap();
    let r = bob.process_incoming(&ct).unwrap();
    assert_eq!(r.plaintext, b"after import");

    // Legacy primary snapshot still resolves (the last created group).
    assert_eq!(restored.snapshot().unwrap().group_id, pair.group_id);
}

#[test]
fn legacy_v1_state_still_imports() {
    let mut alice = MlsClient::new("#alice").unwrap();
    let mut bob = MlsClient::new("#bob").unwrap();
    let bob_kp = bob.create_key_package().unwrap();
    let start = alice.create_group(&bob_kp).unwrap();
    bob.process_incoming(&start.welcome).unwrap();

    // Rewrite the v2 export into the legacy v1 shape (single group_id, no groups list).
    let v2: serde_json::Value = serde_json::from_slice(&alice.export_state().unwrap()).unwrap();
    let mut v1 = v2.clone();
    let obj = v1.as_object_mut().unwrap();
    obj.insert(
        "schema".into(),
        serde_json::Value::String("ss-mls-spike-state-v1".into()),
    );
    obj.insert(
        "group_id".into(),
        serde_json::Value::String(start.group_id.clone()),
    );
    obj.remove("groups");
    obj.remove("primary");
    obj.remove("contact_to_group");
    obj.remove("group_owners");
    let v1_blob = serde_json::to_vec(&v1).unwrap();

    let mut restored = MlsClient::import_state(&v1_blob).unwrap();
    assert_eq!(restored.list_groups().len(), 1);
    assert_eq!(restored.snapshot().unwrap().group_id, start.group_id);
    let ct = restored.encrypt(b"legacy path still works").unwrap();
    let r = bob.process_incoming(&ct).unwrap();
    assert_eq!(r.plaintext, b"legacy path still works");
}

#[test]
fn new_private_chat_replaces_old_direct_group() {
    let mut alice = MlsClient::new("#alice").unwrap();
    let mut bob = MlsClient::new("#bob").unwrap();
    let start1 = alice
        .create_group(&bob.create_key_package().unwrap())
        .unwrap();
    bob.process_incoming(&start1.welcome).unwrap();
    assert_eq!(bob.list_groups().len(), 1);
    assert_eq!(bob.list_groups()[0].group_id, start1.group_id);

    alice.drop_group(&start1.group_id).unwrap();
    let start2 = alice
        .create_group(&bob.create_key_package().unwrap())
        .unwrap();
    assert_ne!(start1.group_id, start2.group_id);
    let joined = bob.process_incoming(&start2.welcome).unwrap();
    assert_eq!(joined.kind, "welcome");
    assert_eq!(joined.group_id, start2.group_id);
    assert_eq!(bob.list_groups().len(), 1);
    assert_eq!(bob.list_groups()[0].group_id, start2.group_id);
    let ct = alice.encrypt_for(&start2.group_id, b"newest").unwrap();
    assert_eq!(bob.process_incoming(&ct).unwrap().plaintext, b"newest");
}

#[test]
fn new_private_chat_replaces_old_direct_group_at_chat_limit() {
    let mut bob = MlsClient::new("#bob").unwrap();
    let mut peers = Vec::new();
    for i in 0..8 {
        let mut peer = MlsClient::new(&format!("#peer{i}")).unwrap();
        let start = peer
            .create_group(&bob.create_key_package().unwrap())
            .unwrap();
        bob.process_incoming(&start.welcome).unwrap();
        peers.push((peer, start.group_id));
    }
    assert_eq!(bob.list_groups().len(), 8);
    let (mut first, old_gid) = peers.remove(0);
    first.drop_group(&old_gid).unwrap();
    let fresh = first
        .create_group(&bob.create_key_package().unwrap())
        .unwrap();
    let joined = bob.process_incoming(&fresh.welcome).unwrap();
    assert_eq!(joined.kind, "welcome");
    assert_eq!(bob.list_groups().len(), 8);
    assert!(bob.list_groups().iter().all(|group| group.group_id != old_gid));
    assert!(bob
        .list_groups()
        .iter()
        .any(|group| group.group_id == fresh.group_id));
}
