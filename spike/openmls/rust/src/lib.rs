//! OpenMLS (RFC 9420) evaluation spike for Secret Squirrel 0.3.0.
//!
//! This crate is a standalone spike. It is not a dependency of `app/build.gradle`
//! and must not be described as production E2EE until the ADR-0001 gates pass.
//! OpenMLS provides the MLS protocol and cryptographic operations; this crate only
//! adapts its public API to the small surface Secret Squirrel needs for evaluation.
//!
//! Stage B (0.4.1): MLS state lives in a Rust-owned SQLCipher (SQLite) database
//! through `openmls_sqlite_storage`. Every mutating entry point runs inside one
//! `BEGIN IMMEDIATE … COMMIT` transaction, so a process kill mid-ratchet rolls
//! back instead of desynchronising the group. The legacy JSON blob export is kept
//! only for the one-shot 0.4.0 migration and for tests.

use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine as _;
use openmls::prelude::{tls_codec::*, *};
use openmls_basic_credential::SignatureKeyPair;
use openmls_rust_crypto::RustCrypto;
use openmls_sqlite_storage::{Codec, SqliteStorageProvider};
use openmls_traits::storage::CURRENT_VERSION as STORAGE_VERSION;
use openmls_traits::OpenMlsProvider;
use rusqlite::{params, Connection, OptionalExtension};
use sha2::{Digest, Sha256, Sha512};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::Path;
use std::time::Duration;
use thiserror::Error;

pub mod ffi;

uniffi::setup_scaffolding!();

/// Cipher suite fixed for the spike: the RFC 9420 mandatory-to-implement suite.
pub const CIPHERSUITE: Ciphersuite = Ciphersuite::MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519;

const PROTOCOL_LABEL: &str = "ss-mls-spike-v1";
const STATE_SCHEMA_V1: &str = "ss-mls-spike-state-v1";
const STATE_SCHEMA_V2: &str = "ss-mls-spike-state-v2";
const STATE_SCHEMA_SQLITE: &str = "ss-mls-spike-state-v3";
const MAX_GROUPS: usize = 32;
/// How many places late a message may arrive and still open. Messages carried by hand
/// can turn up days after newer ones. Only the keys of messages that have not arrived
/// yet are kept, and each is deleted as soon as it is used.
const LATE_MESSAGE_TOLERANCE: u32 = 64;
const MAX_FORWARD_DISTANCE: u32 = 1000;
const MAX_MEMBERS: usize = 16;
const MAX_INPUT_BYTES: usize = 256 * 1024;
const MAX_PLAINTEXT_BYTES: usize = 64 * 1024;
const MAX_STATE_BYTES: usize = 8 * 1024 * 1024;
// Payload sizes are hidden in 512-byte blocks (one-word replies and ordinary
// paragraphs share the same ciphertext size). OpenMLS padding is wire-transparent:
// older receivers strip any all-zero padding regardless of their own setting.
const MLS_PADDING_BYTES: usize = 512;
const SAFETY_VERSION: u8 = 1;
const SAFETY_ITERATIONS: usize = 5200;
const DB_KEY_BYTES: usize = 32;
const BUSY_TIMEOUT_SECONDS: u64 = 5;

#[derive(Debug, Error)]
pub enum SpikeError {
    #[error("MLS operation failed: {0}")]
    Mls(String),
    #[error("TLS codec failed: {0}")]
    Codec(String),
    #[error("invalid state: {0}")]
    State(String),
    #[error("identity binding rejected: {0}")]
    Identity(String),
    #[error("invalid input: {0}")]
    Input(String),
    #[error("input exceeds {0} byte limit")]
    TooLarge(usize),
    #[error("storage error: {0}")]
    Storage(String),
}

fn mls_err(error: impl std::fmt::Display) -> SpikeError {
    SpikeError::Mls(error.to_string())
}

fn codec_err(error: impl std::fmt::Display) -> SpikeError {
    SpikeError::Codec(error.to_string())
}

fn db_err(error: impl std::fmt::Display) -> SpikeError {
    SpikeError::Storage(error.to_string())
}

/// Public identity metadata that can be shown to a user or compared with a saved contact.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PublicIdentity {
    pub handle: String,
    /// Lower-case SHA-256 hex of the MLS signature public key.
    pub fingerprint: String,
    pub signature_public_key: Vec<u8>,
}

impl PublicIdentity {
    fn from_credential(handle: String, signature_public_key: Vec<u8>) -> Self {
        let fingerprint = hex::encode(Sha256::digest(&signature_public_key));
        Self {
            handle,
            fingerprint,
            signature_public_key,
        }
    }
}

#[derive(Clone, Debug)]
pub struct GroupStart {
    pub commit: Vec<u8>,
    pub welcome: Vec<u8>,
    pub group_id: String,
    pub epoch: u64,
}

#[derive(Clone, Debug)]
pub struct GroupSnapshot {
    pub group_id: String,
    pub epoch: u64,
    pub members: Vec<PublicIdentity>,
}

/// Legacy (0.4.0 and earlier) plaintext state snapshot.
///
/// It is accepted only as the one-shot migration input and emitted by
/// `export_state` for tests and migration tooling. New persistence never writes
/// it: MLS state lives in the SQLCipher database instead.
#[derive(serde::Serialize, serde::Deserialize)]
struct PersistedState {
    schema: String,
    handle: String,
    fingerprint: String,
    signature_public_key: String,
    /// Legacy v1 single group id (hex). Absent in v2.
    #[serde(default)]
    group_id: Option<String>,
    /// v2: every group id (hex) held by this identity.
    #[serde(default)]
    groups: Vec<String>,
    /// v2: the primary (legacy single-group API) group id.
    #[serde(default)]
    primary: Option<String>,
    /// v2: lower-case handle -> 1:1 pair group id (hex).
    #[serde(default)]
    contact_to_group: BTreeMap<String, String>,
    /// v2: group id (hex) -> creator fingerprint (owner).
    #[serde(default)]
    group_owners: BTreeMap<String, String>,
    /// Base64 of the old MemoryStorage key -> base64 of its JSON value.
    storage: BTreeMap<String, String>,
}

/// Metadata mirrored in `ss_mls_meta` alongside the OpenMLS tables.
struct StoredMeta {
    handle: String,
    fingerprint: String,
    signature_public_key: String,
    groups: Vec<String>,
    primary: Option<String>,
    contact_to_group: BTreeMap<String, String>,
    group_owners: BTreeMap<String, String>,
}

/// serde_json is the codec for both keys and values in the SQLCipher store.
///
/// This matches the old MemoryStorage serialisation byte-for-byte, which lets
/// the one-shot migration move legacy provider rows without naming any of
/// OpenMLS' crate-private entity types.
#[derive(Default)]
struct JsonCodec;

impl Codec for JsonCodec {
    type Error = serde_json::Error;

    fn to_vec<T: serde::Serialize>(value: &T) -> Result<Vec<u8>, Self::Error> {
        serde_json::to_vec(value)
    }

    fn from_slice<T: serde::de::DeserializeOwned>(slice: &[u8]) -> Result<T, Self::Error> {
        serde_json::from_slice(slice)
    }
}

/// OpenMLS provider composing the Rust crypto/random provider with the SQLCipher
/// `StorageProvider` over the engine's single connection.
struct SqliteProvider<'a> {
    crypto: &'a RustCrypto,
    storage: SqliteStorageProvider<JsonCodec, &'a Connection>,
}

impl<'a> SqliteProvider<'a> {
    fn new(conn: &'a Connection, crypto: &'a RustCrypto) -> Self {
        Self {
            crypto,
            storage: SqliteStorageProvider::new(conn),
        }
    }
}

impl<'a> OpenMlsProvider for SqliteProvider<'a> {
    type CryptoProvider = RustCrypto;
    type RandProvider = RustCrypto;
    type StorageProvider = SqliteStorageProvider<JsonCodec, &'a Connection>;

    fn storage(&self) -> &Self::StorageProvider {
        &self.storage
    }

    fn crypto(&self) -> &Self::CryptoProvider {
        self.crypto
    }

    fn rand(&self) -> &Self::RandProvider {
        self.crypto
    }
}

/// One client identity and its MLS groups (one per conversation).
///
/// Keys and group state remain inside OpenMLS / the SQLCipher provider. Callers
/// receive only public identities, serialized KeyPackages, MLS wire messages and
/// plaintext from authenticated application messages.
pub struct MlsClient {
    conn: Connection,
    crypto: RustCrypto,
    signer: SignatureKeyPair,
    credential_with_key: CredentialWithKey,
    identity: PublicIdentity,
    groups: HashMap<Vec<u8>, MlsGroup>,
    /// Legacy primary group (the one used by the single-group API).
    primary: Option<Vec<u8>>,
    /// 1:1 pair lookup: lowercase handle -> group id (pair groups only).
    contact_to_group: HashMap<String, Vec<u8>>,
    /// group id -> creator fingerprint (owner; only the owner commits in 0.4.0).
    group_owners: HashMap<Vec<u8>, String>,
    /// Set if a rollback could not be reconciled with storage.
    poisoned: Option<String>,
}

/// Result of a membership-changing commit (add, remove, leave).
#[derive(Clone, Debug)]
pub struct MembershipChange {
    pub group_id: String,
    pub epoch: u64,
    pub commit: Vec<u8>,
    pub welcome: Vec<u8>,
}

/// The message being opened, kept until the app has saved it.
#[derive(serde::Serialize, serde::Deserialize)]
struct OpenedMessage {
    print: String,
    group_id: String,
    epoch: u64,
    kind: String,
    plaintext: Vec<u8>,
    sender_handle: String,
    sender_fingerprint: String,
}

/// Result of processing one incoming MLS message.
#[derive(Clone, Debug)]
pub struct ProcessResult {
    pub group_id: String,
    pub epoch: u64,
    /// "application" | "commit" | "proposal" | "welcome" | "own" | "other"
    pub kind: String,
    pub plaintext: Vec<u8>,
    /// Handle authenticated by the MLS leaf credential for this message.
    pub sender_handle: String,
    /// MLS signature-key fingerprint of the authenticated sender leaf.
    pub sender_fingerprint: String,
}

/// Sender the transport claims for an incoming envelope (already lowercased).
struct ExpectedSender {
    handle: String,
    fingerprint: String,
}

impl ExpectedSender {
    fn check(
        &self,
        handle: &str,
        fingerprint: &str,
        fingerprint_required: bool,
    ) -> Result<(), SpikeError> {
        let handle_ok = !handle.trim().is_empty() && handle.trim().to_lowercase() == self.handle;
        let fingerprint_ok = if self.fingerprint.is_empty() {
            !fingerprint_required
        } else {
            fingerprint.to_lowercase() == self.fingerprint
        };
        if handle_ok && fingerprint_ok {
            Ok(())
        } else {
            Err(SpikeError::Identity("authenticated sender mismatch".into()))
        }
    }
}

fn group_id_bytes(group_id_hex: &str) -> Result<Vec<u8>, SpikeError> {
    let trimmed = group_id_hex.trim();
    if trimmed.is_empty() || trimmed.len() > 64 {
        return Err(SpikeError::Input("invalid group id".into()));
    }
    hex::decode(trimmed).map_err(|e| SpikeError::Input(format!("bad group id: {e}")))
}

fn validate_handle(handle: &str) -> Result<&str, SpikeError> {
    let handle = handle.trim();
    if handle.is_empty() || handle.len() > 64 {
        return Err(SpikeError::Input("handle must be 1..=64 bytes".into()));
    }
    Ok(handle)
}

fn group_config() -> MlsGroupCreateConfig {
    MlsGroupCreateConfig::builder()
        .sender_ratchet_configuration(ratchet_config())
        .ciphersuite(CIPHERSUITE)
        .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
        .padding_size(MLS_PADDING_BYTES)
        .use_ratchet_tree_extension(true)
        .build()
}

fn ratchet_config() -> SenderRatchetConfiguration {
    SenderRatchetConfiguration::new(LATE_MESSAGE_TOLERANCE, MAX_FORWARD_DISTANCE)
}

fn join_config() -> MlsGroupJoinConfig {
    MlsGroupJoinConfig::builder()
        .sender_ratchet_configuration(ratchet_config())
        .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
        .padding_size(MLS_PADDING_BYTES)
        .use_ratchet_tree_extension(true)
        .build()
}

fn open_connection(path: Option<&str>, key: Option<&[u8]>) -> Result<Connection, SpikeError> {
    let conn = match path {
        Some(path) => Connection::open(path).map_err(db_err)?,
        None => Connection::open_in_memory().map_err(db_err)?,
    };
    conn.busy_timeout(Duration::from_secs(BUSY_TIMEOUT_SECONDS))
        .map_err(db_err)?;
    if let Some(key) = key {
        if key.len() != DB_KEY_BYTES {
            return Err(SpikeError::Input(format!(
                "database key must be {DB_KEY_BYTES} bytes"
            )));
        }
        // SQLCipher raw key: 64 hex characters inside x'...' skips the KDF.
        conn.execute_batch(&format!("PRAGMA key = \"x'{}'\";", hex::encode(key)))
            .map_err(db_err)?;
        // Any page read now fails if the key is wrong.
        let count: i64 = conn
            .query_row("SELECT count(*) FROM sqlite_master", [], |row| row.get(0))
            .map_err(|error| SpikeError::State(format!("database key rejected: {error}")))?;
        let _ = count;
    }
    conn.execute_batch("PRAGMA foreign_keys = OFF;")
        .map_err(db_err)?;
    Ok(conn)
}

