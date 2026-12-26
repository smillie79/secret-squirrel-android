//! Radio hop-key derivation from the MLS epoch exporter (0.4.2).
//!
//! Both group members must derive identical purpose-bound bytes without any
//! schedule being sent over the air, the key must change when the epoch
//! changes, and invalid inputs must fail closed.

use ss_mls::MlsClient;

#[test]
fn hop_keys_match_across_members_and_change_with_epoch() {
    let mut alice = MlsClient::new("#alice").unwrap();
    let mut bob = MlsClient::new("#bob").unwrap();
    let mut carol = MlsClient::new("#carol").unwrap();

    let bob_kp = bob.create_key_package().unwrap();
    let start = alice.create_group(&bob_kp).unwrap();
    let gid = start.group_id.clone();
    assert_eq!(bob.process_incoming(&start.welcome).unwrap().kind, "welcome");

    let channel_a = alice.group_hop_key(&gid, "channel", 32).unwrap();
    let channel_b = bob.group_hop_key(&gid, "channel", 32).unwrap();
    assert_eq!(channel_a.len(), 32);
    assert_eq!(channel_a, channel_b);

    let offset_a = alice.group_hop_key(&gid, "offset", 32).unwrap();
    let offset_b = bob.group_hop_key(&gid, "offset", 32).unwrap();
    assert_eq!(offset_a, offset_b);
    assert_ne!(channel_a, offset_a);

    let short_a = alice.group_hop_key(&gid, "channel", 16).unwrap();
    let short_b = bob.group_hop_key(&gid, "channel", 16).unwrap();
    assert_eq!(short_a.len(), 16);
    assert_eq!(short_a, short_b);

    // Adding a member advances the epoch, so the hop key must rotate for everyone.
    let carol_kp = carol.create_key_package().unwrap();
    let change = alice.add_members(&gid, &[carol_kp]).unwrap();
    assert_eq!(bob.process_incoming(&change.commit).unwrap().kind, "commit");
    assert_eq!(carol.process_incoming(&change.welcome).unwrap().kind, "welcome");

    let rotated_a = alice.group_hop_key(&gid, "channel", 32).unwrap();
    let rotated_b = bob.group_hop_key(&gid, "channel", 32).unwrap();
    let rotated_c = carol.group_hop_key(&gid, "channel", 32).unwrap();
    assert_eq!(rotated_a, rotated_b);
    assert_eq!(rotated_b, rotated_c);
    assert_ne!(channel_a, rotated_a);
}

#[test]
fn hop_key_rejects_invalid_purpose_length_and_group() {
    let mut alice = MlsClient::new("#alice").unwrap();
    let bob = MlsClient::new("#bob").unwrap();
    let bob_kp = bob.create_key_package().unwrap();
    let start = alice.create_group(&bob_kp).unwrap();
    let gid = start.group_id.clone();

    assert!(alice.group_hop_key(&gid, "bogus", 32).is_err());
    assert!(alice.group_hop_key(&gid, "", 32).is_err());
    assert!(alice.group_hop_key(&gid, "channel", 15).is_err());
    assert!(alice.group_hop_key(&gid, "channel", 65).is_err());
    assert!(alice.group_hop_key("00000000000000000000000000000000", "channel", 32).is_err());
    assert!(alice.group_hop_key("not-hex", "channel", 32).is_err());
    assert!(alice.group_hop_key(&gid, "channel", 0).is_err());
}
