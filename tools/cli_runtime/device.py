"""Exercise only the disposable CLI candidate, verifying installed certificates and digests before updates."""
from pathlib import Path
import argparse,hashlib,json,os,re,subprocess,time,threading
p=argparse.ArgumentParser()
p.add_argument("--serial",required=True)
p.add_argument("--tools",type=Path)
p.add_argument("--runtime",type=Path,required=True)
p.add_argument("--log",type=Path,required=True)
p.add_argument("--original",type=Path,help="Pinned original Astra or QA79 browser reproduction only")
p.add_argument("--flash-proof",action="store_true",help="use the isolated Flash QA output")
p.add_argument("cases",nargs="+",choices=["acp","components","browser-only","tools-pair","tools-remove","dispatch-queries","dispatch-editor-glm","dispatch-browser","dispatch-browser-direct","dispatch-browser-openai","dispatch-browser-boundary-openai","dispatch-browser-url-openai","dispatch-browser-navigate-openai","dispatch-browser-current-openai","dispatch-browser-manual-openai","astra-mode-browser","astra-mode-edit-test","adk-openai","adk-claude","adk-gemini","adk-deepseek","adk-glm","adk-siwc","dispatch-editor","dispatch-runtime","dispatch-terminal","dispatch-git","dispatch-edit","dispatch-edit-openai","dispatch-editor-openai","samples","projects","visit","astra-mode-workspace-run","astra-decision-run","astra-background","notices","update-menu","upgrade-install","upgrade-seed","upgrade-seed-codex","upgrade-check","upgrade-pair","upgrade-removed","upgrade-restored","astra-mode-write","astra-mode-break","recover","install","refresh","pair","draft","native","openai","deepseek","deepseek-delay","flash","astra-model-label","trial-deepseek","trial-openai","partial","catalog-default","catalog-pro","catalog-flash","model-switch","cancel","resume","absent","remove","clean","steer","child","image","shell","reap","pauseon","pauseoff","screen","write","sizes","siwc-native","siwc-review","astra-original","astra-mode-surface","astra-mode-child","astra-mode-child-read","astra-mode-edit","astra-mode-edit-run","astra-mode-edit-boundary","astra-mode-resume","astra-mode-no-proof","astra-mode-wait","astra-mode-mcp","astra-mode-multi","astra-mode-image","astra-native"]+
    ["astra-decision-"+case for case in ("allow","deny","cancel","stale","hold","recreate")]+
    ["astra-stream-"+case for case in ("slow","fast","native","stop","eof","timeout","blank","empty","reasoning","extra")])
a=p.parse_args()
sdk=Path(os.environ["ANDROID_HOME"])
bt=sdk/"build-tools/36.0.0"
qa="dev.vklab.lab.cliproof"
host=Path("app/build/cliFlashProof/outputs/apk" if a.flash_proof else "app/build/cliProof/outputs/apk")
pkgs={qa:host/"debug/app-debug.apk",qa+".test":host/"androidTest/debug/app-debug-androidTest.apk",qa+".runtime":a.runtime}
if a.tools: pkgs[qa+".tools"]=a.tools
if "upgrade-install" in a.cases:
 if a.cases[0]!="upgrade-install" or not set(a.cases)<=set(("upgrade-install","upgrade-seed","upgrade-seed-codex")): raise SystemExit("Old fixture only")
 old=Path("../old/app/build/localPersonal/outputs/apk")
 pkgs[qa]=old/"debug/app-debug.apk"
 pkgs[qa+".test"]=old/"androidTest/debug/app-debug-androidTest.apk"
if a.original and hashlib.sha256(a.original.read_bytes()).hexdigest()=="d6a6d75b4b8b5c2a450a7f0fb1b652791fa20497ba442d9d75331f0aa87d27d8":
 if not set(a.cases)<=set(("install","pair","dispatch-browser","dispatch-browser-openai","dispatch-browser-direct","astra-mode-browser","clean")):
  raise SystemExit("QA79 browser baseline only")
 pkgs[qa]=a.original
