//! Isolated synthetic 7E.6 measurement for Assistance Lab payloads.
//!
//! Serialises the 16, 24, 30 and 38-byte private alert payload sizes, plus the
//! 34-byte full-256-bit-identifier compact receipt, through OpenMLS padding 64,
//! 21-byte AAD metadata and 17-byte outer routing hint. Prints only sizes and
//! configuration; no keys, plaintext or ciphertext bytes. No radio/app code.

use sha2::{Digest, Sha256};
use ss_mls::MlsClient;
use std::error::Error;
use std::fs;
use std::io::{self, BufWriter, Write};
use std::path::Path;

const AAD_METADATA_BYTES: usize = 21;
const OUTER_HINT_BYTES: usize = 17;
const SEALED_CAP: usize = 4096;
const BUDGETS: &[usize] = &[180, 200, 220, 230, 233];
const HEADER: &str = "kind,plaintext_bytes,base_envelope_bytes,aad_bytes,aad_envelope_bytes,\
outer_hint_bytes,complete_framed_bytes,fits_180,fits_200,fits_220,fits_230,fits_233,\
sealed_cap_4096_fits";

fn full_id_receipt(receipt_type: u8, id_hex: &str) -> Result<Vec<u8>, Box<dyn Error>> {
    let id = hex::decode(id_hex)?;
    if id.len() != 32 {
        return Err("full receipt association identifier must be 32 bytes".into());
    }
    let mut frame = Vec::with_capacity(34);
    frame.push(0);
    frame.push((1 << 4) | receipt_type);
    frame.extend_from_slice(&id);
    Ok(frame)
}

/// 7E.7 maximum complete profile: application type (1) + 38-byte Assist payload
/// + heart rate (1) + SpO2 (1) + availability (1) + movement/impact (1)
/// + reading age seconds big-endian (2) = 45 bytes. No battery field.
fn wearable_complete_profile() -> Vec<u8> {
    let mut frame = vec![0x41u8; 45];
    frame[0] = 0x57; // distinct application type
    frame[39] = 96; // heart rate bpm
    frame[40] = 98; // SpO2 percent
    frame[41] = 0x3f; // availability flags
    frame[42] = 0x0f; // movement/impact flags
    frame[43] = 0x00; // reading age high
    frame[44] = 12; // reading age low (seconds)
    frame
}

fn write_row(
    out: &mut dyn Write,
    kind: &str,
    plaintext: usize,
    base: usize,
    aad_env: usize,
    complete: usize,
) -> Result<(), Box<dyn Error>> {
    let mut flags = Vec::with_capacity(BUDGETS.len());
    for budget in BUDGETS {
        flags.push(if complete <= *budget { "true" } else { "false" });
    }
    writeln!(
        out,
        "{kind},{plaintext},{base},{AAD_METADATA_BYTES},{aad_env},{OUTER_HINT_BYTES},\
{complete},{},{},{},{},{},{}",
        flags[0],
        flags[1],
        flags[2],
        flags[3],
        flags[4],
        aad_env <= SEALED_CAP
    )?;
    Ok(())
}

fn measure(
    out: &mut dyn Write,
    sender: &mut MlsClient,
    receiver: &mut MlsClient,
    kind: &str,
    payload: &[u8],
) -> Result<(), Box<dyn Error>> {
    let base = sender.encrypt(payload)?;
    let (base_dec, base_aad) = receiver.decrypt_with_aad(&base)?;
    if base_dec != payload || !base_aad.is_empty() {
        return Err("base envelope roundtrip mismatch".into());
    }
    let aad = vec![0x41u8; AAD_METADATA_BYTES];
    let aad_env = sender.encrypt_with_aad(payload, &aad)?;
    let (aad_dec, got_aad) = receiver.decrypt_with_aad(&aad_env)?;
    if aad_dec != payload || got_aad != aad {
        return Err("AAD roundtrip mismatch".into());
    }
    write_row(
        out,
        kind,
        payload.len(),
        base.len(),
        aad_env.len(),
        aad_env.len() + OUTER_HINT_BYTES,
    )
}

fn main() -> Result<(), Box<dyn Error>> {
    let mut alice = MlsClient::new_with_padding("#assist-a", 64)?;
    let mut bob = MlsClient::new_with_padding("#assist-b", 64)?;
    let kp = bob.create_key_package()?;
    let refs: Vec<&[u8]> = vec![kp.as_slice()];
    let start = alice.create_group_with_key_packages(&refs)?;
    let creator_identity = alice.identity().clone();
    bob.join_group(&start.welcome, &creator_identity)?;

    let build = |kind: &str, payload: &[u8], alice: &mut MlsClient, bob: &mut MlsClient,
                 out: &mut dyn Write| -> Result<(), Box<dyn Error>> {
        measure(out, alice, bob, kind, payload)
    };

    if let Some(path) = std::env::args().nth(1) {
        let path = Path::new(&path);
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)?;
            }
        }
        let mut writer = BufWriter::new(fs::File::create(path)?);
        writeln!(writer, "{HEADER}")?;
        for n in [16usize, 24, 30, 38] {
            build("assist_private_payload", &vec![0x41u8; n], &mut alice, &mut bob,
                  &mut writer)?;
        }
        let id_hex = hex::encode(Sha256::digest(b"synthetic-envelope-id-assist-matrix"));
        let receipt = full_id_receipt(0, &id_hex)?;
        build("full_id_receipt", &receipt, &mut alice, &mut bob, &mut writer)?;
        build("wearable_complete_profile", &wearable_complete_profile(),
              &mut alice, &mut bob, &mut writer)?;
        // Reference boundary points from the 7E.5b matrix.
        build("padding_64_boundary", &vec![0x41u8; 45], &mut alice, &mut bob, &mut writer)?;
        build("padding_64_boundary_overflow", &vec![0x41u8; 46], &mut alice, &mut bob,
              &mut writer)?;
        writer.flush()?;
    } else {
        let stdout = io::stdout();
        let mut writer = BufWriter::new(stdout.lock());
        writeln!(writer, "{HEADER}")?;
        for n in [16usize, 24, 30, 38] {
            build("assist_private_payload", &vec![0x41u8; n], &mut alice, &mut bob,
                  &mut writer)?;
        }
        let id_hex = hex::encode(Sha256::digest(b"synthetic-envelope-id-assist-matrix"));
        let receipt = full_id_receipt(0, &id_hex)?;
        build("full_id_receipt", &receipt, &mut alice, &mut bob, &mut writer)?;
        build("wearable_complete_profile", &wearable_complete_profile(),
              &mut alice, &mut bob, &mut writer)?;
        build("padding_64_boundary", &vec![0x41u8; 45], &mut alice, &mut bob, &mut writer)?;
        build("padding_64_boundary_overflow", &vec![0x41u8; 46], &mut alice, &mut bob,
              &mut writer)?;
        writer.flush()?;
    }
    Ok(())
}
