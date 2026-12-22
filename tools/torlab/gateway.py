"""Two-person test gateway. Reuses the OpenMLS spike Store in-process."""
import argparse, hmac, json, logging, os, re, ssl, sys, threading
from pathlib import Path
from websockets.sync.server import serve
sys.path.insert(0,str(Path(__file__).resolve().parents[2]/"spike/openmls/relay"))
from relay import Store, decode_blob

def require(ok):
    if not ok: raise ValueError("Request rejected")

class Lab:
    def __init__(self, db, ttl, epoch, a, b):
        require(1 <= ttl <= 86400 and 0 < epoch <= 2**53)
        require(a!=b and all(re.fullmatch("[a-f0-9]{64}",v) for v in (a,b)))
        self.tokens={"#lab-a":a,"#lab-b":b}
        self.epoch=epoch
        self.store=Store(str(db)+"."+str(epoch),ttl)
        self.lock=threading.Lock()

    def role(self,request):
        headers=request.headers.get_all("Authorization")
        if len(headers)!=1: return None
        for who,token in self.tokens.items():
            if request.headers.get_all("X-Lab-Role")==[who] and hmac.compare_digest(headers[0].encode(),("Bearer "+token).encode()):return who
        return None

    def execute(self,who,request):
        require(who in self.tokens and set(request)=={"op","body","epoch"})
        require(request["epoch"]==self.epoch and type(request["epoch"]) is int)
        op,body=request["op"],request["body"]
        require(type(body) is dict)
        other="#lab-b" if who=="#lab-a" else "#lab-a"
        with self.lock:
            self.store.health()  # purge TTLs before all operations, including ACK
            if op=="health":
                require(not body)
                return {}
            if op=="publish":
                require(who=="#lab-b" and set(body)=={"identity_fingerprint","key_package_b64"})
                fp=body["identity_fingerprint"]
                require(re.fullmatch("[a-f0-9]{64}",fp))
                key=decode_blob(body["key_package_b64"],"key")
                return {"id":self.store.add_key_package(who,fp,key)}
            if op=="take":
                require(who=="#lab-a" and not body)
                value=self.store.take_key_package(other)
                require(value)
                return value
            if op=="send":
                require(set(body)=={"kind","ciphertext_b64"})
                kind=body["kind"]
                require(kind=="application" or (kind=="welcome" and who=="#lab-a"))
                blob=decode_blob(body["ciphertext_b64"],"data")
                result=self.store.add_envelope(other,who,kind,blob)
                return result
            if op=="inbox":
                require(not body)
                rows=[]
                total=0
                for row in self.store.list_envelopes(who):
                    total+=len(row["ciphertext_b64"])+512
                    if total>3000000:break
                    rows.append(row)
                return {"envelopes":rows}
            if op=="ack":
                require(set(body)=={"id"} and re.fullmatch("[0-9a-f]{32}",body["id"]))
                require(self.store.ack(who,body["id"]))
                return {"acked":True}
            raise ValueError()

def server(lab,port,cert,key):
    ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version=ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(cert,key)
    def verify(ws,req):
        if req.path!="/text-v1" or not lab.role(req):return ws.respond(403,"Denied")
    def handle(ws):
        try:
            who=lab.role(ws.request)
            data=lab.execute(who,json.loads(ws.recv(timeout=15)))
            result=dict(data,ok=True,role=who,epoch=lab.epoch)
        except Exception:result={"ok":False}
        ws.send(json.dumps(result,separators=(",",":")))
    log=logging.getLogger("ss.lab.silent")
    log.propagate=False
    log.addHandler(logging.NullHandler())
    return serve(handle,"127.0.0.1",port,ssl=ctx,process_request=verify,origins=[None],compression=None,
                 open_timeout=15,close_timeout=3,max_size=1024**2,server_header=None,logger=log)

if __name__=="__main__":
    os.umask(0o077)
    parser=argparse.ArgumentParser(description=__doc__)
    for opt in ("cert","key","token-a","token-b","db"):parser.add_argument("--"+opt,required=True)
    parser.add_argument("--epoch",type=int,required=True)
    parser.add_argument("--ttl",type=int,default=3600)
    parser.add_argument("--port",type=int,default=9443)
    args=parser.parse_args()
    lab=Lab(args.db,args.ttl,args.epoch,Path(args.token_a).read_text().strip(),Path(args.token_b).read_text().strip())
    with server(lab,args.port,args.cert,args.key) as service:service.serve_forever()
