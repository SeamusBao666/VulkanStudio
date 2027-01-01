"""Local4B R2 full personal-feature lab only. Invoke explicitly with the serial of a released, authorized B3110."""
from pathlib import Path
import os, shutil, argparse, hashlib, json, re, subprocess, time, zipfile, threading
from datetime import datetime

root=Path(__file__).resolve().parents[3]
pkg='dev.vklab.lab.local4br2'
test=pkg+'.test'
model='Qwen3.5-4B-Q4_K_M.gguf'
digest='00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4'
stage='/sdcard/Android/data/'+pkg+'/files/'+model
app=root/'apks'/'local4b.apk'
runner=root/'apks'/'local4b-test.apk'
out=root/'results'
source=Path(os.getenv('VICO_LOCAL_MODEL_DIR',root/'models'))/model
heavy_cases={'discover','screen','xr-nohands','xr','multi','undo','cancel-loading','background','crash-arm','repair','chat','flat','cancel','cancel-decode','long','long-pair','overflow'}
cases=heavy_cases|{'store-fault','picker','download-cancel','download','restart-safe','partial-safe','import-arm','download-arm','import','cancel-import','delete','window','window4','window8','restart','vendors'}
def require(ok,message):
    if not ok:raise RuntimeError(message)
def check_apks():
    with zipfile.ZipFile(app) as z:
        require({'assets/LocalLlama-NOTICES.txt','lib/arm64-v8a/libvicollm.so',
                 'lib/arm64-v8a/libcodex_app_server.so'}<=set(z.namelist()),'Incomplete lab build')
    sdk=[os.getenv('ANDROID_HOME'),os.getenv('ANDROID_SDK_ROOT')]
    if shutil.which('adb'):sdk.append(Path(shutil.which('adb')).resolve().parents[1])
    if os.getenv('LOCALAPPDATA'):sdk.append(Path(os.environ['LOCALAPPDATA'])/'Android'/'Sdk')
    aapt=shutil.which('aapt2') or next((path for home in sdk if home for path in
                sorted((Path(home)/'build-tools').glob('*/aapt2.exe'),reverse=True)),None)
    require(aapt,'Set ANDROID_HOME or add aapt2 to PATH for APK identity checks')
    for file,expected in [(app,pkg),(runner,test)]:
        data=subprocess.check_output([str(aapt),'dump','badging',str(file)],encoding='utf8',errors='replace')
        require("package: name='"+expected+"'" in data,'Unexpected APK identity: '+file.name)
        if file==app:
            require(('android.permission.INTERNET' in data)!=opts.no_network and 'application-debuggable' not in data,
                    'Only non-debuggable full lab APKs are accepted')

def sha(f):
    with open(f,'rb') as h: return hashlib.file_digest(h,'sha256').hexdigest()
def emit(data):
    print(json.dumps(data,ensure_ascii=False),flush=True)
def inspect():
    result={}
    check_apks()
    base=root/'apks'/'local4b-noengine.apk'
    for f in [app, runner]+([base] if base.is_file() else []):
        with zipfile.ZipFile(f) as archive:
            require(not any(s.endswith(('.gguf','.litertlm','.safetensors')) for s in archive.namelist()),'Embedded weights')
            so=[i for i in archive.infolist() if i.filename.endswith('/libvicollm.so')]
            require(len(so)==int(f==app),'Unexpected engine count')
            item={'bytes':f.stat().st_size,'sha256':sha(f)}
            if so:
                i=so[0]
                require(i.filename=='lib/arm64-v8a/libvicollm.so','Unexpected engine ABI')
                item.update(nativeBytes=i.file_size,compressedNativeBytes=i.compress_size,
                    nativeHash=hashlib.sha256(archive.read(i)).hexdigest())
            result[f.name]=item
    if base.is_file():result['delta']=app.stat().st_size-base.stat().st_size
    emit(result)
    (out/'apk.json').write_text(json.dumps(result,indent=2))
def adb(*args,timeout=50,required=True):
    proc=subprocess.run(['adb','-s',opts.serial,*args],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,
                        timeout=timeout,encoding='utf8',errors='replace')
    if required and proc.returncode:raise RuntimeError(proc.stdout[-700:])
    return proc.stdout.strip()
def shell(cmd,**kw):return adb('shell',cmd,**kw)
def installed(p):
    response=shell('pm path '+p,required=False)
    require(not response or response.startswith('package:'),'Unknown package state: '+response[:120])
    return bool(response)
def verify_installed(p,expected):
    path=shell('pm path '+p).removeprefix('package:')
    require(re.fullmatch(r'/data/app/[a-zA-Z0-9=~/._+-]+/base\.apk',path),'Unexpected APK path')
    require(shell('sha256sum '+path,timeout=90).split()[0]==expected,'Installed APK differs from our record')
