//! Isolated synthetic OpenMLS padding and transport-framing measurement matrix.
//!
//! Prints/writes only configuration and byte counts; never prints keys, plaintext or
//! ciphertext bytes. Receipt frames reproduce the current MlsDevReceipts wire format
//! (5-byte magic/version + 1-byte type + 64-byte ASCII envelope id = 70 bytes) and are
//! encrypted as real MLS application messages. No radio, fragmentation or app-state code
//! is involved. Existing app/spike paths keep the 64-byte padding default.

use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use sha2::{Digest, Sha256};
use ss_mls::MlsClient;
use std::error::Error;
use std::fs;
use std::io::{self, BufWriter, Write};
use std::path::Path;

const COMPACT_HEADER_BYTES: usize = 41; // version 1 + id 16 + destination 16 + expiry 8
const MESHTASTIC_DATA_PAYLOAD_LIMIT: usize = 233;
const SEALED_ENVELOPE_CAP: usize = 4096;
const RECEIPT_FRAME_BYTES: usize = 5 + 1 + 64; // MlsDevReceipts magic(5)+type(1)+hex id(64)
const PADDINGS: &[usize] = &[0, 16, 32, 64, 128];
const GROUP_SIZES: &[usize] = &[2, 5, 10];
const PLAINTEXTS: &[usize] = &[
    1, 4, 8, 16, 24, 31, 32, 33, 48, 63, 64, 65, 96, 128, 256, 512, 1024, 2048, 4096,
];
const HEADER: &str = "padding_bytes,group_size,kind,plaintext_bytes,encoding,envelope_bytes,\
encoded_bytes,header_bytes,complete_framed_bytes,fragment_count_233,meshtastic_233_fits,\
sealed_cap_4096_fits";

fn receipt_frame(receipt_type: u8, envelope_id_hex: &str) -> Result<Vec<u8>, Box<dyn Error>> {
    if envelope_id_hex.len() != 64 || !envelope_id_hex.is_ascii() {
        return Err("receipt id must be 64 ASCII hex characters".into());
    }
    let mut frame = Vec::with_capacity(RECEIPT_FRAME_BYTES);
    frame.extend_from_slice(&[0, b'S', b'S', b'R', 1, receipt_type]);
    frame.extend_from_slice(envelope_id_hex.as_bytes());
    if frame.len() != RECEIPT_FRAME_BYTES {
        return Err("unexpected receipt frame length".into());
    }
    Ok(frame)
}

fn emit<W: Write + ?Sized>(
    out: &mut W,
    padding: usize,
    group_size: usize,
    kind: &str,
    plaintext: Option<usize>,
    envelope: &[u8],
    header_bytes: usize,
) -> Result<(), Box<dyn Error>> {
    let plaintext_text = plaintext.map(|n| n.to_string()).unwrap_or_default();
    let binary_len = envelope.len();
    let base64_len = B64.encode(envelope).len();
    let cap_fits = binary_len <= SEALED_ENVELOPE_CAP;
    for (encoding, encoded_bytes) in [("binary", binary_len), ("base64", base64_len)] {
        let framed = encoded_bytes + header_bytes;
        let fragments = framed.div_ceil(MESHTASTIC_DATA_PAYLOAD_LIMIT);
        let fits_233 = framed <= MESHTASTIC_DATA_PAYLOAD_LIMIT;
        writeln!(
            out,
            "{padding},{group_size},{kind},{plaintext_text},{encoding},{binary_len},\
{encoded_bytes},{header_bytes},{framed},{fragments},{fits_233},{cap_fits}"
        )?;
    }
    Ok(())
}

fn max_plaintext_fitting(sender: &mut MlsClient, cap: usize) -> Result<usize, Box<dyn Error>> {
    let mut low = 1usize;
    let mut high = 16384usize;
    while low < high {
        let mid = (low + high + 1) / 2;
        let probe = vec![0x41u8; mid];
        let envelope = sender.encrypt(&probe)?;
        if envelope.len() <= cap {
            low = mid;
        } else {
            high = mid - 1;
        }
    }
    Ok(low)
}

fn measure_group(
    out: &mut dyn Write,
    padding: usize,
    group_size: usize,
) -> Result<(), Box<dyn Error>> {
    let mut members = Vec::with_capacity(group_size);
    for i in 0..group_size {
        members.push(MlsClient::new_with_padding(
            &format!("#m{padding:03}-{group_size:02}-{i:02}"),
            padding,
        )?);
    }
    let creator_identity = members[0].identity().clone();
    let mut key_packages = Vec::new();
    for peer in &members[1..] {
        key_packages.push(peer.create_key_package()?);
    }
    let refs: Vec<&[u8]> = key_packages.iter().map(|kp| kp.as_slice()).collect();
    let start = members[0].create_group_with_key_packages(&refs)?;
    for peer in members.iter_mut().skip(1) {
        let snapshot = peer.join_group(&start.welcome, &creator_identity)?;
        if snapshot.members.len() != group_size {
            return Err("group member count mismatch".into());
        }
    }
    let mut sender = members.remove(0);

    // Group-establishment messages are measured raw (no compact sealed-packet header):
    // peer pairing belongs on a capable link, not a constrained single packet.
    emit(out, padding, group_size, "key_package", None, &key_packages[0], 0)?;
    emit(out, padding, group_size, "commit", None, &start.commit, 0)?;
    emit(out, padding, group_size, "welcome", None, &start.welcome, 0)?;

    for &n in PLAINTEXTS {
        let plaintext = vec![0x41u8; n];
        let envelope = sender.encrypt(&plaintext)?;
        emit(out, padding, group_size, "data", Some(n), &envelope, COMPACT_HEADER_BYTES)?;
    }

    let envelope_id = hex::encode(Sha256::digest(b"synthetic-envelope-id-matrix-0001"));
    for (receipt_type, kind) in [(0u8, "delivery_receipt"), (1u8, "read_receipt")] {
        let frame = receipt_frame(receipt_type, &envelope_id)?;
        let envelope = sender.encrypt(&frame)?;
        emit(
            out,
            padding,
            group_size,
            kind,
            Some(RECEIPT_FRAME_BYTES),
            &envelope,
            COMPACT_HEADER_BYTES,
        )?;
    }

    // Measure the actual padding boundary: largest plaintext whose binary MLS envelope
    // still fits the retained 4,096-byte sealed-packet cap. Do not hardcode this value.
    let max_fit = max_plaintext_fitting(&mut sender, SEALED_ENVELOPE_CAP)?;
    let boundary_envelope = sender.encrypt(&vec![0x41u8; max_fit])?;
    emit(
        out,
        padding,
        group_size,
        "data_max_plaintext_fits_4096",
        Some(max_fit),
        &boundary_envelope,
        COMPACT_HEADER_BYTES,
    )?;
    Ok(())
}

fn generate<W: Write>(out: &mut W) -> Result<(), Box<dyn Error>> {
    writeln!(out, "{HEADER}")?;
    for &padding in PADDINGS {
        for &group_size in GROUP_SIZES {
            measure_group(out, padding, group_size)?;
        }
    }
    Ok(())
}

fn main() -> Result<(), Box<dyn Error>> {
    if let Some(path) = std::env::args().nth(1) {
        let path = Path::new(&path);
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)?;
            }
        }
        let file = fs::File::create(path)?;
        let mut writer = BufWriter::new(file);
        generate(&mut writer)?;
        writer.flush()?;
    } else {
        let stdout = io::stdout();
        let mut writer = BufWriter::new(stdout.lock());
        generate(&mut writer)?;
        writer.flush()?;
    }
    Ok(())
}
