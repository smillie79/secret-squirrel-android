//! Stage B (0.4.1) storage tests: SQLCipher file persistence, wrong-key
//! rejection, legacy 0.4.0 blob migration and post-migration messaging.

use ss_mls::MlsClient;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

static NEXT_DB: AtomicU64 = AtomicU64::new(0);

struct TempDb {
    path: PathBuf,
}

impl TempDb {
    fn new(name: &str) -> Self {
        let counter = NEXT_DB.fetch_add(1, Ordering::SeqCst);
        let path = std::env::temp_dir().join(format!(
            "ss-mls-test-{}-{name}-{counter}.db",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&path);
        Self { path }
    }

    fn path(&self) -> &str {
        self.path.to_str().expect("utf-8 temp path")
    }

    fn exists(&self) -> bool {
        self.path.exists()
    }
}

impl Drop for TempDb {
    fn drop(&mut self) {
        let path = self.path.to_string_lossy().to_string();
        for suffix in ["", "-journal", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{path}{suffix}"));
        }
    }
}

fn key(seed: u8) -> [u8; 32] {
    [seed; 32]
}

fn fixture(name: &str) -> Vec<u8> {
    let path = Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("tests/fixtures")
        .join(name);
    std::fs::read(&path).unwrap_or_else(|e| panic!("read {}: {e}", path.display()))
}

const MIGRATED_GROUP: &str = "3901848a85c8696592b510da79cd0df0";

#[test]
fn file_database_survives_restart_and_rejects_wrong_key() {
    let alice_db = TempDb::new("alice");
    let bob_db = TempDb::new("bob");
    let alice_key = key(0x11);
    let bob_key = key(0x22);

    let mut alice = MlsClient::create_db(alice_db.path(), &alice_key, "#alice").unwrap();
    let mut bob = MlsClient::create_db(bob_db.path(), &bob_key, "#bob").unwrap();
    let bob_kp = bob.create_key_package().unwrap();
    let start = alice.create_group(&bob_kp).unwrap();
    bob.join_group(&start.welcome, alice.identity()).unwrap();

    let first = alice.encrypt(b"before restart").unwrap();
    assert_eq!(bob.decrypt(&first).unwrap(), b"before restart");
    let reply = bob.encrypt(b"bob before restart").unwrap();
    assert_eq!(alice.decrypt(&reply).unwrap(), b"bob before restart");

    let group_id = start.group_id.clone();
    let alice_fp = alice.identity().fingerprint.clone();
    let bob_fp = bob.identity().fingerprint.clone();
    drop(alice);
    drop(bob);

    // Wrong key fails closed and leaves the database untouched.
    assert!(MlsClient::open_db(alice_db.path(), &key(0x99)).is_err());
    // Missing database fails closed.
    let missing = TempDb::new("missing");
    assert!(MlsClient::open_db(missing.path(), &alice_key).is_err());
    // Creating over an existing database is rejected.
    assert!(MlsClient::create_db(alice_db.path(), &alice_key, "#alice").is_err());

    let mut alice = MlsClient::open_db(alice_db.path(), &alice_key).unwrap();
    let mut bob = MlsClient::open_db(bob_db.path(), &bob_key).unwrap();
    assert_eq!(alice.identity().fingerprint, alice_fp);
    assert_eq!(bob.identity().fingerprint, bob_fp);
    assert_eq!(alice.snapshot().unwrap().group_id, group_id);
    assert_eq!(bob.snapshot().unwrap().group_id, group_id);
    assert_eq!(alice.snapshot().unwrap().epoch, 1);
    assert_eq!(bob.snapshot().unwrap().members.len(), 2);

    // Ratchets continue across the restart in both directions.
    let second = alice.encrypt(b"after restart").unwrap();
    assert_eq!(bob.decrypt(&second).unwrap(), b"after restart");
    let second_reply = bob.encrypt(b"reply after restart").unwrap();
    assert_eq!(alice.decrypt(&second_reply).unwrap(), b"reply after restart");
    assert!(
        bob.decrypt(&second).is_err(),
        "replay must still fail after restart"
    );
    // The database file must not contain the database key or handle in plaintext.
    let raw = std::fs::read(alice_db.path()).unwrap();
    assert!(!raw.windows(alice_key.len()).any(|window| window == alice_key));
    assert!(!raw.windows(b"#alice".len()).any(|window| window == b"#alice"));
}

#[test]
fn file_database_keeps_two_groups_across_restart() {
    let alice_db = TempDb::new("alice-two");
    let bob_db = TempDb::new("bob-two");
    let carol_db = TempDb::new("carol-two");
    let mut alice = MlsClient::create_db(alice_db.path(), &key(1), "#alice").unwrap();
    let mut bob = MlsClient::create_db(bob_db.path(), &key(2), "#bob").unwrap();
    let mut carol = MlsClient::create_db(carol_db.path(), &key(3), "#carol").unwrap();

    let bob_kp = bob.create_key_package().unwrap();
    let carol_kp = carol.create_key_package().unwrap();
    let team = alice.create_group_multi(&[bob_kp, carol_kp]).unwrap();
    bob.process_incoming(&team.welcome).unwrap();
    carol.process_incoming(&team.welcome).unwrap();

    let bob_kp2 = bob.create_key_package().unwrap();
    let pair = alice.create_group(&bob_kp2).unwrap();
    bob.process_incoming(&pair.welcome).unwrap();
    assert_eq!(alice.list_groups().len(), 2);

    drop(alice);
    let mut alice = MlsClient::open_db(alice_db.path(), &key(1)).unwrap();
    assert_eq!(alice.list_groups().len(), 2);

    let team_message = alice.encrypt_for(&team.group_id, b"team after restart").unwrap();
    assert_eq!(
        bob.process_incoming(&team_message).unwrap().plaintext,
        b"team after restart"
    );
    assert_eq!(
        carol.process_incoming(&team_message).unwrap().plaintext,
        b"team after restart"
    );

    let pair_message = alice.encrypt_for(&pair.group_id, b"pair after restart").unwrap();
    assert_eq!(
        bob.process_incoming(&pair_message).unwrap().plaintext,
        b"pair after restart"
    );
    assert!(
        carol.process_incoming(&pair_message).is_err(),
        "carol must not decrypt the 1:1 group"
    );
}

#[test]
fn legacy_040_blob_migrates_and_conversation_continues() {
    let alice_db = TempDb::new("legacy-alice");
    let bob_db = TempDb::new("legacy-bob");
    let carol_db = TempDb::new("legacy-carol");

    let mut alice = MlsClient::migrate_legacy(
        alice_db.path(),
        &key(0x31),
        &fixture("legacy-v2-alice.json"),
    )
    .unwrap();
    let mut bob = MlsClient::migrate_legacy(
        bob_db.path(),
        &key(0x32),
        &fixture("legacy-v2-bob.json"),
    )
    .unwrap();
    let mut carol = MlsClient::migrate_legacy(
        carol_db.path(),
        &key(0x33),
        &fixture("legacy-v2-carol.json"),
    )
    .unwrap();

    assert_eq!(alice.identity().handle, "#alice");
    assert_eq!(bob.identity().handle, "#bob");
    assert_eq!(carol.identity().handle, "#carol");

    let alice_groups = alice.list_groups();
    assert_eq!(alice_groups.len(), 1);
    assert_eq!(alice_groups[0].group_id, MIGRATED_GROUP);
    assert_eq!(alice_groups[0].epoch, 1);
    assert_eq!(alice_groups[0].members.len(), 3);
    assert_eq!(alice.snapshot().unwrap().group_id, MIGRATED_GROUP);
    assert_eq!(bob.list_groups()[0].members.len(), 3);
    assert_eq!(carol.list_groups()[0].members.len(), 3);
    assert_eq!(alice.list_groups()[0].members, bob.list_groups()[0].members);

    // The migrated ratchets continue for every participant.
    let from_alice = alice
        .encrypt_for(MIGRATED_GROUP, b"post-migration from alice")
        .unwrap();
    assert_eq!(
        bob.process_incoming(&from_alice).unwrap().plaintext,
        b"post-migration from alice"
    );
    assert_eq!(
        carol.process_incoming(&from_alice).unwrap().plaintext,
        b"post-migration from alice"
    );
    let from_bob = bob
        .encrypt_for(MIGRATED_GROUP, b"post-migration from bob")
        .unwrap();
    assert_eq!(
        alice.process_incoming(&from_bob).unwrap().plaintext,
        b"post-migration from bob"
    );
    assert_eq!(
        carol.process_incoming(&from_bob).unwrap().plaintext,
        b"post-migration from bob"
    );

    // Migrated databases reopen through the ordinary SQLCipher path.
    drop(alice);
    drop(bob);
    drop(carol);
    let mut alice = MlsClient::open_db(alice_db.path(), &key(0x31)).unwrap();
    let mut bob = MlsClient::open_db(bob_db.path(), &key(0x32)).unwrap();
    let next = alice
        .encrypt_for(MIGRATED_GROUP, b"after migrated restart")
        .unwrap();
    assert_eq!(
        bob.process_incoming(&next).unwrap().plaintext,
        b"after migrated restart"
    );

    // A second migration into the same (now existing) path is refused.
    assert!(MlsClient::migrate_legacy(
        alice_db.path(),
        &key(0x31),
        &fixture("legacy-v2-alice.json")
    )
    .is_err());
}

#[test]
fn failed_migration_leaves_no_partial_database_and_fails_closed() {
    let db = TempDb::new("legacy-bad");
    let mut blob: serde_json::Value =
        serde_json::from_slice(&fixture("legacy-v2-alice.json")).unwrap();
    // Corrupt the stored MLS tree row so verification after import must fail.
    let storage = blob["storage"].as_object_mut().unwrap();
    let tree_key = storage
        .keys()
        .find(|key| {
            use base64::Engine as _;
            let raw = base64::engine::general_purpose::STANDARD.decode(key).unwrap();
            raw.starts_with(b"Tree")
        })
        .cloned()
        .expect("tree row");
    storage.insert(tree_key, "bm90LWpzb24=".into()); // "not-json"
    let bad_blob = serde_json::to_vec(&blob).unwrap();

    assert!(MlsClient::migrate_legacy(db.path(), &key(0x44), &bad_blob).is_err());
    assert!(!db.exists(), "failed migration must delete the partial database");
    assert!(!Path::new(&format!("{}-journal", db.path())).exists());

    // The untouched legacy blob still migrates once repaired.
    let good_blob = fixture("legacy-v2-alice.json");
    let migrated = MlsClient::migrate_legacy(db.path(), &key(0x44), &good_blob).unwrap();
    assert_eq!(migrated.list_groups().len(), 1);
}
