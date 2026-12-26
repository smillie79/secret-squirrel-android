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
use std::collections::{BTreeMap, HashMap};
use thiserror::Error;

pub mod ffi;

uniffi::setup_scaffolding!();

/// Cipher suite fixed for the spike: the RFC 9420 mandatory-to-implement suite.
pub const CIPHERSUITE: Ciphersuite = Ciphersuite::MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519;

const PROTOCOL_LABEL: &str = "ss-mls-spike-v1";
const STATE_SCHEMA_V1: &str = "ss-mls-spike-state-v1";
const STATE_SCHEMA: &str = "ss-mls-spike-state-v2";
const MAX_GROUPS: usize = 8;
const MAX_MEMBERS: usize = 16;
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
    storage: BTreeMap<String, String>,
}

/// One client identity and its MLS groups (one per conversation).
///
/// Keys and group state remain inside OpenMLS/the Rust provider. Callers receive
/// only public identities, serialized KeyPackages, MLs wire messages and plaintext
/// from authenticated application messages.
pub struct MlsClient {
    provider: OpenMlsRustCrypto,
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
}

/// Result of a membership-changing commit (add, remove, leave).
#[derive(Clone, Debug)]
pub struct MembershipChange {
    pub group_id: String,
    pub epoch: u64,
    pub commit: Vec<u8>,
    pub welcome: Vec<u8>,
}

/// Result of processing one incoming MLS message.
#[derive(Clone, Debug)]
pub struct ProcessResult {
    pub group_id: String,
    pub epoch: u64,
    /// "application" | "commit" | "proposal" | "welcome" | "own" | "other"
    pub kind: String,
    pub plaintext: Vec<u8>,
}

fn group_id_bytes(group_id_hex: &str) -> Result<Vec<u8>, SpikeError> {
    let trimmed = group_id_hex.trim();
    if trimmed.is_empty() || trimmed.len() > 64 {
        return Err(SpikeError::Input("invalid group id".into()));
    }
    hex::decode(trimmed).map_err(|e| SpikeError::Input(format!("bad group id: {e}")))
}

fn group_config() -> MlsGroupCreateConfig {
    MlsGroupCreateConfig::builder()
        .ciphersuite(CIPHERSUITE)
        .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
        .padding_size(MLS_PADDING_BYTES)
        .use_ratchet_tree_extension(true)
        .build()
}

fn join_config() -> MlsGroupJoinConfig {
    MlsGroupJoinConfig::builder()
        .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
        .padding_size(MLS_PADDING_BYTES)
        .use_ratchet_tree_extension(true)
        .build()
}

