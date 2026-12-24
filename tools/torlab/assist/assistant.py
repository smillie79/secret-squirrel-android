"""Local transcript and recipient simulator. Python 3.10+. No dispatch or network."""
from dataclasses import dataclass
from datetime import datetime,timezone
import math,struct
from urllib.parse import urlencode

OFFER_HELP=('OFFER_HELP',None)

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

class _OfferHelp(Exception):
    pass

def pickup(ask,contacts,point,clock):
    """ask must return an exact recognised string or None on timeout. No fuzzy recipient selection.
    Emergency at any active step returns OFFER_HELP, matching Android Pickup.OFFER_HELP."""
    def hear(q):
        a=(ask(q) or '').strip().lower().rstrip('!.?')
        if a=='emergency':raise _OfferHelp()
        if not a or a in ('cancel','no','stop'):return ''
        return a
    try:
        if hear('Just a lift or emergency? Say lift to continue. ') not in ('lift','need a lift','i need a lift','pick me up','pickup'):
            return None
        name=hear('Who? '+', '.join(contacts)+' ')
        matches=[c for c in contacts if name and c.lower()==name]
        if len(matches)!=1:return None
        where=(f'{point.lat:.6f}, {point.lon:.6f}, accuracy about {point.metres} m. ' if point else 'Location unavailable. ')
        if hear(where+'Say use this point. ')!='use this point' or not point or not point.fresh(clock()):return None
        if hear('Share this point with '+matches[0]+'? Say send pickup. ')!='send pickup' or not point.fresh(clock()):return None
        return matches[0],point.map_url()
    except _OfferHelp:
        return OFFER_HELP

class EmergencyFlow:
    """Python mirror of Android Assist.Flow for emergency escalation semantics."""
    IDLE='IDLE';CHECK='CHECK';TYPE='TYPE';COUNT='COUNT';REVIEW='REVIEW'
    CONFIRMED='CONFIRMED';UNCONFIRMED='UNCONFIRMED';CANCELLED='CANCELLED';TIMED_OUT='TIMED_OUT'
    def __init__(self):
        self.state=self.IDLE;self.auto=False;self.deadline=0;self.kind=None;self.people=0
    def active(self):
        return self.state in (self.CHECK,self.TYPE,self.COUNT,self.REVIEW)
    def ready(self):
        return self.state in (self.CONFIRMED,self.UNCONFIRMED)
    def remaining(self,now):
        return max(0,self.deadline-now)
    def begin(self,possible_fall,fall_opt_in,manual_timeout,fall_timeout,has_contact,now):
        check(self.state==self.IDLE and has_contact and (not possible_fall or fall_opt_in))
        self.auto=fall_timeout if possible_fall else manual_timeout
        self.kind='FALL' if possible_fall else 'SOS'
        self._move(self.CHECK,now)
    def _move(self,state,now):
        self.state=state;self.deadline=now+60000
    def cancel(self):
        if self.active():self.auto=False;self.state=self.CANCELLED
    def tick(self,now):
        if self.active() and now>=self.deadline:
            self.state=self.UNCONFIRMED if self.auto else self.TIMED_OUT
    @staticmethod
    def _norm(text):
        return (text or '').strip().lower().rstrip('!.?')
    def answer(self,text,now):
        if not self.active() or text is None:return False
        s=self._norm(text)
        if s in ('cancel','i am safe',"i'm safe",'no'):
            self.cancel();return True
        self.tick(now)
        if not self.active():return False
        if self.state==self.CHECK:
            if s not in ('yes','help'):return False
            self.auto=False;self._move(self.TYPE,now);return True
        if self.state==self.TYPE:
            if s.upper() in ('SOS','MEDICAL','FALL','FIRE','STRANDED') and s!='pickup':
                self.kind=s.upper();self._move(self.COUNT,now);return True
            return False
        if self.state==self.COUNT:
            words={'unknown':0,'one':1,'two':2,'three':3,'four':4,'five':5,'six':6,'seven':7,'eight':8,'nine':9}
            for word,value in words.items():
                if s==word or s==str(value):
                    self.people=value;self._move(self.REVIEW,now);return True
            return False
        if self.state==self.REVIEW:
            if s=='change':self.people=0;self._move(self.TYPE,now);return True
            if s=='send alert':self.state=self.CONFIRMED;return True
            return False
        return False
    def send_button(self,now):
        self.tick(now)
        if self.active():self.state=self.CONFIRMED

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

def run_emergency(choice,point,now,ask=input,emit=print):
    """Dry-run emergency/fall flow; mirrors Android Assist.Flow escalation rules."""
    emit('Test only. For an emergency in Australia call 000.')
    fall=choice=='fall'
    if fall and ask('Enable simulated fall check? Type enable: ').strip().lower()!='enable':
        emit('Fall check off. Nothing sent.');return
    auto=ask(('Fall: ' if fall else 'Manual SOS: ')+
             'separately opt into an unconfirmed test after simulated silence? Type enable: ').strip().lower()=='enable'
    flow=EmergencyFlow()
    flow.begin(fall,fall,(not fall) and auto,fall and auto,True,now)
    reply=ask('Need help? yes, cancel, get help now or simulate silence: ')
    cleaned=reply.strip().lower()
    if cleaned in ('get help now','help now','send now'):
        flow.send_button(now)
    elif cleaned=='simulate silence':
        flow.tick(now+60000)
    elif not flow.answer(reply,now+1):
        flow.tick(now+60000)
    while flow.active():
        if flow.state==EmergencyFlow.TYPE:
            prompt='Medical, fall, fire, stranded or SOS: '
        elif flow.state==EmergencyFlow.COUNT:
            prompt='Number of people 1–9 or unknown: '
        else:
            prompt=f'{flow.kind}, {flow.people or "unknown"}. Type send alert, change or cancel: '
        reply=ask(prompt)
        cleaned=reply.strip().lower()
        if cleaned in ('get help now','help now','send now'):
            flow.send_button(now+1);break
        if not flow.answer(reply,now+1):flow.tick(now+60000)
        else:now+=1
    if flow.state==EmergencyFlow.CONFIRMED:
        emit(simulate_group(['Dad','Mum','Alex'],{'Dad':230,'Mum':200},{'Dad','Mum'}))
    elif flow.state==EmergencyFlow.UNCONFIRMED:
        emit('UNCONFIRMED • simulation only')
    elif flow.state==EmergencyFlow.TIMED_OUT:
        emit('TIMED_OUT • no alert')
    else:
        emit('Closed without an alert')

if __name__=='__main__':
    import time
    now=lambda:int(time.time())
    point=Point(-27.4698,153.0251,12,now())
    print('LOCAL TEST • simulated location • no message sent • no monitoring service')
    choice=input('Choose lift, emergency, fall or public preview: ').strip().lower()
    if choice=='lift':
        result=pickup(input,['Dad','Mum','Alex'],point,now)
        if result==OFFER_HELP:
            print('Emergency selected. Starting emergency check — no automatic dispatch.')
            run_emergency('emergency',point,now)
        else:
            print(result or 'Cancelled. No pickup request.')
    elif choice in ('emergency','fall'):
        run_emergency(choice,point,now)
    elif choice=='public preview':
        include=input('Include fake coordinates? Type yes: ')=='yes'
        body=public_test('MEDICAL',point if include else None,now,80)
        print('TEST ONLY • UNVERIFIED •',body,len(body),'bytes before overhead')
