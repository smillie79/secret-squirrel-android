"""Create a private build input from public certificate files."""
import re, argparse, base64, json, os, subprocess, hashlib
from pathlib import Path

p = argparse.ArgumentParser(description=__doc__)
for arg in ('host', 'onion-file', 'cert', 'backup-cert'):
    p.add_argument('--' + arg, required=True)
p.add_argument('--socks', type=int, default=9050)
p.add_argument('--epoch', type=int, required=True, help='messaging identity epoch')
p.add_argument('--tor-epoch', type=int, required=True, help='Tor transport epoch')
p.add_argument('--direct-epoch', type=int, required=True, help='direct WSS transport epoch')
a = p.parse_args()


def pin(path):
    pub = subprocess.check_output(['openssl', 'x509', '-in', path, '-pubkey', '-noout'])
    der = subprocess.check_output(['openssl', 'pkey', '-pubin', '-outform', 'DER'], input=pub)
    return 'sha256/' + base64.b64encode(hashlib.sha256(der).digest()).decode()


cfg = dict(
    host=a.host,
    onion=Path(a.onion_file).read_text().strip(),
    socks=a.socks,
    pin=pin(a.cert),
    backup=pin(a.backup_cert),
    epoch=a.epoch,
    tor_epoch=a.tor_epoch,
    direct_epoch=a.direct_epoch,
)
if cfg['pin'] == cfg['backup']:
    p.error('Use a separate backup key')
if not (0 < a.epoch <= 2**53 and 0 < a.tor_epoch <= 2**53 and 0 < a.direct_epoch <= 2**53):
    p.error("Invalid epoch")
if not 0 < a.socks <= 65535:
    p.error("Invalid port")
if a.tor_epoch == a.direct_epoch:
    p.error("Tor and direct transport epochs must be separate")
if not re.fullmatch(r"(?:[a-z0-9][a-z0-9-]{0,61}[a-z0-9]?\.)+[a-z]{2,63}", a.host) or a.host.endswith(".onion"):
    p.error("Invalid host")
if not re.fullmatch(r"[a-z2-7]{56}\.onion", cfg["onion"]):
    p.error("Invalid v3 address")
raw = base64.b32decode(cfg["onion"][:56].upper())
if raw[-1] != 3 or raw[32:34] != hashlib.sha3_256(b".onion checksum" + raw[:32] + b"\x03").digest()[:2]:
    p.error("Bad onion checksum")
os.umask(0o077)
out = Path(__file__).resolve().parents[2] / ".torlab-local"
out.mkdir(exist_ok=True)
with (out / "LabConfig.kt").open("x") as f:
    f.write("package au.com.whiterabbit.secretsquirrels.mlsdev\ninternal object LabConfig {\n")
    for k, v in cfg.items():
        suffix = "L" if k.endswith("epoch") else ""
        f.write(f"    const val {k.upper()} = {json.dumps(v)}{suffix}\n")
    f.write("}\n")
