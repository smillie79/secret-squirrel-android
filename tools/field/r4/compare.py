"""Compare the five local R4 saved-bag reports from ONE fresh run."""
import re,sys
from pathlib import Path
def load(path):
    lines=Path(path).read_text(encoding='utf-8').splitlines()
    hashes=set(lines[2:])
    if (len(lines)<3 or lines[0]!=f'Saved bag • {len(hashes)} • canary prefix absent'
            or lines[1]!='Ciphertext SHA-256' or len(lines)!=len(hashes)+2
            or any(not re.fullmatch('[0-9a-f]{64}',v) for v in hashes)):
        raise ValueError(f'Bad report or canary present in {path}')
    return hashes
def compare(paths):
    origin,outbound,destination,inbound,home=map(load,paths)
    if not (len(origin)==1 and origin==outbound and len(destination)==2 and
            origin<destination and destination==inbound==home):
        raise ValueError('Unexpected bag contents, count, or ciphertext change')
if __name__=='__main__':
    if len(sys.argv)!=6:sys.exit('python3 compare.py origin.txt carrier-out.txt destination.txt carrier-back.txt home.txt')
    try:compare(sys.argv[1:])
    except (ValueError,OSError) as e:sys.exit(str(e))
    print('PASS • one stable outbound ciphertext and one new stable return ciphertext.')
    print('Check the two endpoint ledgers separately for authenticated delivery.')
