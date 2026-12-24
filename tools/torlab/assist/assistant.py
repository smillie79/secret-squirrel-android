"""Local transcript and recipient simulator. Python 3.10+. No dispatch or network."""
from dataclasses import dataclass
from datetime import datetime,timezone
import math,struct
from urllib.parse import urlencode

def check(condition):
    if not condition: raise ValueError('Invalid or unapproved input')

@dataclass(frozen=True)
class Point:
    lat:float
    lon:float
    metres:int
    timestamp:int
    def fresh(self,now):
        return abs(self.lat)<=90 and abs(self.lon)<=180 and 1<=self.metres<=65535 and 0<self.timestamp<=now<=self.timestamp+120
    def map_url(self):
        return 'https://www.google.com/maps/search/?'+urlencode({'api':'1','query':f'{self.lat:.7f},{self.lon:.7f}'})

def pickup(ask,contacts,point,clock):
    """ask must return an exact recognised string or None on timeout. No fuzzy recipient selection."""
    def hear(q):
        a=(ask(q) or '').strip().lower().rstrip('!.?')
        if not a or a in ('cancel','no','stop'):return ''
        return a
    if hear('Just a lift or emergency? Say lift to continue. ') not in ('lift','need a lift','i need a lift','pick me up','pickup'):
        return None
    name=hear('Who? '+', '.join(contacts)+' ')
    matches=[c for c in contacts if name and c.lower()==name]
    if len(matches)!=1 or not point or not point.fresh(clock()):return None
    if hear(f'{point.lat:.6f}, {point.lon:.6f}, accuracy about {point.metres} m. Say use this point. ')!='use this point':return None
    if hear('Share this point with '+matches[0]+'? Say send pickup. ')!='send pickup' or not point.fresh(clock()):return None
    return matches[0],point.map_url()

def public_test(kind,point,clock,capacity):
    check(kind in ('SOS','MEDICAL','FALL','FIRE','STRANDED'))
    text={'SOS':'SOS','MEDICAL':'SOS MED'}.get(kind,'SOS '+kind)
    if point:
        check(point.fresh(clock()))
        when=datetime.fromtimestamp(point.timestamp,timezone.utc)
        text+=f' {point.lat:.5f},{point.lon:.5f} {when:%Y%m%d-%H%MZ}'
    check(0<len(text.encode('ascii'))<=capacity)
    return text

def private_test(kind,confirmed,people,needs,incident,now,point=None,phone=''):
    """Independent encoding for synthetic Java compatibility tests."""
    k=['SOS','MEDICAL','FALL','FIRE','STRANDED','PICKUP'].index(kind)
    check(type(confirmed) is bool and 0<=people<=9 and 0<=needs<=7 and 0<now<=0xffffffff)
    check(k!=5 or (confirmed and point and not needs and not phone and not people))
    flags=k+8*confirmed+16*bool(point)+32*bool(phone)
    data=struct.pack('>BBBBQI',1,flags,people,needs,incident,now)
    if point:
        check(point.fresh(now))
        data+=struct.pack('>iiHI',math.floor(point.lat*1e7+.5),math.floor(point.lon*1e7+.5),point.metres,point.timestamp)
    if phone:
        check(phone.startswith('+') and len(phone)>1 and phone[1]!='0' and phone[1:].isascii() and phone[1:].isdigit() and 8<=len(phone)<=16)
        data+=bytes.fromhex(phone[1:].ljust(16,'f'))
    return data

def simulate_group(contacts,capacity,authorised):
    """Synthetic group preview. Never infer actual transmission or a person's intent."""
    check(contacts and len(set(contacts))==len(contacts))
    return {c:('WAIT_ROUTE' if c not in authorised else
               'WAIT_CAPACITY' if capacity.get(c,0)<228 else 'FITS_MODEL') for c in contacts}

if __name__=='__main__':
    import time
    now=lambda:int(time.time())
    point=Point(-27.4698,153.0251,12,now())
    print('LOCAL TEST • simulated location • no message sent • no monitoring service')
    choice=input('Choose lift, emergency, fall or public preview: ').strip().lower()
    if choice=='lift':
        print(pickup(input,['Dad','Mum','Alex'],point,now) or 'Cancelled. No pickup request.')
    elif choice in ('emergency','fall'):
        print('Test only. For an emergency in Australia call 000.')
        fall=choice=='fall'
        if fall and input('Enable simulated fall check? Type enable: ')!='enable':quit()
        auto=input('Opt into an unconfirmed test after simulated silence? Type enable: ')=='enable'
        reply=input('Need help? yes, cancel or simulate silence: ').strip().lower()
        if reply=='simulate silence' and auto:
            print('UNCONFIRMED • simulation only')
        elif reply=='yes':
            kind=input('Medical, fall, fire, stranded or SOS: ').strip().upper()
            if kind not in ('MEDICAL','FALL','FIRE','STRANDED','SOS'):quit('Cancelled')
            count=input('Number of people 1–9 or unknown: ').strip()
            if count not in [str(i) for i in range(1,10)]+['unknown']:quit('Cancelled')
            if input(f'{kind}, {count}. Type send alert for simulated queue: ')!='send alert':quit('Cancelled')
        else:quit('Cancelled')
        print(simulate_group(['Dad','Mum','Alex'],{'Dad':230,'Mum':200},{'Dad','Mum'}))
    elif choice=='public preview':
        include=input('Include fake coordinates? Type yes: ')=='yes'
        body=public_test('MEDICAL',point if include else None,now,80)
        print('TEST ONLY • UNVERIFIED •',body,len(body),'bytes before overhead')
