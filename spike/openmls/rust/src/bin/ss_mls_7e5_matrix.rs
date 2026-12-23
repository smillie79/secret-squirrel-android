//! Isolated synthetic 7E.5 measurement matrix: complete authenticated framing,
//! legacy/compact receipts and effective budget boundaries.
//!
//! Prints only configuration and byte counts; never keys, plaintext or ciphertext bytes.
//! Receipt frames compare the legacy MlsDevReceipts layout (70 bytes), a test-only
//! 18-byte truncated-identifier trial, and the adopted 34-byte full 256-bit identifier
//! CompactReceipt layout. Complete framing adds the 21-byte authenticated metadata as
//! MLS AAD (measured 1:1) plus a 17-byte outer routing hint. The 18/34-byte comparison
//! exists to prove whether truncating the association identifier saves any bytes.
//! No radio, fragmentation or app-state code is involved.

use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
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
const PADDINGS: &[usize] = &[0, 16, 32, 64, 128];
const GROUP_SIZES: &[usize] = &[2, 5, 10];
const PLAINTEXTS: &[usize] = &[
    1, 16, 18, 32, 34, 44, 45, 46, 64, 256, 1024, 2048, 4096,
];
const HEADER: &str = "padding_bytes,group_size,kind,budget_bytes,plaintext_bytes,encoding,\
base_envelope_bytes,aad_bytes,aad_envelope_bytes,encoded_envelope_bytes,outer_hint_bytes,\
complete_framed_bytes,next_plaintext_bytes,next_complete_framed_bytes,fits_180,fits_200,\
fits_220,fits_230,fits_233,sealed_cap_4096_fits";

fn envelope_id_hex() -> String {
    hex::encode(Sha256::digest(b"synthetic-envelope-id-7e5-matrix"))
}

fn legacy_receipt(receipt_type: u8, id_hex: &str) -> Vec<u8> {
    let mut frame = Vec::with_capacity(70);
    frame.extend_from_slice(&[0, b'S', b'S', b'R', 1, receipt_type]);
    frame.extend_from_slice(id_hex.as_bytes());
    frame
}

fn compact_receipt_18b_trial(receipt_type: u8, id_hex: &str) -> Result<Vec<u8>, Box<dyn Error>> {
    let tag = hex::decode(&id_hex[..32])?;
    if tag.len() != 16 {
        return Err("trial truncated receipt tag must be 16 bytes".into());
    }
    let mut frame = Vec::with_capacity(18);
    frame.push(0);
    frame.push((1 << 4) | receipt_type);
    frame.extend_from_slice(&tag);
    Ok(frame)
}