impl MlsClient {
    /// Generate a fresh synthetic identity. In the production app this will be bound
    /// to the existing Android Keystore identity key; the spike keeps an Ed25519 key
    /// inside OpenMLS storage.
    pub fn new(handle: &str) -> Result<Self, SpikeError> {
        let handle = handle.trim();
        if handle.is_empty() || handle.len() > 64 {
            return Err(SpikeError::Input("handle must be 1..=64 bytes".into()));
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
            groups: HashMap::new(),
            primary: None,
            contact_to_group: HashMap::new(),
            group_owners: HashMap::new(),
        })
    }

    pub fn identity(&self) -> &PublicIdentity {
        &self.identity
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
        if 1 + 1 > MAX_MEMBERS {
            return Err(SpikeError::Input("group too large".into()));
        }
        let peer_key_package = parse_key_package(&self.provider, peer_key_package)?;
        let peer = leaf_identity(peer_key_package.leaf_node());
        let mut group = MlsGroup::new(
            &self.provider,
            &self.signer,
            &group_config(),
            self.credential_with_key.clone(),
        )
        .map_err(mls_err)?;
        let (commit_out, welcome_out, _group_info) = group
            .add_members(
                &self.provider,
                &self.signer,
                std::slice::from_ref(&peer_key_package),
            )
            .map_err(mls_err)?;
        group.merge_pending_commit(&self.provider).map_err(mls_err)?;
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
        let mut key_packages = Vec::with_capacity(peer_key_packages.len());
        for bytes in peer_key_packages {
            key_packages.push(parse_key_package(&self.provider, bytes)?);
        }
        let mut group = MlsGroup::new(
            &self.provider,
            &self.signer,
            &group_config(),
            self.credential_with_key.clone(),
        )
        .map_err(mls_err)?;
        let (commit_out, welcome_out, _group_info) = group
            .add_members(&self.provider, &self.signer, &key_packages)
            .map_err(mls_err)?;
        group.merge_pending_commit(&self.provider).map_err(mls_err)?;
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
        let group = self.welcome_into_group(welcome_bytes, Some(expected_peer))?;
        let snapshot = snapshot_of(&group);
        let gid = group.group_id().as_slice().to_vec();
        self.groups.insert(gid.clone(), group);
        self.primary = Some(gid.clone());
        self.contact_to_group.insert(expected_peer.handle.to_lowercase(), gid.clone());
        self.group_owners.insert(gid, expected_peer.fingerprint.clone());
        Ok(snapshot)
    }

    fn welcome_into_group(
        &self,
        welcome_bytes: &[u8],
        expected_peer: Option<&PublicIdentity>,
    ) -> Result<MlsGroup, SpikeError> {
        check_input_size(welcome_bytes)?;
        let message = MlsMessageIn::tls_deserialize_exact(welcome_bytes).map_err(codec_err)?;
        let welcome = match message.extract() {
            MlsMessageBodyIn::Welcome(welcome) => welcome,
            _ => return Err(SpikeError::Input("MLS message is not a Welcome".into())),
        };
        let staged = StagedWelcome::new_from_welcome(&self.provider, &join_config(), welcome, None)
            .map_err(mls_err)?;
        let sender = staged.welcome_sender().map_err(mls_err)?;
        if let Some(expected) = expected_peer {
            verify_leaf_identity(sender, expected)?;
        }
        staged.into_group(&self.provider).map_err(mls_err)
    }

    /// Add members to an existing group (owner only). Returns the Commit for existing
    /// members and the Welcome for the new member(s).
    pub fn add_members(
        &mut self,
        group_id_hex: &str,
        peer_key_packages: &[Vec<u8>],
    ) -> Result<MembershipChange, SpikeError> {
        if peer_key_packages.is_empty() {
            return Err(SpikeError::Input("at least one member is required".into()));
        }
        let gid = group_id_bytes(group_id_hex)?;
        self.require_owner(&gid)?;
        let mut key_packages = Vec::with_capacity(peer_key_packages.len());
        for bytes in peer_key_packages {
            key_packages.push(parse_key_package(&self.provider, bytes)?);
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
            .add_members(&self.provider, &self.signer, &key_packages)
            .map_err(mls_err)?;
        group.merge_pending_commit(&self.provider).map_err(mls_err)?;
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
        let gid = group_id_bytes(group_id_hex)?;
        self.require_owner(&gid)?;
        let fingerprint = member_fingerprint.trim().to_ascii_lowercase();
        if fingerprint == self.identity.fingerprint {
            return Err(SpikeError::Input(
                "use leave_group to leave the group".into(),
            ));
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
        let leaf = group
            .members()
            .find(|member| leaf_identity_from_member(member).fingerprint == fingerprint)
            .map(|member| member.index)
            .ok_or_else(|| SpikeError::State("member not in group".into()))?;
        let (commit_out, _welcome, _group_info) = group
            .remove_members(&self.provider, &self.signer, &[leaf])
            .map_err(mls_err)?;
        group.merge_pending_commit(&self.provider).map_err(mls_err)?;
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
        let gid = group_id_bytes(group_id_hex)?;
        self.require_owner(&gid)?;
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
            .load_psks(self.provider.storage())
            .map_err(mls_err)?
            .build(self.provider.rand(), self.provider.crypto(), &self.signer, |_| true)
            .map_err(mls_err)?
            .stage_commit(&self.provider)
            .map_err(mls_err)?;
        let welcome: Vec<u8> = match bundle.to_welcome_msg() {
            Some(message) => message.to_bytes().map_err(mls_err)?,
            None => Vec::new(),
        };
        let (commit_out, _welcome_msg, _group_info) = bundle.into_contents();
        group.merge_pending_commit(&self.provider).map_err(mls_err)?;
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
        let gid = group_id_bytes(group_id_hex)?;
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
        let proposal_out = group.leave_group(&self.provider, &self.signer).map_err(mls_err)?;
        let epoch = group.epoch().as_u64();
        let commit = proposal_out.to_bytes().map_err(mls_err)?;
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
        self.encrypt_for_bytes(&gid, plaintext)
    }

    /// Encrypt an application message for a specific group.
    pub fn encrypt_for(
        &mut self,
        group_id_hex: &str,
        plaintext: &[u8],
    ) -> Result<Vec<u8>, SpikeError> {
        let gid = group_id_bytes(group_id_hex)?;
        self.encrypt_for_bytes(&gid, plaintext)
    }

    fn encrypt_for_bytes(&mut self, gid: &[u8], plaintext: &[u8]) -> Result<Vec<u8>, SpikeError> {
        if plaintext.is_empty() || plaintext.len() > MAX_PLAINTEXT_BYTES {
            return Err(SpikeError::Input(format!(
                "plaintext must be 1..={MAX_PLAINTEXT_BYTES} bytes"
            )));
        }
        let group = self
            .groups
            .get_mut(gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        let message = group
            .create_message(&self.provider, &self.signer, plaintext)
            .map_err(mls_err)?;
        message.to_bytes().map_err(mls_err)
    }

    /// Legacy single-group API: decrypt and authenticate one MLS application message
    /// on the primary group.
    pub fn decrypt(&mut self, ciphertext: &[u8]) -> Result<Vec<u8>, SpikeError> {
        check_input_size(ciphertext)?;
        let gid = self
            .primary
            .clone()
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        let message = MlsMessageIn::tls_deserialize_exact(ciphertext).map_err(codec_err)?;
        let protocol_message = message.try_into_protocol_message().map_err(mls_err)?;
        let group = self
            .groups
            .get_mut(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        let processed = group
            .process_message(&self.provider, protocol_message)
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
    pub fn process_incoming(&mut self, ciphertext: &[u8]) -> Result<ProcessResult, SpikeError> {
        check_input_size(ciphertext)?;
        let message = MlsMessageIn::tls_deserialize_exact(ciphertext).map_err(codec_err)?;
        if let MlsMessageBodyIn::Welcome(welcome) = message.clone().extract() {
            if self.groups.len() >= MAX_GROUPS {
                return Err(SpikeError::State(format!(
                    "at most {MAX_GROUPS} encrypted chats per identity"
                )));
            }
            let staged = StagedWelcome::new_from_welcome(&self.provider, &join_config(), welcome, None)
                .map_err(mls_err)?;
            let sender = leaf_identity(staged.welcome_sender().map_err(mls_err)?);
            let group = staged.into_group(&self.provider).map_err(mls_err)?;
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
                    self.contact_to_group.insert(other.handle.to_lowercase(), gid.clone());
                }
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
            });
        }
        let protocol_message = message.try_into_protocol_message().map_err(mls_err)?;
        let gid = protocol_message.group_id().as_slice().to_vec();
        let group = self
            .groups
            .get_mut(&gid)
            .ok_or_else(|| SpikeError::State("unknown group".into()))?;
        let processed = group
            .process_message(&self.provider, protocol_message)
            .map_err(mls_err)?;
        let epoch = processed.epoch().as_u64();
        let content = processed.into_content();
        let result = match content {
            ProcessedMessageContent::ApplicationMessage(application) => ProcessResult {
                group_id: hex::encode(&gid),
                epoch,
                kind: "application".into(),
                plaintext: application.into_bytes(),
            },
            ProcessedMessageContent::StagedCommitMessage(staged_commit) => {
                group
                    .merge_staged_commit(&self.provider, *staged_commit)
                    .map_err(mls_err)?;
                ProcessResult {
                    group_id: hex::encode(&gid),
                    epoch: group.epoch().as_u64(),
                    kind: "commit".into(),
                    plaintext: Vec::new(),
                }
            }
            ProcessedMessageContent::ProposalMessage(proposal) => {
                group
                    .store_pending_proposal(self.provider.storage(), *proposal)
                    .map_err(mls_err)?;
                ProcessResult {
                    group_id: hex::encode(&gid),
                    epoch,
                    kind: "proposal".into(),
                    plaintext: Vec::new(),
                }
            }
            ProcessedMessageContent::ExternalJoinProposalMessage(_) => ProcessResult {
                group_id: hex::encode(&gid),
                epoch,
                kind: "proposal".into(),
                plaintext: Vec::new(),
            },
            ProcessedMessageContent::OwnPrivateMessage => ProcessResult {
                group_id: hex::encode(&gid),
                epoch,
                kind: "own".into(),
                plaintext: Vec::new(),
            },
            _ => ProcessResult {
                group_id: hex::encode(&gid),
                epoch,
                kind: "other".into(),
                plaintext: Vec::new(),
            },
        };
        Ok(result)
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

    /// Drop the in-memory handle and reload the primary group from the provider's
    /// storage.
    pub fn reload_group_from_storage(&mut self) -> Result<GroupSnapshot, SpikeError> {
        let gid = self
            .primary
            .clone()
            .ok_or_else(|| SpikeError::State("no active group".into()))?;
        let group_id = GroupId::from_slice(&gid);
        let reloaded = MlsGroup::load(self.provider.storage(), &group_id)
            .map_err(mls_err)?
            .ok_or_else(|| SpikeError::State("group not found in provider storage".into()))?;
        let snapshot = snapshot_of(&reloaded);
        self.groups.insert(gid, reloaded);
        Ok(snapshot)
    }

    /// Serialize the client state (all groups) for encrypted persistence.
    ///
    /// This blob contains private key material and group secrets. It is returned as
    /// bytes for the caller to seal with the Keystore-backed store before writing.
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
        let persisted = PersistedState {
            schema: STATE_SCHEMA.to_string(),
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

    /// Restore a client from `export_state` bytes (schema v2 or legacy v1).
    pub fn import_state(bytes: &[u8]) -> Result<Self, SpikeError> {
        if bytes.is_empty() || bytes.len() > MAX_STATE_BYTES {
            return Err(SpikeError::Input(format!(
                "state must be 1..={MAX_STATE_BYTES} bytes"
            )));
        }
        let persisted: PersistedState = serde_json::from_slice(bytes)
            .map_err(|error| SpikeError::State(format!("state parse failed: {error}")))?;
        if persisted.schema != STATE_SCHEMA && persisted.schema != STATE_SCHEMA_V1 {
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

        // v1 had a single group_id; v2 has a list.
        let mut group_ids: Vec<String> = persisted.groups.clone();
        if persisted.schema == STATE_SCHEMA_V1 {
            if let Some(group_id_hex) = &persisted.group_id {
                group_ids.push(group_id_hex.clone());
            }
        }
        group_ids.sort();
        group_ids.dedup();
        let mut groups: HashMap<Vec<u8>, MlsGroup> = HashMap::new();
        for group_id_hex in &group_ids {
            let gid = group_id_bytes(group_id_hex)?;
            let group_id = GroupId::from_slice(&gid);
            let group = MlsGroup::load(provider.storage(), &group_id)
                .map_err(mls_err)?
                .ok_or_else(|| SpikeError::State("group missing from persisted state".into()))?;
            groups.insert(gid, group);
        }
        let primary = match &persisted.primary {
            Some(hex_id) => Some(group_id_bytes(hex_id)?),
            None if persisted.schema == STATE_SCHEMA_V1 => persisted
                .group_id
                .as_ref()
                .map(|hex_id| group_id_bytes(hex_id))
                .transpose()?,
            None => None,
        };
        if let Some(gid) = &primary {
            if !groups.contains_key(gid) {
                return Err(SpikeError::State(
                    "primary group missing from persisted state".into(),
                ));
            }
        }
        let mut contact_to_group: HashMap<String, Vec<u8>> = HashMap::new();
        for (handle, hex_id) in &persisted.contact_to_group {
            contact_to_group.insert(handle.clone(), group_id_bytes(hex_id)?);
        }
        let mut group_owners: HashMap<Vec<u8>, String> = HashMap::new();
        for (hex_id, fingerprint) in &persisted.group_owners {
            group_owners.insert(group_id_bytes(hex_id)?, fingerprint.clone());
        }
        // Defaults for legacy state / missing entries.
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
        Ok(Self {
            provider,
            signer,
            credential_with_key,
            identity,
            groups,
            primary,
            contact_to_group,
            group_owners,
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
