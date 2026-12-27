import subprocess,re,time,sys,os
P='it.mitran.droidnormalizer'; os.makedirs('shots',exist_ok=True)
def sh(*a,**k): return subprocess.run(['adb',*a],capture_output=True,text=True,**k).stdout
def dump():
    for _ in range(5):
        sh('shell','uiautomator dump /sdcard/u.xml'); x=sh('shell','cat /sdcard/u.xml')
        if '<node' in x: return x
        time.sleep(1)
    return ''
def shot(n):
    open(f'shots/{n}.png','wb').write(subprocess.run(['adb','exec-out','screencap','-p'],capture_output=True).stdout)
def texts(): return [t for t in re.findall(r'text="([^"]+)"',dump())]
def tap(rx,wait=40):
    end=time.time()+wait
    while time.time()<end:
        for n in re.findall(r'<node [^>]+>',dump()):
            t=re.search(r' text="([^"]*)"',n).group(1)
            if re.fullmatch(rx,t,re.I):
                a,b,c,d=map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups())
                sh('shell',f'input tap {(a+c)//2} {(b+d)//2}'); print('tap',t); time.sleep(2); return
        time.sleep(1)
    shot('fail'); print('NOT FOUND',rx,texts()); print(sh('logcat','-d','-s','AndroidRuntime:E')); sys.exit(1)
def ls(f): return subprocess.run(['ffmpeg','-nostats','-i',f,'-map','0:a','-af','ebur128=peak=true:framelog=quiet','-f','null','-'],capture_output=True,text=True).stderr
def lufs(f): return float(re.findall(r'I:\s+(-?[\d.]+) LUFS',ls(f))[-1])
D='/sdcard/Music/test'; U='content://com.android.externalstorage.documents/tree/primary%3AMusic%2Ftest'
print(sh('install','-r','app-release.apk')); sh('root'); time.sleep(4); sh('wait-for-device'); sh('shell','settings put global hide_error_dialogs 1'); sh('shell','am force-stop com.google.android.apps.nexuslauncher'); time.sleep(30); [tap('Wait|Close app') for _ in range(3) if any('responding' in t for t in texts())]
os.makedirs('in/sub',exist_ok=True)
def mk(f,vol,br,d=30): subprocess.run(['ffmpeg','-v','error','-y','-f','lavfi','-i',f"aevalsrc='0.2*sin(300*2*PI*t)+0.1*random(0)|0.2*sin(410*2*PI*t)':d={d}:s=44100",'-af',f'volume={vol}dB','-metadata','title=Țară','-b:a',br,f],check=True)
mk('in/a încet.mp3',-15,'192k'); mk('in/b tare.mp3',6,'320k'); mk('in/sub/c.mp3',-8,'128k'); open('in/stricat.mp3','wb').write(b'junk'*3000); open('in/nota.txt','w').write('x')
sh('shell',f'mkdir -p {D}'); print(sh('push','in/.',D)); before=sh('shell',f'md5sum {D}/stricat.mp3 {D}/nota.txt')
sh('shell',f'am start -W -n {P}/.MainActivity'); time.sleep(5); shot('1_start'); print(texts())
sh('shell',f'am force-stop {P}')
own=sh('shell',f'stat -c %u /data/data/{P}').strip()
open('s.xml','w').write(f'<?xml version="1.0" encoding="utf-8"?><map><string name="folder">{U}</string></map>')
sh('shell',f'mkdir -p /data/data/{P}/shared_prefs'); sh('push','s.xml',f'/data/data/{P}/shared_prefs/settings.xml')
sh('shell',f'chown -R {own}:{own} /data/data/{P}/shared_prefs; restorecon -R /data/data/{P}')
sh('shell',f'am start -W -n {P}/.MainActivity'); time.sleep(4); print(texts())
tap('Schimbă|Alege'); tap('Music'); tap('test'); shot('2_picker'); tap('use this folder'); tap('allow'); time.sleep(3); shot('3_list'); print(texts())
tap('Normalizează 4 fișiere'); shot('4_confirm'); tap('Suprascrie')
if any(re.fullmatch('allow',t,re.I) for t in texts()): tap('allow')
shot('5_run'); end=time.time()+240
while time.time()<end and 'Recitește folderul' not in texts(): time.sleep(2)
shot('6_done'); print(texts())
bad=0
subprocess.run(['adb','pull',D,'out'])
for f in ['a încet.mp3','b tare.mp3','sub/c.mp3']:
    a,b=lufs('in/'+f),lufs('out/'+f); t=subprocess.run(['ffprobe','-v','error','-show_entries','format_tags=title','-of','csv=p=0','out/'+f],capture_output=True,text=True).stdout.strip()
    ok=abs(b+14)<.3 and t=='Țară'; bad|=not ok; print(f,a,'->',b,t,'ok' if ok else 'FAIL')
ok=before==sh('shell',f'md5sum {D}/stricat.mp3 {D}/nota.txt'); bad|=not ok; print('others untouched',ok)
W=f'/data/data/{P}/files/work'; left=sh('shell',f'ls {W}'); print('leftovers:',repr(left)); bad|=bool(left.strip())
# interrupted overwrite: half-written original, finished file and note in private storage
sh('shell',f'am force-stop {P}')
sh('shell',f'cp {D}/sub/c.mp3 {W}/9_0.ready; cp {D}/sub/c.mp3 {W}/9_0.in; md5sum {W}/9_0.ready')
want=sh('shell',f'md5sum < {D}/sub/c.mp3')
open('n','w').write(U+'/document/primary%3AMusic%2Ftest%2Fsub%2Fc.mp3'); sh('push','n',f'{W}/9_0.note'); sh('shell',f'chown {own}:{own} {W}/*; restorecon -R {W}; head -c 1000 {W}/9_0.in > {D}/sub/c.mp3')
sh('shell',f'am start -W -n {P}/.MainActivity'); time.sleep(6)
ok=want==sh('shell',f'md5sum < {D}/sub/c.mp3') and not sh('shell',f'ls {W}').strip(); bad|=not ok; print('recovery',ok); shot('7_recovered'); print(texts())
c=sh('logcat','-d','-s','AndroidRuntime:E'); print(c); bad|='FATAL' in c
print('RESULT','FAIL' if bad else 'PASS'); sys.exit(bad)
