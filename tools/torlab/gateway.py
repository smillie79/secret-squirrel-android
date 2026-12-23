"""Two-person test gateway. Reuses the OpenMLS spike Store in-process.

Tor and direct WSS are separate transport namespaces: each route has its own
credential pair, transport epoch and mailbox Store. A route header must match
the credential and epoch for that route. This prevents accidental client-side
credential/epoch reuse and route mailbox mixing, but does not guarantee
unlinkability if the same MLS identity, ciphertexts or traffic patterns are
exposed on both routes. Keep this gateway dev-only.
"""
import argparse, hmac, json, logging, os, re, ssl, sys, threading, time
from pathlib import Path
from websockets.sync.server import serve
sys.path.insert(0,str(Path(__file__).resolve().parents[2]/"spike/openmls/relay"))
from relay import Store, decode_blob

ROUTES=("TOR","DIRECT")

def require(ok):
    if not ok: raise ValueError("Request rejected")

class Lab:
    def __init__(self, db, ttl, tor_epoch, direct_epoch, tor_a, tor_b, direct_a, direct_b):
        require(1 <= ttl <= 86400)
        require(all(type(v) is int and 0 < v <= 2**53 for v in (tor_epoch, direct_epoch)))
        require(tor_epoch != direct_epoch)
        tokens={
            "TOR":{"#lab-a":tor_a,"#lab-b":tor_b},
            "DIRECT":{"#lab-a":direct_a,"#lab-b":direct_b},
        }
        values=[v for route in ROUTES for v in tokens[route].values()]
        require(len(set(values))==4 and all(re.fullmatch("[a-f0-9]{64}",v) for v in values))
        self.tokens=tokens
        self.epochs={"TOR":tor_epoch,"DIRECT":direct_epoch}
        self.stores={
            route: Store(str(db)+"."+route.lower()+"."+str(self.epochs[route]),ttl)
            for route in ROUTES
        }
        self.lock=threading.Lock()

    def close(self):
        for store in self.stores.values():
            store.db.close()

    def role(self,request):
        routes=request.headers.get_all("X-Lab-Route")
        roles=request.headers.get_all("X-Lab-Role")
        auths=request.headers.get_all("Authorization")
        if len(routes)!=1 or routes[0] not in self.epochs: return None
        route=routes[0]
        if len(roles)!=1 or roles[0] not in self.tokens[route]: return None
        if len(auths)!=1: return None
        who=roles[0]
        expected="Bearer "+self.tokens[route][who]
        if hmac.compare_digest(auths[0].encode(),expected.encode()): return route,who
        return None

    def execute(self,route,who,request):
        require(route in self.epochs and who in self.tokens[route])
        require(set(request)=={"op","body","epoch"})
        require(type(request["epoch"]) is int and request["epoch"]==self.epochs[route])
        op,body=request["op"],request["body"]
        require(type(body) is dict)
        other="#lab-b" if who=="#lab-a" else "#lab-a"
        with self.lock:
            store=self.stores[route]
            store.health()  # purge TTLs before all operations, including ACK
            if op=="health":
                require(not body)
                return {}
            if op=="publish":
                require(who=="#lab-b" and set(body)=={"identity_fingerprint","key_package_b64"})
                fp=body["identity_fingerprint"]
                require(re.fullmatch("[a-f0-9]{64}",fp))
                key=decode_blob(body["key_package_b64"],"key")
                return {"id":store.add_key_package(who,fp,key)}
            if op=="take":
                require(who=="#lab-a" and not body)
                value=store.take_key_package(other)
                require(value)
                return value
            if op=="send":
                require(set(body)=={"kind","ciphertext_b64"})
                kind=body["kind"]
                require(kind=="application" or (kind=="welcome" and who=="#lab-a"))
                blob=decode_blob(body["ciphertext_b64"],"data")
                result=store.add_envelope(other,who,kind,blob)
                return result
            if op=="inbox":
                require(not body)
                rows=[]
                total=0
                for row in store.list_envelopes(who):
                    total+=len(row["ciphertext_b64"])+512
                    if total>3000000:break
                    rows.append(row)
                return {"envelopes":rows}
            if op=="ack":
                require(set(body)=={"id"} and re.fullmatch("[0-9a-f]{32}",body["id"]))
                require(store.ack(who,body["id"]))
                return {"acked":True}
            raise ValueError()

def server(lab,port,cert,key,ws_idle_timeout=60):
    ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version=ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(cert,key)
    def verify(ws,req):
        if req.path!="/text-v1" or not lab.role(req):return ws.respond(403,"Denied")
    def handle(ws):
        try:
            auth=lab.role(ws.request)
            require(auth)
            route,who=auth
        except Exception:
            return
        while True:
            try:
                raw=ws.recv(timeout=ws_idle_timeout)
            except Exception:
                return
            try:
                request=json.loads(raw)
                started=time.perf_counter()
                data=lab.execute(route,who,request)
                processing_ms=round((time.perf_counter()-started)*1000,3)
                result=dict(data,ok=True,role=who,route=route,epoch=lab.epochs[route],processing_ms=processing_ms)
            except Exception:
                result={"ok":False}
            try:
                ws.send(json.dumps(result,separators=(",",":")))
            except Exception:
                return
    log=logging.getLogger("ss.lab.silent")
    log.propagate=False
    log.addHandler(logging.NullHandler())
    return serve(handle,"127.0.0.1",port,ssl=ctx,process_request=verify,origins=[None],compression=None,
                 open_timeout=15,close_timeout=3,max_size=1024**2,server_header=None,logger=log)

if __name__=="__main__":
    os.umask(0o077)
    parser=argparse.ArgumentParser(description=__doc__)
    for opt in ("cert","key","token-a","token-b","direct-token-a","direct-token-b","db"):
        parser.add_argument("--"+opt,required=True)
    parser.add_argument("--tor-epoch",type=int,required=True)
    parser.add_argument("--direct-epoch",type=int,required=True)
    parser.add_argument("--ttl",type=int,default=3600)
    parser.add_argument("--port",type=int,default=9443)
    parser.add_argument("--ws-idle-timeout",type=int,default=60)
    args=parser.parse_args()
    if not 5<=args.ws_idle_timeout<=600:
        parser.error("--ws-idle-timeout must be between 5 and 600 seconds")
    lab=Lab(
        args.db,args.ttl,args.tor_epoch,args.direct_epoch,
        Path(args.token_a).read_text().strip(),
        Path(args.token_b).read_text().strip(),
        Path(args.direct_token_a).read_text().strip(),
        Path(args.direct_token_b).read_text().strip(),
    )
    with server(lab,args.port,args.cert,args.key,args.ws_idle_timeout) as service:service.serve_forever()
