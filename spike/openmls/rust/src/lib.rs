//! OpenMLS (RFC 9420) evaluation spike for Secret Squirrel 0.3.0.
//!
//! This crate is a standalone spike. It is not a dependency of `app/build.gradle`
//! and must not be described as production E2EE until the ADR-0001 gates pass.
//! OpenMLS provides the MLS protocol and cryptographic operations; this crate only
//! adapts its public API to the small surface Secret Squirrel needs for evaluation.

use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine as _;
use openmls::prelude::{tls_codec::*, *};
use openmls_basic_credential::SignatureKeyPair;
use openmls_rust_crypto::OpenMlsRustCrypto;
use sha2::{Digest, Sha256, Sha512};
use std::collections::BTreeMap;
use thiserror::Error;

pub mod ffi;

uniffi::setup_scaffolding!();

/// Cipher suite fixed for the spike: the RFC 9420 mandatory-to-implement suite.
pub const CIPHERSUITE: Ciphersuite = Ciphersuite::MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519;

const PROTOCOL_LABEL: &str = "ss-mls-spike-v1";
const STATE_SCHEMA: &str = "ss-mls-spike-state-v1";
const MAX_INPUT_BYTES: usize = 256 * 1024;
const MAX_PLAINTEXT_BYTES: usize = 64 * 1024;
const MAX_STATE_BYTES: usize = 8 * 1024 * 1024;
const MLS_PADDING_BYTES: usize = 64;
const SAFETY_VERSION: u8 = 1;
const SAFETY_ITERATIONS: usize = 5200;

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
}

fn mls_err(error: impl std::fmt::Display) -> SpikeError {
    SpikeError::Mls(error.to_string())
}

