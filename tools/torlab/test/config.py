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
    def run(addr,backup,expected):
        (root/"address").write_text(addr)
        r=subprocess.run([sys.executable,str(path),"--cert","one","--backup-cert",backup,
            "--onion-file","address","--host","relay.example","--epoch","101"],cwd=root,stderr=subprocess.PIPE)
        if (r.returncode==0)!=expected:raise RuntimeError("configuration check failed")
    pub=os.urandom(32)
    raw=pub+hashlib.sha3_256(b".onion checksum"+pub+b"\x03").digest()[:2]+b"\x03"
    addr=base64.b32encode(raw).decode().lower()+".onion"
    run("a"*56+".onion","two",False)
    run(addr,"one",False)
    run(addr,"two",True)
    run(addr,"two",False)
    if "EPOCH = 101L" not in (root/".torlab-local"/"LabConfig.kt").read_text():raise RuntimeError()
print("PASS onion validation, distinct pins, generation and overwrite refusal")
