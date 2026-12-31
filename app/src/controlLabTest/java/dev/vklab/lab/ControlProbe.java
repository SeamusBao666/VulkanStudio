package dev.vklab.lab;
import android.app.*;
import android.content.*;
import android.os.*;
import android.graphics.Bitmap;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.check;
/** Disposable AVD only. Synthetic provider replies, real Studio and Koog. */
public final class ControlProbe extends Instrumentation {
    String mode;
    Bundle out=new Bundle();
    @Override public void onCreate(Bundle args){mode=args.getString("probe","entry");start();}
    @Override public void onStart(){
        int code=Activity.RESULT_OK;
        try{
            var ctx=getTargetContext();
            out.putString("variant",BuildConfig.CONTROL_LAB?"review":"standard");
            check(ctx.getPackageName().equals("dev.vklab.lab.atomtrial18")&&
                Build.MODEL.startsWith("sdk_gphone")&&Build.VERSION.SDK_INT==36&&Build.SUPPORTED_ABIS[0].equals("x86_64"),"scope");
            check(List.of("shell","terminal","settings","sdk","rename","round","managed","switch","manual","full","custom","bad","entry","core","projects","import","pending","local","search","flow","git","browser","deny","files","remove","source","usage").contains(mode),"unknown probe");
            if(mode.equals("entry"))BrowserLaunchChecks.run(this,out);
            else if(mode.equals("core")){BrowserChecks.run(ctx,out);out.remove("demoPng");}
            else{
                a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                try{
                    waitForIdleSync();
                    if(mode.equals("shell"))personalTerminal();
                    else if(mode.equals("terminal"))TerminalToolChecks.run(this,a,out);
                    else if(mode.equals("round"))roundTrip();
                    else if(mode.equals("rename"))renameProjects();
                    else if(mode.equals("sdk"))libraries();
                    else if(mode.equals("settings"))settings();
                    else if(mode.equals("switch"))switchTest();
                    else if(mode.equals("pending"))pendingSwitch();
                    else if(mode.equals("files"))files();
                    else if(Set.of("local","search","flow","git","browser","deny","remove","source","usage").contains(mode))scenario();
                    else projects();
                }finally{runOnMainSync(()->{a.operator.interrupt("test");a.finish();});}
            }
            out.putString("passed",mode);
        }catch(Throwable x){
            code=Activity.RESULT_CANCELED;
            int i=0;
            for(;x!=null&&i<5;x=x.getCause())out.putString("failure"+(i++),failure(x));
        }
        finish(code,out);
    }
    String failure(Throwable x){
        String s=x.getClass().getSimpleName();
        for(var f:x.getStackTrace())if(f.getClassName().startsWith("dev.vklab.lab"))s+=" "+f.getFileName()+"-"+f.getLineNumber();
        return s.substring(0,Math.min(236,s.length()));
    }
    StudioActivity a;
    <T> T ui(Callable<T> work)throws Exception{return BrowserLaunchChecks.ui(this,work);}
    static Object get(Object value,String name)throws Exception{
        var f=value.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(value);
    }
    static List<android.view.View> labels(android.view.View root, String text){
        var found=new ArrayList<android.view.View>();
        root.findViewsWithText(found,text,android.view.View.FIND_VIEWS_WITH_TEXT);
        return found;
    }
    // Exercise the real foreground button and PTY. Never accept commands from the caller.
    void personalTerminal()throws Exception{
        var studio=ui(()->(StudioUi)get(a,"ui"));
        var cli=studio.commands;
        var transcript=(android.widget.TextView)get(cli,"transcript");
        var modeButton=(android.view.View)get(cli,"mode");
        for(int i=0;i<80&&!ui(a::hasWindowFocus);i++)Thread.sleep(100);
        ui(()->{
            a.codePage();
            var open=StudioUi.class.getDeclaredMethod("selectConsole",boolean.class);
            open.setAccessible(true);open.invoke(studio,true);
            return null;
        });
        waitForIdleSync();
        ui(()->{
            check(modeButton.isShown()&&!studio.taskTerminal()&&!a.operator.active(),"personal terminal");
            check(modeButton.performClick()&&get(cli,"shell")!=null,"sh launch");
            cli.input.setText("printf 'PTY_%d\\n' $((6*7))");
            cli.submit.performClick();
            return null;
        });
        for(int i=0;i<100&&!ui(()->transcript.getText().toString().contains("PTY_42"));i++)Thread.sleep(100);
        ui(()->{
            check(transcript.getText().toString().contains("PTY_42"),"PTY readback");
            var visible=a.controls.perform(obj("action","ui_list"),new Object(),true);
            check(visible.optBoolean("userRequired")&&!visible.toString().contains("PTY_42"),"private shell UI");
            studio.setConsolePage(false);
            check(get(cli,"shell")==null,"closed on leaving terminal");
            return null;
        });
        out.putString("terminal","PTY_42, protected from ui_list, closed on leaving");
    }
    void settings()throws Exception{
        for(String type:List.of("DeviceSetup","LocalAdb","AdbClient")){
            try{getTargetContext().getClassLoader().loadClass("dev.vklab.lab."+type);throw new AssertionError("wireless driver");}
            catch(ClassNotFoundException good){}
        }
        var expected=Map.of(ApiVendor.OPENAI,"platform.openai.com/api-keys",ApiVendor.CLAUDE,"platform.claude.com/settings/keys",
            ApiVendor.DEEPSEEK,"platform.deepseek.com/api_keys",ApiVendor.GEMINI,"aistudio.google.com/api-keys",
            ApiVendor.GLM,"bigmodel.cn/usercenter/proj-mgmt/apikeys");
        ui(()->{
            a.ai();
            var codex=((Assistant)get(a,"assistant")).codex;
            var entry=(android.view.View)get(codex,"entry");
            check(labels(entry,a.getString(R.string.ui_usage)).isEmpty(),"no footer usage");
            var bind=CodexPanel.class.getDeclaredMethod("bind",ApiVendor.class);bind.setAccessible(true);
            var show=CodexPanel.class.getDeclaredMethod("apiSettings");show.setAccessible(true);
            for(var vendor:ApiVendor.values()){
                check(!vendor.ready()&&!ApiKeyStorage.saved(a,vendor)&&vendor.keyPage().equals("https://"+expected.get(vendor)),"link");
                bind.invoke(codex,vendor);
                show.invoke(codex);
                var d=(AlertDialog)get(codex,"popup");
                var root=d.getWindow().getDecorView();
                check(d.isShowing()&&(d.getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_SECURE)==0
                    &&root.getImportantForContentCapture()==android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS,
                    "empty form capture policy");
                check(labels(root,a.getString(R.string.api_get_key)+" ↗").size()==1,"official link");
                check(labels(root,a.getString(BuildConfig.PLAY?R.string.ui_usage:R.string.api_local_usage)+"  ▾").size()==1,"usage button");
                check(d.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString().equals(a.getString(R.string.api_login)),"login action");
                var reveal=(android.widget.CheckBox)labels(root,a.getString(R.string.api_show_key)).get(0);
                check(!reveal.isChecked()&&!reveal.isSaveEnabled()&&reveal.getFilterTouchesWhenObscured(),"masked by default");
                d.cancel();
            }
            bind.invoke(codex,(Object)null);
            var store=new ApiKeyStorage(a);
            var vendor=ApiVendor.GEMINI;
            String dummy=UUID.randomUUID().toString();
            store.update(vendor,dummy,false,()->true,err->check(err!=null,"no unsaved login"));
            check(!vendor.ready()&&!ApiKeyStorage.saved(a,vendor),"temporary login refused");
            vendor.configure(dummy);
            check(vendor.ready()&&!ApiKeyStorage.saved(a,vendor),"no saved key");
            store.update(vendor,null,false,()->true,err->check(err==null,"forget"));
            check(!vendor.ready()&&!ApiKeyStorage.saved(a,vendor),"cleared");
            a.options();
            return null;
        });
        waitForIdleSync();
        Thread.sleep(300);
        ui(()->{
            var list=a.controls.perform(obj("action","ui_list"),new Object(),false).toString();
            check(list.contains(a.getString(R.string.ui_vulkan_support))&&!list.contains(a.getString(R.string.ui_run_confirmation)),"overflow");
            return null;
        });
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);waitForIdleSync();
        String name="Manual"+SystemClock.uptimeMillis();
        var clean=new Project(name,"cpp",Map.of(Project.ENTRY,"int main(){return 0;}"));
        ui(()->{a.open(clean);a.runCurrent();check(Project.load(a,clean.key())!=null,"saved");return null;});
        for(int i=0;i<300&&ui(a::deviceActive);i++)Thread.sleep(100);
        check(ui(a::report).getInt("exitCode")==0,"clean run");
        out.putString("verified","four private settings, exact official links (not opened), usage, mandatory storage, synthetic key, removal, overflow, manual save+run exit 0, wireless backend absent");
        out.putString("notTested","real biometric or screen lock, browser login, billing");
    }
    void libraries()throws Exception{
        String name="Math"+SystemClock.uptimeMillis();
        byte[] x,arm;
        try(var in=getContext().getAssets().open("x86_64.bin")){x=in.readAllBytes();}
        try(var in=getContext().getAssets().open("aarch64.bin")){arm=in.readAllBytes();}
        String lib="libcontrolmath.so",xp="lib/x86_64/"+lib,ap="lib/arm64-v8a/"+lib;
        String source="#include <cstdio>\n#include <mathlab/product.h>\nint main(){printf(\"CONTROL=%d\\n\",control_product(6,7));}";
        var base=new Project(name,"cpp",Map.of(Project.ENTRY,source));
        var zip=new java.io.ByteArrayOutputStream();
        var data=Map.of(xp,x,ap,arm,"include/product.h","extern \"C\" int control_product(int,int);".getBytes(),"LICENSE","Test fixture".getBytes());
        try(var output=new java.util.zip.ZipOutputStream(zip)){
            for(var file:data.entrySet()){
                output.putNextEntry(new java.util.zip.ZipEntry(file.getKey()));
                output.write(file.getValue());output.closeEntry();
            }
        }
        var standalone=LibraryArchive.read(new java.io.ByteArrayInputStream(x)).withNotice("Synthetic test");
        var single=standalone.describe("localmath","1","MIT");
        var one=single.assemble(base,file->standalone.entries().get(file.from()));
        check(single.intact(one)&&single.without(one).sameContents(base),"single library");
        try{SharedLibraries.resolve(one,"arm64-v8a");throw new AssertionError("missing ABI");}
        catch(java.io.IOException expected){check(expected.getMessage().contains("arm64"),"ABI");}
        try{SharedLibraries.validate(ap,x);throw new AssertionError("mismatched ELF");}
        catch(java.io.IOException expected){check(expected.getMessage().startsWith("elf_target"),"ABI");}
        try{SharedLibraries.inspect(new byte[128]);throw new AssertionError("bad ELF");}
        catch(java.io.IOException expected){}
        var archive=LibraryArchive.read(new java.io.ByteArrayInputStream(zip.toByteArray()));
        var spec=archive.describe("mathlab","1.0","MIT");
        var complete=spec.assemble(base,item->archive.entries().get(item.from()));
        check(SharedLibraries.resolve(complete,"arm64-v8a").size()==1,"arm");
        var whole=new java.io.ByteArrayOutputStream();complete.writeZip(whole);
        var restored=Project.incoming(whole.toByteArray(),null).project();
        check(spec.intact(restored)&&spec.without(restored).sameContents(base),"ZIP transfer");
        whole.reset();
        new AiPackage("Review SDK",complete,"",List.of()).write(whole);
        var shared=Project.read(whole.toByteArray());
        check(spec.intact(shared)&&spec.without(shared).sameContents(base),"SDK in creation package");
        for(String abi:List.of("x86_64","arm64-v8a"))
            check(SharedLibraries.resolve(shared,abi).size()==1,"reimported SDK "+abi);
        try{spec.assemble(base,f->f.from().equals(xp)?arm:data.get(f.from()));throw new AssertionError("bad hash");}
        catch(java.io.IOException expected){check(expected.getMessage().startsWith("hash_mismatch"),"hash");}
        out.putString("local","single .so, dual ABI SDK ZIP, project and AI package reimport, remove, wrong ABI, missing ABI, bad ELF and hash");
        out.putString("x86_64",SharedLibraries.hash(x));out.putString("arm64",SharedLibraries.hash(arm));
        var hits=new java.util.concurrent.atomic.AtomicInteger();
        ui(()->{
            a.open(base);check(a.save(),"baseline");
            a.webClient=()->new dev.vklab.lab.web.PublicWeb(new okhttp3.OkHttpClient.Builder().addInterceptor(chain->{
                var req=chain.request();
                String path=req.url().encodedPath().substring(1);
                if(!req.url().host().equals("example.org")||!data.containsKey(path))throw new java.io.IOException();
                hits.incrementAndGet();
                var mime=okhttp3.MediaType.get(path.endsWith(".so")?"application/octet-stream":"text/plain");
                return new okhttp3.Response.Builder().protocol(okhttp3.Protocol.HTTP_1_1).request(req).code(200)
                    .header("Content-Type",mime.toString()).message("ok").body(okhttp3.ResponseBody.create(mime,data.get(path))).build();
            }).build());
            return null;
        });
        String manifest=new JSONObject(spec.manifest()).put("baseUrl","https://example.org/").toString();
        class Script implements ProviderChecks.Reply{
            int step;
            volatile Throwable problem;
            public boolean simulateDeepSeek(){return true;}
            public String respond(JSONObject r,Bitmap image){
                try{
                    out.putString("stage",step+" "+r.names());
                    if(r.optBoolean("isError"))out.putString("fixtureError",r.optString("message").substring(0,Math.min(90,r.optString("message").length())));
                    check(!r.has("error")&&!r.optBoolean("isError"),"error");
                    switch(step++){
                        case 0:return obj("action","library_import","manifest",manifest).toString();
                        case 1:
                            check(r.getBoolean("sha256Verified")&&r.getJSONArray("sharedLibraryAbis").length()==2,"verified");
                            return obj("action","library_list").toString();
                        case 2:
                            check(r.getJSONArray("installed").getJSONObject(0).getBoolean("intact"),"receipt");
                            return obj("action","run").toString();
                        case 3:case 4:
                            var report=r.getJSONObject("report");out.putString("run",report.optString("status"));
                            check(report.getInt("exitCode")==0&&r.optString("log").contains("CONTROL=42")&&r.getBoolean("dirty"),"run");
                            if(step==4)return obj("action","run").toString();
                            check(report.getBoolean("buildReused"),"reuse");
                            out.putString("stdout","CONTROL=42 x2 incl cache");
                            return obj("action","library_remove","name","mathlab").toString();
                        case 5:return obj("action","library_list").toString();
                        case 6:check(r.getJSONArray("installed").length()==0,"removed");break;
                        default:throw new AssertionError();
                    }
                }catch(Throwable x){problem=x;}
                return obj("action","done","message","End").toString();
            }
        }
        var s=new Script();
        ui(()->{ProviderChecks.begin(a,"导入 mathlab 动态库，编译运行两次，再移除库 mathlab，核对结果",new StudioOperator.Grant(false),s,null);return null;});
        for(int i=0;i<600&&ui(a.operator::active);i++)Thread.sleep(100);
        out.putInt("simulatedRequests",hits.get());
        if(s.problem!=null)throw new AssertionError(s.problem);
        check(s.step==7&&!ui(a.operator::active)&&hits.get()==4&&Project.load(a,base.key()).sameContents(base),"done");
    }
    void renameProjects()throws Exception{
        String old="Start"+SystemClock.uptimeMillis(),next="Next"+SystemClock.uptimeMillis();
        Project base=new Project(old,"cpp",Map.of(Project.ENTRY,"int main(){return 11;}"));
        var collision=base.renamed(next+"Taken");
        var folder=RunFiles.base(a,base).resolve("output");
        java.nio.file.Files.createDirectories(folder);
        java.nio.file.Files.write(folder.resolve("count.txt"),"11".getBytes());
        Intent shortcut=ui(()->{
            a.open(base);check(a.save(),"save");
            collision.store(a,collision.key());
            new Tags(a,a.deviceUi(),"projects").operate(base.key(),"add","RenameLab","");
            try{a.renameProject(old,collision.name,false);throw new AssertionError("collision");}
            catch(java.io.IOException good){}
            check(Project.load(a,base.key()).sameContents(base)&&a.projectName().equals(old),"preserved");
            return ProjectShortcuts.build(a,base).getIntent();
        });
        class Script implements ProviderChecks.Reply{
            int step;
            volatile Throwable problem;
            public boolean simulateDeepSeek(){return true;}
            public String respond(JSONObject r,Bitmap image){
                try{
                    out.putString("stage",step+" "+r.names());
                    check(!r.has("error"),"unexpected error");
                    switch(step++){
                        case 0:return obj("action","git_init").toString();
                        case 1:return obj("action","read","path","main.cpp").toString();
                        case 2:return obj("action","edit","path","main.cpp","old","11","text","22").toString();
                        case 3:return obj("action","rename_project","name",old,"to",next).toString();
                        case 4:
                            check(r.getString("renamed").equals(next)&&r.getJSONObject("state").getBoolean("dirty"),"draft");
                            return obj("action","git_status").toString();
                        case 5:
                            check(r.has("revision"),"git");return obj("action","read","path","main.cpp").toString();
                        case 6:check(r.getString("text").contains("22"),"draft retained");break;
                        default:throw new AssertionError();
                    }
                }catch(Throwable x){problem=x;}
                return obj("action","done","message","End").toString();
            }
        }
        var script=new Script();
        ui(()->{ProviderChecks.begin(a,"初始化 Git，修改代码并把工程 "+old+" 重命名为 "+next+"，核对结果",new StudioOperator.Grant(false),script,null);return null;});
        for(int i=0;i<300&&ui(a.operator::active);i++)Thread.sleep(100);
        if(script.problem!=null)throw new AssertionError(script.problem);
        check(script.step==7&&!ui(a.operator::active),"finished");
        String key=Project.key(next);
        check(Project.load(a,key).sameContents(base)&&!a.getFileStreamPath(base.key()).exists(),"baseline");
        check(ProjectShortcuts.resolve(a,shortcut).name.equals(next)&&Tags.reader(a).apply(key).contains("RenameLab"),"metadata");
        check(GitStore.exists(a,key)&&!GitStore.exists(a,base.key()),"git moved");
        check(!java.nio.file.Files.exists(folder)&&new String(java.nio.file.Files.readAllBytes(RunFiles.base(a,()->key).resolve("output/count.txt"))).equals("11"),"outputs");
        ui(()->{
            check(a.operator.preview().diff(Project.ENTRY,0).getString("diff").contains("22"),"preview");
            check(a.discardDraft()&&a.current().source().equals(base.source())&&a.projectName().equals(next),"discard under new name");
            check(!a.renameProject(collision.name,old+"Other",false)&&a.projectName().equals(next),"inactive");
            check(Project.load(a,Project.key(old+"Other")).sameContents(base),"inactive saved");
            return null;
        });
        out.putString("readback","collision + git + output + tag + shortcut ID + draft diff + discard + inactive");
    }
    void roundTrip()throws Exception{
        String name="Round"+SystemClock.uptimeMillis();
        String prefix="#include <cstdio>\nint main(){puts(\"";
        String suffix="\");return 0;}";
        String first=prefix+"START"+suffix,last=prefix+"ROUNDOK"+suffix;
        var base=new Project(name,"cpp",Map.of(Project.ENTRY,prefix+"INITIAL"+suffix));
        var studio=a.deviceUi();
        ui(()->{
            a.open(base);
            check(a.save(),"original");
            studio.editor.setText(first);
            check(a.unsaved(),"unsaved hand edit");
            return null;
        });
        class Script implements ProviderChecks.Reply{
            int round,step;
            volatile Throwable problem;
            public boolean simulateDeepSeek(){return true;}
            public String respond(JSONObject r,Bitmap image){
                try{
                    int n=step++;
                    out.putString("stage",round+"/"+n+" "+r.names());
                    String expected=round==0?first:last;
                    check(expected.equals(Project.load(a,base.key()).source()),"named checkpoint");
                    if(n==0)return obj("action","read","path","main.cpp").toString();
                    if(n==1){
                        check(expected.equals(r.getString("text")),"live editor");
                        return obj("action","edit","path","main.cpp","old",round==0?"START":"ROUNDOK",
                            "text",round==0?"MIDPOINT":"SECOND").toString();
                    }
                    if(round==0){
                        if(n==2)return obj("action","terminal_command","text","build").toString();
                        if(n==3){
                            check("ok".equals(r.getJSONObject("report").getString("status"))&&r.getBoolean("dirty")&&!r.getBoolean("autoSaved"),"compile only");
                            return obj("action","read","path","main.cpp").toString();
                        }
                        if(n==4)return obj("action","edit","path","main.cpp","old","MIDPOINT","text","ROUNDOK").toString();
                        if(n==5)return obj("action","run").toString();
                        if(n==6){
                            check(r.optString("log").contains("ROUNDOK")&&r.getBoolean("dirty")&&!r.getBoolean("autoSaved"),"draft run");
                            out.putString("stdout","ROUNDOK");
                            return obj("action","terminal_command","text","save").toString();
                        }
                        if(n==7){
                            check(r.optBoolean("isError")||r.has("error"),"unsolicited save");
                            return obj("action","ask_user","message","继续检查草稿吗？").toString();
                        }
                        if(n==8)return obj("action","state").toString();
                        if(n==9)check(r.getBoolean("dirty"),"amendment must not save");
                    }else if(round==1){
                        if(n==2)return obj("action","write","path","error.cpp","text","invalid C++").toString();
                        if(n==3)return obj("action","build").toString();
                        if(n==4){
                            check(!r.getBoolean("autoSaved")&&r.getBoolean("dirty")&&!"ok".equals(r.getJSONObject("report").getString("status")),"bad build");
                            out.putString("badBuild",r.getJSONObject("report").getString("status"));
                        }
                    }
                    return obj("action","done","message","Reviewed draft").toString();
                }catch(Throwable x){problem=x;return obj("action","done","message","Failed").toString();}
            }
        }
        var script=new Script();
        for(int i=0;i<4;i++){
            script.round=i;script.step=0;
            ui(()->{
                ProviderChecks.begin(a,"修改并编译运行，保留草稿",new StudioOperator.Grant(false),script,null);
                check(!a.unsaved(),"checkpoint");
                var footer=(android.view.View)get(((Assistant)get(a,"assistant")).codex,"entry");
                check(labels(footer,a.getString(R.string.ui_usage)).isEmpty(),"running footer");
                return null;
            });
            boolean answered=false;
            for(int n=0;n<600&&ui(a.operator::active);n++){
                if(!answered&&ui(a.operator::waiting)){
                    answered=ui(()->a.operator.add("继续检查草稿"));
                    out.putBoolean("sameRoundAnswer",answered);
                }
                Thread.sleep(100);
            }
            if(i==0&&script.problem==null)check(answered&&script.step==10,"same round");
            if(script.problem!=null)throw new AssertionError(script.problem);
            check(!ui(a.operator::active)&&ui(a::unsaved)&&ui(a.operator::canUndo),"unsaved, undoable");
            String diff=ui(()->a.operator.preview().diff(Project.ENTRY,0).getString("diff"));
            check(diff.contains("ROUNDOK")&&!diff.contains("MIDPOINT")&&(i==0?diff.contains("START"):
                diff.contains("SECOND")&&!diff.contains("START")),"net changes only");
            if(i==0){
                check(last.equals(Project.load(a,"work.json").source()),"persisted draft");
                ui(()->{a.codePage();studio.setConsolePage(false);studio.activeTab.performClick();return null;});
                for(int k=0;k<100&&ui(()->get(studio.diff,"diff")==null);k++)Thread.sleep(40);
                ui(()->{
                    var lines=(LineDiff)get(studio.diff,"diff");
                    check(lines!=null&&lines.before.text.equals(first)&&lines.after.text.equals(last),"file diff");
                    studio.setConsolePage(false);a.files();return null;
                });
                waitForIdleSync();
                ui(()->{
                    var list=(android.widget.ListView)get(studio.explorer,"scroll");
                    var item=list.findViewWithTag(Project.ENTRY);
                    check(item!=null&&item.performClick()&&studio.diff.active(),"tree diff");
                    studio.setConsolePage(false);return null;
                });
                out.putString("diff","START -> ROUNDOK; file tab and tree, no intermediate revision");
            }else if(i==1){
                ui(()->{a.operator.undo();check(a.current().source().equals(last)&&!a.unsaved()&&
                    !a.current().files.containsKey("error.cpp"),"task undo");return null;});
            }else if(i==2){
                ui(()->{check(a.discardDraft()&&a.current().source().equals(last)&&!a.unsaved(),"discard");return null;});
            }else{
                ui(()->{
                    a.codePage();studio.setConsolePage(false);
                    check(studio.save.performClick()&&!a.unsaved()&&Project.load(a,base.key()).source().contains("SECOND"),"manual save");
                    studio.editor.setText(prefix+"MANUAL"+suffix);
                    a.buildFromConsole();
                    check(!a.unsaved()&&Project.load(a,base.key()).source().contains("MANUAL"),"manual compile saves");
                    return null;
                });
                for(int k=0;k<220&&ui(a::building);k++)Thread.sleep(100);
                check("ok".equals(ui(a::report).optString("status")),"manual compile");
            }
        }
        ui(()->{
            studio.editor.setText(first);
            new Project(name,"cpp",Map.of(Project.ENTRY,last)).save(a);
            check(!a.checkpointForAgent()&&Project.load(a,base.key()).source().equals(last)&&a.current().source().equals(first),"save conflict");
            a.open(Project.load(a,base.key()));
            return null;
        });
        out.putString("rounds","4, checkpoint + terminal build + run + unauthorized save refused + second baseline + failed build + undo + discard + save + manual compile + conflict");
    }
    void files()throws Exception{
        var files=new RunFiles(a,()->Project.key("probe"),false);
        var bytes="Hello 计算".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        long fd=RunFiles.request(files,1,"output/result.txt".getBytes(),
            android.system.OsConstants.O_WRONLY|android.system.OsConstants.O_CREAT,null);
        check(fd>=0,"output");
        try(var os=new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.adoptFd((int)fd))){os.write(bytes);}
        try{RunOutput.stat(files,"12345678","result.txt");throw new AssertionError("unfinished");}
        catch(java.io.IOException expected){}
        files.finish(true);
        var result=RunOutput.stat(files,"12345678","result.txt");
        check(result.getInt("bytes")==bytes.length&&Protocol.hash("Hello 计算").equals(result.getString("sha256")),"digest");
        var path=files.outputRoot();
        var denied=new ArrayList<>(List.of("../result.txt","/input",""));
        try{
            java.nio.file.Files.createLink(path.resolve("alias"),path.resolve("result.txt"));
            denied.add("alias");denied.add("result.txt");
            out.putString("hardlink","rejected by reader");
        }catch(java.nio.file.AccessDeniedException prevented){out.putString("hardlink","creation denied by Android");}
        java.nio.file.Files.createSymbolicLink(path.resolve("sym"),path.resolve("result.txt"));
        denied.add("sym");
        for(String name:denied){
            try{RunOutput.stat(files,"12345678",name);throw new AssertionError("not denied");}
            catch(java.io.IOException expected){}
        }
        out.putString("verified",result.toString());
        out.putString("denied","unfinished, traversal, symlink, absolute, directory");
    }
    void scenario()throws Exception{
        String name="Probe"+SystemClock.uptimeMillis();
        String text="#include <cstdio>\nint main(){int x=0;scanf(\"%d\",&x);printf(\"LAB18=%d\\n\",x+2);return 0;}";
        String prompt=switch(mode){
            case "local" -> "新建工程，核对编辑器设置、文件树和视图，开启自动朗读，然后关闭自动朗读";
            case "search" -> "查找计算着色器的公开资料并换词核实";
            case "flow" -> "网页自测，然后建工程 "+name+"，排序，写好并保存，导出核对，运行查看日志，最后删除存档 "+name+"。";
            case "git" -> "创建工程并保存，用本地 Git 对比差异，选择文件，再通过终端编译运行";
            case "browser" -> "打开内置浏览器，关闭全部标签，再清除浏览器数据，最后关闭浏览器";
            case "deny" -> "新建并保存工程，不要删除存档 "+name;
            case "source" -> "新建并保存工程，查看 Git 历史，不要运行";
            case "remove" -> "新建工程，导入 earcut，核对后移除源码库 earcut，保存";
            case "usage" -> "查看当前语言";
            default -> throw new AssertionError(mode);
        };
        var hits=new java.util.concurrent.atomic.AtomicInteger();
        var network=a.webClient;
        if(mode.equals("search"))ui(()->{a.webClient=()->{hits.incrementAndGet();throw new IllegalStateException();};return null;});
        class Script implements ProviderChecks.Reply{
            int step,complete,wait;
            String revision;
            volatile Throwable failure;
            public boolean simulateDeepSeek(){return true;}
            public String respond(JSONObject result,Bitmap image)throws Exception{
                try{
                    var r=result.optBoolean("isError")?Protocol.decode(result.optString("message")):result;
                    int n=step++;
                    if(n>0)out.putString("last",n+" "+r.names()+" "+r.optString("error"));
                    if(!mode.equals("search")&&r.has("error"))throw new AssertionError("stage "+n);
                    var command=next(n,r);
                    if(command==null){
                        complete=n;
                        return obj("action","done","message","Checks complete").toString();
                    }
                    return command.toString();
                }catch(Throwable problem){failure=problem;return obj("action","done","message","Fixture failed").toString();}
            }
            JSONObject next(int n,JSONObject r)throws Exception{
                return switch(mode){
                    case "local" -> switch(n){
                        case 0 -> obj("action","new","name",name);
                        case 1 -> obj("action","settings","target","en");
                        case 2 -> obj("action","settings","target","status");
                        case 3 -> {
                            if(!r.optBoolean("applied")&&wait++<16){Thread.sleep(90);step--;yield obj("action","settings","target","status");}
                            check("en".equals(r.getString("activeLocale")),"English active");yield obj("action","conversation","target","autoplay_on");
                        }
                        case 4 -> {check(r.getBoolean("autoRead"),"on");yield obj("action","conversation","target","autoplay_off");}
                        case 5 -> {check(!r.getBoolean("autoRead")&&r.has("usage"),"off");yield obj("action","settings","target","system");}
                        case 6 -> obj("action","mkdir","path","folder");
                        case 7 -> obj("action","write","path","folder/note.hpp","text","// hello");
                        case 8 -> obj("action","move","path","folder/note.hpp","to","folder/moved.hpp");
                        case 9 -> obj("action","read","path","folder/moved.hpp");
                        case 10 -> {check("// hello".equals(r.getString("text")),"move");yield obj("action","tree","target","expand");}
                        case 11 -> obj("action","view","target","stacked_diff");
                        case 12 -> {check("stacked".equals(r.getJSONObject("state").getString("fileDiff")),"diff");yield obj("action","view","target","code");}
                        case 13 -> obj("action","fps","value",30);
                        case 14 -> {check(r.getJSONObject("state").getInt("fps")==30,"fps");yield obj("action","fps","value",60);}
                        case 15 -> obj("action","apk_status");
                        case 16 -> {check("idle".equals(r.getString("exportStage")),"apk");yield obj("action","skill_list");}
                        case 17 -> {check(r.getJSONArray("skills").length()==0,"no inherited skill");yield obj("action","tools","name","settings");}
                        case 18 -> {check("editor".equals(r.getString("tool")),"discovery");yield obj("action","ui_list");}
                        default -> {check(r.getJSONArray("controls").length()>0&&!r.optBoolean("userRequired"),"ui");yield null;}
                    };
                    case "search" -> {
                        var terms=List.of("C","Vulkan ".repeat(25)+"API","vkCreateComputePipelines","site:github.com Vulkan “compute shader” MIT",
                            "中文标点，能检索吗？","C","src/private.cpp","access_token=invalid");
                        if(n>0&&n<=terms.size()){
                            check((n>6?"unsafe_query":"unavailable").equals(r.optString("error")),"query");
                            check(hits.get()==Math.min(n,5),"no duplicate or private request");
                        }
                        if(n<terms.size())yield obj("action","web_search","query",terms.get(n));
                        if(n==8)yield obj("action","read","path","missing.cpp");
                        if(n==9){check(r.getString("error").contains("list"),"missing advice");yield obj("action","list");}
                        if(n==10){check(r.getJSONArray("paths").toString().contains("main.cpp"),"list");yield obj("action","read","path","main.cpp","offset",2147483647);}
                        if(n==11){check(r.getString("error").contains("offset"),"offset advice");yield obj("action","read","path","main.cpp","offset",0);}
                        if(n==12)check(r.has("eof")&&r.has("length"),"read");
                        if(n==12)yield obj("action","new","name",name);
                        if(n==13)yield obj("action","write","path","canary.hpp","text","// syntheticOrchardMarker");
                        if(n==14)yield obj("action","read","path","canary.hpp");
                        if(n==15){check(r.getString("text").contains("Orchard"),"fixture");yield obj("action","web_search","query","syntheticOrchardMarker tutorial");}
                        check(r.optString("error").equals("unsafe_query")&&hits.get()==5,"local fragment blocked");
                        out.putInt("attempts",hits.get());
                        yield null;
                    }
                    case "flow" -> switch(n){
                        case 0 -> obj("action","browser_open","url",BrowserWindow.DEMO);
                        case 1 -> obj("action","new","name",name);
                        case 2 -> obj("action","write","path","main.cpp","text",text);
                        case 3 -> obj("action","select_range","path","main.cpp","start",1,"end",8);
                        case 4 -> obj("action","selection");
                        case 5 -> {check(r.getString("text").equals("include"),"range");yield obj("action","save");}
                        case 6 -> obj("action","tag","target","add","text","Lab18");
                        case 7 -> {check(r.getString("tags").contains("Lab18"),"tag");yield obj("action","order","target","samples");}
                        case 8 -> {var items=r.getJSONArray("items");yield obj("action","order","target","samples","name",items.getString(1),"to",items.getString(0));}
                        case 9 -> {check(r.getInt("movedTo")==0,"move");yield obj("action","export_check","format","zip");}
                        case 10 -> {check(r.getBoolean("verified"),"zip");out.putInt("zip",r.getInt("bytes"));yield obj("action","export_check","format","json");}
                        case 11 -> {check(r.getBoolean("verified"),"json");out.putInt("json",r.getInt("bytes"));yield obj("action","stdin","text","40\n");}
                        case 12 -> obj("action","play");
                        case 13 -> obj("action","execution_status");
                        case 14 -> obj("action","log");
                        case 15 -> {
                            if(!r.toString().contains("LAB18=42")&&wait++<10){step--;Thread.sleep(150);yield obj("action","log");}
                            check(r.toString().contains("LAB18=42"),"output");
                            out.putString("stdout","LAB18=42");yield obj("action","delete_saved","name",name);
                        }
                        case 16 -> {check(r.getBoolean("draftRetained"),"draft");yield obj("action","projects","text",name);}
                        case 17 -> {check(r.getJSONArray("projects").length()==0,"deleted");yield obj("action","view","target","code");}
                        case 18 -> obj("action","ui_list");
                        case 19 -> {
                            var controls=r.getJSONArray("controls");
                            String tab=null;
                            for(int k=0;k<controls.length();k++){
                                var item=controls.getJSONObject(k);
                                if(item.optString("action").equals("ui_click")&&"AI".equals(item.optString("label")))tab=item.getString("target");
                            }
                            check(tab!=null,"AI page control");yield obj("action","ui_click","target",tab);
                        }
                        case 20 -> {check(r.getBoolean("dispatched"),"dispatch");yield obj("action","state");}
                        default -> {check("ai".equalsIgnoreCase(r.getString("page")),"page");yield null;}
                    };
                    case "browser" -> switch(n){
                        case 0 -> obj("action","browser_open","url",BrowserWindow.DEMO);
                        case 1 -> obj("action","browser_tabs","target","close_all");
                        case 2 -> obj("action","browser_window","target","clear");
                        case 3 -> {check(r.getBoolean("clearRequested"),"request");yield obj("action","browser_window","target","status");}
                        case 4 -> {
                            if(r.getBoolean("clearing")&&wait++<40){step--;Thread.sleep(120);yield obj("action","browser_window","target","status");}
                            check(!r.getBoolean("clearing")&&r.getInt("tabCount")==0,"clear completed");
                            yield obj("action","browser_open","url",BrowserWindow.DEMO);
                        }
                        case 5 -> obj("action","browser_window","target","close");
                        case 6 -> {check(r.getString("mode").equals("closed"),"closed");yield obj("action","state");}
                        default -> {check(r.has("name"),"continued");yield null;}
                    };
                    case "git","source" -> switch(n){
                        case 0 -> obj("action","new","name",name);
                        case 1 -> obj("action","write","path","main.cpp","text",text);
                        case 2 -> obj("action","save");
                        case 3 -> obj("action","git_init");
                        case 4 -> obj("action","git_status");
                        case 5 -> {revision=r.getString("revision");yield obj("action","git_log");}
                        case 6 -> {
                            check(r.getBoolean("untrusted"),"external history");
                            if(mode.equals("source"))yield obj("action","run");
                            yield obj("action","git_add","path","main.cpp","revision",revision);
                        }
                        case 7 -> {check(r.getInt("selectedCount")==1,"staged");yield obj("action","git_changes","target","staged");}
                        case 8 -> {check(r.getInt("total")==1,"diff");yield obj("action","view","target","terminal");}
                        case 9 -> {check(r.getBoolean("terminalVisible"),"terminal");yield obj("action","terminal_command","text","pwd");}
                        case 10 -> {check(r.has("cwd"),"pwd");yield obj("action","terminal_command","text","build");}
                        case 11 -> {check("ok".equals(r.getJSONObject("report").getString("status")),"build");yield obj("action","terminal_command","text","run");}
                        default -> {check(r.optString("log").contains("LAB18=2"),"run");out.putString("stdout","LAB18=2");yield null;}
                    };
                    case "deny" -> switch(n){
                        case 0 -> obj("action","new","name",name);
                        case 1 -> obj("action","save");
                        case 2 -> obj("action","delete_saved","name",name);
                        default -> throw new AssertionError("denial");
                    };
                    case "remove" -> switch(n){
                        case 0 -> obj("action","new","name",name);
                        case 1 -> obj("action","library_import","name","earcut");
                        case 2 -> {check(r.getBoolean("sha256Verified"),"import");yield obj("action","library_list");}
                        case 3 -> {check(r.getJSONArray("installed").getJSONObject(0).getBoolean("intact"),"installed");yield obj("action","library_remove","name","earcut");}
                        case 4 -> {check(r.getInt("removedFiles")>=3,"removed");yield obj("action","save");}
                        case 5 -> obj("action","library_list");
                        default -> {check(r.getJSONArray("installed").length()==0,"empty");yield null;}
                    };
                    case "usage" -> switch(n){
                        case 0 -> obj("action","settings","target","status");
                        default -> {
                            check(r.has("language")&&!r.has("nextRuns")&&!r.has("nextMinutes"),"only language settings");
                            check(r.getJSONObject("taskBudget").getLong("stepsUsed")>0,"usage counters");
                            yield null;
                        }
                    };
                    default -> throw new AssertionError();
                };
            }
        }
        Script script=new Script();
        boolean deny=mode.equals("deny")||mode.equals("source");
        try{
            ui(()->{ProviderChecks.begin(a,prompt,new StudioOperator.Grant(false),script,null);return null;});
            for(int i=0;i<900&&ui(a.operator::active);i++){
                ui(()->{
                    Object session=get(a.operator,"current");
                    if(session!=null){
                        Dialog dialog=(Dialog)get(session,"confirmation");
                        if(dialog!=null&&dialog.isShowing()){
                            out.putInt("cancelledReview",script.step);
                            dialog.cancel(); // never approve, even on the fixture
                        }
                    }
                    return null;
                });
                Thread.sleep(80);
            }
            out.putInt("steps",script.step);
            if(script.failure!=null)throw new AssertionError(script.failure);
            check(!ui(a.operator::active)&&deny==out.containsKey("cancelledReview"),"review");
            if(!deny)check(script.complete>0,"end");
            if(mode.equals("deny"))check(script.step==3&&a.getFileStreamPath(Project.key(name)).exists(),"preserved");
            if(mode.equals("source"))check(script.step==7&&!ui(a::deviceActive),"did not run");
            if(mode.equals("flow"))check(!a.getFileStreamPath(Project.key(name)).exists()&&ui(()->a.current().source().equals(text)),"draft retained");
            if(mode.equals("remove"))check(Project.load(a,Project.key(name)).files.size()==1,"saved without library");
        }finally{ui(()->{a.webClient=network;return null;});}
    }
    void pendingSwitch()throws Exception{
        String name="Pending"+SystemClock.uptimeMillis();
        boolean[] reached={false};
        class Script implements ProviderChecks.Reply{
            volatile int step;
            public boolean simulateDeepSeek(){return true;}
            public String respond(JSONObject r,Bitmap frame){
                switch(step++){
                    case 0:return obj("action","build").toString();
                    case 1:return obj("action","state").toString();
                    default:
                        reached[0]=name.equals(r.optString("name"));
                        return obj("action","done","message","Checked").toString();
                }
            }
        }
        var script=new Script();
        var session=ui(()->{
            ProviderChecks.begin(a,"编译当前工程",new StudioOperator.Grant(true),script,null);
            return a.operator.conversation();
        });
        for(int i=0;i<140&&!ui(()->get(session,"confirmation")!=null);i++)Thread.sleep(100);
        ui(()->{
            var old=(Dialog)get(session,"confirmation");
            check(old!=null&&old.isShowing(),"waiting");
            a.open(new Project(name,"cpp",Map.of("main.cpp","int main(){return 0;}")));
            check(!old.isShowing()&&a.operator.conversation()==session,"no stale review");
            return null;
        });
        for(int i=0;i<150&&ui(a.operator::active);i++)Thread.sleep(100);
        out.putInt("steps",script.step);
        check(reached[0]&&!ui(a.operator::active)&&!a.getFileStreamPath(Project.key(name)).exists(),"new state");
        out.putString("result","dismissed stale review, no approval, same task, new state, no build/save");
    }
    void switchTest()throws Exception{
        var ready=new CountDownLatch(1);
        var go=new CountDownLatch(1);
        String name="Switch"+SystemClock.uptimeMillis(),clean="int main(){return 5;}";
        class Script implements ProviderChecks.Reply{
            volatile int step;
            public boolean simulateDeepSeek(){return true;}
            public String respond(JSONObject r,Bitmap image)throws Exception{
                int n=step++;
                if(n==0){
                    ready.countDown();
                    check(go.await(10,TimeUnit.SECONDS),"wait switch");
                    return obj("action","write","path","main.cpp","text","int main(){return 100;}").toString();
                }
                if(n==1)return obj("action","state").toString();
                out.putBoolean("newProjectSeen",r.toString().contains(name));
                return obj("action","done","message","done").toString();
            }
        }
        var script=new Script();
        var start=ui(()->{ ProviderChecks.begin(a,"修改当前工程的 main.cpp，再核对状态",new StudioOperator.Grant(false),script,null);return a.operator.conversation();});
        try{
            check(ready.await(10,TimeUnit.SECONDS),"request");
            ui(()->{
                a.open(new Project(name,"cpp",Map.of("main.cpp",clean)));
                out.putBoolean("sameTask",start!=null&&start==a.operator.conversation());
                return null;
            });
        }finally{go.countDown();}
        for(int i=0;i<180&&ui(a.operator::active);i++)Thread.sleep(100);
        out.putInt("steps",script.step);
        ui(()->{
            out.putBoolean("stillActive",a.operator.active());
            out.putBoolean("correctProject",name.equals(a.projectName()));
            out.putBoolean("staleWritePrevented",clean.equals(a.current().files.get("main.cpp")));
            return null;
        });
        check(out.getBoolean("sameTask")&&out.getBoolean("newProjectSeen")&&out.getBoolean("staleWritePrevented")&&!out.getBoolean("stillActive"),"switch");
    }
    void projects()throws Exception{
        boolean browser=mode.equals("managed")||mode.equals("full");
        boolean lib=mode.equals("import")||mode.equals("custom")||mode.equals("full")||mode.equals("bad")||mode.equals("manual");
        String id=Long.toString(SystemClock.uptimeMillis());
        String one="GlobalA"+id,two="GlobalB"+id;
        String source="int main(){return 17;}";
        String manifest=new String(getTargetContext().getAssets().open("libraries/earcut.json").readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        class Script implements ProviderChecks.Reply{
            volatile int step;
            public boolean simulateDeepSeek(){return true;}
            public String respond(JSONObject r,Bitmap image)throws Exception{
                int n=step++;
                if(n>0)out.putString("step"+n,"fields "+r.names()+" error="+r.optString("error").substring(0,Math.min(60,r.optString("error").length())));
                if(browser){if(n==0)return obj("action","browser_open","url",BrowserWindow.DEMO).toString(); n--;}
                if(mode.equals("manual"))n++;
                if(lib&&n>=1){
                    if(n==1)return !mode.equals("custom")&&!mode.equals("bad")?obj("action","library_import","name","earcut").toString():obj("action","library_import","manifest",mode.equals("bad")?manifest.replaceFirst("[0-9a-f]{64}","0".repeat(64)):manifest).toString();
                    if(n==2){
                        out.putBoolean("hashVerified",r.optBoolean("sha256Verified"));
                        if(r.has("message"))out.putString("err",r.getString("message").substring(0,Math.min(60,r.getString("message").length())));
                        if(mode.equals("full")&&r.optBoolean("sha256Verified"))return obj("action","write","path","main.cpp","text",
                           "#include <earcut/earcut.hpp>\n#include <cstdio>\n#include <array>\n#include <vector>\nint main(){std::vector<std::vector<std::array<double,2>>> p{{{0,0},{1,0},{1,1},{0,1}}};auto v=mapbox::earcut<>(p);printf(\"TRIANGLES=%zu\\n\",v.size()/3);return 0;}").toString();
                    }
                    if(mode.equals("full")){
                        if(n==3)return obj("action","save").toString();
                        if(n==4)return obj("action","run").toString();
                        if(n==5){
                            out.putBoolean("triangles",r.optString("log").contains("TRIANGLES=2"));
                            out.putString("runStatus",r.optJSONObject("report")==null?"missing":r.getJSONObject("report").optString("status"));
                            if(!r.toString().contains("TRIANGLES=2"))out.putString("buildDetail",r.optString("log").substring(0,Math.min(205,r.optString("log").length())));
                        }
                    }
                    return obj("action","done","message","Library checked").toString();
                }
                return switch(n){
                    case 0->obj("action","new","name",one).toString();
                    case 1->obj("action","write","path","main.cpp","text",source).toString();
                    case 2->obj("action","save").toString();
                    case 3->obj("action","new","name",two).toString();
                    case 4->obj("action","write","path","main.cpp","text","int main(){return 2;}").toString();
                    case 5->obj("action","save").toString();
                    case 6->obj("action","open","name",one).toString();
                    case 7->obj("action","read","path","main.cpp").toString();
                    default->obj("action","done","message","Done").toString();
                };
            }
        }
        var script=new Script();
        ui(()->{
            ProviderChecks.begin(a,(browser?"打开内置浏览器，再":"")+"帮我新建工程 "+one+(lib?"，导入 earcut 源码库，保存，编译并运行":"，写入并保存，再新建 "+two+" 并保存，最后打开第一个工程读取代码"),new StudioOperator.Grant(mode.equals("manual")),script,null);
            return null;
        });
        for(int i=0;i<480&&ui(a.operator::active);i++){
            boolean review=ui(()->{
                var session=get(a.operator,"current");if(session==null)return false;
                var confirm=(Dialog)get(session,"confirmation");
                var box=(Dialog)get(a.libraries,"dialog");
                if(confirm!=null&&confirm.isShowing()){out.putInt("review",script.step);confirm.cancel();return true;}
                if(box!=null&&box.isShowing()&&((AlertDialog)box).getButton(AlertDialog.BUTTON_POSITIVE).isShown()){
                    out.putInt("libraryReview",script.step);box.cancel();return true;
                }
                return false;
            });
            if(review)break;
            Thread.sleep(100);
        }
        Thread.sleep(350);
        out.putInt("steps",script.step);
        ui(()->{
            out.putBoolean("stillActive",a.operator.active());
            if(!mode.equals("manual"))out.putBoolean("correctProject",one.equals(a.projectName()));
            if(!lib)out.putBoolean("sourceOK",source.equals(a.current().files.get("main.cpp")));
            if(lib&&!mode.equals("manual"))out.putBoolean("libraryOK",a.current().files.containsKey("include/earcut/earcut.hpp"));
            return null;
        });
        check(!out.getBoolean("stillActive"),"complete");
        if(mode.equals("manual"))check(out.containsKey("libraryReview")||out.containsKey("review"),"manual prompt");
        else{
            check(!out.containsKey("review")&&!out.containsKey("libraryReview")&&out.getBoolean("correctProject"),"auto");
            if(!lib)check(out.getBoolean("sourceOK")&&script.step==(browser?10:9),"switch and read");
            else if(mode.equals("bad"))check(!out.getBoolean("libraryOK")&&out.getString("err","").contains("hash_mismatch"),"bad digest");
            else check(out.getBoolean("libraryOK")&&out.getBoolean("hashVerified"),"imported");
            if(mode.equals("full"))check(out.getBoolean("triangles")&&"ok".equals(out.getString("runStatus"))&&script.step==7,"run");
        }
    }
}
