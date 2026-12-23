"""Local integration checks using a disposable TLS endpoint and the real relay store."""
import contextlib, io, json, logging, secrets, ssl, subprocess, sys, tempfile, threading
from pathlib import Path
import asyncio
from websockets.asyncio.client import connect
from websockets.exceptions import InvalidStatus
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import gateway

a,b="#lab-a","#lab-b"
keys={
    "TOR":{a:secrets.token_hex(32),b:secrets.token_hex(32)},
    "DIRECT":{a:secrets.token_hex(32),b:secrets.token_hex(32)},
}
all_tokens=[keys[route][who] for route in ("TOR","DIRECT") for who in (a,b)]
assert len(set(all_tokens))==4
if not __debug__: raise RuntimeError("Enable assertions")
with tempfile.TemporaryDirectory() as tmp:
    root=Path(tmp)
    cert,key=map(str,(root/"cert",root/"key"))
    subprocess.run(["openssl","req","-x509","-newkey","ec","-pkeyopt","ec_paramgen_curve:prime256v1",
        "-nodes","-subj","/CN=localhost","-addext","subjectAltName=DNS:localhost","-days","1",
        "-out",cert,"-keyout",key],check=True,stderr=subprocess.DEVNULL)
    tls=ssl.create_default_context(cafile=cert)
    def open_db():return gateway.Lab(
        root/"db",60,101,202,
        keys["TOR"][a],keys["TOR"][b],keys["DIRECT"][a],keys["DIRECT"][b],
    )
    for bad_epochs in ((101,101),(0,202),(101,0)):
        try:gateway.Lab(root/"bad",60,*bad_epochs,keys["TOR"][a],keys["TOR"][b],keys["DIRECT"][a],keys["DIRECT"][b])
        except ValueError:pass
        else:raise AssertionError("equal/invalid transport epochs accepted")
    try:gateway.Lab(root/"bad",60,101,202,keys["TOR"][a],keys["TOR"][b],keys["DIRECT"][a],keys["TOR"][a])
    except ValueError:pass
    else:raise AssertionError("shared token across routes accepted")
    lab=open_db()
    logs=io.StringIO()
    logging.basicConfig(stream=logs,level=logging.INFO)
    with contextlib.redirect_stderr(logs),contextlib.redirect_stdout(logs),gateway.server(lab,0,cert,key) as server:
        thread=threading.Thread(target=server.serve_forever,daemon=True)
        thread.start()
        url=f"wss://localhost:{server.socket.getsockname()[1]}/text-v1"
        async def exchange(route,role,op,body=None,epoch=None,token=None,ok=True,headers=None):
            if headers is None:
                headers={"X-Lab-Route":route,"X-Lab-Role":role}
                if token!="":headers["Authorization"]="Bearer "+(token or keys[route][role])
            if epoch is None:epoch=101 if route=="TOR" else 202
            async with connect(url,ssl=tls,proxy=None,open_timeout=3,additional_headers=headers,close_timeout=2) as ws:
                await ws.send(json.dumps(dict(op=op,body=body or {},epoch=epoch)))
                result=json.loads(await asyncio.wait_for(ws.recv(),5))
                assert result["ok"] is ok
                if ok:
                    assert result["role"]==role and result["route"]==route and result["epoch"]==epoch
                return result
        def req(*args,**kwargs):return asyncio.run(exchange(*args,**kwargs))
        def denied(**kwargs):
            try:req(**kwargs)
            except InvalidStatus as err:assert err.response.status_code==403
            else:raise AssertionError("bad route/credential accepted")
        try:
            # Missing/extra headers and cross-route credentials must be rejected.
            denied(route="TOR",role=a,op="health",headers={"X-Lab-Role":a,"Authorization":"Bearer "+keys["TOR"][a]})
            denied(route="TOR",role=a,op="health",headers={"X-Lab-Route":"TOR","Authorization":"Bearer "+keys["TOR"][a]})
            denied(route="TOR",role=a,op="health",headers={"X-Lab-Route":"TOR","X-Lab-Role":a})
            denied(route="MIXED",role=a,op="health",headers={"X-Lab-Route":"MIXED","X-Lab-Role":a,"Authorization":"Bearer "+keys["TOR"][a]})
            for token in ("",keys["TOR"][b],"bad"):denied(route="TOR",role=a,op="health",token=token)
            denied(route="DIRECT",role=a,op="health",token=keys["TOR"][a])
            denied(route="TOR",role=a,op="health",token=keys["DIRECT"][a])
            health=req("TOR",a,"health")
            assert isinstance(health.get("processing_ms"),(int,float)) and health["processing_ms"]>=0
            health=req("DIRECT",a,"health")
            assert isinstance(health.get("processing_ms"),(int,float)) and health["processing_ms"]>=0
            async def persistent_health():
                headers={"X-Lab-Route":"TOR","X-Lab-Role":a,"Authorization":"Bearer "+keys["TOR"][a]}
                async with connect(url,ssl=tls,proxy=None,open_timeout=3,additional_headers=headers,close_timeout=2) as ws:
                    for _ in range(3):
                        await ws.send(json.dumps(dict(op="health",body={},epoch=101)))
                        result=json.loads(await asyncio.wait_for(ws.recv(),5))
                        assert result["ok"] is True and result["role"]==a and result["route"]=="TOR" and result["epoch"]==101
                        assert isinstance(result.get("processing_ms"),(int,float))
            asyncio.run(persistent_health())
            req("TOR",a,"health",epoch=202,ok=False)
            req("DIRECT",a,"health",epoch=101,ok=False)
            req("TOR",a,"send",{"text":"PLAINTEXT_CANARY"},ok=False)
            pkg=dict(identity_fingerprint="e"*64,key_package_b64="cGtn")
            req("TOR",a,"publish",pkg,ok=False)
            req("DIRECT",a,"publish",pkg,ok=False)
            req("TOR",b,"publish",pkg)
            assert req("TOR",a,"take")["key_package_b64"]=="cGtn"
            req("TOR",a,"take",ok=False)
            req("DIRECT",a,"take",ok=False)  # separate mailboxes per route
            req("DIRECT",b,"publish",pkg)
            assert req("DIRECT",a,"take")["key_package_b64"]=="cGtn"
            req("DIRECT",a,"take",ok=False)
            data=dict(kind="welcome",ciphertext_b64="YmxvYg==")
            req("TOR",b,"send",data,ok=False)
            mid=req("TOR",a,"send",data)["id"]
            assert req("TOR",a,"send",data)["id"]==mid
            assert len(req("TOR",b,"inbox")["envelopes"])==1
            assert not req("DIRECT",b,"inbox")["envelopes"]
            req("TOR",a,"ack",dict(id=mid),ok=False)
            req("DIRECT",b,"ack",dict(id=mid),ok=False)  # cannot ACK a Tor mailbox id via direct
            for _ in range(2): req("TOR",b,"ack",dict(id=mid))
            assert req("TOR",a,"send",data)["id"]==mid
            assert not req("TOR",b,"inbox")["envelopes"]
            data["kind"]="application"
            req("DIRECT",b,"send",data)
            direct_inbox=req("DIRECT",a,"inbox")["envelopes"]
            assert len(direct_inbox)==1 and direct_inbox[0]["sender"]==b
            assert not req("TOR",a,"inbox")["envelopes"]
            tor_data=dict(data,ciphertext_b64="Y2lwaGVydGV4dA==")
            req("TOR",b,"send",tor_data)
            tor_inbox=req("TOR",a,"inbox")["envelopes"]
            assert len(tor_inbox)==1 and tor_inbox[0]["sender"]==b
            # 6F strict route affinity: Tor and direct mailboxes stay separate.
            # Retrieving direct mail must not reveal the Tor envelope id.
            assert all(row["id"]!=tor_inbox[0]["id"] for row in req("DIRECT",a,"inbox")["envelopes"])
            # Alice sends on Tor while Bob checks only direct: the message stays
            # in Bob's Tor mailbox; direct cannot see or ACK it.
            req("TOR",a,"send",dict(kind="application",ciphertext_b64="YWxpY2UtdG9y"))
            assert not req("DIRECT",b,"inbox")["envelopes"]
            tor_for_bob=req("TOR",b,"inbox")["envelopes"]
            assert len(tor_for_bob)==1 and tor_for_bob[0]["sender"]==a
            req("DIRECT",b,"ack",dict(id=tor_for_bob[0]["id"]),ok=False)
            req("TOR",b,"ack",dict(id=tor_for_bob[0]["id"]))
            assert not req("TOR",b,"inbox")["envelopes"]
        finally:
            server.shutdown()
            thread.join()
    lab.close()
    lab=open_db()
    assert len(lab.execute("TOR",a,dict(op="inbox",body={},epoch=101))["envelopes"])==1
    assert len(lab.execute("DIRECT",a,dict(op="inbox",body={},epoch=202))["envelopes"])==1
    lab.stores["TOR"].db.execute("UPDATE envelopes SET expires_at=0")
    lab.stores["TOR"].db.commit()
    assert not lab.execute("TOR",a,dict(op="inbox",body={},epoch=101))["envelopes"]
    assert len(lab.execute("DIRECT",a,dict(op="inbox",body={},epoch=202))["envelopes"])==1
    lab.close()
    for marker in [a,b,"#lab-a","#lab-b",*all_tokens,"127.0.0.1","PLAINTEXT_CANARY","YmxvYg==","Y2lwaGVydGV4dA==","YWxpY2UtdG9y","cGtn"]:
        assert marker not in logs.getvalue()
print("PASS local TLS WSS route-separated credentials, epochs, mailboxes, schema, role, retry, ACK, restart, TTL, cross-route strict affinity and log canaries")
