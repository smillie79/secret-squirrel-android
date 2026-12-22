"""Guided F05. No install, key changes, screen captures or automatic approval."""
import json, subprocess, tempfile, sys, re
from datetime import datetime, timezone
from pathlib import Path
def adb(*args):
    return subprocess.check_output(['adb',*args],text=True,timeout=20).strip()
def now():
    return datetime.now(timezone.utc).isoformat()
def main():
    ids=[line.split()[0] for line in adb('devices').splitlines()[1:] if line.endswith('\tdevice')]
    if len(ids)!=2 or any(s.startswith('emulator-') for s in ids):
        sys.exit('Connect exactly two authorised physical test phones over USB.')
    phones=[]
    for serial in ids:
        def shell(*args):
            return adb('-s',serial,'shell',*args)
        if shell('getprop','ro.kernel.qemu')=='1':
            sys.exit('Emulator detected')
        pkg=shell('dumpsys','package','au.com.whiterabbit.secretsquirrels')
        code=re.search(r'versionCode=(\d+)',pkg)
        name=re.search(r'versionName=(\S+)',pkg)
        if not code or not name:
            sys.exit('Install the same test build on each dedicated device first.')
        phones.append(dict(vendor=shell('getprop','ro.product.manufacturer'),
                           model=shell('getprop','ro.product.model'),
                           android=shell('getprop','ro.build.version.release'),
                           version=name[1], code=code[1]))
    print(phones)
    if len({(p['version'],p['code']) for p in phones})!=1:
        sys.exit('Build versions differ')
    if not all(p['vendor'] for p in phones) or len({p['vendor'].lower() for p in phones})!=2:
        sys.exit('F05 needs two different manufacturers.')
    directory=Path(tempfile.mkdtemp(prefix='ss-phones-'))
    result=directory/'f05.json'
    print('Private record:',result)
    data=dict(start=now(),phones=phones,status='INCOMPLETE',observations={},source='manual operator responses')
    def save():
        result.write_text(json.dumps(data,indent=2)+'\n')
    save()
    checks=[
        'Confirm two distinct physical phones, same tested APK, synthetic profiles, same Wi-Fi, no emulator bridge.',
        'With Nearby off on B, start a fresh scan on A. B stays hidden.',
        'Enable Nearby on B. A discovers B without revealing its profile before consent.',
        'B declines the request. A receives no profile.',
        'Ignore a fresh request until timeout. A receives no profile.',
        'Cancel a fresh request. No stale prompt or profile appears.',
        'Approve a new request on B. A sees the expected test identity.',
        'Reverse the roles and verify discovery and approval.',
        'Background and foreground the responder. Check discovery respects the intended visibility settings.',
        'Change networks during a request. No stale approval succeeds. Rejoin the same Wi-Fi and retry successfully.',
        'Turn Nearby off and verify a fresh scan can no longer discover that phone.'
    ]
    for question in checks:
        answer=''
        while answer not in ('p','f','s'):
            answer=input(question+' [p pass / f fail / s skip] ').strip().lower()
        data['observations'][question]=dict(result=answer,utc=now())
        save()
    answers=[item['result'] for item in data['observations'].values()]
    data['status']='FAIL' if 'f' in answers else 'INCOMPLETE' if 's' in answers else 'MANUAL_PASS_PENDING_REVIEW'
    save()
    print(data['status'])
    return int(data['status']!='MANUAL_PASS_PENDING_REVIEW')
if __name__=='__main__':
    sys.exit(main())
