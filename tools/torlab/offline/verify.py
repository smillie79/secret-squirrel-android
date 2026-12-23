"""Check the reported outcomes against an independent temporal reachability model."""
import csv
from collections import defaultdict
events=defaultdict(list)
with open('data/contacts.csv') as f:
    for prob,trial,t,u,v,link,ok,back in list(csv.reader(f))[1:]:
        if ok=='true': events[prob,trial].append((int(t),int(u),int(v)))
        if back=='true': events[prob,trial].append((int(t),int(v),int(u)))
seen=set()
with open('data/trials.csv') as f:
    for prob,trial,mode,d,a,dup,tx in list(csv.reader(f))[1:]:
        key=prob,trial,mode
        assert key not in seen
        seen.add(key)
        data={0}
        receipts=set()
        got=ack=-1
        for t,u,v in events[prob,trial]:
            if mode=='NEARBY_ONLY' and 1 in (u,v): continue
            if t<3600 and u in data:
                data.add(v)
                if v==2 and got<0:
                    got=t
                    receipts.add(2)
            if u in receipts:
                receipts.add(v)
                if v==0 and ack<0: ack=t
        assert (got,ack)==(int(d),int(a)),key
        if mode!='CARRY': assert int(dup)==0
assert len(seen)==9000
print('9000 delivery and receipt outcomes match independent temporal reachability checks')
