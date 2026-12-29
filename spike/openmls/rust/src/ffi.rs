//! Thin UniFFI boundary for the OpenMLS spike.
//!
//! The exported object keeps keys and MLS group state inside Rust. Kotlin sees
//! only public identities, wire-message bytes, ciphertext bytes and decrypted
//! application plaintext returned from `decrypt`.

use crate::{
    inspect_key_package, protocol_info, safety_number, verify_key_package_identity, GroupSnapshot,
    GroupStart, MembershipChange, MlsClient, ProcessResult, PublicIdentity, SpikeError,
};
use std::sync::{Arc, LockResult, Mutex};
use thiserror::Error;

#[derive(Debug, Error, uniffi::Error)]
pub enum FfiError {
    #[error("{detail}")]
    Mls { detail: String },
}

impl From<SpikeError> for FfiError {
    fn from(error: SpikeError) -> Self {
        Self::Mls {
            detail: error.to_string(),
        }
    }
}

fn lock<T>(result: LockResult<T>) -> Result<T, FfiError> {
    result.map_err(|_| FfiError::Mls {
        detail: "client lock poisoned".to_string(),
    })
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiPublicIdentity {
    pub handle: String,
    pub fingerprint: String,
    pub signature_public_key: Vec<u8>,
}

impl From<PublicIdentity> for FfiPublicIdentity {
    fn from(identity: PublicIdentity) -> Self {
        Self {
            handle: identity.handle,
            fingerprint: identity.fingerprint,
            signature_public_key: identity.signature_public_key,
        }
    }
}

impl From<FfiPublicIdentity> for PublicIdentity {
    fn from(identity: FfiPublicIdentity) -> Self {
        Self {
            handle: identity.handle,
            fingerprint: identity.fingerprint,
            signature_public_key: identity.signature_public_key,
        }
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct FfiGroupStart {
    pub commit: Vec<u8>,
    pub welcome: Vec<u8>,
    pub group_id: String,
    pub epoch: u64,
}

impl From<GroupStart> for FfiGroupStart {
    fn from(start: GroupStart) -> Self {
        Self {
            commit: start.commit,
            welcome: start.welcome,
            group_id: start.group_id,
            epoch: start.epoch,
        }
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct FfiGroupSnapshot {
    pub group_id: String,
    pub epoch: u64,
    pub members: Vec<FfiPublicIdentity>,
}

impl From<GroupSnapshot> for FfiGroupSnapshot {
    fn from(snapshot: GroupSnapshot) -> Self {
        Self {
            group_id: snapshot.group_id,
            epoch: snapshot.epoch,
            members: snapshot.members.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct FfiMembershipChange {
    pub group_id: String,
    pub epoch: u64,
    pub commit: Vec<u8>,
    pub welcome: Vec<u8>,
}

impl From<MembershipChange> for FfiMembershipChange {
    fn from(change: MembershipChange) -> Self {
        Self {
            group_id: change.group_id,
            epoch: change.epoch,
            commit: change.commit,
            welcome: change.welcome,
        }
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct FfiProcessResult {
    pub group_id: String,
    pub epoch: u64,
    pub kind: String,
    pub plaintext: Vec<u8>,
    pub sender_handle: String,
    pub sender_fingerprint: String,
}

impl From<ProcessResult> for FfiProcessResult {
    fn from(result: ProcessResult) -> Self {
        Self {
            group_id: result.group_id,
            epoch: result.epoch,
            kind: result.kind,
            plaintext: result.plaintext,
            sender_handle: result.sender_handle,
            sender_fingerprint: result.sender_fingerprint,
        }
    }
}

fn verify_peer_packages(
    packages: &[Vec<u8>],
    handles: &[String],
    fingerprints: &[String],
) -> Result<(), FfiError> {
    if packages.len() != handles.len() || packages.len() != fingerprints.len() {
        return Err(FfiError::Mls {
            detail: "peer key package list lengths must match".into(),
        });
    }
    for ((key_package, handle), fingerprint) in packages
        .iter()
        .zip(handles.iter())
        .zip(fingerprints.iter())
    {
        let expected = PublicIdentity {
            handle: handle.clone(),
            fingerprint: fingerprint.clone(),
            signature_public_key: Vec::new(),
        };
        verify_key_package_identity(key_package, &expected)?;
    }
    Ok(())
}

/// One synthetic OpenMLS client exposed to Kotlin through UniFFI.
#[derive(uniffi::Object)]
pub struct MlsFfiClient {
    inner: Mutex<MlsClient>,
}

#[uniffi::export]
impl MlsFfiClient {
    #[uniffi::constructor]
    pub fn new(handle: String) -> Result<Arc<Self>, FfiError> {
        Ok(Arc::new(Self {
            inner: Mutex::new(MlsClient::new(&handle)?),
        }))
    }

    pub fn identity(&self) -> Result<FfiPublicIdentity, FfiError> {
        let client = lock(self.inner.lock())?;
        Ok(client.identity().clone().into())
    }

    pub fn create_key_package(&self) -> Result<Vec<u8>, FfiError> {
        let client = lock(self.inner.lock())?;
        Ok(client.create_key_package()?)
    }

    pub fn create_group(
        &self,
        peer_key_package: Vec<u8>,
        peer_handle: String,
        peer_fingerprint: String,
    ) -> Result<FfiGroupStart, FfiError> {
        let expected = PublicIdentity {
            handle: peer_handle,
            fingerprint: peer_fingerprint,
            signature_public_key: Vec::new(),
        };
        verify_key_package_identity(&peer_key_package, &expected)?;
        let mut client = lock(self.inner.lock())?;
        Ok(client.create_group(&peer_key_package)?.into())
    }

    pub fn join_group(
        &self,
        welcome: Vec<u8>,
        peer_handle: String,
        peer_fingerprint: String,
    ) -> Result<FfiGroupSnapshot, FfiError> {
        let expected = PublicIdentity {
            handle: peer_handle,
            fingerprint: peer_fingerprint,
            signature_public_key: Vec::new(),
        };
        let mut client = lock(self.inner.lock())?;
        Ok(client.join_group(&welcome, &expected)?.into())
    }

    pub fn encrypt(&self, plaintext: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let mut client = lock(self.inner.lock())?;
        Ok(client.encrypt(&plaintext)?)
    }

    pub fn decrypt(&self, ciphertext: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let mut client = lock(self.inner.lock())?;
        Ok(client.decrypt(&ciphertext)?)
    }

    pub fn snapshot(&self) -> Result<FfiGroupSnapshot, FfiError> {
        let client = lock(self.inner.lock())?;
        Ok(client.snapshot()?.into())
    }

    /// Multi-party group creation (peer key packages, handles and fingerprints).
    pub fn create_group_multi(
        &self,
        peer_key_packages: Vec<Vec<u8>>,
        peer_handles: Vec<String>,
        peer_fingerprints: Vec<String>,
    ) -> Result<FfiGroupStart, FfiError> {
        verify_peer_packages(&peer_key_packages, &peer_handles, &peer_fingerprints)?;
        let mut client = lock(self.inner.lock())?;
        Ok(client.create_group_multi(&peer_key_packages)?.into())
    }

    pub fn add_members(
        &self,
        group_id: String,
        peer_key_packages: Vec<Vec<u8>>,
        peer_handles: Vec<String>,
        peer_fingerprints: Vec<String>,
    ) -> Result<FfiMembershipChange, FfiError> {
        verify_peer_packages(&peer_key_packages, &peer_handles, &peer_fingerprints)?;
        let mut client = lock(self.inner.lock())?;
        Ok(client.add_members(&group_id, &peer_key_packages)?.into())
    }

    pub fn remove_member(
        &self,
        group_id: String,
        member_fingerprint: String,
    ) -> Result<FfiMembershipChange, FfiError> {
        let mut client = lock(self.inner.lock())?;
        Ok(client.remove_member(&group_id, &member_fingerprint)?.into())
    }

    pub fn leave_group(&self, group_id: String) -> Result<FfiMembershipChange, FfiError> {
        let mut client = lock(self.inner.lock())?;
        Ok(client.leave_group(&group_id)?.into())
    }

    /// Processes an envelope only if the MLS sender matches the reported sender.
    pub fn process_incoming_from(
        &self,
        ciphertext: Vec<u8>,
        sender_handle: String,
        sender_fingerprint: String,
    ) -> Result<FfiProcessResult, FfiError> {
        let mut client = lock(self.inner.lock())?;
        Ok(client
            .process_incoming_from(&ciphertext, &sender_handle, &sender_fingerprint)?
            .into())
    }

    /// Call once everything opened so far has been saved by the app.
    pub fn forget_opened(&self) -> Result<(), FfiError> {
        let mut client = lock(self.inner.lock())?;
        Ok(client.forget_opened()?)
    }

    /// Newest private chat with this handle, or null.
    pub fn direct_group_for(&self, handle: String) -> Result<Option<String>, FfiError> {
        let client = lock(self.inner.lock())?;
        Ok(client.direct_group_for(&handle))
    }

    pub fn drop_group(&self, group_id: String) -> Result<(), FfiError> {
        let mut client = lock(self.inner.lock())?;
        client.drop_group(&group_id)?;
        Ok(())
    }

    pub fn commit_pending(&self, group_id: String) -> Result<FfiMembershipChange, FfiError> {
        let mut client = lock(self.inner.lock())?;
        Ok(client.commit_pending(&group_id)?.into())
    }

    pub fn process_incoming(&self, ciphertext: Vec<u8>) -> Result<FfiProcessResult, FfiError> {
        let mut client = lock(self.inner.lock())?;
        Ok(client.process_incoming(&ciphertext)?.into())
    }

    pub fn snapshot_group(&self, group_id: String) -> Result<FfiGroupSnapshot, FfiError> {
        let client = lock(self.inner.lock())?;
        Ok(client.snapshot_group(&group_id)?.into())
    }

    pub fn list_groups(&self) -> Result<Vec<FfiGroupSnapshot>, FfiError> {
        let client = lock(self.inner.lock())?;
        Ok(client.list_groups().into_iter().map(Into::into).collect())
    }

    pub fn encrypt_for(&self, group_id: String, plaintext: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let mut client = lock(self.inner.lock())?;
        Ok(client.encrypt_for(&group_id, &plaintext)?)
    }

    pub fn safety_number(&self, other: FfiPublicIdentity) -> Result<String, FfiError> {
        let client = lock(self.inner.lock())?;
        Ok(safety_number(client.identity(), &other.into())?)
    }

    /// Derive a purpose-bound radio hop key from the group's current MLS epoch
    /// exporter (`channel` or `offset`). Both group members get identical bytes.
    pub fn group_hop_key(
        &self,
        group_id: String,
        purpose: String,
        length: u32,
    ) -> Result<Vec<u8>, FfiError> {
        let client = lock(self.inner.lock())?;
        Ok(client.group_hop_key(&group_id, &purpose, length as usize)?)
    }

    /// Export spike-only plaintext state for encrypted persistence tests.
    /// The caller must encrypt it with Keystore-backed AES-GCM before storing it.
    pub fn export_state(&self) -> Result<Vec<u8>, FfiError> {
        let client = lock(self.inner.lock())?;
        Ok(client.export_state()?)
    }
}

/// Restore a client from state produced by `MlsFfiClient::export_state`.
/// The caller is responsible for decrypting and authenticating stored state first.
#[uniffi::export]
pub fn ffi_import_client_state(state: Vec<u8>) -> Result<Arc<MlsFfiClient>, FfiError> {
    Ok(Arc::new(MlsFfiClient {
        inner: Mutex::new(MlsClient::import_state(&state)?),
    }))
}

/// Open an existing SQLCipher-backed MLS engine. `key` is the 32-byte database
/// master key (wrapped at rest by the Android Keystore).
#[uniffi::export]
pub fn ffi_open_engine(db_path: String, key: Vec<u8>) -> Result<Arc<MlsFfiClient>, FfiError> {
    Ok(Arc::new(MlsFfiClient {
        inner: Mutex::new(MlsClient::open_db(&db_path, &key)?),
    }))
}

/// Create a brand-new SQLCipher-backed MLS engine for `handle` at `db_path`.
#[uniffi::export]
pub fn ffi_create_engine(
    db_path: String,
    key: Vec<u8>,
    handle: String,
) -> Result<Arc<MlsFfiClient>, FfiError> {
    Ok(Arc::new(MlsFfiClient {
        inner: Mutex::new(MlsClient::create_db(&db_path, &key, &handle)?),
    }))
}

/// One-shot migration of a legacy 0.4.0 `export_state` blob into a new
/// SQLCipher database at `db_path`. The legacy blob is plaintext JSON; the
/// caller decrypts it from the old sealed file first and zeroes it afterwards.
#[uniffi::export]
pub fn ffi_migrate_legacy_state(
    db_path: String,
    key: Vec<u8>,
    legacy_state: Vec<u8>,
) -> Result<Arc<MlsFfiClient>, FfiError> {
    Ok(Arc::new(MlsFfiClient {
        inner: Mutex::new(MlsClient::migrate_legacy(&db_path, &key, &legacy_state)?),
    }))
}

#[uniffi::export]
pub fn ffi_inspect_key_package(bytes: Vec<u8>) -> Result<FfiPublicIdentity, FfiError> {
    Ok(inspect_key_package(&bytes)?.into())
}

#[uniffi::export]
pub fn ffi_verify_key_package_identity(
    bytes: Vec<u8>,
    expected: FfiPublicIdentity,
) -> Result<(), FfiError> {
    Ok(verify_key_package_identity(&bytes, &expected.into())?)
}

#[uniffi::export]
pub fn ffi_protocol_info() -> String {
    protocol_info()
}