fn run_migrations(conn: &mut Connection) -> Result<(), SpikeError> {
    let mut provider = SqliteStorageProvider::<JsonCodec, &mut Connection>::new(conn);
    provider
        .run_migrations()
        .map_err(|error| SpikeError::Storage(format!("OpenMLS migrations failed: {error}")))?;
    conn.execute_batch(
        "CREATE TABLE IF NOT EXISTS ss_mls_meta (
            key TEXT PRIMARY KEY,
            value BLOB NOT NULL
        );",
    )
    .map_err(db_err)?;
    Ok(())
}

fn remove_db_files(path: &str) {
    for suffix in ["", "-journal", "-wal", "-shm"] {
        let candidate = format!("{path}{suffix}");
        let _ = std::fs::remove_file(candidate);
    }
}

fn ensure_fresh_db_path(path: &str) -> Result<(), SpikeError> {
    let target = Path::new(path);
    if target.exists() {
        let len = target.metadata().map(|m| m.len()).unwrap_or(0);
        if len > 0 {
            return Err(SpikeError::State(
                "target MLS database file already exists".into(),
            ));
        }
        remove_db_files(path);
    } else {
        // Sidecars without the main file are leftovers from a failed attempt.
        for suffix in ["-journal", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{path}{suffix}"));
        }
    }
    Ok(())
}

impl MlsClient {
    /// Create a fresh synthetic identity backed by an in-memory SQLCipher schema.
    /// Used by tests and the legacy FFI constructor; file persistence uses
    /// [`MlsClient::create_db`] / [`MlsClient::open_db`].
    pub fn new(handle: &str) -> Result<Self, SpikeError> {
        let handle = validate_handle(handle)?;
        let mut conn = Connection::open_in_memory().map_err(db_err)?;
        conn.busy_timeout(Duration::from_secs(BUSY_TIMEOUT_SECONDS))
            .map_err(db_err)?;
        run_migrations(&mut conn)?;
        Self::bootstrap_new(conn, handle)
    }

    /// Create a brand-new 0.4.1 engine in a SQLCipher database file.
    pub fn create_db(path: &str, key: &[u8], handle: &str) -> Result<Self, SpikeError> {
        let handle = validate_handle(handle)?;
        if key.len() != DB_KEY_BYTES {
            return Err(SpikeError::Input(format!(
                "database key must be {DB_KEY_BYTES} bytes"
            )));
        }
        ensure_fresh_db_path(path)?;
        let mut conn = match open_connection(Some(path), Some(key)) {
            Ok(conn) => conn,
            Err(error) => {
                remove_db_files(path);
                return Err(error);
            }
        };
        if let Err(error) = run_migrations(&mut conn) {
            drop(conn);
            remove_db_files(path);
            return Err(error);
        }
        match Self::bootstrap_new(conn, handle) {
            Ok(client) => Ok(client),
            Err(error) => {
                remove_db_files(path);
                Err(error)
            }
        }
    }

    /// Open an existing SQLCipher-backed MLS engine. Fails closed when the file
    /// is missing, the key is wrong, or the database holds no identity.
    pub fn open_db(path: &str, key: &[u8]) -> Result<Self, SpikeError> {
        let target = Path::new(path);
        if !target.is_file() || target.metadata().map(|m| m.len()).unwrap_or(0) == 0 {
            return Err(SpikeError::State(
                "MLS database file is missing or empty".into(),
            ));
        }
        let mut conn = open_connection(Some(path), Some(key))?;
        run_migrations(&mut conn)?;
        Self::load_existing(conn)
    }

    /// One-shot migration of a legacy `export_state` blob into a new SQLCipher
    /// database file. The destination must not exist. On any failure the partial
    /// database is removed and the legacy blob is untouched.
    pub fn migrate_legacy(path: &str, key: &[u8], legacy_state: &[u8]) -> Result<Self, SpikeError> {
        if key.len() != DB_KEY_BYTES {
            return Err(SpikeError::Input(format!(
                "database key must be {DB_KEY_BYTES} bytes"
            )));
        }
        let persisted = parse_legacy_state(legacy_state)?;
        ensure_fresh_db_path(path)?;
        let mut conn = match open_connection(Some(path), Some(key)) {
            Ok(conn) => conn,
            Err(error) => {
                remove_db_files(path);
                return Err(error);
            }
        };
        if let Err(error) = run_migrations(&mut conn) {
            drop(conn);
            remove_db_files(path);
            return Err(error);
        }
        match Self::migrate_into_conn(conn, &persisted) {
            Ok(client) => Ok(client),
            Err(error) => {
                remove_db_files(path);
                Err(error)
            }
        }
    }

    /// Legacy `import_state`: migrate a v1/v2 blob into an in-memory engine.
    pub fn import_state(bytes: &[u8]) -> Result<Self, SpikeError> {
        let persisted = parse_legacy_state(bytes)?;
        let mut conn = Connection::open_in_memory().map_err(db_err)?;
        conn.busy_timeout(Duration::from_secs(BUSY_TIMEOUT_SECONDS))
            .map_err(db_err)?;
        run_migrations(&mut conn)?;
        Self::migrate_into_conn(conn, &persisted)
    }

    fn bootstrap_new(conn: Connection, handle: &str) -> Result<Self, SpikeError> {
        let crypto = RustCrypto::default();
        conn.execute_batch("BEGIN IMMEDIATE").map_err(db_err)?;
        let built = (|| -> Result<(SignatureKeyPair, CredentialWithKey, PublicIdentity), SpikeError> {
            let provider = SqliteProvider::new(&conn, &crypto);
            let signer =
                SignatureKeyPair::new(CIPHERSUITE.signature_algorithm()).map_err(mls_err)?;
            signer.store(provider.storage()).map_err(mls_err)?;
            let signature_public_key = signer.to_public_vec();
            let credential = BasicCredential::new(handle.as_bytes().to_vec());
            let credential_with_key = CredentialWithKey {
                credential: credential.into(),
                signature_key: signature_public_key.clone().into(),
            };
            let identity =
                PublicIdentity::from_credential(handle.to_string(), signature_public_key);
            Ok((signer, credential_with_key, identity))
        })();
        let (signer, credential_with_key, identity) = match built {
            Ok(values) => values,
            Err(error) => {
                let _ = conn.execute_batch("ROLLBACK");
                return Err(error);
            }
        };
        let client = Self {
            conn,
            crypto,
            signer,
            credential_with_key,
            identity,
            groups: HashMap::new(),
            primary: None,
            contact_to_group: HashMap::new(),
            group_owners: HashMap::new(),
            poisoned: None,
        };
        if let Err(error) = client.persist_meta() {
            let _ = client.rollback_tx();
            return Err(error);
        }
        if let Err(error) = client.commit_tx() {
            let _ = client.rollback_tx();
            return Err(error);
        }
        Ok(client)
    }

    fn load_existing(conn: Connection) -> Result<Self, SpikeError> {
        let meta = read_meta(&conn)?.ok_or_else(|| {
            SpikeError::State("MLS database has no identity metadata".into())
        })?;
        let handle = validate_handle(&meta.handle)?.to_string();
        let signature_public_key = hex::decode(&meta.signature_public_key)
            .map_err(|error| SpikeError::State(format!("bad signature key: {error}")))?;
        let identity =
            PublicIdentity::from_credential(handle.clone(), signature_public_key.clone());
        if identity.fingerprint != meta.fingerprint {
            return Err(SpikeError::Identity(
                "persisted identity fingerprint does not match its signature key".into(),
            ));
        }
        let crypto = RustCrypto::default();
        let mut group_ids: Vec<String> = meta.groups.clone();
        group_ids.sort();
        group_ids.dedup();
        let mut groups: HashMap<Vec<u8>, MlsGroup> = HashMap::new();
        let signer = {
            let provider = SqliteProvider::new(&conn, &crypto);
            let signer = SignatureKeyPair::read(
                provider.storage(),
                &signature_public_key,
                CIPHERSUITE.signature_algorithm(),
            )
            .ok_or_else(|| {
                SpikeError::State("signing key missing from MLS database".into())
            })?;
            for group_id_hex in &group_ids {
                let gid = group_id_bytes(group_id_hex)?;
                let group_id = GroupId::from_slice(&gid);
                let mut group = MlsGroup::load(provider.storage(), &group_id)
                    .map_err(mls_err)?
                    .ok_or_else(|| {
                        SpikeError::State(format!(
                            "group {group_id_hex} missing from MLS database"
                        ))
                    })?;
                // Chats made by an older version keep the setting they were created with.
                if group.configuration().sender_ratchet_configuration() != &ratchet_config() {
                    group
                        .set_configuration(provider.storage(), &join_config())
                        .map_err(mls_err)?;
                }
                if group.members().count() > MAX_MEMBERS {
                    return Err(SpikeError::Input(format!(
                        "a group can have at most {MAX_MEMBERS} members"
                    )));
                }
                groups.insert(gid, group);
            }
            signer
        };
        let primary = match &meta.primary {
            Some(hex_id) => {
                let gid = group_id_bytes(hex_id)?;
                if !groups.contains_key(&gid) {
                    return Err(SpikeError::State(
                        "primary group missing from MLS database".into(),
                    ));
                }
                Some(gid)
            }
            None => None,
        };
        let mut contact_to_group: HashMap<String, Vec<u8>> = HashMap::new();
        for (handle, hex_id) in &meta.contact_to_group {
            contact_to_group.insert(handle.clone(), group_id_bytes(hex_id)?);
        }
        let mut group_owners: HashMap<Vec<u8>, String> = HashMap::new();
        for (hex_id, fingerprint) in &meta.group_owners {
            group_owners.insert(group_id_bytes(hex_id)?, fingerprint.clone());
        }
        // Defaults for legacy or partial metadata.
        for (gid, group) in &groups {
            group_owners
                .entry(gid.clone())
                .or_insert_with(|| identity.fingerprint.clone());
            let snapshot = snapshot_of(group);
            if snapshot.members.len() == 2 {
                if let Some(other) = snapshot
                    .members
                    .iter()
                    .find(|member| member.fingerprint != identity.fingerprint)
                {
                    contact_to_group
                        .entry(other.handle.to_lowercase())
                        .or_insert_with(|| gid.clone());
                }
            }
        }
        let credential = BasicCredential::new(handle.as_bytes().to_vec());
        let credential_with_key = CredentialWithKey {
            credential: credential.into(),
            signature_key: signature_public_key.into(),
        };
        Ok(Self {
            conn,
            crypto,
            signer,
            credential_with_key,
            identity,
            groups,
            primary,
            contact_to_group,
            group_owners,
            poisoned: None,
        })
    }

    fn migrate_into_conn(conn: Connection, persisted: &PersistedState) -> Result<Self, SpikeError> {
        let legacy = LegacyIdentity::from_persisted(persisted)?;
        conn.execute_batch("BEGIN IMMEDIATE").map_err(db_err)?;
        let imported = (|| -> Result<(), SpikeError> {
            import_legacy_storage(&conn, &legacy, &persisted.storage)?;
            write_meta_rows(&conn, &legacy.meta)?;
            Ok(())
        })();
        if let Err(error) = imported {
            let _ = conn.execute_batch("ROLLBACK");
            return Err(error);
        }
        if let Err(error) = conn.execute_batch("COMMIT").map_err(db_err) {
            let _ = conn.execute_batch("ROLLBACK");
            return Err(error);
        }
        let client = Self::load_existing(conn)?;
        // The legacy metadata may have omitted defaults; persist the normalised copy.
        let mut client = client;
        client.with_mutation(|_| Ok(()))?;
        Ok(client)
    }

    fn ensure_healthy(&self) -> Result<(), SpikeError> {
        if let Some(reason) = &self.poisoned {
            Err(SpikeError::State(format!(
                "MLS engine is in a failed state: {reason}"
            )))
        } else {
            Ok(())
        }
    }

    fn begin_tx(&self) -> Result<(), SpikeError> {
        self.conn.execute_batch("BEGIN IMMEDIATE").map_err(db_err)
    }

    fn commit_tx(&self) -> Result<(), SpikeError> {
        self.conn.execute_batch("COMMIT").map_err(db_err)
    }

    fn rollback_tx(&self) -> Result<(), SpikeError> {
        self.conn.execute_batch("ROLLBACK").map_err(db_err)
    }

