import base64,hashlib,os,shutil,subprocess,sys,tempfile
from pathlib import Path
with tempfile.TemporaryDirectory() as tmp:
    root=Path(tmp)
    path=root/"tools"/"torlab"/"configure.py"
    path.parent.mkdir(parents=True)
    shutil.copy(Path(__file__).resolve().parents[1]/"configure.py",path)
    for name in ("one","two"):
        subprocess.run(["openssl","req","-x509","-newkey","ec","-pkeyopt","ec_paramgen_curve:prime256v1",
            "-nodes","-subj","/CN=relay.example","-days","1","-keyout",os.devnull,"-out",str(root/name)],
            check=True,stderr=subprocess.DEVNULL)
    def run(addr,backup,expected,tor_epoch=301,direct_epoch=402,epoch=101):
        (root/"address").write_text(addr)
        r=subprocess.run([sys.executable,str(path),"--cert","one","--backup-cert",backup,
            "--onion-file","address","--host","relay.example",
            "--epoch",str(epoch),"--tor-epoch",str(tor_epoch),"--direct-epoch",str(direct_epoch)],
            cwd=root,stderr=subprocess.PIPE)
        if (r.returncode==0)!=expected:raise RuntimeError("configuration check failed")
    pub=os.urandom(32)
    raw=pub+hashlib.sha3_256(b".onion checksum"+pub+b"\x03").digest()[:2]+b"\x03"
    addr=base64.b32encode(raw).decode().lower()+".onion"
    run("a"*56+".onion","two",False)
    run(addr,"one",False)
    run(addr,"two",False,tor_epoch=402,direct_epoch=402)
    run(addr,"two",True)
    run(addr,"two",False)
    text=(root/".torlab-local"/"LabConfig.kt").read_text()
    for expected in ("EPOCH = 101L","TOR_EPOCH = 301L","DIRECT_EPOCH = 402L"):
        if expected not in text:raise RuntimeError("missing "+expected)
print("PASS onion validation, distinct pins, separate transport epochs, generation and overwrite refusal")