def info():
    state=shell('date; getprop ro.soc.model; getprop ro.build.display.id; getprop ro.product.cpu.abilist; '
                'head -n1 /proc/loadavg; grep -m1 "^Features" /proc/cpuinfo; '
                'grep -E "^(MemAvailable|MemTotal|SwapFree|SwapTotal|MemFree):" /proc/meminfo; '
                'df -k /data; dumpsys battery | grep -E "level:|temperature:|status:"; '
                'dumpsys thermalservice | grep -i "Thermal Status"; '
                'ps -A -o STAT,TIME,NAME | grep -Ei "vklab|simpleperf|benchmark|vicofun|nativeactivity|gpuinspector" || true')
    print(state)
    print('Installed', {p:installed(p) for p in (pkg,test)})
    return state
def sample(stop,stream,heavy,flat,overheat):
    while not stop.is_set():
        t=time.time()
        try:
            mem=shell('cat /proc/uptime; grep -E "^(MemAvailable|SwapFree):" /proc/meminfo; '
                      'dumpsys battery | grep -E "^  (temperature|level):"; '
                      'dumpsys thermalservice | grep -i "Thermal Status"; '
                      'dumpsys meminfo -s '+pkg+' | grep -E "MEMINFO in pid|TOTAL PSS:|TOTAL RSS:|TOTAL SWAP PSS:|TOTAL +[0-9]" || true',
                      timeout=10)
            row={'time':t,'diag':mem}
            if flat:
                # Graphics memory can be omitted by a vendor driver. Missing is not zero.
                gfx=shell('dumpsys meminfo -s '+pkg+':graphics | grep -E "MEMINFO in pid|TOTAL PSS:|TOTAL RSS:|Graphics:|GL mtrack|EGL mtrack" || true',timeout=8)
                row['graphicsProcess']=gfx
                for key,pattern in [('gfxProcessPssKiB','TOTAL PSS:'),('gfxAccountedKiB','Graphics:')]:
                    match=re.search(pattern+r'\s*(\d+)',gfx)
                    if match:row[key]=int(match[1])
            for key in ['MemAvailable','SwapFree','temperature','level','Thermal Status']:
                m=re.search(key+r':\s*(\d+)',mem)
                if m:row[key]=int(m[1])
            for key,name in [('pssKiB','PSS'),('rssKiB','RSS')]:
                found=re.findall('TOTAL '+name+r':\s*(\d+)',mem)
                if found:row[key]=sum(map(int,found))
            row['sampleMs']=round((time.time()-t)*1000)
        except Exception as e:row={'time':t,'error':str(e)}
        stream.write(json.dumps(row)+'\n');stream.flush()
        if heavy and row.get('Thermal Status',0)>=3 and not stop.is_set():
            overheat.set()
            print('Thermal stop, ending this isolated app only',flush=True)
            shell('am force-stop '+pkg,required=False)
            break
        stop.wait(1.8)
def screen_cycle(line,nonce,result,overheat):
    """One opt-in cycle after the app proves a focused, unsecured, active display."""
    marker=re.fullmatch(r'INSTRUMENTATION_STATUS: local4b=screen \+\d+ms SCREEN_READY '+re.escape(nonce)
                        +r' pid=(\d+) until=(\d+)',line.strip())
    if not marker or result.get('ready'):return
    result['ready']=True
    try:
        require(pkg=='dev.vklab.lab.local4br2' and opts.exclusive_screen and nonce,'Screen mode unavailable')
        pid,until=marker.groups()
        require(shell('pidof '+pkg,timeout=3)==pid,'Test process changed')
        # PICO may report the system shell instead of its hosted panel. Do not infer
        # focus from a visible or resumed Activity, and never store other window names.
        component=pkg+'/dev.vklab.lab.StudioActivity'
        focused=shell("dumpsys window displays | grep -F 'mCurrentFocus=' | grep -F '"+component+"'",
                      timeout=3,required=False)
        require(re.search(r'mCurrentFocus=Window\{[^}]*\s'+re.escape(component)+r'(?:\s|\})',focused),
                'Could not confirm focused PICO panel; no key sent')
        uptime=float(shell('cat /proc/uptime',timeout=2).split()[0])
        require(500<int(until)-uptime*1000<=5500 and not overheat.is_set(),'Screen readiness expired')
        start=time.monotonic()
        result['issued']=True
        try:
            # Run the entire interval on device so waking does not depend on a second
            # host round trip. This never dismisses a keyguard or alters settings.
            shell('input keyevent KEYCODE_SLEEP && sleep 3 && input keyevent KEYCODE_WAKEUP',timeout=10)
            result['wakeSent']=True
        finally:
            if not result.get('wakeSent'):
                result['wakeFallback']=True
                shell('input keyevent KEYCODE_WAKEUP',timeout=5)
                result['wakeSent']=True
            result['commandMs']=round((time.monotonic()-start)*1000)
    except Exception as error:
        result['error']=str(error)[:300]
        emit({'screen':result})

