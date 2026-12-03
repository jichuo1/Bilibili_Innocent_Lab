from pathlib import Path
import re, subprocess, sys, time, xml.etree.ElementTree as ET

app='com.Bilibili_Innocent_Lab.xposedmodule'
out=Path('r8-ui-evidence')
def adb(*args,timeout=25):
    return subprocess.check_output(['adb',*args],text=True,errors='replace',timeout=timeout)
def cmd(*args):
    return adb('shell',*args)
def snap():
    raw=adb('exec-out','uiautomator','dump','/dev/tty')
    i=raw.find('<?xml')
    j=raw.rfind('</hierarchy>')
    if i<0 or j<i:raise ValueError('UI hierarchy not ready')
    return ET.fromstring(raw[i:j+len('</hierarchy>')])
def bounds(node):
    return tuple(map(int,re.findall(r'-?\d+',node.get('bounds',''))))
def matching(tree,labels):
    for node in tree.iter('node'):
        if node.get('package') != app:continue
        candidates=[node.get(x,'').strip().casefold() for x in ('text','content-desc','hint')]
        if any(a == b or b in a.splitlines() or a.startswith(b+',') for a in candidates for b in labels):
            v=bounds(node)
            if len(v)==4 and v[2]>v[0] and v[3]>v[1]:return node
def await_node(labels, title, scroll=False):
    labels=[x.casefold() for x in labels]
    for i in range(16):
        try: tree=snap()
        except (ValueError,ET.ParseError,subprocess.TimeoutExpired):time.sleep(.4);continue
        node=matching(tree,labels)
        if node is not None: return node
        if scroll and i>=3:
            size=cmd('wm','size'); w,h=map(int,re.findall(r'(\d+)x(\d+)',size)[-1]); cmd('input','swipe',str(w//2),str(h*73//100),str(w//2),str(h*32//100),'350')
        time.sleep(.4)
    try:(out/('missing-'+title+'.xml')).write_bytes(ET.tostring(snap(),encoding='utf-8'))
    except Exception:pass
    raise AssertionError(title)
def tap(node):
    l,t,r,b=bounds(node);cmd('input','tap',str((l+r)//2),str((t+b)//2));time.sleep(.7)
def top():
    activity=cmd('dumpsys','activity','activities')
    return [line.strip() for line in activity.splitlines() if 'mResumedActivity' in line or 'topResumedActivity=' in line]
cmd('am','force-stop',app)
start=cmd('am','start','-W','-n',app+'/'+app+'.ui.activity.MainActivity')
assert 'Status: ok' in start,start
tap(await_node(['Module','Module settings','模块'],'module'))
tap(await_node(['Plugin management','插件管理'],'plugins',scroll=True))
tap(await_node(['Plugin group management','插件组管理'],'groups',scroll=True))
for cycle in (1,2):
    button=await_node(['New group','新建分组'],'create')
    assert any('PluginGroupManagementActivity' in line for line in top()),top()
    tap(button)
    await_node(['Group name','分组名称'],'name')
    cmd('input','keyevent','KEYCODE_BACK')
    for retry in range(10):
        tree=snap()
        if matching(tree,['new group','新建分组']) is not None and matching(tree,['group name','分组名称']) is None:break
        time.sleep(.4)
    else:raise AssertionError('dialog did not return to group list')
assert any('PluginGroupManagementActivity' in line for line in top()),top()
print('r8 sdk30 public_main_and_group_modal_twice',flush=True)