elif a.original:
 if not set(a.cases)<=set(("install","refresh","pair","astra-original","remove","clean")) or \
    hashlib.sha256(a.original.read_bytes()).hexdigest()!="9f85c9a29350d807f8db98accd274c1522354b91bcea7ead152d5f6f1ae0ce2e":
  raise SystemExit("Wrong baseline or case")
 pkgs[qa]=a.original
a.log.mkdir(parents=True,exist_ok=True)
lock=a.log/"installed.json"
state=json.loads(lock.read_text()) if lock.exists() else {}
def cmd(*argv,timeout=130):
 r=subprocess.run([str(x) for x in argv],capture_output=True,timeout=timeout)
 if r.returncode:raise RuntimeError("command failed: "+(r.stdout+r.stderr).decode("utf8","replace")[-560:])
 return r.stdout.decode("utf8","replace").strip()
def adb(*argv):return cmd(sdk/"platform-tools/adb","-s",a.serial,*argv)
def shell(*argv):return adb("shell",*argv)
def require(ok,what):
 if not ok:raise SystemExit(what)
require(shell("getprop","ro.product.cpu.abi")=="arm64-v8a","ARM64 only")
def remote(name):
 path=shell("pm","path",name)
 require(path.startswith("package:/data/app/") and path.endswith("/base.apk") and "\n" not in path,"unexpected path")
 return shell("sha256sum",path[8:]).split()[0]
def present():
 return {v[8:] for v in shell("pm","list","packages","-u",qa).splitlines() if v.startswith("package:")}
def save():lock.write_text(json.dumps(state,indent=2))
def check(name):
 require(name in state and name in present() and state[name]==remote(name),"ownership mismatch "+name)
def timed(name,action,argv):
 def free():return int(shell("df","-k","/data").splitlines()[-1].split()[3])*1024
 base=free()
 available=[base]
 complete=threading.Event()
 def sample():
  while not complete.wait(.08):
   try:available.append(free())
   except (RuntimeError,ValueError,IndexError,subprocess.TimeoutExpired):return
 worker=threading.Thread(target=sample,daemon=True)
 worker.start()
 start=time.monotonic()
 try:result=adb(*argv)
 finally:
  elapsed=time.monotonic()-start
  complete.set()
  worker.join(timeout=2)
 try:available.append(free())
 except Exception:pass
 metrics=dict(package=name,action=action,seconds=round(elapsed,3),samples=len(available),peak=base-min(available),delta=base-available[-1])
 (a.log/(str(time.time_ns())+"-storage.json")).write_text(json.dumps(metrics),encoding="utf8")
 print(metrics,flush=True)
 return result
def install(name):
 apk=pkgs[name].resolve(strict=True)
 if name in present():check(name)
 else:require(name not in state,"stale receipt")
 dump=cmd(bt/"aapt2","dump","badging",apk)
 require(("package: name='"+name+"'") in dump,"unexpected package")
 sig=cmd("java","-jar",bt/"lib/apksigner.jar","verify","--print-certs",apk)
 cert=re.search("certificate SHA-256 digest: ([0-9a-f]{64})",sig)[1]
 require(cert!="211ecb751f783e8928a21ea3c1e07b1efbbe6ede53530bb5268dbef46db6d67c","Use QA certificate")
 require(state.get("cert",cert)==cert and state.get("serial",a.serial)==a.serial,"certificate or serial")
 digest=hashlib.sha256(apk.read_bytes()).hexdigest()
 if state.get(name)==digest:return
 outcome=timed(name,"update" if name in state else "install",["install",*(["-r"] if name in state else []),apk])
 require("Success" in outcome,"installation failed")
 require(remote(name)==digest,"remote digest")
 state.update(cert=cert,serial=a.serial)
 state[name]=digest;save()
 print("installed",name,apk.stat().st_size,digest,flush=True)
def remove(name):
 if name not in state:return
 check(name)
 require("Success" in timed(name,"uninstall",["uninstall",name]) and name not in present(),"cleanup failed")
 del state[name];save();print("removed",name,flush=True)