def verify_screen(result,events):
    states=[e for e in events if e.get('event')=='screen_state']
    final=[e for e in events if e.get('event')=='screen']
    result['states']=states
    if len(final)==1:result['device']=final[0]
    return bool(result.get('issued') and result.get('wakeSent') and not result.get('error')
        and [s.get('interactive') for s in states]==[False,True] and len(final)==1
        and final[0].get('unchanged') is True and final[0].get('requests')==1
        and 2000<=final[0].get('offMs',-1)<=6000
        and states[1].get('observedMs',0)-states[0].get('observedMs',0)==final[0]['offMs'])

def run(case,claimed):
    stamp=datetime.now().strftime('%Y%m%d-%H%M%S-%f')+'-'+case
    folder=out/stamp
    folder.mkdir()
    before=info()
    (folder/'before.txt').write_text(before,encoding='utf8')
    heavy=case in heavy_cases
    if heavy and not re.search(r'Thermal Status: [01]\b',before):
        raise RuntimeError('Wait for natural cooling before inference and compilation')
    metric_path='/sdcard/Android/data/'+pkg+'/files/local-metrics.jsonl'
    stat="if [ -f "+metric_path+" ]; then wc -c < "+metric_path+"; else echo 0; fi"
    offset=int(shell(stat))
    stop=threading.Event()
    overheat=threading.Event()
    kill_point={'crash-arm':'agent','import-arm':'import','download-arm':'download'}.get(case)
    interrupted=False
    nonce=os.urandom(8).hex() if case=='screen' else None
    screen={}
    with open(folder/'memory.jsonl','w',encoding='utf8') as stream:
        thread=threading.Thread(target=sample,args=(stop,stream,heavy,case in ("xr","xr-nohands","flat"),overheat),daemon=True)
        thread.start()
        try:
            command=['adb','-s',opts.serial,'shell','am','instrument','-w','-r','-e','case',case,
                     test+'/dev.vklab.lab.LocalLlamaDeviceTest']
            if opts.no_network:command[-1:-1]=['-e','no_network','1']
            if nonce:command[-1:-1]=['-e','screen_nonce',nonce]
            with subprocess.Popen(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,encoding='utf8',errors='replace') as proc, \
                    open(folder/'test.txt','w',encoding='utf8') as output:
                for line in proc.stdout:
                    print(line,end='',flush=True);output.write(line);output.flush()
                    if nonce:screen_cycle(line,nonce,screen,overheat)
                    if kill_point and not interrupted and 'KILL_READY='+kill_point in line:
                        # This is only the previously verified R2 lab installation. Never terminate the release.
                        require(pkg=="dev.vklab.lab.local4br2" and case in line,"wrong kill point")
                        shell("am force-stop "+pkg)
                        interrupted=True
        finally:
            stop.set();thread.join()
    # Each scenario gets only the rows it generated. Byte offset comes from the device.
    metrics=shell('tail -c +'+str(offset+1)+' '+metric_path,required=False)
    (folder/'metrics.jsonl').write_text(metrics+'\n',encoding='utf8')
    for line in metrics.splitlines()[-5:]:
        print(line[:1000])
    (folder/'after.txt').write_text(info(),encoding='utf8')
    rows=[json.loads(x) for x in (folder/'memory.jsonl').read_text().splitlines()]
    events=[]
    for line in metrics.splitlines():
        try:events.append(json.loads(line))
        except ValueError:pass
    def bounds(items,key):
        values=[r[key] for r in items if isinstance(r.get(key),(float,int)) and r[key]>=0]
        return [min(values),max(values)] if values else None
    samples=[e for e in events if e.get('event')=='sample']
    transcript=(folder/'test.txt').read_text(encoding='utf8')
    passed=(proc.returncode==0 and not overheat.is_set() and
        bool(re.search(r'^INSTRUMENTATION_RESULT: local4b=PASS '+re.escape(case)+r' \d+ms\s*$',transcript,re.M)) and
        bool(re.search(r'^INSTRUMENTATION_CODE: -1\s*$',transcript,re.M)))
    if nonce:passed=verify_screen(screen,events) and passed
    record={'noNetwork':opts.no_network,'screen':screen if nonce else None,'interruption':kill_point if interrupted else None,'case':case,'folder':stamp,'apkHashes':claimed,'passed':passed,'returnCode':proc.returncode,
            'thermalStop':overheat.is_set(),'uiTimeouts':sum(bool(e.get('uiPingTimeout')) for e in samples),
            'hostSampleErrors':sum('error' in r for r in rows),'hostThermal':bounds(rows,'Thermal Status'),
            'samples':len(rows),'appSamples':len(samples),
            'gfxProcessPssKiB':bounds(rows,'gfxProcessPssKiB'),'gfxAccountedKiB':bounds(rows,'gfxAccountedKiB'),
            'processPssKiB':bounds(events,'pssKiB'),'packagePssKiB':bounds([r for r in rows if r.get('pssKiB')],'pssKiB'),
            'processPeakRssKiB':bounds(samples,'peakRssKiB'),'availableKiB':bounds(rows,'MemAvailable'),
            'thermal':bounds(samples,'thermal'),'batteryDeciC':bounds(samples,'batteryDeciC'),
            'uiQueueMs':bounds(samples,'uiQueueMs'),'loadMs':bounds(events,'loadMs'),
            'releasedPssKiB':bounds([e for e in events if e.get('event')=='release'],'pssKiB'),
            'responses':[e for e in events if e.get('event')=='response'],
            'toolEvents':[e for e in events if e.get('event')=='tool'],
            'errors':[e for e in events if e.get('event') in ('sample_unavailable','error','load_error')]}
    (folder/'summary.json').write_text(json.dumps(record,indent=2))
    emit({k:v for k,v in record.items() if k not in ('responses','toolEvents')})
    if kill_point:
        if not interrupted or overheat.is_set() or passed:raise SystemExit(1)
        print('Expected test-package interruption; recovery still requires a separate verification')
    elif not passed:raise SystemExit(1)

