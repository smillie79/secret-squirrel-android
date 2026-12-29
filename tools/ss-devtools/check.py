"""Run from the Android repo root. Python 3.10+, Linux."""
import argparse, tempfile, subprocess, sys, json, shutil, hashlib, os
from pathlib import Path

ap = argparse.ArgumentParser(description=__doc__)
ap.add_argument('--apply-f11', action='store_true', help='apply checked patch once')
ap.add_argument('--server', type=Path, help='directory containing test_server.py')
ap.add_argument('--reports', type=Path, help='validate exported evidence folder instead of building')
ap.add_argument('--runs', type=int, choices=[1,2], default=2)
ap.add_argument('--production', action='store_true',
                help='verify the 0.4.x production messaging profile (-PssTorCandidate=true -PssTorPlayInternal=true)')
ap.add_argument('--self-test', action='store_true', help='only test validator and optional server')
a = ap.parse_args()
if a.reports and a.self_test:
    ap.error('choose one mode')
validator = Path('scripts/validate_test_reports.py')
if not validator.exists() or not Path('app/build.gradle').exists():
    ap.error('run in the Secret Squirrel Android repo root')
patch = Path(__file__).resolve().with_name('f11.patch')
def git(*args):
    return subprocess.run(['git', *args], text=True, capture_output=True)
if a.apply_f11:
    if git('apply','--reverse','--check',str(patch)).returncode == 0:
        print('F11 patch already present')
    elif git('apply','--check',str(patch)).returncode == 0:
        subprocess.run(['git','apply',str(patch)],check=True)
    else:
        sys.exit('Patch does not match. Review changes manually. No patch applied.')
sys.path.insert(0, str(validator.resolve().parent))
sys.dont_write_bytecode = True
import validate_test_reports as v

out = Path(tempfile.mkdtemp(prefix='ss-check-'))
print('Private local results:', out, flush=True)
meta = dict(status='INCOMPLETE', revision=git('rev-parse','HEAD').stdout.strip() or 'unavailable',
            dirty=bool(git('status','--porcelain').stdout.strip()) if git('rev-parse','HEAD').returncode==0 else None,
            validator_sha256=hashlib.sha256(validator.read_bytes()).hexdigest(),
            mode=('reports' if a.reports else 'self-test' if a.self_test
                  else 'production-debug' if a.production else 'debug'),
            server=bool(a.server), runs=[], release_approval=False)
def record():
    (out/'summary.json').write_text(json.dumps(meta, indent=2)+'\n')
def annotate(label,lines):
    """Put the reason for a failed build on the GitHub run page, not only in the log."""
    if os.environ.get('GITHUB_ACTIONS')!='true':
        return
    reason=[line for line in lines if line.startswith(('e: ','error: '))][:8]
    starts=[i for i,line in enumerate(lines) if line.startswith('* What went wrong')]
    if starts:
        for line in lines[starts[0]+1:starts[0]+26]:
            if line.startswith('* '):
                break
            if line.strip():
                reason.append(line)
    text='\n'.join(reason or lines[-15:])[:3500]
    text=text.replace('%','%25').replace('\r','%0D').replace('\n','%0A')
    print(f'::error::{label}: {text}',flush=True)
def run(label,cmd,cwd=None,timeout=600):
    log=out/(label+'.log')
    print('Running',label,flush=True)
    env=os.environ.copy()
    for key in ('SS_KEYSTORE','SS_KS_PASS','SS_KS_ALIAS'):
        env.pop(key,None)
    try:
        with log.open('w') as f:
            rc=subprocess.run(cmd, cwd=cwd, stdout=f, stderr=subprocess.STDOUT, env=env, timeout=timeout).returncode
    except subprocess.TimeoutExpired:
        rc=124
        with log.open('a') as f:
            f.write(f'\nTIMEOUT after {timeout}s\n')
    if rc:
        lines=log.read_text(errors='replace').splitlines()
        tail='\n'.join(lines[-60:])
        print(f'--- {label} log tail (last {len(lines[-60:])} lines) ---', flush=True)
        print(tail, flush=True)
        annotate(label, lines)
        diagnostics=Path('build/check-logs')
        diagnostics.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(log, diagnostics/f'{label}.log')
        raise RuntimeError(f'{label} exited {rc}, see {log}; tail copied to build/check-logs/{label}.log')
def validate(paths,kind):
    result=v.validate_report_paths([str(p) for p in paths],kind)
    print(result)
    return result
record()
try:
    for n in range(1, (1 if a.reports else a.runs)+1):
        row={'run':n}
        meta['runs'].append(row)
        row['self_test']=v.run_self_test()
        print(row['self_test'])
        if a.server:
            if not (a.server/'test_server.py').is_file():
                raise RuntimeError('missing test_server.py')
            run(f'server-{n}',[sys.executable,'-m','unittest','-v','test_server'],a.server)
            if 'Ran 0 tests' in (out/f'server-{n}.log').read_text():
                raise RuntimeError('no server tests')
            row['server']='passed'
        if a.reports:
            row['unit']=validate((a.reports/'unit-test-results').rglob('*.xml'),'unit')
            row['instrumentation']=validate(a.reports.glob('TEST*.xml'),'instrumentation')
        elif not a.self_test:
            profile_args = (['-PssTorCandidate=true', '-PssTorPlayInternal=true']
                            if a.production else [])
            run(f'gradle-{n}',['bash','gradlew', *profile_args,
                              '--console=plain','--no-build-cache','--rerun-tasks',
                              ':app:testDebugUnitTest',':app:lintDebug',':app:assembleDebug'])
            row['unit']=v.validate_kind('unit', production=a.production)
            print(row['unit'])
            lint=Path('app/build/reports/lint-results-debug.txt')
            if not lint.is_file() or not lint.stat().st_size:
                raise RuntimeError('missing lint output')
            shutil.copyfile(lint,out/f'lint-{n}.txt')
            row['lint']=lint.read_text().strip().splitlines()[-1]
            if not (row['lint'].startswith('0 errors,') or row['lint'].startswith('No issues found')):
                raise RuntimeError('inspect lint summary: '+row['lint'])
            apk=Path('app/build/outputs/apk/debug/app-debug.apk')
            row['debug_apk_sha256']=hashlib.sha256(apk.read_bytes()).hexdigest()
        record()
    meta['status']='PASS'
    record()
    print('PASS for selected checks only. No device or release approval.')
except Exception as exc:
    meta['status']='FAIL'
    meta['reason']=str(exc)
    record()
    sys.exit(str(exc))