fn compact_receipt_full_id(receipt_type: u8, id_hex: &str) -> Result<Vec<u8>, Box<dyn Error>> {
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

#[allow(clippy::too_many_arguments)]
fn write_row<W: Write + ?Sized>(
    out: &mut W,
    padding: usize,
    group_size: usize,
    kind: &str,
    budget: Option<usize>,
    plaintext: Option<usize>,
    encoding: &str,
    base_env: usize,
    aad_env: usize,
    encoded_env: usize,
    complete: usize,
    next_plaintext: Option<usize>,
    next_complete: Option<usize>,
    fits: Option<([bool; 5], bool)>,
) -> Result<(), Box<dyn Error>> {
    let budget_text = budget.map(|v| v.to_string()).unwrap_or_default();
    let plaintext_text = plaintext.map(|v| v.to_string()).unwrap_or_default();
    let next_plaintext_text = next_plaintext.map(|v| v.to_string()).unwrap_or_default();
    let next_complete_text = next_complete.map(|v| v.to_string()).unwrap_or_default();
    let fit_text = match fits {
        Some((flags, cap)) => format!(
            "{},{},{},{},{},{}",
            flags[0],
            flags[1],
            flags[2],
            flags[3],
            flags[4],
            cap
        ),
        None => ",,,,,".to_string(),
    };
    writeln!(
        out,
        "{padding},{group_size},{kind},{budget_text},{plaintext_text},{encoding},\
{base_env},{AAD_METADATA_BYTES},{aad_env},{encoded_env},{OUTER_HINT_BYTES},{complete},\
{next_plaintext_text},{next_complete_text},{fit_text}"
    )?;
    Ok(())
}

fn fits_flags(complete: usize, aad_env: usize) -> ([bool; 5], bool) {
    let mut flags = [false; 5];
    for (i, budget) in BUDGETS.iter().enumerate() {
        flags[i] = complete <= *budget;
    }
    (flags, aad_env <= SEALED_CAP)
}

fn measure_payload<W: Write + ?Sized>(
    out: &mut W,
    sender: &mut MlsClient,
    receiver: &mut MlsClient,
    padding: usize,
    group_size: usize,
    kind: &str,
    plaintext: &[u8],
    plaintext_for_row: Option<usize>,
) -> Result<(), Box<dyn Error>> {
    let base = sender.encrypt(plaintext)?;
    let (base_dec, base_aad) = receiver.decrypt_with_aad(&base)?;
    if base_dec != plaintext || !base_aad.is_empty() {
        return Err("base envelope roundtrip mismatch".into());
    }
    let aad = vec![0x4du8; AAD_METADATA_BYTES];
    let aad_env = sender.encrypt_with_aad(plaintext, &aad)?;
    let (aad_dec, got_aad) = receiver.decrypt_with_aad(&aad_env)?;
    if aad_dec != plaintext || got_aad != aad {
        return Err("authenticated metadata roundtrip mismatch".into());
    }
    for (encoding, encoded_env) in [
        ("binary", aad_env.len()),
        ("base64", B64.encode(&aad_env).len()),
    ] {
        let complete = encoded_env + OUTER_HINT_BYTES;
        write_row(
            out,
            padding,
            group_size,
            kind,
            None,
            plaintext_for_row,
            encoding,
            base.len(),
            aad_env.len(),
            encoded_env,
            complete,
            None,
            None,
            Some(fits_flags(complete, aad_env.len())),
        )?;
    }
    Ok(())
}

fn complete_for_plaintext(
    sender: &mut MlsClient,
    plaintext_len: usize,
) -> Result<(usize, usize), Box<dyn Error>> {
    let aad = vec![0x4du8; AAD_METADATA_BYTES];
    let envelope = sender.encrypt_with_aad(&vec![0x41u8; plaintext_len], &aad)?;
    Ok((envelope.len() + OUTER_HINT_BYTES, envelope.len()))
}

fn find_budget_boundary(
    sender: &mut MlsClient,
    budget: usize,
) -> Result<(Option<usize>, Option<usize>), Box<dyn Error>> {
    let fits = |n: usize, sender: &mut MlsClient| -> Result<bool, Box<dyn Error>> {
        let (complete, envelope) = complete_for_plaintext(sender, n)?;
        Ok(envelope <= SEALED_CAP && complete <= budget)
    };
    if !fits(1, sender)? {
        let (next_complete, _envelope) = complete_for_plaintext(sender, 1)?;
        return Ok((None, Some(next_complete)));
    }
    let mut low = 1usize;
    let mut high = 4096usize;
    while low < high {
        let mid = (low + high + 1) / 2;
        if fits(mid, sender)? {
            low = mid;
        } else {
            high = mid - 1;
        }
    }
    let next_complete = if low < 4096 {
        Some(complete_for_plaintext(sender, low + 1)?.0)
    } else {
        None
    };
    Ok((Some(low), next_complete))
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
    let mut receiver = members.remove(1);
    let mut sender = members.remove(0);

    for &n in PLAINTEXTS {
        measure_payload(out, &mut sender, &mut receiver, padding, group_size,
            "data", &vec![0x41u8; n], Some(n))?;
    }
    let id_hex = envelope_id_hex();
    for (kind, frame) in [
        ("legacy_delivery_receipt", legacy_receipt(0, &id_hex)),
        ("legacy_read_receipt", legacy_receipt(1, &id_hex)),
        ("compact_delivery_receipt", compact_receipt_full_id(0, &id_hex)?),
        ("compact_read_receipt", compact_receipt_full_id(1, &id_hex)?),
        ("compact18_delivery_receipt_trial", compact_receipt_18b_trial(0, &id_hex)?),
        ("compact18_read_receipt_trial", compact_receipt_18b_trial(1, &id_hex)?),
    ] {
        measure_payload(out, &mut sender, &mut receiver, padding, group_size,
            kind, &frame, Some(frame.len()))?;
    }

    // Dynamic exact-fit boundaries for each effective budget (binary complete framing).
    for &budget in BUDGETS {
        let (max_n, next_complete) = find_budget_boundary(&mut sender, budget)?;
        let (complete, base_env, aad_env) = match max_n {
            Some(n) => {
                let base = sender.encrypt(&vec![0x41u8; n])?;
                let aad = vec![0x4du8; AAD_METADATA_BYTES];
                let aad_env = sender.encrypt_with_aad(&vec![0x41u8; n], &aad)?;
                (aad_env.len() + OUTER_HINT_BYTES, base.len(), aad_env.len())
            }
            None => (0, 0, 0),
        };
        write_row(
            out,
            padding,
            group_size,
            "budget_boundary",
            Some(budget),
            max_n,
            "binary",
            base_env,
            aad_env,
            aad_env,
            complete,
            Some(max_n.map(|n| n + 1).unwrap_or(1)),
            next_complete,
            None,
        )?;
    }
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
