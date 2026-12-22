"""Read-only Kotlin inventory. Counts are approximate, not a Kotlin parser."""
from pathlib import Path
import re
source=Path('app/src/main')
files=[]
for path in source.rglob('*.kt'):
    lines=path.read_text().splitlines()
    funcs=[(i,m[1]) for i,line in enumerate(lines,1)
           if (m:=re.match(r'^    (?:(?:private|public|internal|protected|suspend|override|inline|open|operator|tailrec) +)*fun +(\w+)\s*\(',line))]
    files.append((len(lines),path,funcs))
if not files:
    raise SystemExit('Run from the Android project root')
print('Largest Kotlin files by source lines')
for count,path,funcs in sorted(files,reverse=True)[:12]:
    print(f'{count:5d}  {path}')
    if path.name=='MainActivity.kt':
        print('    Longest approximate spans between method starts')
        for span,start,name in sorted(((b-a,a,name) for (a,name),(b,_) in
            zip(funcs,funcs[1:]+[(count+1,'')])),reverse=True)[:12]:
            print(f'    L{start:<5} {span:4} lines  {name}')