fn codec_err(error: impl std::fmt::Display) -> SpikeError {
    SpikeError::Codec(error.to_string())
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

/// Plaintext spike-only state snapshot used for reboot/recovery tests.
///
/// This includes private key material and MLS group secrets. It exists only for
/// the evaluation spike and must be stored in private storage (mode 0600 in the
/// test harness). Production persistence must wrap state in the app's encrypted
/// vault / Android Keystore-backed storage instead of using this format.
#[derive(serde::Serialize, serde::Deserialize)]
struct PersistedState {
    schema: String,
    handle: String,
    fingerprint: String,
    signature_public_key: String,
    group_id: Option<String>,
    storage: BTreeMap<String, String>,
}

/// One client identity and its optional active MLS group.
///
/// Keys and group state remain inside OpenMLS/the Rust provider. Callers receive
/// only public identities, serialized KeyPackages, MLs wire messages and plaintext
/// from authenticated application messages.
pub struct MlsClient {
    provider: OpenMlsRustCrypto,
    signer: SignatureKeyPair,
    credential_with_key: CredentialWithKey,
    identity: PublicIdentity,
    group: Option<MlsGroup>,
    padding_bytes: usize,
}

impl MlsClient {
    /// Generate a fresh synthetic identity with the spike's existing 64-byte padding.
    /// In the production app this will be bound to the existing Android Keystore identity
    /// key; the spike keeps an Ed25519 key inside OpenMLS storage.
    pub fn new(handle: &str) -> Result<Self, SpikeError> {
        Self::new_with_padding(handle, MLS_PADDING_BYTES)
    }

    /// Generate a fresh synthetic identity with an explicit MLS padding configuration.
    /// Measurement probes use this to isolate padding boundaries; the app and existing
    /// lab APK paths always use `new()` and therefore keep the 64-byte default.
    pub fn new_with_padding(handle: &str, padding_bytes: usize) -> Result<Self, SpikeError> {
        let handle = handle.trim();
        if handle.is_empty() || handle.len() > 64 {
            return Err(SpikeError::Input("handle must be 1..=64 bytes".into()));
        }
        if padding_bytes > MAX_PLAINTEXT_BYTES {
            return Err(SpikeError::Input("padding exceeds limit".into()));
        }
        let provider = OpenMlsRustCrypto::default();
        let signer = SignatureKeyPair::new(CIPHERSUITE.signature_algorithm()).map_err(mls_err)?;
        signer.store(provider.storage()).map_err(mls_err)?;
        let signature_public_key = signer.to_public_vec();
        let credential = BasicCredential::new(handle.as_bytes().to_vec());
        let credential_with_key = CredentialWithKey {
            credential: credential.into(),
            signature_key: signature_public_key.clone().into(),
        };
        let identity = PublicIdentity::from_credential(handle.to_string(), signature_public_key);
        Ok(Self {
            provider,
            signer,
            credential_with_key,
            identity,
            group: None,
            padding_bytes,
        })
    }

    pub fn identity(&self) -> &PublicIdentity {
        &self.identity
    }

    pub fn padding_bytes(&self) -> usize {
        self.padding_bytes
    }

    /// Publish one one-time KeyPackage for another member to add.
    pub fn create_key_package(&self) -> Result<Vec<u8>, SpikeError> {
        let bundle = KeyPackage::builder()
            .build(
                CIPHERSUITE,
                &self.provider,
                &self.signer,
                self.credential_with_key.clone(),
            )
            .map_err(mls_err)?;
        bundle
            .key_package()
            .tls_serialize_detached()
            .map_err(codec_err)
    }

    /// Create a two-party group and add the peer identified by its KeyPackage.
    /// The returned commit and welcome are MLS wire messages for the delivery service.
    pub fn create_group(&mut self, peer_key_package: &[u8]) -> Result<GroupStart, SpikeError> {
        self.create_group_with_key_packages(&[peer_key_package])
    }

    /// Create a group with one or more peers from their one-time KeyPackages. Measurement
    /// probes use this for 2/5/10-member groups; `create_group` keeps the existing
    /// two-party API and behavior unchanged.
    pub fn create_group_with_key_packages(
        &mut self,
        peer_key_packages: &[&[u8]],
    ) -> Result<GroupStart, SpikeError> {
        if self.group.is_some() {
            return Err(SpikeError::State(
                "group already exists on this client".into(),
            ));
        }
        if peer_key_packages.is_empty() {
            return Err(SpikeError::Input("at least one peer KeyPackage required".into()));
        }
        let mut parsed = Vec::with_capacity(peer_key_packages.len());
        for bytes in peer_key_packages {
            parsed.push(parse_key_package(&self.provider, bytes)?);
        }
        let config = MlsGroupCreateConfig::builder()
            .ciphersuite(CIPHERSUITE)
            .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
            .padding_size(self.padding_bytes)
            .use_ratchet_tree_extension(true)
            .build();
        let mut group = MlsGroup::new(
            &self.provider,
            &self.signer,
            &config,
            self.credential_with_key.clone(),
        )
        .map_err(mls_err)?;
        let (commit_out, welcome_out, _group_info) = group
            .add_members(&self.provider, &self.signer, &parsed)
            .map_err(mls_err)?;
        group
            .merge_pending_commit(&self.provider)
            .map_err(mls_err)?;
        let result = GroupStart {
            commit: commit_out.to_bytes().map_err(mls_err)?,
            welcome: welcome_out.to_bytes().map_err(mls_err)?,
            group_id: hex::encode(group.group_id().as_slice()),
            epoch: group.epoch().as_u64(),
        };
        self.group = Some(group);
        Ok(result)
    }

    /// Join a group from a Welcome, requiring the Welcome sender to match the
    /// expected peer identity and fingerprint.
    pub fn join_group(
        &mut self,
        welcome_bytes: &[u8],
        expected_peer: &PublicIdentity,
    ) -> Result<GroupSnapshot, SpikeError> {
        if self.group.is_some() {
            return Err(SpikeError::State(
                "group already exists on this client".into(),
            ));
        }
        check_input_size(welcome_bytes)?;
        let message = MlsMessageIn::tls_deserialize_exact(welcome_bytes).map_err(codec_err)?;
        let welcome = match message.extract() {
            MlsMessageBodyIn::Welcome(welcome) => welcome,
            _ => return Err(SpikeError::Input("MLS message is not a Welcome".into())),
        };
        let config = MlsGroupJoinConfig::builder()
            .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
            .padding_size(self.padding_bytes)
            .use_ratchet_tree_extension(true)
            .build();
        let staged = StagedWelcome::new_from_welcome(&self.provider, &config, welcome, None)
            .map_err(mls_err)?;
        verify_leaf_identity(staged.welcome_sender().map_err(mls_err)?, expected_peer)?;
        let group = staged.into_group(&self.provider).map_err(mls_err)?;
        let snapshot = snapshot_of(&group);
        self.group = Some(group);
        Ok(snapshot)
    }

    /// Encrypt an application message. Application messages are always MLS private
    /// messages even though the handshake wire-format policy is configured explicitly.
    pub fn encrypt(&mut self, plaintext: &[u8]) -> Result<Vec<u8>, SpikeError> {
        if plaintext.is_empty() || plaintext.len() > MAX_PLAINTEXT_BYTES {
            return Err(SpikeError::Input(format!(
                "plaintext must be 1..={MAX_PLAINTEXT_BYTES} bytes"
            )));
        }
        let group = self
            .group
            .as_mut()
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        let message = group
            .create_message(&self.provider, &self.signer, plaintext)
            .map_err(mls_err)?;
        message.to_bytes().map_err(mls_err)
    }

    /// Encrypt an application message with caller-supplied MLS additional
    /// authenticated data. Measurement and review probes use this to quantify
    /// authenticated metadata overhead without changing the default app path.
    pub fn encrypt_with_aad(
        &mut self,
        plaintext: &[u8],
        aad: &[u8],
    ) -> Result<Vec<u8>, SpikeError> {
        if plaintext.is_empty() || plaintext.len() > MAX_PLAINTEXT_BYTES {
            return Err(SpikeError::Input(format!(
                "plaintext must be 1..={MAX_PLAINTEXT_BYTES} bytes"
            )));
        }
        if aad.len() > MAX_INPUT_BYTES {
            return Err(SpikeError::TooLarge(MAX_INPUT_BYTES));
        }
        let group = self
            .group
            .as_mut()
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        group.set_aad(aad.to_vec());
        let message = group
            .create_message(&self.provider, &self.signer, plaintext)
            .map_err(mls_err)?;
        message.to_bytes().map_err(mls_err)
    }

    /// Decrypt and authenticate one MLS application message.
    pub fn decrypt(&mut self, ciphertext: &[u8]) -> Result<Vec<u8>, SpikeError> {
        self.decrypt_with_aad(ciphertext).map(|(plaintext, _)| plaintext)
    }

    /// Decrypt an MLS application message and return its authenticated data
    /// alongside the plaintext. The receiver must verify/consume the AAD as
    /// part of its application protocol.
    pub fn decrypt_with_aad(
        &mut self,
        ciphertext: &[u8],
    ) -> Result<(Vec<u8>, Vec<u8>), SpikeError> {
        check_input_size(ciphertext)?;
        let group = self
            .group
            .as_mut()
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        let message = MlsMessageIn::tls_deserialize_exact(ciphertext).map_err(codec_err)?;
        let protocol_message = message.try_into_protocol_message().map_err(mls_err)?;
        let processed = group
            .process_message(&self.provider, protocol_message)
            .map_err(mls_err)?;
        let aad = processed.aad().to_vec();
        match processed.into_content() {
            ProcessedMessageContent::ApplicationMessage(application) => {
                Ok((application.into_bytes(), aad))
            }
            // The spike only accepts application messages through decrypt();
            // proposals, commits, own-message echoes and any feature-gated variants
            // are rejected rather than silently treated as message text.
            _ => Err(SpikeError::State(
                "message is not an application message".into(),
            )),
        }
    }

    pub fn snapshot(&self) -> Result<GroupSnapshot, SpikeError> {
        self.group
            .as_ref()
            .map(snapshot_of)
            .ok_or_else(|| SpikeError::State("no active group".into()))
    }

    pub fn epoch(&self) -> Result<u64, SpikeError> {
        self.group
            .as_ref()
            .map(|group| group.epoch().as_u64())
            .ok_or_else(|| SpikeError::State("no active group".into()))
    }

    /// Drop the in-memory handle and reload the group from the provider's storage.
    /// This demonstrates that MLS state is held in the storage provider rather than
    /// only in the group object; production persistence will use encrypted storage.
    pub fn reload_group_from_storage(&mut self) -> Result<GroupSnapshot, SpikeError> {
        let group_id = self
            .group
            .as_ref()
            .map(|group| group.group_id().clone())
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        self.group = None;
        let reloaded = MlsGroup::load(self.provider.storage(), &group_id)
            .map_err(mls_err)?
            .ok_or_else(|| SpikeError::State("group not found in provider storage".into()))?;
        let snapshot = snapshot_of(&reloaded);
        self.group = Some(reloaded);
        Ok(snapshot)
    }

    /// Serialize the spike client state for reboot/recovery tests.
    ///
    /// Spike-only: this blob contains private key material and group secrets.
    /// Never log, transmit or commit it. Production persistence must encrypt it.
    pub fn export_state(&self) -> Result<Vec<u8>, SpikeError> {
        let values = self
            .provider
            .storage()
            .values
            .read()
            .map_err(|_| SpikeError::State("provider storage lock poisoned".into()))?;
        let mut storage = BTreeMap::new();
        for (key, value) in values.iter() {
            storage.insert(B64.encode(key), B64.encode(value));
        }
        let persisted = PersistedState {
            schema: STATE_SCHEMA.to_string(),
            handle: self.identity.handle.clone(),
            fingerprint: self.identity.fingerprint.clone(),
            signature_public_key: hex::encode(&self.identity.signature_public_key),
            group_id: self
                .group
                .as_ref()
                .map(|group| hex::encode(group.group_id().as_slice())),
            storage,
        };
        serde_json::to_vec(&persisted)
            .map_err(|error| SpikeError::State(format!("state serialization failed: {error}")))
    }

    /// Restore a client from `export_state` bytes and reload its MLS group.
    pub fn import_state(bytes: &[u8]) -> Result<Self, SpikeError> {
        if bytes.is_empty() || bytes.len() > MAX_STATE_BYTES {
            return Err(SpikeError::Input(format!(
                "state must be 1..={MAX_STATE_BYTES} bytes"
            )));
        }
        let persisted: PersistedState = serde_json::from_slice(bytes)
            .map_err(|error| SpikeError::State(format!("state parse failed: {error}")))?;
        if persisted.schema != STATE_SCHEMA {
            return Err(SpikeError::State(format!(
                "unsupported state schema {}",
                persisted.schema
            )));
        }
        let signature_public_key = hex::decode(&persisted.signature_public_key)
            .map_err(|error| SpikeError::State(format!("bad signature key: {error}")))?;
        let identity =
            PublicIdentity::from_credential(persisted.handle.clone(), signature_public_key.clone());
        if identity.fingerprint != persisted.fingerprint {
            return Err(SpikeError::Identity(
                "persisted identity fingerprint does not match its signature key".into(),
            ));
        }
        let provider = OpenMlsRustCrypto::default();
        {
            let mut values = provider
                .storage()
                .values
                .write()
                .map_err(|_| SpikeError::State("provider storage lock poisoned".into()))?;
            for (key_b64, value_b64) in &persisted.storage {
                let key = B64
                    .decode(key_b64)
                    .map_err(|error| SpikeError::State(format!("bad state key: {error}")))?;
                let value = B64
                    .decode(value_b64)
                    .map_err(|error| SpikeError::State(format!("bad state value: {error}")))?;
                values.insert(key, value);
            }
        }
        let signer = SignatureKeyPair::read(
            provider.storage(),
            &signature_public_key,
            CIPHERSUITE.signature_algorithm(),
        )
        .ok_or_else(|| SpikeError::State("signing key missing from persisted state".into()))?;
        let credential = BasicCredential::new(persisted.handle.as_bytes().to_vec());
        let credential_with_key = CredentialWithKey {
            credential: credential.into(),
            signature_key: signature_public_key.into(),
        };
        let group = match persisted.group_id {
            Some(group_id_hex) => {
                let group_id_bytes = hex::decode(&group_id_hex)
                    .map_err(|error| SpikeError::State(format!("bad group id: {error}")))?;
                let group_id = GroupId::from_slice(&group_id_bytes);
                Some(
                    MlsGroup::load(provider.storage(), &group_id)
                        .map_err(mls_err)?
                        .ok_or_else(|| {
                            SpikeError::State("group missing from persisted state".into())
                        })?,
                )
            }
            None => None,
        };
        Ok(Self {
            provider,
            signer,
            credential_with_key,
            identity,
            group,
            padding_bytes: MLS_PADDING_BYTES,
        })
    }
}

fn check_input_size(bytes: &[u8]) -> Result<(), SpikeError> {
    if bytes.is_empty() {
        return Err(SpikeError::Input("empty MLS message".into()));
    }
    if bytes.len() > MAX_INPUT_BYTES {
        return Err(SpikeError::TooLarge(MAX_INPUT_BYTES));
    }
    Ok(())
}

fn parse_key_package(provider: &OpenMlsRustCrypto, bytes: &[u8]) -> Result<KeyPackage, SpikeError> {
    check_input_size(bytes)?;
    let mut cursor = bytes;
    let parsed = KeyPackageIn::tls_deserialize(&mut cursor).map_err(codec_err)?;
    parsed
        .validate(provider.crypto(), ProtocolVersion::Mls10)
        .map_err(mls_err)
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
    let provider = OpenMlsRustCrypto::default();
    let key_package = parse_key_package(&provider, bytes)?;
    Ok(leaf_identity(key_package.leaf_node()))
}

/// Require a KeyPackage to match the expected handle and key fingerprint before use.
pub fn verify_key_package_identity(
    bytes: &[u8],
    expected: &PublicIdentity,
) -> Result<(), SpikeError> {
    let provider = OpenMlsRustCrypto::default();
    let key_package = parse_key_package(&provider, bytes)?;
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
        "protocol={PROTOCOL_LABEL} ciphersuite={:?} mls=0.9.2",
        CIPHERSUITE
    )
}
