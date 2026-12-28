"""USB-only Android lab helper. Never changes network, VPN or debugging settings."""
import argparse,csv,hashlib,subprocess,sys
from pathlib import Path
ROOT=Path(__file__).resolve().parent
PACKAGE='au.com.whiterabbit.secretsquirrels.field.r3'
def usb(*args):
    return subprocess.run(['adb','-d',*args],check=True,text=True,capture_output=True).stdout.strip()
def check():
    print('USB phone:',usb('shell','getprop','ro.product.model'))
    for setting in ('airplane_mode_on','wifi_on','bluetooth_on'):
        print(setting,usb('shell','settings','get','global',setting))
    print('Check isolation in the app too. No radio settings changed.')
def install():
    apk=ROOT/'CarryR3.apk'
    expected=next(x.split()[0] for x in (ROOT/'SHA256SUMS').read_text().splitlines() if x.endswith('  CarryR3.apk'))
    if hashlib.sha256(apk.read_bytes()).hexdigest()!=expected:raise ValueError('APK checksum mismatch')
    print(usb('install','-r',str(apk)))
def analyse(paths):
    out=csv.writer(sys.stdout,lineterminator='\n')
    out.writerow(['file','attempt','first_seen_ms','dial_to_connect_ms','first_transfer_ms','first_exchange_ms','accepted_total','given_total','failures','exchanges'])
    for path in paths:
        groups={}
        with open(path,encoding='utf-8-sig',newline='') as fp:
            for r in csv.DictReader(fp):
                if r['link']=='BLE':groups.setdefault(r['attempt'],[]).append(r)
        for n,rows in groups.items():
            rows.sort(key=lambda r:int(r['elapsed_ms']))
            first={};dial=opened=None;connect=duration='';accepted=given=failed=exchanges=0
            for r in rows:
                name=r['outcome'];ms=int(r['elapsed_ms']);first.setdefault(name,ms)
                if name=='dial':dial=ms
                if name=='dial_failed':dial=None
                if name.startswith('connected_'):
                    opened=ms
                    if name=='connected_out' and dial is not None and connect=='':connect=ms-dial
                if name=='transfer_done' and opened is not None and duration=='':duration=ms-opened
                if name.endswith('failed'):failed+=1
                if name=='exchange':
                    exchanges+=1;accepted+=int(r['accepted_local']);given+=int(r['given'])
            out.writerow([Path(path).name,n,first.get('first_seen',''),connect,duration,first.get('exchange',''),accepted,given,failed,exchanges])
if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action',choices=['check','install','open','restart','analyse'])
    parser.add_argument('files',nargs='*')
    args=parser.parse_args()
    if args.action=='analyse':
        if not args.files:parser.error('Supply R3 Field CSV paths')
        analyse(args.files)
    else:
        try:
            check()
            if args.action=='install':install()
            if args.action=='restart':
                if input('Saved CSV and stopped link? Type RESTART to stop only R3: ')!='RESTART':sys.exit(1)
                usb('shell','am','force-stop',PACKAGE)
            if args.action in ('open','restart'):
                print(usb('shell','am','start','-n',PACKAGE+'/au.com.whiterabbit.secretsquirrels.carry.FieldActivity'))
        except subprocess.CalledProcessError as e:sys.exit(e.stderr or e.stdout)
        except FileNotFoundError as e:sys.exit(str(e))