    /// Run one mutating entry point inside a single immediate transaction.
    /// Any error rolls the database back and reloads the in-memory group handles
    /// from storage, so a failed operation (including a kill mid-ratchet) can
    /// never leave memory and storage at different epochs.
    fn with_mutation<T>(
        &mut self,
        f: impl FnOnce(&mut Self) -> Result<T, SpikeError>,
    ) -> Result<T, SpikeError> {
        self.ensure_healthy()?;
        self.begin_tx()?;
        match f(self) {
            Ok(value) => {
                if let Err(error) = self.persist_meta() {
                    let _ = self.rollback_tx();
                    self.reload_after_rollback();
                    return Err(error);
                }
                match self.commit_tx() {
                    Ok(()) => Ok(value),
                    Err(error) => {
                        let _ = self.rollback_tx();
                        self.reload_after_rollback();
                        Err(error)
                    }
                }
            }
            Err(error) => {
                let _ = self.rollback_tx();
                self.reload_after_rollback();
                Err(error)
            }
        }
    }

    fn reload_after_rollback(&mut self) {
        if let Err(error) = self.reload_from_storage() {
            self.poisoned = Some(format!("reload after rollback failed: {error}"));
        }
    }

    fn reload_from_storage(&mut self) -> Result<(), SpikeError> {
        let meta = read_meta(&self.conn)?.ok_or_else(|| {
            SpikeError::State("MLS database has no identity metadata".into())
        })?;
        let mut group_ids = meta.groups.clone();
        group_ids.sort();
        group_ids.dedup();
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let mut groups = HashMap::new();
        for group_id_hex in &group_ids {
            let gid = group_id_bytes(group_id_hex)?;
            let group_id = GroupId::from_slice(&gid);
            let group = MlsGroup::load(provider.storage(), &group_id)
                .map_err(mls_err)?
                .ok_or_else(|| {
                    SpikeError::State(format!(
                        "group {group_id_hex} missing from MLS database"
                    ))
                })?;
            groups.insert(gid, group);
        }
        drop(provider);
        let primary = match &meta.primary {
            Some(hex_id) => Some(group_id_bytes(hex_id)?),
            None => None,
        };
        let mut contact_to_group = HashMap::new();
        for (handle, hex_id) in &meta.contact_to_group {
            contact_to_group.insert(handle.clone(), group_id_bytes(hex_id)?);
        }
        let mut group_owners = HashMap::new();
        for (hex_id, fingerprint) in &meta.group_owners {
            group_owners.insert(group_id_bytes(hex_id)?, fingerprint.clone());
        }
        self.groups = groups;
        self.primary = primary;
        self.contact_to_group = contact_to_group;
        self.group_owners = group_owners;
        Ok(())
    }

    fn persist_meta(&self) -> Result<(), SpikeError> {
        let mut groups: Vec<String> = self.groups.keys().map(hex::encode).collect();
        groups.sort();
        let contact_to_group: BTreeMap<String, String> = self
            .contact_to_group
            .iter()
            .map(|(handle, gid)| (handle.clone(), hex::encode(gid)))
            .collect();
        let group_owners: BTreeMap<String, String> = self
            .group_owners
            .iter()
            .map(|(gid, fingerprint)| (hex::encode(gid), fingerprint.clone()))
            .collect();
        let meta = StoredMeta {
            handle: self.identity.handle.clone(),
            fingerprint: self.identity.fingerprint.clone(),
            signature_public_key: hex::encode(&self.identity.signature_public_key),
            groups,
            primary: self.primary.as_ref().map(hex::encode),
            contact_to_group,
            group_owners,
        };
        write_meta_rows(&self.conn, &meta)
    }

    pub fn identity(&self) -> &PublicIdentity {
        &self.identity
    }

    /// Publish one one-time KeyPackage for another member to add.
    pub fn create_key_package(&self) -> Result<Vec<u8>, SpikeError> {
        self.ensure_healthy()?;
        self.begin_tx()?;
        let result = self.create_key_package_inner();
        match result {
            Ok(value) => match self.commit_tx() {
                Ok(()) => Ok(value),
                Err(error) => {
                    let _ = self.rollback_tx();
                    Err(error)
                }
            },
            Err(error) => {
                let _ = self.rollback_tx();
                Err(error)
            }
        }
    }

    fn create_key_package_inner(&self) -> Result<Vec<u8>, SpikeError> {
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let bundle = KeyPackage::builder()
            .build(
                CIPHERSUITE,
                &provider,
                &self.signer,
                self.credential_with_key.clone(),
            )
            .map_err(mls_err)?;
        bundle
            .key_package()
            .tls_serialize_detached()
            .map_err(codec_err)
    }

    fn require_owner(&self, gid: &[u8]) -> Result<(), SpikeError> {
        match self.group_owners.get(gid) {
            Some(fingerprint) if fingerprint == &self.identity.fingerprint => Ok(()),
            Some(_) => Err(SpikeError::State(
                "only the group creator can change members in this version".into(),
            )),
            None => Err(SpikeError::State("unknown group".into())),
        }
    }

    /// Legacy single-group API: create a two-party group and add the peer identified
    /// by its KeyPackage. The new group becomes the primary group.
    pub fn create_group(&mut self, peer_key_package: &[u8]) -> Result<GroupStart, SpikeError> {
        self.with_mutation(|client| client.create_group_inner(peer_key_package))
    }

    fn create_group_inner(&mut self, peer_key_package: &[u8]) -> Result<GroupStart, SpikeError> {
        if 1 + 1 > MAX_MEMBERS {
            return Err(SpikeError::Input("group too large".into()));
        }
        if self.groups.len() >= MAX_GROUPS {
            return Err(SpikeError::State(format!(
                "at most {MAX_GROUPS} encrypted chats per identity"
            )));
        }
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let peer_key_package = parse_key_package(&provider, peer_key_package)?;
        let peer = leaf_identity(peer_key_package.leaf_node());
        let mut group = MlsGroup::new(
            &provider,
            &self.signer,
            &group_config(),
            self.credential_with_key.clone(),
        )
        .map_err(mls_err)?;
        let (commit_out, welcome_out, _group_info) = group
            .add_members(
                &provider,
                &self.signer,
                std::slice::from_ref(&peer_key_package),
            )
            .map_err(mls_err)?;
        group.merge_pending_commit(&provider).map_err(mls_err)?;
        let result = GroupStart {
            commit: commit_out.to_bytes().map_err(mls_err)?,
            welcome: welcome_out.to_bytes().map_err(mls_err)?,
            group_id: hex::encode(group.group_id().as_slice()),
            epoch: group.epoch().as_u64(),
        };
        let gid = group.group_id().as_slice().to_vec();
        self.groups.insert(gid.clone(), group);
        self.primary = Some(gid.clone());
        self.contact_to_group.insert(peer.handle.to_lowercase(), gid.clone());
        self.group_owners.insert(gid, self.identity.fingerprint.clone());
        Ok(result)
    }

    /// Multi-party group: create a group with all peers in peer_key_packages.
    pub fn create_group_multi(
        &mut self,
        peer_key_packages: &[Vec<u8>],
    ) -> Result<GroupStart, SpikeError> {
        self.with_mutation(|client| client.create_group_multi_inner(peer_key_packages))
    }

    fn create_group_multi_inner(
        &mut self,
        peer_key_packages: &[Vec<u8>],
    ) -> Result<GroupStart, SpikeError> {
        if peer_key_packages.is_empty() {
            return Err(SpikeError::Input("at least one member is required".into()));
        }
        if 1 + peer_key_packages.len() > MAX_MEMBERS {
            return Err(SpikeError::Input(format!(
                "a group can have at most {MAX_MEMBERS} members"
            )));
        }
        if self.groups.len() >= MAX_GROUPS {
            return Err(SpikeError::State(format!(
                "at most {MAX_GROUPS} encrypted chats per identity"
            )));
        }
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let mut key_packages = Vec::with_capacity(peer_key_packages.len());
        for bytes in peer_key_packages {
            key_packages.push(parse_key_package(&provider, bytes)?);
        }
        let mut group = MlsGroup::new(
            &provider,
            &self.signer,
            &group_config(),
            self.credential_with_key.clone(),
        )
        .map_err(mls_err)?;
        let (commit_out, welcome_out, _group_info) = group
            .add_members(&provider, &self.signer, &key_packages)
            .map_err(mls_err)?;
        group.merge_pending_commit(&provider).map_err(mls_err)?;
        let gid = group.group_id().as_slice().to_vec();
        let result = GroupStart {
            commit: commit_out.to_bytes().map_err(mls_err)?,
            welcome: welcome_out.to_bytes().map_err(mls_err)?,
            group_id: hex::encode(&gid),
            epoch: group.epoch().as_u64(),
        };
        if key_packages.len() == 1 {
            let peer = leaf_identity(key_packages[0].leaf_node());
            self.contact_to_group.insert(peer.handle.to_lowercase(), gid.clone());
        }
        self.groups.insert(gid.clone(), group);
        if self.primary.is_none() {
            self.primary = Some(gid.clone());
        }
        self.group_owners.insert(gid, self.identity.fingerprint.clone());
        Ok(result)
    }

    /// Legacy single-group API: join from a Welcome, requiring the Welcome sender to
    /// match the expected peer identity and fingerprint.
    pub fn join_group(
        &mut self,
        welcome_bytes: &[u8],
        expected_peer: &PublicIdentity,
    ) -> Result<GroupSnapshot, SpikeError> {
        self.with_mutation(|client| client.join_group_inner(welcome_bytes, expected_peer))
    }

    fn join_group_inner(
        &mut self,
        welcome_bytes: &[u8],
        expected_peer: &PublicIdentity,
    ) -> Result<GroupSnapshot, SpikeError> {
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let group = self.welcome_into_group(welcome_bytes, Some(expected_peer))?;
        let snapshot = snapshot_of(&group);
        let gid = group.group_id().as_slice().to_vec();
        drop(provider);
        self.groups.insert(gid.clone(), group);
        self.primary = Some(gid.clone());
        self.group_owners.insert(gid.clone(), expected_peer.fingerprint.clone());
        self.contact_to_group.insert(expected_peer.handle.to_lowercase(), gid);
        Ok(snapshot)
    }

    fn welcome_into_group(
        &self,
        welcome_bytes: &[u8],
        expected_peer: Option<&PublicIdentity>,
    ) -> Result<MlsGroup, SpikeError> {
        if self.groups.len() >= MAX_GROUPS {
            return Err(SpikeError::State(format!(
                "at most {MAX_GROUPS} encrypted chats per identity"
            )));
        }
        check_input_size(welcome_bytes)?;
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let message = MlsMessageIn::tls_deserialize_exact(welcome_bytes).map_err(codec_err)?;
        let welcome = match message.extract() {
            MlsMessageBodyIn::Welcome(welcome) => welcome,
            _ => return Err(SpikeError::Input("MLS message is not a Welcome".into())),
        };
        let staged = StagedWelcome::new_from_welcome(&provider, &join_config(), welcome, None)
            .map_err(mls_err)?;
        let sender = staged.welcome_sender().map_err(mls_err)?;
        if let Some(expected) = expected_peer {
            verify_leaf_identity(sender, expected)?;
        }
        staged.into_group(&provider).map_err(mls_err)
    }

    /// Add members to an existing group (owner only). Returns the Commit for existing
    /// members and the Welcome for the new member(s).
    pub fn add_members(
        &mut self,
        group_id_hex: &str,
        peer_key_packages: &[Vec<u8>],
    ) -> Result<MembershipChange, SpikeError> {
        self.with_mutation(|client| client.add_members_inner(group_id_hex, peer_key_packages))
    }

