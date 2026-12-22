"""Local integration checks using a disposable TLS endpoint and the real relay store."""
import contextlib, io, json, logging, secrets, ssl, subprocess, sys, tempfile, threading
from pathlib import Path
import asyncio
from websockets.asyncio.client import connect
from websockets.exceptions import InvalidStatus
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import gateway

a,b="#lab-a","#lab-b"
keys={who:secrets.token_hex(32) for who in (a,b)}
if not __debug__: raise RuntimeError("Enable assertions")
with tempfile.TemporaryDirectory() as tmp:
    root=Path(tmp)
    cert,key=map(str,(root/"cert",root/"key"))
    subprocess.run(["openssl","req","-x509","-newkey","ec","-pkeyopt","ec_paramgen_curve:prime256v1",
        "-nodes","-subj","/CN=localhost","-addext","subjectAltName=DNS:localhost","-days","1",
        "-out",cert,"-keyout",key],check=True,stderr=subprocess.DEVNULL)
    tls=ssl.create_default_context(cafile=cert)
    def open_db():return gateway.Lab(root/"db",60,101,keys[a],keys[b])
    lab=open_db()
    logs=io.StringIO()
    logging.basicConfig(stream=logs,level=logging.INFO)
    with contextlib.redirect_stderr(logs),contextlib.redirect_stdout(logs),gateway.server(lab,0,cert,key) as server:
        thread=threading.Thread(target=server.serve_forever,daemon=True)
        thread.start()
        url=f"wss://localhost:{server.socket.getsockname()[1]}/text-v1"
        async def exchange(role,op,body=None,epoch=101,token=None,ok=True):
            headers={"X-Lab-Role":role}
            if token!="":headers["Authorization"]="Bearer "+(token or keys[role])
            async with connect(url,ssl=tls,proxy=None,open_timeout=3,additional_headers=headers,close_timeout=2) as ws:
                await ws.send(json.dumps(dict(op=op,body=body or {},epoch=epoch)))
                result=json.loads(await asyncio.wait_for(ws.recv(),5))
                assert result["ok"] is ok
                if ok: assert result["role"]==role and result["epoch"]==epoch
                return result
        def req(*args,**kwargs):return asyncio.run(exchange(*args,**kwargs))
        try:
            for token in ("",keys[b],"bad"):
                try:req(a,"health",token=token)
                except InvalidStatus as err:assert err.response.status_code==403
                else:raise AssertionError("bad credentials accepted")
            req(a,"health")
            req(b,"health",epoch=102,ok=False)
            req(a,"send",{"text":"PLAINTEXT_CANARY"},ok=False)
            pkg=dict(identity_fingerprint="e"*64,key_package_b64="cGtn")
            req(a,"publish",pkg,ok=False)
            req(b,"publish",pkg)
            assert req(a,"take")["key_package_b64"]=="cGtn"
            req(a,"take",ok=False)
            data=dict(kind="welcome",ciphertext_b64="YmxvYg==")
            req(b,"send",data,ok=False)
            mid=req(a,"send",data)["id"]
            assert req(a,"send",data)["id"]==mid
            assert len(req(b,"inbox")["envelopes"])==1
            req(a,"ack",dict(id=mid),ok=False)
            for _ in range(2): req(b,"ack",dict(id=mid))
            assert req(a,"send",data)["id"]==mid
            assert not req(b,"inbox")["envelopes"]
            data["kind"]="application"
            req(b,"send",data)
            assert req(a,"inbox")["envelopes"][0]["sender"]==b
        finally:
            server.shutdown()
            thread.join()
    lab.store.db.close()
    lab=open_db()
    assert len(lab.store.list_envelopes(a))==1 and not lab.store.list_envelopes(b)
    lab.store.db.execute("UPDATE envelopes SET expires_at=0")
    lab.store.db.commit()
    assert not lab.execute(a,dict(op="inbox",body={},epoch=101))["envelopes"]
    lab.store.db.close()
    for marker in [a,b,*keys.values(),"127.0.0.1","PLAINTEXT_CANARY","YmxvYg==","cGtn"]:
        assert marker not in logs.getvalue()
print("PASS local TLS WSS six operations, credentials, epoch, schema, role, retry, ACK, restart, TTL and log canaries")
