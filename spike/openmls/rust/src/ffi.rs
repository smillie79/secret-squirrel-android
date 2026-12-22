//! Thin UniFFI boundary for the OpenMLS spike.
//!
//! The exported object keeps keys and MLS group state inside Rust. Kotlin sees
//! only public identities, wire-message bytes, ciphertext bytes and decrypted
//! application plaintext returned from `decrypt`.

use crate::{
    inspect_key_package, protocol_info, safety_number, verify_key_package_identity, GroupSnapshot,
    GroupStart, MlsClient, PublicIdentity, SpikeError,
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

    pub fn safety_number(&self, other: FfiPublicIdentity) -> Result<String, FfiError> {
        let client = lock(self.inner.lock())?;
        Ok(safety_number(client.identity(), &other.into())?)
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
