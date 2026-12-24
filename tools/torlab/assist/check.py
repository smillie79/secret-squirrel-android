from assistant import *
import sys
n=0
for line in open(sys.argv[1]):
    k,m,v=line.split()
    m=int(m)
    p=Point(-27.4698,153.0251,12,1799999980) if m&2 else None
    b=private_test(k,bool(m&1),0 if k=='PICKUP' else 2,0 if k=='PICKUP' else 3,42,1800000000,p,'+61400000000' if m&4 else '')
    assert b.hex()==v
    n+=1
assert n==41
p=Point(-27.4698,153.0251,12,1799999980)
def scenario(seq):
    a=iter(seq)
    return pickup(lambda q:next(a,None),['Dad','Mum'],p,lambda:1800000000)
base=['lift','dad','use this point','send pickup']
assert scenario(base)==('Dad',p.map_url())
for i in range(4):
    for s in [None,'cancel','no','unrecognised']:
        assert scenario(base[:i]+[s]) is None
assert public_test('MEDICAL',p,lambda:1800000000,80)=='SOS MED -27.46980,153.02510 20270115-0759Z'
print('PASS 41 Java/Python encodings, 17 pickup paths and public preview')
