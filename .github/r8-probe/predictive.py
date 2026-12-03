from pathlib import Path
import argparse, json, os, re, subprocess

root=Path('Bilibili_Innocent_Lab/app/build')
prefix='com.Bilibili_Innocent_Lab.xposedmodule.ui.'
wanted={prefix+'activity.ModalPresenter',prefix+'activity.ModalPresenterKt',prefix+'overlay.ReplyTopologyTreeExplorer',prefix+'activity.PredictiveBackApi33'}
mapping={}
outlines={}
back=re.compile(r'android[./]window[./]OnBack')
with (root/'outputs/mapping/release/mapping.txt').open(encoding='utf-8') as f:
    for line in f:
        if not line.startswith((' ','#')) and ' -> ' in line:
            name,value=line.strip().split(' -> ',1)
            alias='L'+value.removesuffix(':').replace('.','/')+';'
            if any(name==key or name.startswith(key+'$') for key in wanted): mapping.setdefault(alias,[]).append(name)
            if 'ApiModelOutline' in name: outlines.setdefault(alias,[]).append(name)
assert set(name for names in mapping.values() for name in names).issuperset(wanted)
proof={'classes':{},'outlines':{},'methodBodyRead':0,'dex':[]}
for dex in sorted((root/'intermediates/dex/release/minifyReleaseWithR8').rglob('*.dex')):
    proof['dex'].append(dex.name)
    cmd=[os.environ['ANDROID_HOME']+'/build-tools/37.0.0/dexdump','-d',str(dex)]
    proc=subprocess.Popen(cmd,stdout=subprocess.PIPE,text=True,encoding='utf-8',errors='replace')
    current=None
    method=None
    for line in proc.stdout:
        if 'Class descriptor' in line:
            m=re.search(r"'(L[^']+;)'",line)
            if not m: raise ValueError(line)
            current=m.group(1)
            if current in mapping: proof['classes'].setdefault(current,{'source':mapping[current],'methodsSeen':0,'refs':[],'outlineCalls':[]})
            if current in outlines: proof['outlines'].setdefault(current,[])
            continue
        if current not in mapping and current not in outlines:continue
        if m:=re.match(r"\s+name\s+: '([^']+)'",line):method=m.group(1)
        if current in mapping and 'insns size' in line:
            proof['classes'][current]['methodsSeen']+=1;proof['methodBodyRead']+=1
        text=line.strip()
        if back.search(text) and not ('const-string' in text or text.startswith('source_file_idx')):
            item=[method,text[:420]]
            if current in mapping: proof['classes'][current]['refs'].append(item)
            if current in outlines: proof['outlines'][current].append(item)
        if current in mapping and 'invoke-' in text:
            m=re.search(r'(L[^ ,]+;)\.[^ ]+',text)
            if m and m.group(1) in outlines: proof['classes'][current]['outlineCalls'].append([method,m.group(1),text[:420]])
    if proc.wait()!=0: raise RuntimeError(cmd)
assert proof['methodBodyRead']>0 and len(proof['classes'])>=3,proof
proof['outlines']={k:rows for k,rows in proof['outlines'].items() if rows}
dest=Path('r8-evidence')
dest.mkdir(exist_ok=True)
(dest/'predictive.json').write_text(json.dumps(proof,ensure_ascii=False))
for row in proof['classes'].values():
    if any(name in wanted for name in row['source']):
        print(row['source'], 'bodyCount',row['methodsSeen'],'direct',len(row['refs']),'outlineCalls',len(row['outlineCalls']))
for alias,rows in proof['outlines'].items(): print('back outline',alias,len(rows))