def main():
    global opts,app
    ap=argparse.ArgumentParser()
    ap.add_argument('command',choices=sorted(cases|{'inspect','check','install','stage','update','uninstall'}))
    ap.add_argument('--serial')
    ap.add_argument('--exclusive-screen',action='store_true',
                    help='Only for screen on a released, exclusively reserved PICO; sleep 3 s then wake, never unlock')
    ap.add_argument('--no-network',action='store_true',help='Expect same lab with INTERNET removed')
    opts=ap.parse_args()
    if opts.no_network:app=app.with_name('local4b-no-network.apk')
    cmd=opts.command
    if (cmd=='screen')!=opts.exclusive_screen:ap.error('Only screen requires --exclusive-screen on a reserved device')
    out.mkdir(exist_ok=True)
    if cmd=='inspect':return inspect()
    if not opts.serial:ap.error('Specify the released device serial')
    require(adb('get-state')=='device' and shell('getprop ro.product.model')=='B3110','Wrong device')
    if cmd=='check':info();return
    marker=out/('owned-'+hashlib.sha256(opts.serial.encode()).hexdigest()[:12]+'.json')
    targets=[(pkg,'app',app),(test,'test',runner)]
    if cmd in ('install','update'):check_apks()
    if cmd=='install':
        require(not installed(pkg) and not installed(test) and not marker.exists(),'Existing package or ownership record')
        claimed={key:sha(f) for _,key,f in targets}
        with marker.open('x') as handle:json.dump(claimed,handle)
        for p,key,f in targets:
            print(adb('install','-t',str(f),timeout=240))
            verify_installed(p,claimed[key])
        return
    if not marker.is_file():raise RuntimeError('Not this experiment installation')
    claimed=json.loads(marker.read_text())
    for p,key,_ in targets:
        if installed(p):verify_installed(p,claimed[key])
        elif cmd!='uninstall':raise RuntimeError('Missing lab APK '+p)
    if cmd=='uninstall':
        for p in [test,pkg]:
            if installed(p):print(adb('uninstall',p,timeout=120))
            require(not installed(p),'Lab package still installed')
        marker.rename(marker.with_name(marker.stem+'-restored-'+str(time.time_ns())+'.json'))
        return
    if cmd=='update':
        for p,key,f in targets:
            new_hash=sha(f)
            if new_hash==claimed[key]:continue
            print(adb('install','-r','-t',str(f),timeout=240))
            verify_installed(p,new_hash)
            claimed[key]=new_hash
            marker.write_text(json.dumps(claimed))
        return
    if cmd=='stage':
        require(source.stat().st_size==2740937888 and sha(source)==digest,'Wrong local weights')
        shell('mkdir -p /sdcard/Android/data/'+pkg+'/files')
        status=shell('if [ -e '+stage+' ]; then echo existing; else echo absent; fi')
        if status=='absent':print(adb('push','-Z',str(source),stage,timeout=600))
        else:require(status=='existing','Unexpected staging state')
        require(shell('stat -c %s '+stage)==str(source.stat().st_size) and
                shell('sha256sum '+stage,timeout=240).split()[0]==digest,'Staged file mismatch, refusing overwrite')
        print('Staged model verified')
        return
    run(cmd,claimed)
if __name__=='__main__':main()
