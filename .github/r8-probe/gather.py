from pathlib import Path
import hashlib, json, shutil, zipfile, re
root=Path('Bilibili_Innocent_Lab')
out=Path('r8-evidence');out.mkdir(exist_ok=True)
build=root/'app/build'
debug=build/'outputs/apk/debug/app-debug.apk'
def digest(b): return hashlib.sha256(b).hexdigest()
receipt={}
for variant in ('d8','r8'):
    native=out/variant; native.mkdir(exist_ok=True)
    archive=out/(variant+'.jar')
    with zipfile.ZipFile(archive,'w') as dst:
        if variant=='d8':
            z=zipfile.ZipFile(debug)
            dex={n:z.read(n) for n in z.namelist() if re.fullmatch(r'classes(?:[2-9]|[1-9]\d+)?\.dex',n)}
            for so in ('libinnocent_danmaku_wire.so','libdexmeguviz.so','libc++_shared.so'):
                member='lib/arm64-v8a/'+so
                if so=='libc++_shared.so' and member not in z.namelist(): continue
                (native/so).write_bytes(z.read(member))
        else:
            dex={p.name:p.read_bytes() for p in (build/'intermediates/dex/release/minifyReleaseWithR8').rglob('*.dex')}
            z=zipfile.ZipFile(build/'intermediates/merged_java_res/release/minifyReleaseWithR8/base.jar')
            for so in ('libinnocent_danmaku_wire.so','libdexmeguviz.so','libc++_shared.so'):
                paths=list((build/'intermediates/stripped_native_libs/release').rglob('arm64-v8a/'+so))
                if so=='libc++_shared.so' and not paths: continue
                assert len(paths)==1,paths
                shutil.copyfile(paths[0],native/so)
        assert 'classes.dex' in dex
        for n,data in dex.items(): dst.writestr(n,data)
        for so in native.glob('*.so'): dst.write(so,'lib/arm64-v8a/'+so.name,compress_type=zipfile.ZIP_STORED)
        for name in ['META-INF/xposed/java_init.list','META-INF/xposed/module.prop','META-INF/xposed/scope.list']:
            dst.writestr(name,z.read(name))
        receipt[variant]={'dex':{n:digest(data) for n,data in dex.items()}, 'jni':digest((native/'libinnocent_danmaku_wire.so').read_bytes())}
        z.close()
assert receipt['d8']['dex']!=receipt['r8']['dex']
(out/'dex-receipt.json').write_text(json.dumps(receipt,sort_keys=True))
base='com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.'
translated={}
current=None
with (build/'outputs/mapping/release/mapping.txt').open(encoding='utf-8') as mapping:
    for line in mapping:
        if line.startswith('# pg_map_id: '): translated['source']='r8-map-id-'+line.split(': ',1)[1].strip()
        if not line.startswith((' ','#')):
            key,sep,value=line.strip().partition(' -> ')
            current=key if sep else None
            if current in (base+'NPatchCrashHandler',base+'NPatchCrashStore'):
                translated[current[len(base):]]=value.removesuffix(':')
        elif current==base+'NPatchCrashHandler':
            if re.search(r'\bINSTANCE -> ',line): translated['instance']=line.split(' -> ')[1].strip()
            if re.search(r'\bvoid install\('+re.escape(base+'NPatchCrashStore')+r'\)',line): translated['install']=line.split(' -> ')[1].strip()
assert {'NPatchCrashHandler','NPatchCrashStore','install','source'}<=translated.keys(),translated
(out/'r8.properties').write_text('\n'.join(k+'='+v for k,v in translated.items())+'\n')
plugin=root/'plugins/comment-classifier/build'
classes=sorted(p for p in plugin.rglob('*.class') if p.name.startswith(('CommentClassifierPluginEntry','ClassifierPluginSession')) and '/com/bilab/plugin/comment/classifier/' in p.as_posix())
assert {p.name for p in classes}>={'CommentClassifierPluginEntry.class','CommentClassifierPluginEntry$ClassifierPluginSession.class'},classes
with zipfile.ZipFile(out/'classifier-classes.jar','w') as z:
    for name in sorted({p.name for p in classes}):
        matching=[p.read_bytes() for p in classes if p.name==name]
        assert len(set(matching))==1,name
        z.writestr('com/bilab/plugin/comment/classifier/'+name,matching[0])