    fn add_members_inner(
        &mut self,
        group_id_hex: &str,
        peer_key_packages: &[Vec<u8>],
    ) -> Result<MembershipChange, SpikeError> {
        if peer_key_packages.is_empty() {
            return Err(SpikeError::Input("at least one member is required".into()));
        }
        let gid = group_id_bytes(group_id_hex)?;
        self.require_owner(&gid)?;
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let mut key_packages = Vec::with_capacity(peer_key_packages.len());
        for bytes in peer_key_packages {
            key_packages.push(parse_key_package(&provider, bytes)?);
        }
        let group = self
            .groups
            .get_mut(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        if group.pending_commit().is_some() {
            return Err(SpikeError::State(
                "a commit is already pending for this group".into(),
            ));
        }
        if group.members().count() + key_packages.len() > MAX_MEMBERS {
            return Err(SpikeError::Input(format!(
                "a group can have at most {MAX_MEMBERS} members"
            )));
        }
        let (commit_out, welcome_out, _group_info) = group
            .add_members(&provider, &self.signer, &key_packages)
            .map_err(mls_err)?;
        group.merge_pending_commit(&provider).map_err(mls_err)?;
        Ok(MembershipChange {
            group_id: hex::encode(&gid),
            epoch: group.epoch().as_u64(),
            commit: commit_out.to_bytes().map_err(mls_err)?,
            welcome: welcome_out.to_bytes().map_err(mls_err)?,
        })
    }

    /// Remove a member by fingerprint (owner only).
    pub fn remove_member(
        &mut self,
        group_id_hex: &str,
        member_fingerprint: &str,
    ) -> Result<MembershipChange, SpikeError> {
        self.with_mutation(|client| client.remove_member_inner(group_id_hex, member_fingerprint))
    }

    fn remove_member_inner(
        &mut self,
        group_id_hex: &str,
        member_fingerprint: &str,
    ) -> Result<MembershipChange, SpikeError> {
        let gid = group_id_bytes(group_id_hex)?;
        self.require_owner(&gid)?;
        let fingerprint = member_fingerprint.trim().to_ascii_lowercase();
        if fingerprint == self.identity.fingerprint {
            return Err(SpikeError::Input(
                "use leave_group to leave the group".into(),
            ));
        }
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let group = self
            .groups
            .get_mut(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        if group.pending_commit().is_some() {
            return Err(SpikeError::State(
                "a commit is already pending for this group".into(),
            ));
        }
        let leaf = group
            .members()
            .find(|member| leaf_identity_from_member(member).fingerprint == fingerprint)
            .map(|member| member.index)
            .ok_or_else(|| SpikeError::State("member not in group".into()))?;
        let (commit_out, _welcome, _group_info) = group
            .remove_members(&provider, &self.signer, &[leaf])
            .map_err(mls_err)?;
        group.merge_pending_commit(&provider).map_err(mls_err)?;
        Ok(MembershipChange {
            group_id: hex::encode(&gid),
            epoch: group.epoch().as_u64(),
            commit: commit_out.to_bytes().map_err(mls_err)?,
            welcome: Vec::new(),
        })
    }

    /// Owner only: commit any proposals received since the last commit (for
    /// example a member's Remove proposal from leave_group()). Returns the Commit
    /// to send to the remaining members.
    pub fn commit_pending(&mut self, group_id_hex: &str) -> Result<MembershipChange, SpikeError> {
        self.with_mutation(|client| client.commit_pending_inner(group_id_hex))
    }

    fn commit_pending_inner(&mut self, group_id_hex: &str) -> Result<MembershipChange, SpikeError> {
        let gid = group_id_bytes(group_id_hex)?;
        self.require_owner(&gid)?;
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let group = self
            .groups
            .get_mut(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        if group.pending_commit().is_some() {
            return Err(SpikeError::State(
                "a commit is already pending for this group".into(),
            ));
        }
        if group.pending_proposals().next().is_none() {
            return Err(SpikeError::State("no pending proposals".into()));
        }
        let bundle = group
            .commit_builder()
            .load_psks(provider.storage())
            .map_err(mls_err)?
            .build(provider.rand(), provider.crypto(), &self.signer, |_| true)
            .map_err(mls_err)?
            .stage_commit(&provider)
            .map_err(mls_err)?;
        let welcome: Vec<u8> = match bundle.to_welcome_msg() {
            Some(message) => message.to_bytes().map_err(mls_err)?,
            None => Vec::new(),
        };
        let (commit_out, _welcome_msg, _group_info) = bundle.into_contents();
        group.merge_pending_commit(&provider).map_err(mls_err)?;
        Ok(MembershipChange {
            group_id: hex::encode(&gid),
            epoch: group.epoch().as_u64(),
            commit: commit_out.to_bytes().map_err(mls_err)?,
            welcome,
        })
    }

    /// Leave a group (any member). The returned Commit is sent to the remaining
    /// members; this client drops the group afterwards.
    pub fn leave_group(&mut self, group_id_hex: &str) -> Result<MembershipChange, SpikeError> {
        self.with_mutation(|client| client.leave_group_inner(group_id_hex))
    }

    fn leave_group_inner(&mut self, group_id_hex: &str) -> Result<MembershipChange, SpikeError> {
        let gid = group_id_bytes(group_id_hex)?;
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let group = self
            .groups
            .get_mut(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        if group.pending_commit().is_some() {
            return Err(SpikeError::State(
                "a commit is already pending for this group".into(),
            ));
        }
        // OpenMLS leave_group() creates a Remove proposal for this member; another
        // member (the owner in 0.4.0) then commits it with commit_pending().
        let proposal_out = group.leave_group(&provider, &self.signer).map_err(mls_err)?;
        let epoch = group.epoch().as_u64();
        let commit = proposal_out.to_bytes().map_err(mls_err)?;
        // Remove this member's local persisted state as well; nothing else can use it.
        group.delete(provider.storage()).map_err(mls_err)?;
        drop(provider);
        self.groups.remove(&gid);
        if self.primary.as_deref() == Some(gid.as_slice()) {
            self.primary = self.groups.keys().next().cloned();
        }
        self.contact_to_group.retain(|_, value| value != &gid);
        self.group_owners.remove(&gid);
        Ok(MembershipChange {
            group_id: hex::encode(&gid),
            epoch,
            commit,
            welcome: Vec::new(),
        })
    }

    /// Legacy single-group API: encrypt on the primary group.
    pub fn encrypt(&mut self, plaintext: &[u8]) -> Result<Vec<u8>, SpikeError> {
        let gid = self
            .primary
            .clone()
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        self.with_mutation(|client| client.encrypt_for_bytes(&gid, plaintext))
    }

    /// Encrypt an application message for a specific group.
    pub fn encrypt_for(
        &mut self,
        group_id_hex: &str,
        plaintext: &[u8],
    ) -> Result<Vec<u8>, SpikeError> {
        let gid = group_id_bytes(group_id_hex)?;
        self.with_mutation(|client| client.encrypt_for_bytes(&gid, plaintext))
    }

    fn encrypt_for_bytes(&mut self, gid: &[u8], plaintext: &[u8]) -> Result<Vec<u8>, SpikeError> {
        if plaintext.is_empty() || plaintext.len() > MAX_PLAINTEXT_BYTES {
            return Err(SpikeError::Input(format!(
                "plaintext must be 1..={MAX_PLAINTEXT_BYTES} bytes"
            )));
        }
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let group = self
            .groups
            .get_mut(gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        let message = group
            .create_message(&provider, &self.signer, plaintext)
            .map_err(mls_err)?;
        message.to_bytes().map_err(mls_err)
    }

    /// Legacy single-group API: decrypt and authenticate one MLS application message
    /// on the primary group.
    pub fn decrypt(&mut self, ciphertext: &[u8]) -> Result<Vec<u8>, SpikeError> {
        self.with_mutation(|client| client.decrypt_inner(ciphertext))
    }

    fn decrypt_inner(&mut self, ciphertext: &[u8]) -> Result<Vec<u8>, SpikeError> {
        check_input_size(ciphertext)?;
        let gid = self
            .primary
            .clone()
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let message = MlsMessageIn::tls_deserialize_exact(ciphertext).map_err(codec_err)?;
        let protocol_message = message.try_into_protocol_message().map_err(mls_err)?;
        let group = self
            .groups
            .get_mut(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        let processed = group
            .process_message(&provider, protocol_message)
            .map_err(mls_err)?;
        match processed.into_content() {
            ProcessedMessageContent::ApplicationMessage(application) => {
                Ok(application.into_bytes())
            }
            // Only application messages through decrypt(); proposals, commits and
            // own-message echoes are rejected rather than silently treated as text.
            _ => Err(SpikeError::State(
                "message is not an application message".into(),
            )),
        }
    }

    /// Route and process any incoming MLS message (application, commit, proposal or
    /// Welcome). Returns what was processed; for a Welcome the new group is added.
    ///
    /// The sender is not checked here. Anything that arrives from the network must use
    /// `process_incoming_from` instead.
    pub fn process_incoming(&mut self, ciphertext: &[u8]) -> Result<ProcessResult, SpikeError> {
        self.with_mutation(|client| client.process_incoming_inner(ciphertext, None))
    }

    /// Like `process_incoming`, but the authenticated MLS sender must match the sender
    /// the transport reported. A mismatch is an error inside the transaction, so it
    /// rolls back: a forged message or Welcome cannot add, replace or advance a chat.
    /// A blank fingerprint checks the handle only, except for a Welcome, where the
    /// fingerprint is mandatory.
    pub fn process_incoming_from(
        &mut self,
        ciphertext: &[u8],
        sender_handle: &str,
        sender_fingerprint: &str,
    ) -> Result<ProcessResult, SpikeError> {
        let expected = ExpectedSender {
            handle: sender_handle.trim().to_lowercase(),
            fingerprint: sender_fingerprint.trim().to_lowercase(),
        };
        if expected.handle.is_empty() {
            return Err(SpikeError::Input("missing sender handle".into()));
        }
        let print = hex::encode(Sha256::digest(ciphertext));
        if let Some(opened) = self.opened_before(&print)? {
            expected.check(
                &opened.sender_handle,
                &opened.sender_fingerprint,
                opened.kind == "welcome",
            )?;
            return Ok(opened);
        }
        self.with_mutation(|client| {
            let opened = client.process_incoming_inner(ciphertext, Some(&expected))?;
            client.keep_opened(&print, &opened)?;
            Ok(opened)
        })
    }

    /// Opening a message uses up its key. If the phone stops before the app has saved the
    /// words, they could never be read again. So the one message being opened is kept, in
    /// the same transaction that uses the key, until `forget_opened`.
    fn keep_opened(&self, print: &str, opened: &ProcessResult) -> Result<(), SpikeError> {
        let row = OpenedMessage {
            print: print.into(),
            group_id: opened.group_id.clone(),
            epoch: opened.epoch,
            kind: opened.kind.clone(),
            plaintext: opened.plaintext.clone(),
            sender_handle: opened.sender_handle.clone(),
            sender_fingerprint: opened.sender_fingerprint.clone(),
        };
        let value = serde_json::to_vec(&row).map_err(codec_err)?;
        self.conn
            .execute(
                "INSERT INTO ss_mls_meta(key, value) VALUES('opened', ?1) \
                 ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                [value],
            )
            .map_err(db_err)?;
        Ok(())
    }

    fn opened_before(&self, print: &str) -> Result<Option<ProcessResult>, SpikeError> {
        let value: Option<Vec<u8>> = self
            .conn
            .query_row(
                "SELECT value FROM ss_mls_meta WHERE key = 'opened'",
                [],
                |row| row.get(0),
            )
            .optional()
            .map_err(db_err)?;
        let Some(value) = value else { return Ok(None) };
        let row: OpenedMessage = serde_json::from_slice(&value).map_err(codec_err)?;
        if row.print != print {
            return Ok(None);
        }
        Ok(Some(ProcessResult {
            group_id: row.group_id,
            epoch: row.epoch,
            kind: row.kind,
            plaintext: row.plaintext,
            sender_handle: row.sender_handle,
            sender_fingerprint: row.sender_fingerprint,
        }))
    }

    /// The app has saved everything it opened, so nothing needs keeping here.
    pub fn forget_opened(&mut self) -> Result<(), SpikeError> {
        self.ensure_healthy()?;
        self.conn
            .execute("DELETE FROM ss_mls_meta WHERE key = 'opened'", [])
            .map_err(db_err)?;
        Ok(())
    }

    /// Newest private (two-person) chat with this handle: the one to send on. Older
    /// chats with the same person stay readable until they are dropped.
    pub fn direct_group_for(&self, handle: &str) -> Option<String> {
        self.contact_to_group
            .get(&handle.trim().to_lowercase())
            .filter(|gid| self.groups.contains_key(*gid))
            .map(hex::encode)
    }

    fn process_incoming_inner(
        &mut self,
        ciphertext: &[u8],
        expected: Option<&ExpectedSender>,
    ) -> Result<ProcessResult, SpikeError> {
        check_input_size(ciphertext)?;
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let message = MlsMessageIn::tls_deserialize_exact(ciphertext).map_err(codec_err)?;
        if let MlsMessageBodyIn::Welcome(welcome) = message.clone().extract() {
            let staged = StagedWelcome::new_from_welcome(&provider, &join_config(), welcome, None)
                .map_err(mls_err)?;
            let sender = leaf_identity(staged.welcome_sender().map_err(mls_err)?);
            let sender_handle = sender.handle.clone();
            let sender_fingerprint = sender.fingerprint.clone();
            if let Some(expected) = expected {
                expected.check(&sender_handle, &sender_fingerprint, true)?;
            }
            let group = staged.into_group(&provider).map_err(mls_err)?;
            if group.members().count() > MAX_MEMBERS {
                return Err(SpikeError::Input(format!(
                    "a group can have at most {MAX_MEMBERS} members"
                )));
            }
            let gid = group.group_id().as_slice().to_vec();
            let snapshot = snapshot_of(&group);
            if snapshot.members.len() == 2 {
                if let Some(other) = snapshot
                    .members
                    .iter()
                    .find(|member| member.fingerprint != self.identity.fingerprint)
                {
                    let peer_handle = other.handle.to_lowercase();
                    // Keep the previous private chat with this person: if both phones
                    // started a chat at the same moment, each still needs to read the
                    // other's. Only when all slots are taken does the new chat replace it.
                    if self.groups.len() >= MAX_GROUPS {
                        if let Some(old_gid) = self.contact_to_group.get(&peer_handle).cloned() {
                            if let Some(mut old_group) = self.groups.remove(&old_gid) {
                                old_group.delete(provider.storage()).map_err(mls_err)?;
                            }
                            if self.primary.as_deref() == Some(old_gid.as_slice()) {
                                self.primary = self.groups.keys().next().cloned();
                            }
                            self.group_owners.remove(&old_gid);
                        }
                    }
                    self.contact_to_group.insert(peer_handle, gid.clone());
                }
            }
            if self.groups.len() >= MAX_GROUPS {
                // Rolled back by with_mutation, including the new group's storage.
                return Err(SpikeError::State(format!(
                    "at most {MAX_GROUPS} encrypted chats per identity"
                )));
            }
            self.groups.insert(gid.clone(), group);
            if self.primary.is_none() {
                self.primary = Some(gid.clone());
            }
            self.group_owners.insert(gid.clone(), sender.fingerprint);
            return Ok(ProcessResult {
                group_id: hex::encode(&gid),
                epoch: snapshot.epoch,
                kind: "welcome".into(),
                plaintext: Vec::new(),
                sender_handle,
                sender_fingerprint,
            });
        }
        let protocol_message = message.try_into_protocol_message().map_err(mls_err)?;
        let gid = protocol_message.group_id().as_slice().to_vec();
        let group = self
            .groups
            .get_mut(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        let processed = group
            .process_message(&provider, protocol_message)
            .map_err(mls_err)?;
        // The MLS layer authenticates the sender leaf; return that identity so callers
        // can reject envelope headers that claim a different sender.
        let sender_identity = match processed.sender() {
            Sender::Member(leaf) => group
                .members()
                .find(|member| member.index == *leaf)
                .map(|member| leaf_identity_from_member(&member)),
            _ => None,
        };
        let (sender_handle, sender_fingerprint) = match sender_identity {
            Some(identity) => (identity.handle, identity.fingerprint),
            None => (String::new(), String::new()),
        };
        if let Some(expected) = expected {
            expected.check(&sender_handle, &sender_fingerprint, false)?;
        }
        let epoch = processed.epoch().as_u64();
        let content = processed.into_content();
        let result = match content {
            ProcessedMessageContent::ApplicationMessage(application) => ProcessResult {
                group_id: hex::encode(&gid),
                epoch,
                kind: "application".into(),
                plaintext: application.into_bytes(),
                sender_handle,
                sender_fingerprint,
            },
            ProcessedMessageContent::StagedCommitMessage(staged_commit) => {
                // The app only lets the owner change a group. Hold other phones to the same
                // rule, or a member running a changed app could add a stranger unnoticed.
                if let Some(owner) = self.group_owners.get(&gid) {
                    if !owner.eq_ignore_ascii_case(&sender_fingerprint) {
                        return Err(SpikeError::Mls(
                            "group change refused: not from the group owner".into(),
                        ));
                    }
                }
                group
                    .merge_staged_commit(&provider, *staged_commit)
                    .map_err(mls_err)?;
                ProcessResult {
                    group_id: hex::encode(&gid),
                    epoch: group.epoch().as_u64(),
                    kind: "commit".into(),
                    plaintext: Vec::new(),
                    sender_handle,
                    sender_fingerprint,
                }
            }
            ProcessedMessageContent::ProposalMessage(proposal) => {
                group
                    .store_pending_proposal(provider.storage(), *proposal)
                    .map_err(mls_err)?;
                ProcessResult {
                    group_id: hex::encode(&gid),
                    epoch,
                    kind: "proposal".into(),
                    plaintext: Vec::new(),
                    sender_handle,
                    sender_fingerprint,
                }
            }
            ProcessedMessageContent::ExternalJoinProposalMessage(_) => ProcessResult {
                group_id: hex::encode(&gid),
                epoch,
                kind: "proposal".into(),
                plaintext: Vec::new(),
                sender_handle,
                sender_fingerprint,
            },
            ProcessedMessageContent::OwnPrivateMessage => ProcessResult {
                group_id: hex::encode(&gid),
                epoch,
                kind: "own".into(),
                plaintext: Vec::new(),
                sender_handle,
                sender_fingerprint,
            },
            _ => ProcessResult {
                group_id: hex::encode(&gid),
                epoch,
                kind: "other".into(),
                plaintext: Vec::new(),
                sender_handle,
                sender_fingerprint,
            },
        };
        Ok(result)
    }

    /// Removes a local group's MLS state without sending anything (for example
    /// after processing a Commit that removed this member, or when clearing a
    /// conversation on this phone only).
    pub fn drop_group(&mut self, group_id_hex: &str) -> Result<(), SpikeError> {
        self.with_mutation(|client| client.drop_group_inner(group_id_hex))
    }

    fn drop_group_inner(&mut self, group_id_hex: &str) -> Result<(), SpikeError> {
        let gid = group_id_bytes(group_id_hex)?;
        let provider = SqliteProvider::new(&self.conn, &self.crypto);
        let mut group = self
            .groups
            .remove(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        group.delete(provider.storage()).map_err(mls_err)?;
        drop(provider);
        if self.primary.as_deref() == Some(gid.as_slice()) {
            self.primary = self.groups.keys().next().cloned();
        }
        self.contact_to_group.retain(|_, value| value != &gid);
        self.group_owners.remove(&gid);
        Ok(())
    }

    /// Legacy single-group API: snapshot of the primary group.
    pub fn snapshot(&self) -> Result<GroupSnapshot, SpikeError> {
        let gid = self
            .primary
            .as_ref()
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        let group = self
            .groups
            .get(gid)
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        Ok(snapshot_of(group))
    }

    /// Snapshot of one group.
    pub fn snapshot_group(&self, group_id_hex: &str) -> Result<GroupSnapshot, SpikeError> {
        let gid = group_id_bytes(group_id_hex)?;
        let group = self
            .groups
            .get(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        Ok(snapshot_of(group))
    }

    /// Snapshots of every group held by this identity.
    pub fn list_groups(&self) -> Vec<GroupSnapshot> {
        let mut snapshots: Vec<GroupSnapshot> = self.groups.values().map(snapshot_of).collect();
        snapshots.sort_by(|a, b| a.group_id.cmp(&b.group_id));
        snapshots
    }

    pub fn epoch(&self) -> Result<u64, SpikeError> {
        let gid = self
            .primary
            .as_ref()
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        self.groups
            .get(gid)
            .map(|group| group.epoch().as_u64())
            .ok_or_else(|| SpikeError::State("no active group".into()))
    }

    /// Derive a purpose-bound key from a group's current MLS epoch exporter.
    ///
    /// Used for radio channel/hopping schedules: both members of the same MLS
    /// group derive the same bytes without sending anything over the air. The
    /// raw exporter secret never leaves the engine; only this purpose-bound
    /// output is returned. Supported purposes are `channel` and `offset`.
    pub fn group_hop_key(
        &self,
        group_id_hex: &str,
        purpose: &str,
        length: usize,
    ) -> Result<Vec<u8>, SpikeError> {
        self.ensure_healthy()?;
        let gid = group_id_bytes(group_id_hex)?;
        let group = self
            .groups
            .get(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        if !(16..=64).contains(&length) {
            return Err(SpikeError::Input(
                "hop key length must be 16..=64 bytes".into(),
            ));
        }
        let (label, context) = match purpose.trim() {
            "channel" => ("ss-hop-v1", "ss-hop-v1:channel".to_string()),
            "offset" => ("ss-hop-v1", "ss-hop-v1:offset".to_string()),
            // Distinct exporter label for rotating relay queue identifiers.
            "queue" => ("ss-queue-v1", "ss-queue-v1:queue".to_string()),
            other => {
                return Err(SpikeError::Input(format!(
                    "unsupported hop key purpose {other:?}"
                )))
            }
        };
        group
            .export_secret(&self.crypto, label, context.as_bytes(), length)
            .map_err(mls_err)
    }

    /// Drop the in-memory handle and reload the primary group from the provider's
    /// storage.
    pub fn reload_group_from_storage(&mut self) -> Result<GroupSnapshot, SpikeError> {
        self.ensure_healthy()?;
        let gid = self
            .primary
            .clone()
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        let group_id = GroupId::from_slice(&gid);
        let reloaded = {
            let provider = SqliteProvider::new(&self.conn, &self.crypto);
            MlsGroup::load(provider.storage(), &group_id)
                .map_err(mls_err)?
                .ok_or_else(|| SpikeError::State("group not found in provider storage".into()))?
        };
        let snapshot = snapshot_of(&reloaded);
        self.groups.insert(gid, reloaded);
        Ok(snapshot)
    }

    /// Legacy-format state export retained for tests and migration tooling only.
    ///
    /// New persistence never calls this: all writes committed through the
    /// SQLCipher provider are already durable.
    pub fn export_state(&self) -> Result<Vec<u8>, SpikeError> {
        let mut groups: Vec<String> = self.groups.keys().map(hex::encode).collect();
        groups.sort();
        let contact_to_group: BTreeMap<String, String> = self
            .contact_to_group
            .iter()
            .map(|(handle, gid)| (handle.clone(), hex::encode(gid)))
            .collect();
        let group_owners: BTreeMap<String, String> = self
            .group_owners
            .iter()
            .map(|(gid, fingerprint)| (hex::encode(gid), fingerprint.clone()))
            .collect();
        let storage = export_legacy_storage(&self.conn)?;
        let persisted = PersistedState {
            schema: STATE_SCHEMA_V2.to_string(),
            handle: self.identity.handle.clone(),
            fingerprint: self.identity.fingerprint.clone(),
            signature_public_key: hex::encode(&self.identity.signature_public_key),
            group_id: None,
            groups,
            primary: self.primary.as_ref().map(hex::encode),
            contact_to_group,
            group_owners,
            storage,
        };
        serde_json::to_vec(&persisted)
            .map_err(|error| SpikeError::State(format!("state serialization failed: {error}")))
    }
}

// ---------------------------------------------------------------------------
// Metadata table
// ---------------------------------------------------------------------------

fn write_meta_rows(conn: &Connection, meta: &StoredMeta) -> Result<(), SpikeError> {
    let rows: Vec<(&str, Vec<u8>)> = vec![
        (
            "schema",
            serde_json::to_vec(STATE_SCHEMA_SQLITE).map_err(db_err)?,
        ),
        ("handle", serde_json::to_vec(&meta.handle).map_err(db_err)?),
        (
            "fingerprint",
            serde_json::to_vec(&meta.fingerprint).map_err(db_err)?,
        ),
        (
            "signature_public_key",
            serde_json::to_vec(&meta.signature_public_key).map_err(db_err)?,
        ),
        ("groups", serde_json::to_vec(&meta.groups).map_err(db_err)?),
        ("primary", serde_json::to_vec(&meta.primary).map_err(db_err)?),
        (
            "contact_to_group",
            serde_json::to_vec(&meta.contact_to_group).map_err(db_err)?,
        ),
        (
            "group_owners",
            serde_json::to_vec(&meta.group_owners).map_err(db_err)?,
        ),
    ];
    for (key, value) in rows {
        conn.execute(
            "INSERT OR REPLACE INTO ss_mls_meta (key, value) VALUES (?1, ?2)",
            params![key, value],
        )
        .map_err(db_err)?;
    }
    Ok(())
}

fn read_meta(conn: &Connection) -> Result<Option<StoredMeta>, SpikeError> {
    let mut stmt = conn
        .prepare("SELECT key, value FROM ss_mls_meta")
        .map_err(db_err)?;
    let rows = stmt
        .query_map([], |row| {
            Ok::<(String, Vec<u8>), rusqlite::Error>((row.get(0)?, row.get(1)?))
        })
        .map_err(db_err)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(db_err)?;
    if rows.is_empty() {
        return Ok(None);
    }
    let mut map: HashMap<String, Vec<u8>> = HashMap::new();
    for (key, value) in rows {
        map.insert(key, value);
    }
    let parse = |key: &str| -> Result<serde_json::Value, SpikeError> {
        let raw = map
            .get(key)
            .ok_or_else(|| SpikeError::State(format!("metadata key {key} missing")))?;
        serde_json::from_slice(raw)
            .map_err(|error| SpikeError::State(format!("metadata key {key} corrupt: {error}")))
    };
    let schema: String = serde_json::from_value(parse("schema")?).map_err(db_err)?;
    if schema != STATE_SCHEMA_SQLITE {
        return Err(SpikeError::State(format!(
            "unsupported MLS database schema {schema}"
        )));
    }
    let handle: String = serde_json::from_value(parse("handle")?).map_err(db_err)?;
    let fingerprint: String = serde_json::from_value(parse("fingerprint")?).map_err(db_err)?;
    let signature_public_key: String =
        serde_json::from_value(parse("signature_public_key")?).map_err(db_err)?;
    let groups: Vec<String> = serde_json::from_value(parse("groups")?).map_err(db_err)?;
    let primary: Option<String> = serde_json::from_value(parse("primary")?).map_err(db_err)?;
    let contact_to_group: BTreeMap<String, String> =
        serde_json::from_value(parse("contact_to_group")?).map_err(db_err)?;
    let group_owners: BTreeMap<String, String> =
        serde_json::from_value(parse("group_owners")?).map_err(db_err)?;
    Ok(Some(StoredMeta {
        handle,
        fingerprint,
        signature_public_key,
        groups,
        primary,
        contact_to_group,
        group_owners,
    }))
}

// ---------------------------------------------------------------------------
// Legacy state (0.4.0 blob) parsing, migration and export
// ---------------------------------------------------------------------------

struct LegacyIdentity {
    meta: StoredMeta,
    /// JSON-encoded group ids (`C::to_vec(&GroupId)`) present in metadata.
    group_ids_json: HashSet<Vec<u8>>,
}

impl LegacyIdentity {
    fn from_persisted(persisted: &PersistedState) -> Result<Self, SpikeError> {
        if persisted.schema != STATE_SCHEMA_V2 && persisted.schema != STATE_SCHEMA_V1 {
            return Err(SpikeError::State(format!(
                "unsupported state schema {}",
                persisted.schema
            )));
        }
        let handle = validate_handle(&persisted.handle)?.to_string();
        let signature_public_key = hex::decode(&persisted.signature_public_key)
            .map_err(|error| SpikeError::State(format!("bad signature key: {error}")))?;
        let identity =
            PublicIdentity::from_credential(handle.clone(), signature_public_key.clone());
        if identity.fingerprint != persisted.fingerprint {
            return Err(SpikeError::Identity(
                "persisted identity fingerprint does not match its signature key".into(),
            ));
        }
        let mut group_ids: Vec<String> = persisted.groups.clone();
        if persisted.schema == STATE_SCHEMA_V1 {
            if let Some(group_id_hex) = &persisted.group_id {
                group_ids.push(group_id_hex.clone());
            }
        }
        group_ids.sort();
        group_ids.dedup();
        if group_ids.len() > MAX_GROUPS {
            return Err(SpikeError::State(format!(
                "at most {MAX_GROUPS} encrypted chats per identity"
            )));
        }
        let mut group_ids_json = HashSet::new();
        for group_id_hex in &group_ids {
            let gid = group_id_bytes(group_id_hex)?;
            let encoded = serde_json::to_vec(&GroupId::from_slice(&gid))
                .map_err(|error| SpikeError::State(format!("bad group id encoding: {error}")))?;
            group_ids_json.insert(encoded);
        }
        let primary = match &persisted.primary {
            Some(hex_id) => Some(hex_id.clone()),
            None if persisted.schema == STATE_SCHEMA_V1 => persisted.group_id.clone(),
            None => None,
        };
        if let Some(hex_id) = &primary {
            if !group_ids.contains(hex_id) {
                return Err(SpikeError::State(
                    "primary group missing from persisted state".into(),
                ));
            }
        }
        Ok(Self {
            meta: StoredMeta {
                handle,
                fingerprint: persisted.fingerprint.clone(),
                signature_public_key: hex::encode(&signature_public_key),
                groups: group_ids,
                primary,
                contact_to_group: persisted.contact_to_group.clone(),
                group_owners: persisted.group_owners.clone(),
            },
            group_ids_json,
        })
    }
}

fn parse_legacy_state(bytes: &[u8]) -> Result<PersistedState, SpikeError> {
    if bytes.is_empty() || bytes.len() > MAX_STATE_BYTES {
        return Err(SpikeError::Input(format!(
            "state must be 1..={MAX_STATE_BYTES} bytes"
        )));
    }
    serde_json::from_slice(bytes)
        .map_err(|error| SpikeError::State(format!("state parse failed: {error}")))
}

/// MemoryStorage label prefixes used by the 0.4.0 blob, longest first so no
/// shorter label can claim another label's key.
const LEGACY_LABELS: &[&[u8]] = &[
    b"InterimTranscriptHash",
    b"MlsGroupJoinConfig",
    b"ProposalQueueRefs",
    b"SignatureKeyPair",
    b"EncryptionKeyPair",
    b"ConfirmationTag",
    b"OwnLeafNodeIndex",
    b"GroupContext",
    b"QueuedProposal",
    b"ResumptionPsk",
    b"OwnLeafNodes",
    b"MessageSecrets",
    b"EpochKeyPairs",
    b"GroupState",
    b"EpochSecrets",
    b"KeyPackage",
    b"Tree",
    b"Psk",
];

fn decode_legacy_entry(
    key_b64: &str,
    value_b64: &str,
) -> Result<(&'static [u8], Vec<u8>, Vec<u8>), SpikeError> {
    let key = B64
        .decode(key_b64)
        .map_err(|error| SpikeError::State(format!("bad legacy state key: {error}")))?;
    let value = B64
        .decode(value_b64)
        .map_err(|error| SpikeError::State(format!("bad legacy state value: {error}")))?;
    if key.len() < 2 + 1 || value.is_empty() {
        return Err(SpikeError::State("malformed legacy storage entry".into()));
    }
    let version = u16::from_be_bytes([key[key.len() - 2], key[key.len() - 1]]);
    if version != STORAGE_VERSION {
        return Err(SpikeError::State(format!(
            "unsupported legacy storage version {version}"
        )));
    }
    let without_version = &key[..key.len() - 2];
    for label in LEGACY_LABELS {
        if let Some(tail) = without_version.strip_prefix(*label) {
            if !tail.is_empty() {
                // The entity JSON must at least parse; key shapes are validated per label.
                serde_json::from_slice::<serde_json::Value>(&value).map_err(|error| {
                    SpikeError::State(format!(
                        "corrupt legacy {} value: {error}",
                        String::from_utf8_lossy(label)
                    ))
                })?;
                return Ok((*label, tail.to_vec(), value));
            }
        }
    }
    Err(SpikeError::State(format!(
        "unsupported legacy storage entry label {:?}",
        String::from_utf8_lossy(without_version)
    )))
}

fn json_prefix_len(bytes: &[u8]) -> Result<usize, SpikeError> {
    let mut stream = serde_json::Deserializer::from_slice(bytes).into_iter::<serde_json::Value>();
    match stream.next() {
        Some(Ok(_)) => Ok(stream.byte_offset()),
        Some(Err(error)) => Err(SpikeError::State(format!(
            "bad JSON prefix in legacy key: {error}"
        ))),
        None => Err(SpikeError::State("empty JSON prefix in legacy key".into())),
    }
}

fn import_legacy_storage(
    conn: &Connection,
    legacy: &LegacyIdentity,
    storage: &BTreeMap<String, String>,
) -> Result<(), SpikeError> {
    let mut entries = Vec::with_capacity(storage.len());
    for (key_b64, value_b64) in storage {
        entries.push(decode_legacy_entry(key_b64, value_b64)?);
    }

    // Own leaf index is needed to split EpochKeyPairs keys, which are
    // serde_json(group_id) || serde_json(epoch) || serde_json(leaf_index)
    // without separators.
    let mut leaf_indices: HashMap<Vec<u8>, u32> = HashMap::new();
    for (label, tail, value) in &entries {
        if *label == b"OwnLeafNodeIndex" && legacy.group_ids_json.contains(tail) {
            let leaf: u32 = serde_json::from_slice(value).map_err(|error| {
                SpikeError::State(format!("bad legacy own leaf index: {error}"))
            })?;
            leaf_indices.insert(tail.clone(), leaf);
        }
    }

    let mut group_data_count = 0usize;
    let mut group_ids_seen: HashSet<Vec<u8>> = HashSet::new();

    for (label, tail, value) in entries {
        match label {
            b"Tree"
            | b"GroupContext"
            | b"InterimTranscriptHash"
            | b"ConfirmationTag"
            | b"GroupState"
            | b"MessageSecrets"
            | b"ResumptionPsk"
            | b"OwnLeafNodeIndex"
            | b"EpochSecrets"
            | b"MlsGroupJoinConfig" => {
                if !legacy.group_ids_json.contains(&tail) {
                    // Orphaned group data from a group this identity already left.
                    continue;
                }
                let data_type = match label {
                    b"Tree" => "tree",
                    b"GroupContext" => "context",
                    b"InterimTranscriptHash" => "interim_transcript_hash",
                    b"ConfirmationTag" => "confirmation_tag",
                    b"GroupState" => "group_state",
                    b"MessageSecrets" => "message_secrets",
                    b"ResumptionPsk" => "resumption_psk_store",
                    b"OwnLeafNodeIndex" => "own_leaf_index",
                    b"EpochSecrets" => "group_epoch_secrets",
                    b"MlsGroupJoinConfig" => "join_group_config",
                    _ => unreachable!(),
                };
                conn.execute(
                    "INSERT OR REPLACE INTO openmls_group_data
                     (provider_version, group_id, data_type, group_data)
                     VALUES (?1, ?2, ?3, ?4)",
                    params![STORAGE_VERSION, tail, data_type, value],
                )
                .map_err(db_err)?;
                group_data_count += 1;
                group_ids_seen.insert(tail);
            }
            b"OwnLeafNodes" => {
                if !legacy.group_ids_json.contains(&tail) {
                    continue;
                }
                let leaves: Vec<Vec<u8>> = serde_json::from_slice(&value).map_err(|error| {
                    SpikeError::State(format!("bad legacy own leaf node list: {error}"))
                })?;
                for leaf in leaves {
                    conn.execute(
                        "INSERT OR REPLACE INTO openmls_own_leaf_nodes
                         (provider_version, group_id, leaf_node) VALUES (?1, ?2, ?3)",
                        params![STORAGE_VERSION, tail, leaf],
                    )
                    .map_err(db_err)?;
                }
            }
            b"QueuedProposal" => {
                let parts = match serde_json::from_slice::<serde_json::Value>(&tail) {
                    Ok(serde_json::Value::Array(parts)) if parts.len() == 2 => parts,
                    _ => {
                        return Err(SpikeError::State(
                            "malformed legacy queued proposal key".into(),
                        ))
                    }
                };
                let group_id = serde_json::to_vec(&parts[0]).map_err(db_err)?;
                if !legacy.group_ids_json.contains(&group_id) {
                    continue;
                }
                let proposal_ref = serde_json::to_vec(&parts[1]).map_err(db_err)?;
                conn.execute(
                    "INSERT OR REPLACE INTO openmls_proposals
                     (provider_version, group_id, proposal_ref, proposal)
                     VALUES (?1, ?2, ?3, ?4)",
                    params![STORAGE_VERSION, group_id, proposal_ref, value],
                )
                .map_err(db_err)?;
            }
            b"ProposalQueueRefs" => {
                // Derived from openmls_proposals in the SQLite schema.
                continue;
            }
            b"SignatureKeyPair" => {
                conn.execute(
                    "INSERT OR REPLACE INTO openmls_signature_keys
                     (provider_version, public_key, signature_key) VALUES (?1, ?2, ?3)",
                    params![STORAGE_VERSION, tail, value],
                )
                .map_err(db_err)?;
            }
            b"EncryptionKeyPair" => {
                conn.execute(
                    "INSERT OR REPLACE INTO openmls_encryption_keys
                     (provider_version, public_key, key_pair) VALUES (?1, ?2, ?3)",
                    params![STORAGE_VERSION, tail, value],
                )
                .map_err(db_err)?;
            }
            b"EpochKeyPairs" => {
                let prefix_len = json_prefix_len(&tail)?;
                let group_id = tail[..prefix_len].to_vec();
                if !legacy.group_ids_json.contains(&group_id) {
                    continue;
                }
                let leaf = *leaf_indices.get(&group_id).ok_or_else(|| {
                    SpikeError::State("legacy epoch key pairs missing own leaf index".into())
                })?;
                let leaf_suffix = leaf.to_string();
                let digits = std::str::from_utf8(&tail[prefix_len..]).map_err(|_| {
                    SpikeError::State("legacy epoch key pairs key is not numeric".into())
                })?;
                let epoch_digits = digits.strip_suffix(&leaf_suffix).ok_or_else(|| {
                    SpikeError::State(
                        "legacy epoch key pairs key does not end with the own leaf index".into(),
                    )
                })?;
                if epoch_digits.is_empty() || !epoch_digits.bytes().all(|b| b.is_ascii_digit()) {
                    return Err(SpikeError::State(
                        "legacy epoch key pairs epoch is missing".into(),
                    ));
                }
                conn.execute(
                    "INSERT OR REPLACE INTO openmls_epoch_keys_pairs
                     (provider_version, group_id, epoch_id, leaf_index, key_pairs)
                     VALUES (?1, ?2, ?3, ?4, ?5)",
                    params![
                        STORAGE_VERSION,
                        group_id,
                        epoch_digits.as_bytes().to_vec(),
                        leaf,
                        value
                    ],
                )
                .map_err(db_err)?;
            }
            b"KeyPackage" => {
                conn.execute(
                    "INSERT OR REPLACE INTO openmls_key_packages
                     (provider_version, key_package_ref, key_package) VALUES (?1, ?2, ?3)",
                    params![STORAGE_VERSION, tail, value],
                )
                .map_err(db_err)?;
            }
            b"Psk" => {
                conn.execute(
                    "INSERT OR REPLACE INTO openmls_psks
                     (provider_version, psk_id, psk_bundle) VALUES (?1, ?2, ?3)",
                    params![STORAGE_VERSION, tail, value],
                )
                .map_err(db_err)?;
            }
            other => {
                return Err(SpikeError::State(format!(
                    "unsupported legacy storage entry label {:?}",
                    String::from_utf8_lossy(other)
                )))
            }
        }
    }

    // Every group named in the legacy metadata must have importable state.
    for group_id in &legacy.group_ids_json {
        if !group_ids_seen.contains(group_id) {
            return Err(SpikeError::State(
                "legacy state is missing a group's stored MLS data".into(),
            ));
        }
    }
    if !legacy.meta.groups.is_empty() && group_data_count == 0 {
        return Err(SpikeError::State("legacy state contains no group data".into()));
    }
    Ok(())
}

fn export_legacy_storage(conn: &Connection) -> Result<BTreeMap<String, String>, SpikeError> {
    let mut out: BTreeMap<Vec<u8>, Vec<u8>> = BTreeMap::new();
    let version = STORAGE_VERSION.to_be_bytes();

    let build_key = |label: &[u8], key: &[u8]| -> Vec<u8> {
        let mut full = Vec::with_capacity(label.len() + key.len() + 2);
        full.extend_from_slice(label);
        full.extend_from_slice(key);
        full.extend_from_slice(&version);
        full
    };

    // Group data
    {
        let mut stmt = conn
            .prepare(
                "SELECT group_id, data_type, group_data FROM openmls_group_data
                 WHERE provider_version = ?1",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map(params![STORAGE_VERSION], |row| {
                Ok::<(Vec<u8>, String, Vec<u8>), rusqlite::Error>((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                ))
            })
            .map_err(db_err)?;
        for row in rows {
            let (group_id, data_type, data) = row.map_err(db_err)?;
            let label: &[u8] = match data_type.as_str() {
                "join_group_config" => b"MlsGroupJoinConfig",
                "tree" => b"Tree",
                "interim_transcript_hash" => b"InterimTranscriptHash",
                "context" => b"GroupContext",
                "confirmation_tag" => b"ConfirmationTag",
                "group_state" => b"GroupState",
                "message_secrets" => b"MessageSecrets",
                "resumption_psk_store" => b"ResumptionPsk",
                "own_leaf_index" => b"OwnLeafNodeIndex",
                "group_epoch_secrets" => b"EpochSecrets",
                other => {
                    return Err(SpikeError::State(format!(
                        "unsupported group data type {other}"
                    )))
                }
            };
            out.insert(build_key(label, &group_id), data);
        }
    }

    // Own leaf nodes (ordered, stored in MemoryStorage as a JSON list of byte arrays)
    {
        let mut stmt = conn
            .prepare(
                "SELECT group_id, leaf_node FROM openmls_own_leaf_nodes
                 WHERE provider_version = ?1 ORDER BY id ASC",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map(params![STORAGE_VERSION], |row| {
                Ok::<(Vec<u8>, Vec<u8>), rusqlite::Error>((row.get(0)?, row.get(1)?))
            })
            .map_err(db_err)?;
        let mut by_group: BTreeMap<Vec<u8>, Vec<Vec<u8>>> = BTreeMap::new();
        for row in rows {
            let (group_id, leaf_node) = row.map_err(db_err)?;
            by_group.entry(group_id).or_default().push(leaf_node);
        }
        for (group_id, leaves) in by_group {
            let list = serde_json::to_vec(&leaves).map_err(db_err)?;
            out.insert(build_key(b"OwnLeafNodes", &group_id), list);
        }
    }

    // Proposals and the per-group proposal-ref list
    {
        let mut stmt = conn
            .prepare(
                "SELECT group_id, proposal_ref, proposal FROM openmls_proposals
                 WHERE provider_version = ?1 ORDER BY group_id, proposal_ref",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map(params![STORAGE_VERSION], |row| {
                Ok::<(Vec<u8>, Vec<u8>, Vec<u8>), rusqlite::Error>((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                ))
            })
            .map_err(db_err)?;
        let mut refs_by_group: BTreeMap<Vec<u8>, Vec<Vec<u8>>> = BTreeMap::new();
        for row in rows {
            let (group_id, proposal_ref, proposal) = row.map_err(db_err)?;
            let mut tuple_key = Vec::with_capacity(group_id.len() + proposal_ref.len() + 3);
            tuple_key.push(b'[');
            tuple_key.extend_from_slice(&group_id);
            tuple_key.push(b',');
            tuple_key.extend_from_slice(&proposal_ref);
            tuple_key.push(b']');
            out.insert(build_key(b"QueuedProposal", &tuple_key), proposal);
            refs_by_group
                .entry(group_id)
                .or_default()
                .push(proposal_ref);
        }
        for (group_id, refs) in refs_by_group {
            let list = serde_json::to_vec(&refs).map_err(db_err)?;
            out.insert(build_key(b"ProposalQueueRefs", &group_id), list);
        }
    }

    // Identity-level key material
    {
        let mut stmt = conn
            .prepare(
                "SELECT public_key, signature_key FROM openmls_signature_keys
                 WHERE provider_version = ?1",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map(params![STORAGE_VERSION], |row| {
                Ok::<(Vec<u8>, Vec<u8>), rusqlite::Error>((row.get(0)?, row.get(1)?))
            })
            .map_err(db_err)?;
        for row in rows {
            let (public_key, signature_key) = row.map_err(db_err)?;
            out.insert(build_key(b"SignatureKeyPair", &public_key), signature_key);
        }
    }
    {
        let mut stmt = conn
            .prepare(
                "SELECT public_key, key_pair FROM openmls_encryption_keys
                 WHERE provider_version = ?1",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map(params![STORAGE_VERSION], |row| {
                Ok::<(Vec<u8>, Vec<u8>), rusqlite::Error>((row.get(0)?, row.get(1)?))
            })
            .map_err(db_err)?;
        for row in rows {
            let (public_key, key_pair) = row.map_err(db_err)?;
            out.insert(build_key(b"EncryptionKeyPair", &public_key), key_pair);
        }
    }
    {
        let mut stmt = conn
            .prepare(
                "SELECT group_id, epoch_id, leaf_index, key_pairs FROM openmls_epoch_keys_pairs
                 WHERE provider_version = ?1",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map(params![STORAGE_VERSION], |row| {
                Ok::<(Vec<u8>, Vec<u8>, u32, Vec<u8>), rusqlite::Error>((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                ))
            })
            .map_err(db_err)?;
        for row in rows {
            let (group_id, epoch_id, leaf_index, key_pairs) = row.map_err(db_err)?;
            let mut key = Vec::with_capacity(group_id.len() + epoch_id.len() + 4);
            key.extend_from_slice(&group_id);
            key.extend_from_slice(&epoch_id);
            key.extend_from_slice(leaf_index.to_string().as_bytes());
            out.insert(build_key(b"EpochKeyPairs", &key), key_pairs);
        }
    }
    {
        let mut stmt = conn
            .prepare(
                "SELECT key_package_ref, key_package FROM openmls_key_packages
                 WHERE provider_version = ?1",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map(params![STORAGE_VERSION], |row| {
                Ok::<(Vec<u8>, Vec<u8>), rusqlite::Error>((row.get(0)?, row.get(1)?))
            })
            .map_err(db_err)?;
        for row in rows {
            let (hash_ref, key_package) = row.map_err(db_err)?;
            out.insert(build_key(b"KeyPackage", &hash_ref), key_package);
        }
    }
    {
        let mut stmt = conn
            .prepare(
                "SELECT psk_id, psk_bundle FROM openmls_psks
                 WHERE provider_version = ?1",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map(params![STORAGE_VERSION], |row| {
                Ok::<(Vec<u8>, Vec<u8>), rusqlite::Error>((row.get(0)?, row.get(1)?))
            })
            .map_err(db_err)?;
        for row in rows {
            let (psk_id, psk_bundle) = row.map_err(db_err)?;
            out.insert(build_key(b"Psk", &psk_id), psk_bundle);
        }
    }

    let mut encoded = BTreeMap::new();
    for (key, value) in out {
        encoded.insert(B64.encode(key), B64.encode(value));
    }
    Ok(encoded)
}

// ---------------------------------------------------------------------------
// Shared helpers
// ---------------------------------------------------------------------------

fn check_input_size(bytes: &[u8]) -> Result<(), SpikeError> {
    if bytes.is_empty() {
        return Err(SpikeError::Input("empty MLS message".into()));
    }
    if bytes.len() > MAX_INPUT_BYTES {
        return Err(SpikeError::TooLarge(MAX_INPUT_BYTES));
    }
    Ok(())
}

fn parse_key_package_with(crypto: &RustCrypto, bytes: &[u8]) -> Result<KeyPackage, SpikeError> {
    check_input_size(bytes)?;
    let mut cursor = bytes;
    let parsed = KeyPackageIn::tls_deserialize(&mut cursor).map_err(codec_err)?;
    parsed
        .validate(crypto, ProtocolVersion::Mls10)
        .map_err(mls_err)
}

fn parse_key_package(provider: &SqliteProvider<'_>, bytes: &[u8]) -> Result<KeyPackage, SpikeError> {
    parse_key_package_with(provider.crypto, bytes)
}

fn leaf_identity(leaf: &LeafNode) -> PublicIdentity {
    let handle = String::from_utf8_lossy(leaf.credential().serialized_content()).to_string();
    PublicIdentity::from_credential(handle, leaf.signature_key().as_slice().to_vec())
}

fn verify_leaf_identity(leaf: &LeafNode, expected: &PublicIdentity) -> Result<(), SpikeError> {
    let actual = leaf_identity(leaf);
    if actual.handle != expected.handle {
        return Err(SpikeError::Identity(format!(
            "expected handle {}, got {}",
            expected.handle, actual.handle
        )));
    }
    if actual.fingerprint != expected.fingerprint {
        return Err(SpikeError::Identity(
            "MLS signature key fingerprint does not match the expected identity".into(),
        ));
    }
    Ok(())
}

/// Inspect a published KeyPackage and return its claimed public identity.
pub fn inspect_key_package(bytes: &[u8]) -> Result<PublicIdentity, SpikeError> {
    let crypto = RustCrypto::default();
    let key_package = parse_key_package_with(&crypto, bytes)?;
    Ok(leaf_identity(key_package.leaf_node()))
}

/// Require a KeyPackage to match the expected handle and key fingerprint before use.
pub fn verify_key_package_identity(
    bytes: &[u8],
    expected: &PublicIdentity,
) -> Result<(), SpikeError> {
    let crypto = RustCrypto::default();
    let key_package = parse_key_package_with(&crypto, bytes)?;
    verify_leaf_identity(key_package.leaf_node(), expected)
}

fn snapshot_of(group: &MlsGroup) -> GroupSnapshot {
    GroupSnapshot {
        group_id: hex::encode(group.group_id().as_slice()),
        epoch: group.epoch().as_u64(),
        members: group
            .members()
            .map(|member| leaf_identity_from_member(&member))
            .collect(),
    }
}

fn leaf_identity_from_member(member: &Member) -> PublicIdentity {
    let handle = String::from_utf8_lossy(member.credential.serialized_content()).to_string();
    PublicIdentity::from_credential(handle, member.signature_key.clone())
}

/// 30 decimal digits for one party, matching the existing Kotlin `SafetyNumbers`
/// derivation (SHA-512, 5,200 iterations, version 1).
pub fn party_digits(fingerprint: &str, handle: &str) -> Result<String, SpikeError> {
    let normalized = fingerprint.trim().to_ascii_lowercase();
    if normalized.len() != 64 || !normalized.chars().all(|c| c.is_ascii_hexdigit()) {
        return Err(SpikeError::Identity(
            "full 64-hex fingerprint required for safety number".into(),
        ));
    }
    let key = hex::decode(&normalized).map_err(|e| SpikeError::Identity(e.to_string()))?;
    let id = handle.trim().to_ascii_lowercase();
    let mut hasher = Sha512::new();
    hasher.update([0u8, SAFETY_VERSION]);
    hasher.update(&key);
    hasher.update(id.as_bytes());
    let mut hash: [u8; 64] = hasher.finalize().into();
    for _ in 0..SAFETY_ITERATIONS {
        let mut next = Sha512::new();
        next.update(hash);
        next.update(&key);
        hash = next.finalize().into();
    }
    let mut digits = String::with_capacity(30);
    for chunk in 0..6 {
        let mut value: u64 = 0;
        for k in 0..5 {
            value = (value << 8) | u64::from(hash[chunk * 5 + k]);
        }
        digits.push_str(&format!("{:05}", value % 100_000));
    }
    Ok(digits)
}

/// The 60-digit safety number both devices display, derived from both identity
/// fingerprints and handles. This keeps the existing app's scheme unchanged.
pub fn safety_number(a: &PublicIdentity, b: &PublicIdentity) -> Result<String, SpikeError> {
    let a_digits = party_digits(&a.fingerprint, &a.handle)?;
    let b_digits = party_digits(&b.fingerprint, &b.handle)?;
    Ok(if a_digits <= b_digits {
        format!("{a_digits}{b_digits}")
    } else {
        format!("{b_digits}{a_digits}")
    })
}

/// Protocol-level self-description for evidence reports.
pub fn protocol_info() -> String {
    format!(
        "protocol={PROTOCOL_LABEL} ciphersuite={:?} mls=0.9.2 storage=sqlcipher",
        CIPHERSUITE
    )
}

#[cfg(test)]
mod storage_rollback_tests {
    use super::*;

    fn install_secret_failure_trigger(client: &MlsClient) {
        client
            .conn
            .execute_batch(
                "CREATE TRIGGER ss_test_fail_secret_insert
                 BEFORE INSERT ON openmls_group_data
                 WHEN NEW.data_type = 'message_secrets'
                 BEGIN SELECT RAISE(ABORT, 'injected storage failure'); END;
                 CREATE TRIGGER ss_test_fail_secret_update
                 BEFORE UPDATE ON openmls_group_data
                 WHEN NEW.data_type = 'message_secrets'
                 BEGIN SELECT RAISE(ABORT, 'injected storage failure'); END;",
            )
            .expect("install failure trigger");
    }

    fn remove_failure_trigger(client: &MlsClient) {
        client
            .conn
            .execute_batch(
                "DROP TRIGGER IF EXISTS ss_test_fail_secret_insert;
                 DROP TRIGGER IF EXISTS ss_test_fail_secret_update;",
            )
            .expect("remove failure trigger");
    }

    fn two_party_group() -> (MlsClient, MlsClient, String) {
        let mut alice = MlsClient::new("#alice").unwrap();
        let mut bob = MlsClient::new("#bob").unwrap();
        let bob_kp = bob.create_key_package().unwrap();
        let start = alice.create_group(&bob_kp).unwrap();
        bob.join_group(&start.welcome, alice.identity()).unwrap();
        (alice, bob, start.group_id)
    }

    #[test]
    fn a_message_opened_as_the_phone_died_is_not_lost_and_repeats_are_refused() {
        let path = std::env::temp_dir().join(format!("ss-opened-{}.db", std::process::id()));
        let _ = std::fs::remove_file(&path);
        let path = path.to_str().unwrap();
        let key = [7u8; 32];
        let mut ann = MlsClient::new("#ann").unwrap();
        let mut bob = MlsClient::create_db(path, &key, "#bob").unwrap();
        let g = ann.create_group(&bob.create_key_package().unwrap()).unwrap();
        let ann_fp = ann.identity().fingerprint.clone();
        bob.process_incoming_from(&g.welcome, "#ann", &ann_fp).unwrap();
        bob.forget_opened().unwrap();
        let first = ann.encrypt_for(&g.group_id, b"come and get me").unwrap();
        let second = ann.encrypt_for(&g.group_id, b"creek is up").unwrap();

        // Somebody else's name on it is refused, and does not use up the key.
        assert!(bob.process_incoming_from(&first, "#eve", &ann_fp).is_err());
        assert!(bob.process_incoming_from(&first, "#ann", &"0".repeat(64)).is_err());

        // Opened, and then the phone dies before the app can save the words.
        let opened = bob.process_incoming_from(&first, "#ann", &ann_fp).unwrap();
        assert_eq!(opened.plaintext, b"come and get me");
        drop(bob);
        let mut bob = MlsClient::open_db(path, &key).unwrap();
        assert!(bob.process_incoming_from(&first, "#eve", &ann_fp).is_err());
        let again = bob.process_incoming_from(&first, "#ann", &ann_fp).unwrap();
        assert_eq!(again.plaintext, b"come and get me");

        // Saved. From here a repeat is refused, straight away, later and after a restart.
        bob.forget_opened().unwrap();
        assert!(bob.process_incoming_from(&first, "#ann", &ann_fp).is_err());
        assert_eq!(
            bob.process_incoming_from(&second, "#ann", &ann_fp).unwrap().plaintext,
            b"creek is up"
        );
        bob.forget_opened().unwrap();
        drop(bob);
        let mut bob = MlsClient::open_db(path, &key).unwrap();
        for repeat in [&first, &second] {
            assert!(bob.process_incoming_from(repeat, "#ann", &ann_fp).is_err());
        }
        let third = ann.encrypt_for(&g.group_id, b"still here").unwrap();
        assert_eq!(
            bob.process_incoming_from(&third, "#ann", &ann_fp).unwrap().plaintext,
            b"still here"
        );
        drop(bob);
        let _ = std::fs::remove_file(path);
    }

    #[test]
    fn only_the_owner_can_change_a_group() {
        let mut ann = MlsClient::new("#ann").unwrap();
        let mut bob = MlsClient::new("#bob").unwrap();
        let mut cat = MlsClient::new("#cat").unwrap();
        let spy = MlsClient::new("#spy").unwrap();
        let dan = MlsClient::new("#dan").unwrap();
        let g = ann
            .create_group_multi(&[
                bob.create_key_package().unwrap(),
                cat.create_key_package().unwrap(),
            ])
            .unwrap();
        let ann_fp = ann.identity().fingerprint.clone();
        for member in [&mut bob, &mut cat] {
            member.process_incoming_from(&g.welcome, "#ann", &ann_fp).unwrap();
        }
        let gid = group_id_bytes(&g.group_id).unwrap();
        // Bob runs a changed app that skips the owner check and adds a stranger.
        let provider = SqliteProvider::new(&bob.conn, &bob.crypto);
        let kp = parse_key_package(&provider, &spy.create_key_package().unwrap()).unwrap();
        let (commit, _, _) = bob
            .groups
            .get_mut(&gid)
            .unwrap()
            .add_members(&provider, &bob.signer, &[kp])
            .unwrap();
        let bob_fp = bob.identity.fingerprint.clone();
        for member in [&mut cat, &mut ann] {
            let refused = member.process_incoming_from(&commit.to_bytes().unwrap(), "#bob", &bob_fp);
            assert!(refused.is_err());
            assert_eq!(member.snapshot_group(&g.group_id).unwrap().members.len(), 3);
        }
        // The group still works, and the owner can still add someone.
        let added = ann.add_members(&g.group_id, &[dan.create_key_package().unwrap()]).unwrap();
        cat.process_incoming_from(&added.commit, "#ann", &ann_fp).unwrap();
        assert_eq!(cat.snapshot_group(&g.group_id).unwrap().members.len(), 4);
        let hello = ann.encrypt_for(&g.group_id, b"still here").unwrap();
        let opened = cat.process_incoming_from(&hello, "#ann", &ann_fp).unwrap();
        assert_eq!(opened.plaintext, b"still here");
    }

    #[test]
    fn chats_made_by_an_older_version_learn_to_accept_late_messages() {
        let dir = std::env::temp_dir().join(format!("ss-late-{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let path = dir.join("bob.db");
        let path = path.to_str().unwrap();
        remove_db_files(path);
        let key = [7u8; DB_KEY_BYTES];
        let mut alice = MlsClient::new("#alice").unwrap();
        let mut bob = MlsClient::create_db(path, &key, "#bob").unwrap();
        let start = alice.create_group(&bob.create_key_package().unwrap()).unwrap();
        bob.join_group(&start.welcome, alice.identity()).unwrap();
        {
            let old = MlsGroupJoinConfig::builder()
                .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
                .padding_size(MLS_PADDING_BYTES)
                .use_ratchet_tree_extension(true)
                .build();
            let provider = SqliteProvider::new(&bob.conn, &bob.crypto);
            for group in bob.groups.values_mut() {
                group.set_configuration(provider.storage(), &old).unwrap();
            }
        }
        drop(bob);

        let mut bob = MlsClient::open_db(path, &key).unwrap();
        let late = alice.encrypt(b"late").unwrap();
        for _ in 0..40 {
            let ct = alice.encrypt(b"newer").unwrap();
            bob.decrypt(&ct).unwrap();
        }
        assert_eq!(bob.decrypt(&late).unwrap(), b"late");
        assert!(bob.decrypt(&late).is_err(), "a used key must be gone");
        drop(bob);
        remove_db_files(path);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn failed_encrypt_rolls_back_the_sending_ratchet() {
        let (mut alice, mut bob, _gid) = two_party_group();
        let before = alice.encrypt(b"before failure").unwrap();
        assert_eq!(bob.decrypt(&before).unwrap(), b"before failure");

        install_secret_failure_trigger(&alice);
        let failed = alice.encrypt(b"must fail");
        remove_failure_trigger(&alice);
        assert!(failed.is_err(), "injected storage failure must surface");
        assert!(
            alice.poisoned.is_none(),
            "rollback reload must leave the engine usable"
        );

        let after = alice.encrypt(b"after rollback").unwrap();
        assert_eq!(bob.decrypt(&after).unwrap(), b"after rollback");
        let reply = bob.encrypt(b"reply after rollback").unwrap();
        assert_eq!(alice.decrypt(&reply).unwrap(), b"reply after rollback");
    }

    #[test]
    fn failed_decrypt_rolls_back_the_receiving_ratchet() {
        let (mut alice, mut bob, _gid) = two_party_group();
        let ct = alice.encrypt(b"retry after rollback").unwrap();

        install_secret_failure_trigger(&bob);
        assert!(bob.process_incoming(&ct).is_err());
        remove_failure_trigger(&bob);
        assert!(bob.poisoned.is_none());

        // The same ciphertext must still decrypt: the failed attempt rolled back.
        let result = bob.process_incoming(&ct).unwrap();
        assert_eq!(result.plaintext, b"retry after rollback");
        // The sender's next message still works at the same epoch.
        let next = alice.encrypt(b"next").unwrap();
        assert_eq!(bob.process_incoming(&next).unwrap().plaintext, b"next");
    }

    #[test]
    fn failed_commit_merge_rolls_back_and_can_be_retried() {
        let mut alice = MlsClient::new("#alice").unwrap();
        let mut bob = MlsClient::new("#bob").unwrap();
        let mut carol = MlsClient::new("#carol").unwrap();
        let bob_kp = bob.create_key_package().unwrap();
        let carol_kp = carol.create_key_package().unwrap();
        let start = alice.create_group_multi(&[bob_kp, carol_kp]).unwrap();
        let gid = start.group_id.clone();
        bob.process_incoming(&start.welcome).unwrap();
        carol.process_incoming(&start.welcome).unwrap();
        let dave = MlsClient::new("#dave").unwrap();
        let dave_kp = dave.create_key_package().unwrap();
        let change = alice.add_members(&gid, &[dave_kp]).unwrap();

        // Fail the new-epoch message-secrets write while Bob merges the commit.
        install_secret_failure_trigger(&bob);
        assert!(bob.process_incoming(&change.commit).is_err());
        remove_failure_trigger(&bob);
        assert!(bob.poisoned.is_none());
        assert_eq!(bob.snapshot_group(&gid).unwrap().epoch, 1);

        // The same commit applies cleanly on retry and the new epoch works.
        assert_eq!(bob.process_incoming(&change.commit).unwrap().kind, "commit");
        assert_eq!(bob.snapshot_group(&gid).unwrap().epoch, 2);
        assert_eq!(bob.snapshot_group(&gid).unwrap().members.len(), 4);
        let ct = alice.encrypt_for(&gid, b"after retried commit").unwrap();
        assert_eq!(
            bob.process_incoming(&ct).unwrap().plaintext,
            b"after retried commit"
        );
    }

    #[test]
    fn payload_padding_hides_small_size_differences_but_not_large_ones() {
        let (mut alice, mut bob, _gid) = two_party_group();
        let short = alice.encrypt(b"hi").unwrap();
        let longer = alice.encrypt(&vec![b'x'; 200]).unwrap();
        assert_eq!(short.len(), longer.len());
        assert_eq!(bob.decrypt(&short).unwrap(), b"hi");
        assert_eq!(bob.decrypt(&longer).unwrap(), vec![b'x'; 200]);
        let large = alice.encrypt(&vec![b'y'; 600]).unwrap();
        assert!(large.len() > short.len());
        assert_eq!(bob.decrypt(&large).unwrap(), vec![b'y'; 600]);
    }

    #[test]
    fn queue_exporter_is_shared_and_separate_from_hop_channels() {
        let (alice, bob, gid) = two_party_group();
        let from_alice = alice.group_hop_key(&gid, "queue", 32).unwrap();
        let from_bob = bob.group_hop_key(&gid, "queue", 32).unwrap();
        assert_eq!(from_alice.len(), 32);
        assert_eq!(from_alice, from_bob);
        let channel = alice.group_hop_key(&gid, "channel", 32).unwrap();
        assert_ne!(from_alice, channel);
        assert!(alice.group_hop_key(&gid, "bogus", 32).is_err());
    }
}
