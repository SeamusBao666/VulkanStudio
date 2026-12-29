package dev.vklab.lab;

import android.content.*;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.*;
import android.os.Bundle;
import android.net.Uri;
import android.view.accessibility.AccessibilityNodeInfo;
import static android.provider.DocumentsContract.*;
import java.io.*;
import java.nio.file.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import org.json.JSONObject;
import static dev.vklab.lab.StudioAiChecks.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class RuntimeChecks {
    final StudioAiChecks test;
    final Context context;
    StudioActivity a;
    DeviceRunner runner;
    StudioUi ui;
    RuntimeChecks(StudioAiChecks test){this.test=test;context=test.getTargetContext();}
    void report(String s){
        Bundle status=new Bundle();
        status.putString("runtime",s);
        test.sendStatus(1,status);
    }
    String asset(String name)throws Exception{
        try(var in=test.getContext().getAssets().open(name)){return new String(in.readAllBytes(),UTF_8);}
    }
    static Project consoleModel(Context context,String key)throws Exception{
        var sample=Project.sample(context,"ondevice/gltf",key);
        return new Project(key,"cpp",Map.of("model.hpp",sample.files.get("model.hpp"),
            "balloon.hpp",sample.files.get("balloon.hpp"),"main.cpp","""
            #include "model.hpp"
            int main(){return balloon::build().empty();}
            """)).check();
    }
    void run(String mode)throws Exception{
        check(android.os.Build.SUPPORTED_ABIS[0].equals("x86_64")||
            mode.equals("runtime-xr")&&headsetPreview(context)&&!new ChatGptAuth(context).signedIn(),
            "use test emulator or isolated signed-out XR preview");
        if(mode.equals("runtime-recovery")){recovery();return;}
        a=(StudioActivity)test.startActivitySync(new Intent(context,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        runner=(DeviceRunner)field(a,"deviceRunner");
        ui=(StudioUi)field(a,"ui");
        try{
            test.awaitUi(a::foreground,"foreground");
            report("XR "+ui.xrAvailable+" Spatial "+ui.spatialAvailable);
            if(mode.equals("runtime-handoff")){handoff();return;}
            if(mode.equals("runtime-journey")||mode.equals("runtime-external")){journey(mode.equals("runtime-external"));return;}
            if(mode.equals("runtime-incremental")||mode.equals("runtime-restart")){
                incremental(mode.equals("runtime-restart"));return;
            }
            if(mode.equals("runtime-large")){large();return;}
            if(mode.equals("runtime-archive")){
                Project fixture=treeChecks(Project.sample(context,"ondevice/cube","Cube"));
                Project archive=LargeProjectChecks.run(context,fixture,24);
                checkExecution(GitChecks.roundTrip(context,archive),false,0);
                check(ui.console.getText().toString().contains("TREE answer=42 GLB=glTF bytes=48 sum=3067"),"archive output");
                return;
            }
            if(mode.equals("runtime-reuse")){reuse();return;}
            if(mode.equals("runtime-rename")){new LibraryChecks(this).renameRecovery();return;}
            if(mode.equals("runtime-library")){new LibraryChecks(this).run();return;}
            if(mode.equals("runtime-web-libraries")){WebProjectChecks.offline(this);return;}
            if(mode.equals("runtime-permissions")){
                String source="""
                    #include <studio_files.hpp>
                    #include <studio_permissions.hpp>
                    #include <aaudio/AAudio.h>
                    #include <camera/NdkCameraManager.h>
                    #include <android/native_window.h>
                    #include <cstdio>
                    using namespace studio;
                    """;
                execute(new Project("PermissionConsole","cpp",Map.of("main.cpp",source+"""
                    int main(){
                        studio::files::write_text(studio::files::output("probe.txt"),"console");
                        return check_permission(permission::camera)!=ENOTSUP ||
                            request_permission(permission::microphone)!=ENOTSUP;
                    }
                    """)),false,0);
                execute(new Project("PermissionWindow","cpp",Map.of("main.cpp",source+"""
                    extern "C" int studio_main(ANativeWindow*){
                        studio::files::write_text(studio::files::output("probe.txt"),"graphics");
                        int mic=check_permission(permission::microphone),camera=check_permission(permission::camera);
                        printf("mic=%d camera=%d\\n",mic,camera);
                        ACameraManager_delete(ACameraManager_create());
                        AAudioStreamBuilder* builder=nullptr;
                        if(AAudio_createStreamBuilder(&builder)==AAUDIO_OK) AAudioStreamBuilder_delete(builder);
                        return (mic && mic!=EACCES)||(camera && camera!=EACCES)||
                            request_permission(permission::microphone)!=EPERM||
                            request_permission(permission::camera)!=EPERM||
                            request_permission(permission::android_hand_tracking)!=EPERM||
                            request_permission(permission::pico_hand_tracking)!=EPERM||
                            check_permission(static_cast<permission>(99))!=EINVAL;
                    }
                    """)),false,0);
                return;
            }
            if(mode.equals("runtime-documents")){
                DocumentChecks.run(this);
                consolePicker();
                var code="""
                    #include <studio_files.hpp>
                    namespace f=studio::files;
                    int main(){
                        auto out=f::output("result.txt");
                        f::write_text(out,"tested");
                        if(f::pick_file().error!=EACCES || f::pick_files().error!=EACCES ||
                           f::pick_folder().error!=EACCES || f::save_file(out).error!=EACCES ||
                           f::save_folder(f::output()).error!=EACCES)return 2;
                        puts("no picker on automated runs");
                        return 0;
                    }
                    """;
                var p=new Project("EmptyInput-"+System.currentTimeMillis(),"cpp",Map.of("main.cpp",code));
                var output=execute(p,false,0);
                check(new String(Files.readAllBytes(output.resolve("result.txt")),UTF_8).equals("tested"),"automated output");
                return;
            }
            if(mode.equals("runtime-balloon")){balloon();return;}
            if(mode.equals("runtime-panel")){
                var p=consoleModel(context,"Panel"+System.currentTimeMillis());
                var in=Files.createDirectories(RunFiles.base(context,p).resolve("input"));
                Files.write(in.resolve("plain.txt"),"ready".getBytes(UTF_8));
                Project[] old=new Project[1];
                try{
                    test.runOnMainSync(()->{old[0]=a.current().copy();a.loadDraft(p);a.runCurrent();});
                    test.press("信任并读取");
                    test.awaitUi(()->!runner.active()&&a.report().has("exitCode"),"manual run");
                    check(ui.console.getText().toString().contains("round-trip OK"),ui.console.getText().toString());
                    test.press("文件输入输出");
                    test.press("输出 · 保存");
                    try(var runs=Files.list(RunFiles.base(context,p).resolve("runs"))){
                        test.press(runs.findFirst().orElseThrow().getFileName().toString());
                    }
                    test.press("Balloon.glb");
                    test.press("保存文件到");
                    test.awaitUi(()->!a.foreground(),"picker");
                    // DocumentsUI may dismiss the keyboard or navigate up before closing.
                    for(int n=0;n<12&&!a.foreground();n++){
                        Thread.sleep(550);
                        var root=test.getUiAutomation().getRootInActiveWindow();
                        if(root!=null&&String.valueOf(root.getPackageName()).endsWith("documentsui"))
                            test.getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
                    }
                    test.awaitUi(a::foreground,"cancel");
                    check(field(a.runFiles,"pending")==null,"pending picker");
                }finally{test.runOnMainSync(()->{if(old[0]!=null){a.loadDraft(old[0]);a.persist();}});}
                return;
            }
            if(mode.equals("runtime-spatial")){
                check(!ui.spatialAvailable,"requires a device without PICO Spatial");
                var p=Project.sample(context,"ondevice/spatial","RuntimeSpatial");
                p.files.put("main.cpp","#include <studio_files.hpp>\n"+p.files.get("main.cpp").replace("if (!host) {",
                        "if (!host) {studio::files::write_text(studio::files::output(\"fallback.txt\"),\"skipped\");"));
                var dir=execute(p,false,0);
                check(new String(Files.readAllBytes(dir.resolve("fallback.txt")),UTF_8).equals("skipped"),"Spatial fallback");
                // Test the service + file descriptors without claiming a Spatial runtime.
                var available=StudioUi.class.getDeclaredField("spatialAvailable");
                available.setAccessible(true);
                available.setBoolean(ui,true);
                var service=new Project("RuntimeService","cpp",Map.of("main.cpp","""
                    #include <studio_spatial.hpp>
                    #include <studio_files.hpp>
                    extern "C" int studio_spatial_main(const StudioSpatialContext* context){
                        if(!context)return 2;
                        studio::files::write_text(studio::files::output("service.txt"),"bound");
                        return 0;
                    }
                    """));
                check(Files.size(execute(service,false,0).resolve("service.txt"))==5,"Spatial service");
                return;
            }
            if(mode.equals("runtime-stop")){
                var p=new Project("Stop"+System.currentTimeMillis(),"cpp",Map.of("main.cpp","""
                    #include <studio_files.hpp>
                    #include <cstdio>
                    int main(){
                        studio::files::write_text(studio::files::temp("transient"),"test");
                        studio::files::write_text(studio::files::output("partial"),"abc");
                        puts("ready to stop");fflush(stdout);
                        for(;;)usleep(10000);
                    }
                    """));
                test.runOnMainSync(()->{a.clearLog();runner.start(p,"",r->{});});
                test.awaitUi(()->ui.console.getText().toString().contains("ready to stop"),"stop");
                test.runOnMainSync(runner::stop);
                try(var runs=Files.list(RunFiles.base(context,p).resolve("runs"))){
                    var run=runs.findFirst().orElseThrow();
                    test.awaitUi(()->!Files.exists(context.getCacheDir().toPath().resolve("runtime").resolve(run.getFileName())),"temp");
                    check(!Files.exists(run.resolve("complete"))&&Files.size(run.resolve("output/partial"))==3,"stop marker");
                }
                return;
            }
            if(mode.equals("runtime-files")){
                var hits=SdkHeaders.query(context.getAssets(),Protocol.obj("action","sdk_search","path","studio_files.hpp","text","open_fd("));
                check(hits.getJSONArray("matches").length()>0,"File SDK header");
                Path out=execute(new Project("Raw","cpp",Map.of("main.cpp",asset("files.cpp"))),false,0);
                check(Arrays.equals(Files.readAllBytes(out.resolve("data.raw")),new byte[]{97,0,98,-1}),"bytes");
                check(Files.isDirectory(out.resolve("目录/empty")),"empty");
                var io=new RunDocuments(context.getContentResolver());
                var uri=ShareProvider.create(a,"data.raw",s->io.share(out.resolve("data.raw"),s));
                try(var in=context.getContentResolver().openInputStream(uri)){
                    check(Arrays.equals(in.readAllBytes(),Files.readAllBytes(out.resolve("data.raw"))),"share raw");
                }
                try{context.getContentResolver().openOutputStream(uri);throw new AssertionError("write share");}
                catch(FileNotFoundException expected){}
                var zip=new ByteArrayOutputStream();
                io.share(out.resolve("目录"),zip);
                try(var in=new java.util.zip.ZipInputStream(new ByteArrayInputStream(zip.toByteArray()))){
                    var names=new HashSet<String>();
                    for(var e=in.getNextEntry();e!=null;e=in.getNextEntry())names.add(e.getName());
                    check(names.equals(Set.of("empty/","📊.csv")),"zip");
                }
                check(new String(Files.readAllBytes(out.resolve("目录/📊.csv")),UTF_8).equals("a,b\r\n1,2\r\n"),"CSV");
                return;
            }
            if(mode.equals("runtime-export")){
                var tree=selectFolder();
                for(String project:ui.xrAvailable?List.of("RuntimeXR"):List.of("RuntimeCPU","RuntimeGPU","Raw")){
                    var base=RunFiles.base(context,new Project(project,"cpp",Map.of()));
                    try(var runs=Files.list(base.resolve("runs"))){
                        Path dir=runs.max(Comparator.naturalOrder()).orElseThrow().resolve("output");
                        String key=project+"-"+System.currentTimeMillis();
                        new RunDocuments(context.getContentResolver()).saveTree(dir,tree,key);
                        var uri=buildDocumentUriUsingTree(tree,getTreeDocumentId(tree)+"/"+key);
                        var copy=new RunDocuments(context.getContentResolver()).importDocument(
                                RunFiles.base(context,new Project(key,"cpp",Map.of())),uri,true);
                        try(var files=Files.walk(dir)){
                            for(Path p:(Iterable<Path>)files::iterator){
                                Path dst=copy.resolve(dir.relativize(p));
                                if(Files.isDirectory(p)){check(Files.isDirectory(dst),"folder");continue;}
                                try(var src=Files.newInputStream(p);var target=Files.newInputStream(dst)){
                                    while(true){
                                        byte[] chunk=src.readNBytes(65536);
                                        check(Arrays.equals(chunk,target.readNBytes(65536)),"raw bytes");
                                        if(chunk.length==0)break;
                                    }
                                }
                                report(key+"/"+p.getFileName()+" identical "+Files.size(dst));
                            }
                        }
                    }
                }
                return;
            }
            if(mode.equals("runtime-saf")){saf();return;}
            if(mode.equals("runtime-xr")){
                Project xr=stereoProject();
                check(ui.xrAvailable,"no XR runtime");
                test.runOnMainSync(()->{
                    a.clearLog();
                    ui.showProject(xr,0);ui.setCollapsed(false);
                    runner.start(xr,"",r->{});
                });
                test.awaitUi(()->runner.running()||!runner.active(),"preview");
                report(ui.console.getText().toString());
                check(runner.running(),"preview");
                test.runOnMainSync(runner::enterXr);
                for(int i=0;i<220&&!ui.console.getText().toString().contains("SBS complete");i++)Thread.sleep(100);
                Thread.sleep(1500);
                String log=ui.console.getText().toString();
                report(log);
                check(log.contains("xrEndFrame=0 stereo=")&&log.contains("SBS complete")&&log.contains("xrEndFrame OK after recording"),"no stereo");
                try(var runs=Files.list(RunFiles.base(context,xr).resolve("runs"))){
                    Path out=runs.max(Comparator.naturalOrder()).orElseThrow().resolve("output");
                    var png=BitmapFactory.decodeFile(out.resolve("frame.png").toString());
                    stereoCheck(png,null);
                    video(out.resolve("stereo.mp4"),true);
                }
                return;
            }
            check(mode.equals("runtime-gpu")||mode.equals("runtime-cpu"),"unknown exercise");
            boolean gpu=mode.equals("runtime-gpu");
            Project p=new Project(gpu?"RuntimeGPU":"RuntimeCPU","cpp",
                Map.of("main.cpp",asset(gpu?"gpu.cpp":"cpu.cpp"),"video.hpp",asset("video.hpp")));
            if(!gpu)p.files.put("intra.hpp",asset("intra.hpp"));
            if(gpu)p.files.put("picture.hpp",asset("picture.hpp"));
            if(gpu)p.files.put("frame.comp",asset("frame.comp"));
            Path out=execute(p,false,0);
            if(gpu){
                var png=BitmapFactory.decodeFile(out.resolve("frame.png").toString());
                check(png!=null&&png.getWidth()==320&&png.getHeight()==192&&bright(png,160,10)&&!bright(png,160,96),"PNG frame");
                png.recycle();
            }else{
                byte[] wav=Files.readAllBytes(out.resolve("tone.wav"));
                check(wav.length==32044&&new String(wav,0,4,UTF_8).equals("RIFF")&&wav[46]!=0,"PCM WAV");
            }
            video(out.resolve(gpu?"vulkan.mp4":"cpu.mp4"),gpu);
        }finally{test.runOnMainSync(()->{runner.stop();a.finish();});}
    }
    private void consolePicker()throws Exception{
        var old=a.current().copy();
        var p=new Project("ConsolePicker-"+System.currentTimeMillis(),"cpp",Map.of("main.cpp","""
            #include <studio_files.hpp>
            int main(){
                namespace f=studio::files;
                auto result=f::pick_file("image/png");
                if(!result.cancelled())return 1;
                f::write_text(f::output("after.txt"),"resumed");
                return 0;
            }
            """)).check();
        var results=new ArrayBlockingQueue<JSONObject>(1);
        try{
            test.runOnMainSync(()->{
                a.loadDraft(p);
                runner.start(p,"",false,true,results::offer);
            });
            test.awaitUi(()->!a.foreground()||!runner.active(),"console picker");
            check(!a.foreground(),ui.console.getText().toString());
            Thread.sleep(700);
            for(int i=0;i<4&&!a.foreground();i++){
                test.getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
                Thread.sleep(500);
            }
            test.awaitUi(()->a.foreground()&&!runner.active(),"console resume");
            check(results.element().optInt("exitCode",-1)==0&&ui.console.getText().toString().contains("isolated uid="),
                ui.console.getText().toString());
            try(var runs=Files.list(RunFiles.base(context,p).resolve("runs"))){
                var out=runs.findFirst().orElseThrow().resolve("output/after.txt");
                check(new String(Files.readAllBytes(out),UTF_8).equals("resumed"),"console result");
            }
            report("isolated console picked PNG dialog, cancelled and continued writing OK");
        }finally{test.runOnMainSync(()->{runner.stop();a.loadDraft(old);a.persist();});}
    }
    private void balloon()throws Exception{
        var p=Project.sample(context,"ondevice/gltf","Balloon-"+System.currentTimeMillis()).check();
        var old=a.current().copy();
        var automation=test.getUiAutomation();
        try{
            automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0);
            test.awaitUi(()->a.foreground()&&!ui.wide&&a.hasWindowFocus(),"portrait");
            test.runOnMainSync(a::samples);
            test.uiScreen("featured");
            test.runOnMainSync(()->{
                var tags=new Tags(a,ui,"examples");
                check(tags.display("ondevice/glb").contains("#glTF")&&tags.display("ondevice/gltf").contains("#glTF"),
                    "glTF tag");
            });
            test.runOnMainSync(()->{
                a.loadDraft(p);
                ui.setCollapsed(false);
                runner.start(p,"",false,true,r->{});
            });
            test.awaitUi(()->!runner.active()||ui.console.getText().toString().contains("frame=1"),"glTF preview");
            report(ui.console.getText().toString());
            check(runner.running(),"no Vulkan preview");
            test.uiScreen("balloon");
            var frame=test.screenCopy(a,false);
            check(frame!=null,"missing frame");
            int w=frame.getWidth(),h=frame.getHeight();
            try(var out=context.openFileOutput("test-balloon.png",Context.MODE_PRIVATE)){
                frame.compress(Bitmap.CompressFormat.PNG,100,out);
            }
            frame.recycle();
            Path output;
            try(var runs=Files.list(RunFiles.base(context,p).resolve("runs"))){
                output=runs.findFirst().orElseThrow().resolve("output");
            }
            for(String name:List.of("Balloon.glb","Balloon.gltf","scene/Balloon.gltf","scene/data/mesh.bin")){
                Path src=output.resolve(name);
                check(Files.size(src)>512,"missing export "+name);
                Files.copy(src,context.getCacheDir().toPath().resolve("test-"+name.replace('/','-')),StandardCopyOption.REPLACE_EXISTING);
            }
            float d=Math.min(46*context.getResources().getDisplayMetrics().density,Math.min(.158f*w,.153f*h));
            for(int sign:new int[]{-1,1}){
                var sent=new ArrayBlockingQueue<Boolean>(1);
                var tap=Protocol.obj("x",Math.round(500+sign*1470*d/w),"y",Math.round(1000-800*d/h),"durationMs",110);
                test.runOnMainSync(()->runner.gesture(this,tap,()->true,sent::offer));
                check(Boolean.TRUE.equals(sent.poll(3,java.util.concurrent.TimeUnit.SECONDS)),"button tap");
                String name=sign<0?"Balloon.glb":"Balloon.gltf";
                test.awaitUi(()->!a.foreground()||ui.console.getText().toString().contains("export failed"),"save picker");
                check(!a.foreground()&&ui.console.getText().toString().contains("export request output/"+name),ui.console.getText().toString());
                Thread.sleep(900);
                // Back out, never submit a real document selection.
                for(int i=0;i<4&&!a.foreground();i++){
                    automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
                    Thread.sleep(500);
                }
                test.awaitUi(()->a.foreground()&&a.hasWindowFocus()&&!runner.paused(),"resume after cancel");
                test.awaitUi(()->ui.console.getText().toString().split("export cancelled",-1).length>=(sign<0?2:3),"cancel");
            }
            automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90);
            test.awaitUi(()->ui.wide&&runner.hasFrame(),"wide");
            Thread.sleep(800);
            test.uiScreen("balloon-wide");
            report(ui.console.getText().toString());
        }finally{
            automation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE);
            test.runOnMainSync(()->{runner.stop();a.loadDraft(old);a.persist();});
        }
    }
    private void large()throws Exception{
        var dir=Files.createTempDirectory(context.getCacheDir().toPath(),"many-files-");
        var isolated=new ContextWrapper(context){
            @Override public File getFileStreamPath(String name){return dir.resolve(name).toFile();}
        };
        try{
            report("capacity "+Project.capacity());
            var files=new LinkedHashMap<String,String>();
            files.put("main.cpp","#include \"src4100/v.hpp\"\n#include <cstdio>\nint main(){puts(TITLE);}");
            for(int i=0;i<=4100;i++)files.put("src"+i+"/v.hpp","#define TITLE \"large-project-ok\"");
            var p=new Project("Many files","cpp",files).check();
            p.save(isolated);
            var saved=Project.load(isolated,p.key());
            check(saved!=null&&p.sameContents(saved),"large save/load");
            p.checkSaveTarget(isolated,saved);
            var unpacked=Project.read(p.archive());
            check(unpacked.sameContents(p),"large ZIP round trip");
            if(Project.SOURCE_LIMIT>16*1024*1024){
                var text=new Project("Many text files","cpp",Map.of("main.cpp","int main(){}"));
                String chunk="a".repeat(65536);
                for(int i=0;i<=256;i++)text.files.put("notes/"+i+".md",chunk);
                text.check();
                check(text.sourceBudget("main.cpp")>0,"large source budget");
            }
            test.runOnMainSync(()->{
                a.codePage();
                ui.explorer.bind(unpacked);
                if(!ui.explorer.visible())ui.explorer.toggle();
                ui.explorer.tree(true);
            });
            var list=(android.widget.ListView)field(ui.explorer,"scroll");
            test.awaitUi(()->list.getCount()==8203&&list.getChildCount()>0&&list.getChildCount()<100,"virtual file tree");
            test.runOnMainSync(()->list.setSelection(8202));
            test.awaitUi(()->list.getLastVisiblePosition()==8202,"large tree scroll");
            test.runOnMainSync(()->{ui.explorer.close();ui.explorer.bind(a.current());});
            var results=new ArrayBlockingQueue<JSONObject>(1);
            test.runOnMainSync(()->runner.start(unpacked,"",results::offer));
            test.awaitUi(()->!runner.active(),"large build");
            String log=ui.console.getText().toString();
            check(results.element().optInt("exitCode",-1)==0&&log.contains("large-project-ok"),log);
            report("4102 files + 4101 directories · ZIP, save, scroll, compile and run");
            var assets=new Project("Small assets","cpp",Map.of("main.cpp","int main(){}"));
            String asset=Base64.getEncoder().encodeToString(new byte[ProjectStorage.INLINE]);
            int end=(int)(ProjectStorage.INLINE_BUDGET/ProjectStorage.INLINE);
            for(int i=0;i<=end;i++)assets.files.put("a"+i+".bin",asset);
            assets.save(isolated);
            String last=assets.files.get("a"+end+".bin");
            check(ProjectStorage.reference(last)&&!ProjectStorage.reference(assets.files.get("a0.bin")),"small asset budget");
            try(InputStream input=ProjectStorage.open(last)){
                check(Arrays.equals(input.readAllBytes(),new byte[ProjectStorage.INLINE]),"spilled bytes");
            }
            check(assets.sameContents(Project.load(isolated,assets.key())),"small asset reload");
            check(assets.sameContents(Project.read(assets.archive())),"small asset ZIP");
            report("small assets recovered from disk");
        }finally{RunFiles.erase(dir);}
    }
    private void incremental(boolean restart)throws Exception{
        var files=new LinkedHashMap<String,String>();
        files.put("main.cpp","#include <cstdio>\nint value(); int main(){printf(\"incremental=%d\\n\",value());}");
        files.put("src/sub dir/impl.cpp","#include \"outer.hpp\"\nint value(){return NUMBER;}");
        files.put("src/sub dir/outer.hpp","#include \"inner.hpp\"");
        String header="src/sub dir/inner.hpp";
        files.put(header,"#define NUMBER 17");
        var p=new Project("Persistent compiler test","cpp",files).check();
        report("Studio PID="+android.os.Process.myPid());
        if(restart){compileRun(p,false,0,0,true,17);return;}
        for(boolean external:new boolean[]{false,true}){
            var schema=StudioActions.catalog(external).getJSONObject("run").getJSONObject("properties");
            check(schema.has("rebuild")&&schema.has("waitMs")!=external,"rebuild discovery");
        }
        check(StudioActions.parse("{\"action\":\"run\",\"rebuild\":1}").getInt("rebuild")==1,"rebuild option");
        try{StudioActions.parse("{\"action\":\"run\",\"rebuild\":2}");throw new AssertionError("rebuild range");}
        catch(IOException expected){}
        compileRun(p,true,2,0,false,17);
        p.files.put(header,"#define NUMBER 42");
        compileRun(p,false,1,1,false,42);
        p.files.put("main.cpp",files.get("main.cpp")+"\n// isolated source edit");
        compileRun(p,false,1,1,false,42);
        p.files.put("src/sub dir/outer.hpp","#include \"missing.hpp\"");
        var attempt=new LocalClang(context);
        try{attempt.build(p,s->{});throw new AssertionError("missing header ran stale code");}
        catch(IOException expected){check(expected.getMessage().contains("Clang"),expected.toString());}
        p.files.putAll(files);
        compileRun(p,false,2,0,false,17);
        compileRun(p,false,0,0,true,17);
        compileRun(p,true,2,0,false,17);
        Path cache=context.getCacheDir().toPath().resolve("build-"+Protocol.hash(p.name)+"-"+LocalClang.targetAbi());
        Files.write(cache.resolve("u-"+Protocol.hash("main.cpp")),new byte[16]);
        p.files.put(header,"#define NUMBER 42");
        compileRun(p,false,2,0,false,42);
        Files.write(cache.resolve("index"),new byte[64]);
        p.files.putAll(files);
        compileRun(p,false,2,0,false,17);
    }
    private void compileRun(Project project,boolean force,int built,int cached,boolean hit,int output)throws Exception{
        var results=new ArrayBlockingQueue<JSONObject>(1);
        test.runOnMainSync(()->{a.clearLog();ui.showProject(project,0);
            runner.start(project.copy(),"",false,false,force,results::offer);});
        test.awaitUi(()->!runner.active(),"incremental execution");
        var result=results.element();
        String log=ui.console.getText().toString();
        report(result.toString());
        check(result.getBoolean("buildReused")==hit&&result.getInt("compiledUnits")==built&&
            result.getInt("reusedUnits")==cached&&result.getInt("exitCode")==0&&
            log.contains("incremental="+output)&&log.contains("isolated uid="),log);
    }
    private void reuse()throws Exception{
        var data=new byte[70001];
        data[70000]=8;
        var p=new Project("Local reuse "+System.currentTimeMillis(),"cpp",Map.of(
            "data.bin",Base64.getEncoder().encodeToString(data),"value.hpp","#define V 1",
            "main.cpp","""
                #include <cstdio>
                #include <studio_assets.hpp>
                #include "value.hpp"
                int main(){
                    static int count;
                    printf("reuse-check %c %d %d %d\\n",getchar(),V,studio::data_bin[70000],++count);
                    return 0;
                }
                """));
        launch(p,"A",false,"A 1 8 1");
        launch(p,"B",true,"B 1 8 1");
        p.files.put(ApkManifest.FILE,"{}");
        launch(p,"C",true,"C 1 8 1");
        p.files.put("value.hpp","#define V 2");
        launch(p,"D",false,"D 2 8 1");
        data[70000]=9;
        p.files.put("data.bin",Base64.getEncoder().encodeToString(data));
        launch(p,"E",false,"E 2 9 1");
        Path dir=context.getFilesDir().toPath().resolve("native-build");
        Files.delete(dir.resolve(NativeAssets.PACK));
        launch(p,"F",false,"F 2 9 1");
        Files.delete(dir.resolve("libstudio_user.so"));
        Files.write(dir.resolve("libstudio_user.so"),new byte[16]);
        launch(p,"G",false,"G 2 9 1");
        String code=p.source();
        p.files.put("main.cpp","#error REUSE_BAD_BUILD");
        launch(p,"H",false,null);
        p.files.put("main.cpp",code);
        launch(p,"I",false,"I 2 9 1");
        launch(p,"J",true,"J 2 9 1");
    }
    private void launch(Project p,String input,boolean reuse,String line)throws Exception{
        var results=new ArrayBlockingQueue<JSONObject>(1);
        p.check();
        test.runOnMainSync(()->{a.clearLog();ui.showProject(p,0);runner.start(p.copy(),input,results::offer);});
        test.awaitUi(()->!runner.active(),"reuse "+input);
        var result=results.element();
        String log=ui.console.getText().toString();
        report(input+" "+result);
        check(result.getBoolean("buildReused")==reuse&&!log.contains("Clang lifecycle")==reuse,log);
        if(line==null)check("error".equals(result.getString("status"))&&log.contains("REUSE_BAD_BUILD")
            &&!log.contains("isolated uid="),log);
        else check(result.getInt("exitCode")==0&&log.contains("reuse-check "+line)&&log.contains("isolated uid="),log);
    }
    private void recovery()throws Exception{
        Path cache=context.getCacheDir().toPath(),runtime=Files.createDirectories(cache.resolve("runtime"));
        Path keep=Files.createTempDirectory(cache,"terminal-other-");
        Path stale=Files.createDirectory(runtime.resolve("20010101-000000-"+UUID.randomUUID().toString().substring(0,8)+"-selection"));
        Path shell=Files.createTempDirectory(cache,"terminal-");
        try{
            Files.write(keep.resolve("saved"),"keep".getBytes(UTF_8));
            for(Path dir:List.of(stale,shell)){
                Files.write(dir.resolve("private"),"scratch".getBytes(UTF_8));
                Files.createSymbolicLink(dir.resolve("link"),keep);
            }
            a=(StudioActivity)test.startActivitySync(new Intent(context,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            test.awaitUi(()->a.foreground()&&!Files.exists(stale)&&!Files.exists(shell),"abandoned scratch cleanup");
            Files.createDirectory(stale);Files.createDirectory(shell);
            RunFiles.recoverCache(context);AndroidShell.recoverCache(a);
            check(Files.isDirectory(stale)&&Files.isDirectory(shell)&&new String(Files.readAllBytes(keep.resolve("saved")),UTF_8).equals("keep"),
                "recreation removed live data or followed symlink");
            report("cold cleanup, symlink target kept, second activity skipped");
        }finally{
            if(a!=null)test.runOnMainSync(a::finish);
            for(Path path:List.of(stale,shell,keep))RunFiles.erase(path);
        }
    }
    // Synthetic provider, real workspace, compiler and viewport. No model credentials or user grants.
    private void journey(boolean external)throws Exception{
        String id=UUID.randomUUID().toString().substring(0,8),tag="飞船"+id;
        String path="shaders/main.frag",paint="0.20,0.35,0.62",marker="// hand edit during task";
        Project ship=Project.sample(context,"ondevice/glb","ShipA"+id).check();
        Project target=Project.sample(context,"ondevice/cube","CubeB"+id).check();
        var tags=new Tags(a,ui,"projects");
        check(!tags.labels().contains(tag)&&!context.getFileStreamPath(target.key()).exists()
            &&!context.getFileStreamPath(ship.key()).exists(),"fixture exists");
        Project[] old=new Project[1],merged=new Project[1];
        class Script implements ProviderChecks.Reply{
            volatile Throwable failure;
            volatile int step;
            String goal,light,firstRun;
            void capture(JSONObject result,Bitmap frame,String role)throws Exception{
                String run=result.getString("run");
                check((external||result.optBoolean("imageAttached")&&result.optBoolean("stoppedAfterSample"))&&
                    frame!=null&&!run.isBlank()&&!run.equals(firstRun),"missing or stale frame "+role);
                int diff=0;
                for(int x=1;x<frame.getWidth();x+=8)for(int y=1;y<frame.getHeight();y+=8)
                    if(frame.getPixel(x,y)!=frame.getPixel(0,0))diff++;
                check(diff>100,"blank frame "+role);
                if(firstRun==null)firstRun=run;
                try(var out=new FileOutputStream(new File(context.getCacheDir(),(external?"external-":"journey-")+role+".png"))){
                    check(frame.compress(Bitmap.CompressFormat.PNG,100,out),"write frame");
                }
                report(role+" run="+run+" "+frame.getWidth()+"x"+frame.getHeight()+" sampled pixels changed="+diff);
            }
            public String respond(JSONObject result,Bitmap frame)throws Exception{
                try{
                    if(result.has("error")||result.optBoolean("isError"))throw new IOException(result.toString());
                    return switch(step++){
                        case 0 -> Protocol.obj("action","state").toString();
                        case 1 -> {
                            goal=result.getString("name");
                            check(goal.equals(target.name),"wrong starting project");
                            test.runOnMainSync(()->ui.editor.getText().append("\n"+marker+"\n"));
                            yield Protocol.obj("action","projects","text",tag).toString();
                        }
                        case 2 -> {
                            var found=result.getJSONArray("projects");
                            check(found.length()==1&&found.getString(0).equals(ship.name),"ambiguous tag");
                            yield Protocol.obj("action","open","name",found.getString(0)).toString();
                        }
                        case 3 -> Protocol.obj("action","state").toString();
                        case 4 -> {
                            check(ship.name.equals(result.getString("name"))&&goal.equals(result.getString("returnProject")),"wrong reference");
                            yield Protocol.obj("action","run","capture",1,"waitMs",1800).toString();
                        }
                        case 5 -> {
                            capture(result,frame,"A");
                            yield Protocol.obj("action","read","path","mesh.frag").toString();
                        }
                        case 6 -> {
                            String src=result.getString("text");
                            int start=src.indexOf("vec3 sun=");
                            light=src.substring(start,src.indexOf(';',start)+1).replace("sun","light");
                            yield Protocol.obj("action","open","name",goal).toString();
                        }
                        case 7 -> {
                            check(result.optBoolean("draftRestored"),"no return receipt");
                            yield Protocol.obj("action","read","path",path).toString();
                        }
                        case 8 -> {
                            String src=result.getString("text");
                            check(src.contains(paint)&&src.contains(marker),"hand edits lost");
                            yield Protocol.obj("action","edit","path",path,"old","vec3 light = normalize(vec3(-0.45, 0.82, 0.55));","text",light).toString();
                        }
                        case 9 -> Protocol.obj("action","run","capture",1,"waitMs",1800).toString();
                        case 10 -> {
                            capture(result,frame,"B");
                            yield Protocol.obj("action","done","message","已验证光照").toString();
                        }
                        case 11 -> Protocol.obj("action","read","path",path).toString();
                        case 12 -> {
                            check(result.getString("text").contains(light),"wrong follow-up project");
                            yield Protocol.obj("action","edit","path",path,"old","diffuse * 0.85","text","diffuse * 0.60").toString();
                        }
                        case 13 -> Protocol.obj("action","done","message","已调暗").toString();
                        default -> throw new AssertionError("unexpected step");
                    };
                }catch(Throwable error){failure=error;throw new IOException("journey "+step,error);}
            }
        }
        var script=new Script();
        try{
            ship.store(context,ship.key());target.store(context,target.key());
            tags.operate(ship.key(),"add",tag,"");
            test.runOnMainSync(()->{
                old[0]=a.current().copy();
                a.loadDraft(target.copy());a.codePage();a.select(path);
                int i=ui.editor.getText().toString().indexOf("0.08,0.25,0.52");
                ui.editor.getText().replace(i,i+paint.length(),paint);
                check(a.unsaved()&&Project.load(a,target.key()).sameContents(target),"expected unsaved B");
                if(!external)ProviderChecks.begin(a,"看看标签为"+tag+"的工程，运行截图，参考里面的光照代码加到现在这个工程再运行截图。",
                    new StudioOperator.Grant(false),script,null);
            });
            if(external)externalSteps(script);
            test.awaitUi(()->!a.operator.active(),"reference trip");
            if(script.failure!=null)throw new AssertionError(script.failure);
            test.runOnMainSync(()->{
                check(script.step==11&&target.name.equals(a.projectName()),"incomplete trip "+script.step);
                merged[0]=a.current().copy();
                String shader=merged[0].files.get(path);
                check(shader.contains(paint)&&shader.contains(marker)&&shader.contains(script.light),"incomplete merge");
                if(!external)ProviderChecks.begin(a,"光照再暗一点",new StudioOperator.Grant(false),script,null);
            });
            if(external)externalSteps(script);
            test.awaitUi(()->!a.operator.active(),"follow-up");
            if(script.failure!=null)throw new AssertionError(script.failure);
            test.runOnMainSync(()->{
                check(script.step==14&&target.name.equals(a.projectName())&&a.current().files.get(path).contains("diffuse * 0.60")
                    &&a.operator.canUndo(),"follow-up lost");
                a.operator.undo();
                check(a.current().sameContents(merged[0])&&target.name.equals(a.projectName()),"undo lost B");
            });
            check(ship.sameContents(Project.load(context,ship.key())),"A changed");
            if(external)check(target.sameContents(Project.load(context,target.key())),"external run overwrote saved B");
            if(!external){
                archiveFixture("reference-A.zip",ship);
                archiveFixture("merged-B.zip",merged[0]);
            }
            report("B unsaved paint + mid-task edit, tag lookup → A light → B merge, follow-up undo OK, A unchanged");
        }finally{
            report("provider steps "+script.step);
            test.runOnMainSync(()->{
                a.operator.interrupt("fixture finished");
                if(old[0]!=null){a.loadDraft(old[0]);a.persist();}
            });
            if(tags.labels().contains(tag))tags.operate(ship.key(),"delete",tag,"");
            context.deleteFile(ship.key());context.deleteFile(target.key());
        }
    }
    // Exercise the external command adapter independently of transport/pairing.
    // A test observer checks the actual viewport separately from the build receipt.
    private void externalSteps(ProviderChecks.Reply script)throws Exception{
        test.runOnMainSync(()->check(a.operator.beginTask("fixture",new StudioOperator.Grant(false),null,List.of()),"external start"));
        JSONObject result=new JSONObject();
        Bitmap frame=null;
        for(int n=0;n<15;n++){
            var command=new JSONObject(script.respond(result,frame));
            if(frame!=null){frame.recycle();frame=null;}
            String action=command.getString("action");
            if(action.equals("run"))command=Protocol.obj("action","run");
            result=externalStep(command);
            if(action.equals("done"))return;
            if(action.equals("run")){
                check(result.optBoolean("startedBuild")&&!result.getBoolean("autoSaved"),"build receipt "+result);
                String run=result.getString("id");
                test.awaitUi(()->runner.running()&&run.equals(runner.previewRunId()),"external launch");
                Thread.sleep(1800);
                var captured=new ArrayBlockingQueue<Optional<Bitmap>>(1);
                test.runOnMainSync(()->{
                    check(run.equals(runner.previewRunId()),"run replaced");
                    a.capture(image->captured.offer(Optional.ofNullable(image)));
                });
                frame=Objects.requireNonNull(captured.poll(8,java.util.concurrent.TimeUnit.SECONDS)).orElseThrow();
                test.runOnMainSync(()->check(run.equals(runner.previewRunId()),"late frame"));
                externalStep(Protocol.obj("action","stop"));
                result.put("run",run);
            }
        }
        throw new AssertionError("missing external finish");
    }
    private JSONObject externalStep(JSONObject command)throws Exception{
        var replies=new ArrayBlockingQueue<JSONObject>(1);
        test.runOnMainSync(()->a.operator.external(command.toString(),new LocalBridge.Reply(){
            public boolean active(){return true;}
            public void json(JSONObject result){replies.offer(result);}
            public void png(Bitmap bitmap){bitmap.recycle();error("unexpected attachment");}
            public void error(String message){json(Protocol.obj("error",message));}
        }));
        var result=replies.poll(12,java.util.concurrent.TimeUnit.SECONDS);
        check(result!=null&&!result.has("error"),"external "+command.optString("action")+" failed "+result);
        return result;
    }
    private Project archiveFixture(String name,Project source)throws Exception{
        Path file=context.getCacheDir().toPath().resolve(name);
        Files.write(file,source.archive());
        var restored=Project.read(Files.readAllBytes(file));
        check(restored.name.equals(source.name)&&restored.sameContents(source),"round trip "+name);
        report(name+" verified "+Files.size(file)+" bytes");
        return restored;
    }
    private void adjust(String prompt,int before,int after)throws Exception{
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        test.runOnMainSync(()->ProviderChecks.begin(a,prompt,new StudioOperator.Grant(false),(result,frame)->{
            if(result.optBoolean("isError"))throw new IOException(result.toString());
            return switch(calls.getAndIncrement()){
                case 0 -> Protocol.obj("action","read","path",Project.ENTRY).toString();
                case 1 -> {
                    check(result.getString("text").contains("height="+before),"stale input");
                    yield Protocol.obj("action","edit","path",Project.ENTRY,"old","height="+before,"text","height="+after).toString();
                }
                case 2 -> Protocol.obj("action","done","message","changed").toString();
                default -> throw new IOException("unexpected extra request");
            };
        },null));
        test.awaitUi(()->!a.operator.active(),"fixture completed");
        test.runOnMainSync(()->check(calls.get()==3&&a.current().source().contains("height="+after),"fixture edit "+calls));
    }
    private void handoff()throws Exception{
        var old=new Project[1];
        var snapshot=new Project[1];
        String source="""
            #include <cstdio>
            #include <studio_files.hpp>
            int main(){
                int height=17, speed=3, color=11;
                char line[80];
                snprintf(line,sizeof(line),"height=%d speed=%d color=%d",height,speed,color);
                puts(line);
                studio::files::write_text(studio::files::output("values.txt"),line);
            }
            """;
        try{
            test.runOnMainSync(()->{
                old[0]=a.current().copy();
                a.loadDraft(new Project("Handoff","cpp",Map.of(Project.ENTRY,"")));
                ui.editor.getText().append(source);
                check(a.current().source().equals(source),"blank editor");
                snapshot[0]=a.current().copy();
            });
            checkExecution(snapshot[0],false,0);
            check(ui.console.getText().toString().contains("height=17 speed=3 color=11"),"first run");
            adjust("调高跳跃，保持速度",17,42);
            test.runOnMainSync(()->{
                a.codePage();a.select(Project.ENTRY);
                int i=ui.editor.getText().toString().indexOf("11");
                ui.editor.getText().replace(i,i+2,"23");
                check(!a.operator.canUndo(),"undo would overwrite manual edit");
                snapshot[0]=a.current().copy();
            });
            adjust("再低一点",42,36);
            test.runOnMainSync(()->{
                check(a.current().source().equals(source.replace("17","36").replace("11","23")),"lost manual edit");
                check(a.operator.canUndo(),"missing rollback");
                a.operator.undo();
                check(a.current().sameContents(snapshot[0]),"rollback lost earlier work");
            });
            Project restored=archiveFixture("handoff.zip",snapshot[0]);
            Path output=execute(restored,false,0);
            check(new String(Files.readAllBytes(output.resolve("values.txt")),UTF_8).equals("height=42 speed=3 color=23"),"output mismatch");
            report("fixture 17 → 42 → 36 → undo 42, speed 3, manual color 23, ZIP rebuilt, values.txt verified");
        }finally{
            test.runOnMainSync(()->{
                a.operator.interrupt("fixture finished");
                if(old[0]!=null){a.loadDraft(old[0]);a.persist();}
            });
        }
    }
    private void checkExecution(Project p,boolean grant,int exit)throws Exception{
        checkExecution(p,grant,exit,"");
    }
    void checkExecution(Project p,boolean grant,int exit,String input)throws Exception{
        var results=new ArrayBlockingQueue<JSONObject>(1);
        p.check();
        test.runOnMainSync(()->{
            a.clearLog();
            ui.showProject(p,0);
            if(p.graphics())ui.setCollapsed(false);
            runner.start(p,input,grant,results::offer);
        });
        test.awaitUi(()->!runner.active(),"runtime");
        String log=ui.console.getText().toString();
        report(log);
        check(results.element().optInt("exitCode",-1)==exit&&log.contains(p.graphics()||ui.spatialAvailable&&p.spatial()?"graphics uid=":"isolated uid="),log);
    }
    Path execute(Project p,boolean grant,int exit)throws Exception{
        checkExecution(p,grant,exit);
        try(var runs=Files.list(RunFiles.base(context,p).resolve("runs"))){
            return runs.max(Comparator.naturalOrder()).orElseThrow().resolve("output");
        }
    }
    void clickPicker(String pattern)throws Exception{
        StringBuilder seen=new StringBuilder();
        for(int i=0;i<90;i++){
            Thread.sleep(200);
            var root=test.getUiAutomation().getRootInActiveWindow();
            if(root==null||!String.valueOf(root.getPackageName()).endsWith("documentsui"))continue;
            var nodes=new ArrayDeque<AccessibilityNodeInfo>();
            nodes.add(root);
            seen.setLength(0);
            while(!nodes.isEmpty()){
                var node=nodes.remove();
                if(node.getText()!=null){
                    seen.append(node.getText()).append(' ');
                    if(node.isEnabled()&&node.isClickable()&&node.getText().toString().matches("(?i)"+pattern)
                            &&node.performAction(AccessibilityNodeInfo.ACTION_CLICK))return;
                }
                for(int j=0;j<node.getChildCount();j++){
                    var child=node.getChild(j);if(child!=null)nodes.add(child);
                }
            }
        }
        throw new AssertionError("picker "+pattern+" "+seen);
    }
    Uri selectFolder()throws Exception{return selectFolder("");}
    Uri selectFolder(String sub)throws Exception{
        // Only on disposable test AVDs, never select a user's folder.
        String auth="com.android.externalstorage.documents",id="primary:Documents/StudioTests"+sub;
        var initial=buildDocumentUri(auth,id);
        var tree=buildTreeDocumentUri(auth,id);
        var intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(EXTRA_INITIAL_URI,initial);
        test.runOnMainSync(()->a.startActivityForResult(intent,95));
        clickPicker("Use this folder|使用此文件夹");
        clickPicker("Allow|允许");
        test.awaitUi(a::foreground,"tree selection");
        check(context.checkUriPermission(tree,android.os.Process.myPid(),android.os.Process.myUid(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0,"tree permission");
        return tree;
    }
    void saf()throws Exception{
        var tree=selectFolder();
        var io=new RunDocuments(context.getContentResolver());
        String key="files-"+System.currentTimeMillis();
        var p=consoleModel(context,key);
        Path src=execute(p,false,0);
        io.saveTree(src,tree,key);
        var doc=buildDocumentUriUsingTree(tree,getTreeDocumentId(tree)+"/"+key);
        Path base=RunFiles.base(context,p);
        var selected=selectFolder("/"+key);
        var target=io.importOne(base,selected,true);
        for(String name:List.of("Balloon.glb","Balloon.gltf","scene/Balloon.gltf","scene/data/mesh.bin"))
            check(Arrays.equals(Files.readAllBytes(target.resolve(name)),Files.readAllBytes(src.resolve(name))),name);
        try{io.importDocument(base,doc,true);throw new AssertionError("conflict");}catch(IOException expected){}
        try{io.saveTree(src,tree,key);throw new AssertionError("overwrite");}catch(IOException expected){}
        Path glb=src.resolve("Balloon.glb");
        String single=key+".glb";
        var create=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,single).putExtra(EXTRA_INITIAL_URI,doc);
        test.runOnMainSync(()->a.startActivityForResult(create,96));
        clickPicker("Save|保存");
        test.awaitUi(a::foreground,"single selection");
        var file=buildDocumentUriUsingTree(tree,getDocumentId(doc)+"/"+single);
        io.save(glb,file);
        io.importOne(base,file,false);
        try{io.save(glb,file);throw new AssertionError("nonempty");}catch(IOException expected){}
        execute(p,true,0);
        check(ui.console.getText().toString().contains("imported=4"),"model reimport");
        execute(p,false,0);
        check(ui.console.getText().toString().contains("imported=0"),"private input");
        io.cancelled=true;
        var other=RunFiles.base(context,new Project(key+"-cancel","cpp",Map.of()));
        try{io.importOne(other,file,false);throw new AssertionError("cancel");}catch(InterruptedIOException expected){}
        check(!Files.exists(other.resolve("input").resolve(single)),"partial import");
        report("SAF "+key+" nested + single, conflicts, cancellation, denied run");
    }
    Project stereoProject()throws Exception{
        Project p=Project.sample(context,"ondevice/openxr","RuntimeXR");
        for(String name:List.of("stereo.hpp","video.hpp","picture.hpp"))p.files.put(name,asset(name));
        // Apply only to the test copy. Leave the sample's preview and frame submission intact.
        // Some emulators report identical poses. Draw a small, eye-specific calibration
        // patch in each application image, before the copy and the XR submission.
        p.files.put("main.frag",p.files.get("main.frag").replace("color=vec4(col,1.);",
            "color=vec4(col,1.); if(uv.x<.1 && uv.y<.08) color=vec4(vec3(c.motion.z),1.);"));
        p.files.put("main.cpp",p.files.get("main.cpp")
            .replace("struct Eye {","#include \"stereo.hpp\"\nstruct Eye {\n    EyeCopy copy;")
            .replace("ci.usageFlags=XR_","ci.usageFlags=XR_SWAPCHAIN_USAGE_TRANSFER_SRC_BIT | XR_")
            .replace("handles,true,d.gpu,hands);","handles,true,d.gpu,hands);\n        copy.init(d,*scene,handles);")
            .replace("bool rotating){","bool rotating,Frame* dst,int side){")
            .replace("scene->draw(index","cam.motion[2]=side==0?1.f:.1f; scene->draw(index")
            .replace("float seconds=sceneSeconds.load();","if(!frames)printf(\"XR view x L=%f R=%f\\n\",views[0].pose.position.x,views[1].pose.position.x); float seconds=sceneSeconds.load();")
            .replace("XR(xrReleaseSwapchainImage","if(dst)copy.read(index,*dst,side);\n        XR(xrReleaseSwapchainImage")
            .replace("Eye eyes[2];","Eye eyes[2]; StereoClip capture;")
            .replace("walk,hands,rotating);","walk,hands,rotating,capture.sample(end.displayTime)?&capture.image:nullptr,i);")
            .replace("++frames;","++frames; capture.submitted(end.displayTime);"));
        return p.check();
    }
    void stereoCheck(Bitmap b,Bitmap previous){
        check(b!=null&&b.getWidth()==320&&b.getHeight()==192,"SBS decode");
        int disparity=0,left=0,right=0;
        for(int y=0;y<192;y++)for(int x=0;x<160;x++){
            if(Math.abs(Color.green(b.getPixel(x,y))-Color.green(b.getPixel(x+160,y)))>8)disparity++;
            if(previous!=null){
                if(Math.abs(Color.green(b.getPixel(x,y))-Color.green(previous.getPixel(x,y)))>8)left++;
                if(Math.abs(Color.green(b.getPixel(x+160,y))-Color.green(previous.getPixel(x+160,y)))>8)right++;
            }
        }
        report("SBS different pixels="+disparity+" motion="+left+"/"+right);
        check(bright(b,6,6)&&!bright(b,166,6),"left/right calibration patches");
        check(disparity>50&&(previous==null||left>50&&right>50),"stereo signal");
    }
    private static boolean bright(Bitmap b,int x,int y){return Color.red(b.getPixel(x,y))>180;}
    void video(Path mp4,boolean gpu)throws Exception{
        MediaExtractor e=new MediaExtractor();
        try{
            e.setDataSource(mp4.toString());
            check(e.getTrackCount()==1,"track count");
            var f=e.getTrackFormat(0);
            check(f.getString("mime").equals("video/avc")&&f.getInteger("width")==320&&f.getInteger("height")==192,"AVC dimensions");
            e.selectTrack(0);
            int count=0;
            do{
                check(e.getSampleSize()>0&&Math.abs(e.getSampleTime()-count*1000000L/12)<1000,"sample "+count);
                count++;
            }while(e.advance());
            report(mp4.getFileName()+" "+f+" samples="+count);
            check(count==24&&Math.abs(f.getLong("durationUs")-2000000L)<100000,"duration");
        }finally{e.release();}
        try(var r=new MediaMetadataRetriever()){
            r.setDataSource(mp4.toString());
            Bitmap prev=null;
            for(int frame:new int[]{0,12,22}){
                Bitmap b=r.getFrameAtTime(frame*1000000L/12,MediaMetadataRetriever.OPTION_CLOSEST);
                check(b!=null,"decode frame "+frame);
                if(mp4.endsWith("stereo.mp4")){
                    stereoCheck(b,prev);prev=b;continue;
                }
                int x=gpu?80:frame*12+18, y=gpu?frame*7+12:80;
                int dx=gpu?x:(x+160)%320,dy=gpu?(y+96)%192:y;
                report("frame "+frame+" signal="+Color.red(b.getPixel(x,y))+" background="+Color.red(b.getPixel(dx,dy)));
                check(bright(b,x,y)&&!bright(b,dx,dy),"motion "+frame);
                b.recycle();
            }
        }
    }
}