for scene in a.cases:
 require(state.get("serial",a.serial)==a.serial,"serial mismatch")
 if scene in ("install","upgrade-install"):
  require(not present() and not any(k in state for k in pkgs),"existing application")
  install(qa);install(qa+".test")
 elif scene=="refresh":
  check(qa);check(qa+".test")
  install(qa);install(qa+".test")
 elif scene=="pair":
  check(qa);install(qa+".runtime")
 elif scene=="tools-pair":check(qa);install(qa+".tools")
 elif scene=="tools-remove":remove(qa+".tools")
 elif scene=="remove":remove(qa+".runtime")
 elif scene=="clean":
  for name in reversed(pkgs):remove(name)
  require(not present(),"unexpected packages")
 else:
  check(qa);check(qa+".test")
  if scene not in ("acp","components","update-menu","draft","absent","upgrade-seed","upgrade-seed-codex","upgrade-check","upgrade-removed"):check(qa+".runtime")
  if scene=="astra-original":
   require(a.original and state[qa]==hashlib.sha256(a.original.read_bytes()).hexdigest()
           and state[qa+".runtime"]=="b7976e7b8b1984730056f2291eefc047041cbfc497ed7bac7e9f27bc04376af5","wrong original pair")
  therm=re.search(r"Thermal Status:\s*(\d+)",shell("dumpsys","thermalservice"))
  require(therm and int(therm[1])<3,"cool before test")
  print(scene,"thermal",therm[1],flush=True)
  if scene=="sizes":
   for name in ["Base","Runtime"]:
    data=shell("am","instrument","-w","-r",qa+".test/dev.vklab.lab.ProofSize"+name)
    require("INSTRUMENTATION_CODE: -1" in data,"appBytes unavailable")
    (a.log/(str(time.time_ns())+"-size"+name+".txt")).write_text(data,encoding="utf8")
    print(data)
   continue
  runner=["am","instrument","-w","-r","-e","exercise","cli-proof-"+scene,qa+".test/dev.vklab.lab.StudioAiChecks"]
  if scene.startswith("upgrade-"):runner[6]="vf-"+scene
  if scene=="astra-mode-break":
   # Verify the disposable tester and the held, already-published sample before stopping it.
   proc=subprocess.Popen([str(sdk/"platform-tools/adb"),"-s",a.serial,"shell",*runner],
                         stdout=subprocess.PIPE,encoding="utf8",errors="replace")
   lines=[];halted=False
   for line in proc.stdout:
    lines.append(line)
    if line.strip()=="INSTRUMENTATION_STATUS: publishedWhilePending=true":
     check(qa);check(qa+".test");check(qa+".runtime")
     pid=shell("pidof",qa).strip()
     require(pid.isdecimal() and not halted,"unexpected process")
     shell("am","force-stop",qa)
     halted=True
   data="".join(lines)+proc.communicate(timeout=30)[0]
   (a.log/(str(time.time_ns())+"-"+scene+".txt")).write_text(data,encoding="utf8")
   print("Interrupted disposable host with a pending synthetic POST:",halted,flush=True)
   require(halted,"did not reach verified interruption")
   continue
  if scene=="screen":
   # Exercise the hardware power transition only after the QA app is foreground with an active transfer.
   # Never change stay-awake, authentication or keyguard policy.
   proc=subprocess.Popen([str(sdk/"platform-tools/adb"),"-s",a.serial,"shell",*runner],
                         stdout=subprocess.PIPE,encoding="utf8",errors="replace")
   lines=[]
   for line in proc.stdout:
    lines.append(line)
    if line.strip()=="INSTRUMENTATION_STATUS: screenReady=true":
     visible=next((x for x in shell("dumpsys","activity","activities").splitlines() if "topResumedActivity=" in x),"")
     if qa+"/" not in visible:break
     try:
      shell("input","keyevent","KEYCODE_SLEEP")
      time.sleep(2)
     finally:
      shell("input","keyevent","KEYCODE_WAKEUP")
   data="".join(lines)+proc.communicate(timeout=50)[0]
  elif scene=="astra-stream-slow":data=cmd(sdk/"platform-tools/adb","-s",a.serial,"shell",*runner,timeout=210)
  else:data=shell(*runner)
  (a.log/(str(time.time_ns())+"-"+scene+".txt")).write_text(data,encoding="utf8")
  print(data[-2200:],flush=True)
  require("INSTRUMENTATION_CODE: -1" in data,"instrumentation failed")
