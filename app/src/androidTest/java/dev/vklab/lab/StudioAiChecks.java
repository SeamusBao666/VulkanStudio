package dev.vklab.lab;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.net.Uri;
import java.net.Socket;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Run on a disposable emulator only. Never sign in or access an external provider during checks. */
public final class StudioAiChecks extends Instrumentation {
    private boolean exercise,treeOnly;
    @Override public void onCreate(Bundle extras){
        super.onCreate(extras);
        String mode=extras==null?null:extras.getString("exercise");
        treeOnly="tree".equals(mode);
        exercise=treeOnly||"true".equals(mode);
        start();
    }
    static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
    static void reject(String raw,String ctx)throws Exception{
        try{StudioAi.decode(raw,ctx);throw new AssertionError("unexpected edit");}
        catch(IOException expected){}
    }
    static void deny(Uri callback,String state,String response)throws Exception{
        try(Socket socket=new Socket("127.0.0.1",callback.getPort())){
            socket.setSoTimeout(4000);
            String get="GET /auth/callback?error=access_denied&state="+state+" HTTP/1.1\r\nHost: "+callback.getAuthority()+"\r\n\r\n";
            socket.getOutputStream().write(get.getBytes(UTF_8));
            check(new String(socket.getInputStream().readAllBytes(),UTF_8).startsWith("HTTP/1.1 "+response),"callback status");
        }
    }
    // Check actual Android Keystore and listener, without visiting the provider or simulating a grant.
    void authChecks(Context ctx)throws Exception{
        ChatGptAuth auth=new ChatGptAuth(ctx);
        check(!auth.signedIn(),"requires an unsigned test device");
        var launches=new ArrayBlockingQueue<Uri>(2);
        var results=new ArrayBlockingQueue<String>(2);
        String host=null,lastState=null;
        for(int i=0;i<2;i++){
            runOnMainSync(()->auth.signIn(new Activity(){
                @Override public void startActivity(Intent intent){launches.add(intent.getData());}
            },message->results.add(message==null?"granted":message)));
            Uri url=launches.poll(8,TimeUnit.SECONDS);
            check(url!=null,"no browser intent");
            check(url.toString().startsWith("https://auth.openai.com/api/accounts/authorize?")&&
                "dynamic_agent_client".equals(url.getQueryParameter("client_id"))&&
                "S256".equals(url.getQueryParameter("code_challenge_method"))&&
                url.getQueryParameter("code_challenge").length()==43&&
                url.getQueryParameter("scope").contains("chatgpt.tokens.use.direct"),"authorization request");
            String id=url.getQueryParameter("ext_agent_host_id"),state=url.getQueryParameter("state");
            check(id.startsWith("urn:uuid:")&&(host==null||id.equals(host))&&!state.equals(lastState),"installation identity");
            host=id;lastState=state;
            Uri cb=Uri.parse(url.getQueryParameter("redirect_uri"));
            check(cb.getHost().equals("127.0.0.1")&&cb.getPort()>0&&cb.getPath().equals("/auth/callback"),"callback uri");
            deny(cb,"incorrect","400");
            deny(cb,state,"200");
            String message=results.poll(5,TimeUnit.SECONDS);
            check(message!=null&&message.contains("未完成")&&!auth.signedIn()&&!auth.planGranted(),"denial");
        }
    }
    @FunctionalInterface interface CheckedRead { void run() throws IOException; }
    static void invalid(String label,CheckedRead test)throws IOException{
        try{test.run();}catch(IOException expected){return;}
        throw new AssertionError("accepted "+label);
    }

    // A complete 48-byte GLB 2.0 with one JSON chunk, including its padding byte.
    static final String BOX="Z2xURgIAAAAwAAAAHAAAAEpTT057ImFzc2V0Ijp7InZlcnNpb24iOiIyLjAifX0g";
    private static Project treeFixture()throws IOException{
        String main="""
                #include <cstdio>
                #include "include/math/answer.hpp"
                #include "studio_assets.hpp"
                int main(){
                    const auto& model=studio::assets_box_glb;
                    unsigned sum=0;
                    for(unsigned char b:model) sum+=b;
                    int n=answer();
                    printf("TREE answer=%d GLB=%.4s bytes=%zu sum=%u\\n", n,
                           reinterpret_cast<const char*>(model), sizeof(model), sum);
                    return n==42 && sizeof(model)==48 && sum==3067 ? 0 : 1;
                }
                """;
        return new Project("Tree","cpp",Map.of(
            "main.cpp",main,
            "include/math/answer.hpp","#pragma once\nint answer();\n",
            "src/math/answer.cpp","#include \"include/math/answer.hpp\"\nint answer(){return 6*7;}\n",
            "assets/box.glb",BOX),Set.of("empty/leaf")).check();
    }

    static void sameTree(Project expected,Project actual,String via){
        check(expected.name.equals(actual.name)&&expected.mode.equals(actual.mode),"metadata "+via);
        check(expected.files.equals(actual.files),"contents "+via);
        check(expected.folders.equals(actual.folders),"folders "+via);
        check(expected.id().equals(actual.id()),"identity "+via);
    }

    // Exercise ZIP names without using the exporter's own validator to construct bad examples.
    static byte[] zipWith(String extra)throws IOException{
        var bytes=new ByteArrayOutputStream();
        try(var out=new ZipOutputStream(bytes)){
            out.putNextEntry(new ZipEntry("project.json"));
            out.write("{\"format\":\"vkstudio\",\"version\":1,\"mode\":\"cpp\",\"name\":\"Tree\"}".getBytes(UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("main.cpp"));
            out.write("int main(){}".getBytes(UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry(extra));
            out.closeEntry();
        }
        return bytes.toByteArray();
    }

    static Project treeChecks(Project cube)throws Exception{
        Project fixture=treeFixture();
        check(!fixture.graphics()&&fixture.folders.equals(Set.of(
            "src","src/math","include","include/math","assets","empty","empty/leaf")),"implicit parents");
        check("assets_box_glb".equals(Project.assetSymbol("assets/box.glb")),"GLB symbol");
        check("shaders_sky_day_vert".equals(Project.assetSymbol("shaders/sky-day.vert")),"shader symbol");
        Project tree=fixture.copy();
        tree.folders.add("素材/空 目录");
        tree.files.put("素材/贴图/texture.png",cube.files.get("assets/images/texture.png"));
        tree.files.put("shaders/sky-day.vert",cube.files.get("shaders/main.vert"));
        tree.files.put("assets/组合/scene.gltf",Base64.getEncoder().encodeToString(
            "{\"asset\":{\"version\":\"2.0\"}}".getBytes(UTF_8)));
        // Opaque binary transport includes embedded zeros and bytes that are not UTF-8.
        for(String suffix:List.of("bin","ktx","ktx2"))tree.files.put("assets/raw/data."+suffix,"AP8AgA==");
        tree.check();
        check(tree.folders.containsAll(Set.of("素材","素材/贴图","素材/空 目录","assets/组合","assets/raw","shaders")),"asset parents");
        check(!fixture.folders.contains("素材")&&!fixture.files.containsKey("shaders/sky-day.vert"),"independent copy");
        sameTree(tree,tree.copy(),"copy");
        sameTree(tree,Project.from(tree.json()),"draft");
        sameTree(tree,Project.read(tree.shareData().toString().getBytes(UTF_8)),"vkstudio");
        byte[] archive=tree.archive();
        sameTree(tree,Project.read(archive),"ZIP");
        var entries=new HashSet<String>();
        try(var zip=new ZipInputStream(new ByteArrayInputStream(archive))){
            for(ZipEntry entry;(entry=zip.getNextEntry())!=null;){
                String path=entry.getName();
                check(entries.add(path),"duplicate ZIP entry "+path);
                if(path.startsWith("assets/")&&!entry.isDirectory()||path.endsWith(".png"))
                    check(Arrays.equals(zip.readAllBytes(),Base64.getDecoder().decode(tree.files.get(path))),
                          "raw ZIP bytes "+path);
            }
        }
        check(entries.containsAll(tree.files.keySet())&&entries.containsAll(Set.of("empty/leaf/","素材/空 目录/")),
              "ZIP files and empty directories");

        Project deep=fixture.copy();
        String eight="a/b/c/d/e/f/g/h";
        deep.files.put(eight+"/ok.hpp","");
        check(deep.check().folders.contains(eight),"eight levels");
        for(String name:List.of("/root.hpp","../x.hpp","x/../y.hpp","src/./x.hpp","src//x.hpp","a\\b.hpp",
                "C:/bad.hpp","src/studio_assets.hpp","lib/studio.hpp","main.cpp/nested.hpp","assets_box.glb",
                eight+"/i/deep.hpp","a".repeat(65)+"/x.hpp",("a".repeat(64)+"/").repeat(3)+"file.hpp")){
            Project bad=fixture.copy();
            bad.files.put(name,name.endsWith(".glb")?BOX:"");
            invalid(name,bad::check);
        }
        for(String path:List.of("../unsafe","/bad","empty//sub","empty/../sub","bad\\folder",
                "main.cpp","assets/box.glb","src/math/answer.cpp/sub",eight+"/i")){
            Project bad=fixture.copy();
            bad.folders.add(path);
            invalid("folder "+path,bad::check);
        }
        for(String path:List.of("assets/box.glb","assets/sub/texture.ktx2","assets/bad.png")){
            Project bad=fixture.copy();
            bad.files.put(path,"not%base64!");
            invalid("binary "+path,bad::check);
        }
        JSONObject badFolders=fixture.shareData().put("folders",new org.json.JSONArray().put("src/../../escape"));
        invalid("JSON folder traversal",()->Project.read(badFolders.toString().getBytes(UTF_8)));
        check(Project.read(zipWith("src/ok.hpp")).folders.contains("src"),"ZIP inferred parent");
        for(String bad:List.of("src/../bad.hpp","src//file.hpp","main.cpp/child.hpp","../empty/")){
            byte[] bytes=zipWith(bad);
            invalid("ZIP "+bad,()->Project.read(bytes));
        }
        Project imported=Project.read(fixture.archive());
        sameTree(fixture,imported,"console ZIP");
        return imported;
    }

    @Override public void onStart(){
        Bundle status=new Bundle();
        try{
            Context ctx=getTargetContext();
            authChecks(ctx);
            status.putString("auth","PASS · Keystore, browser intent, PKCE, random state, loopback rejection and access_denied twice");
            Project cube=Project.sample(ctx,"ondevice/cube","cube");
            check(cube.graphics()&&cube.files.size()==6,"cube");
            check(!Project.read("// studio_main(nullptr)\nint main(){return 0;}".getBytes(UTF_8)).graphics(),"entry in comment");
            check(!Project.read("int main(){puts(\"studio_main()\");}".getBytes(UTF_8)).graphics(),"entry in text");
            Project unused=Project.read("// studio.hpp\nint main(){return 0;}".getBytes(UTF_8));
            unused.files.put("unused.hpp","extern \"C\" int studio_main(void*);");
            check(unused.onDevice()&&!unused.graphics(),"unused prototype and comment");
            String rules=SharePrompt.make(cube,true);
            check(rules.contains("vkstudio")&&!rules.contains("wasm32")&&!rules.contains("drawRect"),"rules");
            var response=StudioAi.decode("{\"action\":\"cpp\",\"files\":[{\"path\":\"main.cpp\",\"source\":\"int main(){}\"}]}",rules);
            check(Project.from(response.project()).onDevice(),"AI program");
            reject("{\"action\":\"game\",\"files\":[]}",rules);
            reject("{\"action\":\"cpp\",\"files\":[{\"path\":\"../bad\",\"source\":\"\"}]}",rules);
            reject("{\"action\":\"edit\",\"edits\":[{\"path\":\"bad\",\"old\":\"foo\",\"new\":\"\"}]}",rules);
            for(String name:new String[]{"../a.cpp","studio_assets.hpp","payload.so","a.png"}){
                Project invalid=cube.copy();
                invalid.files.put(name,"broken");
                try{invalid.check();throw new AssertionError("accepted "+name);}catch(IOException ok){}
            }
            Project tree=treeChecks(cube);
            status.putString("tree","PASS · nested paths, empty folders, image/model bytes, ZIP, JSON, conflicts");
            String[] rows=Project.asset(ctx,"examples.tsv").strip().split("\n");
            check(rows.length==26,"catalog size");
            for(String row:rows){
                String[] cols=row.split("\t");
                Project p=Project.sample(ctx,"ondevice/"+cols[1],cols[0]).check();
                check(p.onDevice()&&p.mode.equals("cpp"),"C++ "+cols[1]);
                check(p.id().equals(Project.read(p.archive()).id()),"ZIP "+cols[1]);
                check(p.id().equals(Project.read(p.shareData().toString().getBytes(UTF_8)).id()),"JSON "+cols[1]);
            }
            ResponseChecks.run();
            status.putString("responses","PASS · text, image, SSE, JSON and failure handling");
            status.putString("catalog","PASS · 26 projects, JSON, ZIP, AI instructions, entry points, invalid files");
            sendStatus(1,status);
            if(exercise)exerciseCatalog(ctx,treeOnly?new String[0]:rows,tree);
            finish(Activity.RESULT_OK,status);
        }catch(Throwable e){
            status.putString("failure",e.toString());
            finish(Activity.RESULT_CANCELED,status);
        }
    }
    private void checkSavedProjects(StudioActivity a){
        String name="QA-"+java.util.UUID.randomUUID();
        Project sample=Project.sample(a,"ondevice/hello",name);
        String key=sample.key();
        check(!a.getFileStreamPath(key).exists(),"unexpected test fixture collision");
        a.open(sample);
        a.save();
        check(!a.unsaved()&&Project.load(a,key)!=null,"named save");
        Project draft=sample.copy();
        draft.files.put(Project.ENTRY,draft.source()+"\n// local edit\n");
        a.open(draft);
        check(a.unsaved(),"same name, different content");
        check(!a.deleteSaved("work.json")&&!a.deleteSaved("before.json"),"workspace guard");
        check(a.deleteSaved(key)&&!a.deleteSaved(key),"delete only once");
        check(Project.load(a,key)==null&&a.unsaved(),"save removed");
        check(a.current().id().equals(draft.id())&&Project.load(a,"work.json").id().equals(draft.id()),
            "keep current draft");
        check(Project.load(a,"before.json").id().equals(sample.id()),"keep previous workspace");
        a.save();
        check(!a.unsaved()&&Project.load(a,key).id().equals(draft.id()),"save again");
        a.open(Project.sample(a,"ondevice/hello","Hello World"));
        check(a.deleteSaved(key)&&a.current().name.equals("Hello World"),"delete inactive save");
    }

    // Only the dedicated 1080x2280 API 36 AVD. Tap the actual confirmation dialog
    // for each example and the fixed console fixture. Never run an incoming project or saved draft.
    private void exerciseCatalog(Context ctx,String[] rows,Project fixture)throws Exception{
        var dm=ctx.getResources().getDisplayMetrics();
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&dm.widthPixels==1080&&dm.densityDpi==420,"AVD");
        StudioActivity a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
        var field=StudioActivity.class.getDeclaredField("ui");field.setAccessible(true);
        StudioUi ui=(StudioUi)field.get(a);
        runOnMainSync(()->checkSavedProjects(a));
        Bundle saved=new Bundle();
        saved.putString("saves","PASS · delete active and inactive saves, retain drafts, save again");
        sendStatus(2,saved);
        java.io.File folder=new java.io.File(ctx.getCacheDir(),"qa06");
        folder.mkdirs();
        int passed=0;
        for(int i=0;i<=rows.length;i++){
            boolean tree=i==rows.length;
            String[] cols=tree?new String[]{fixture.name,"tree"}:rows[i].split("\t");
            String id=cols[1];
            Project p=tree?fixture:Project.sample(ctx,"ondevice/"+id,cols[0]);
            runOnMainSync(()->{
                if(tree){
                    a.open(p.copy());
                    a.select("src/math/answer.cpp");
                    check(ui.editor.getText().toString().equals(p.files.get("src/math/answer.cpp")),"nested source tab");
                    a.select(Project.ENTRY);
                }else a.example("ondevice/"+id,cols[0],"");
                check(a.current().id().equals(p.id()),"unexpected editor contents");
                if(!tree){
                    check(a.current().name.startsWith(p.name+" · 副本"),"example must open as a copy");
                    check(!a.getFileStreamPath(a.current().key()).exists(),"copy overwrites a save");
                }
                a.runCurrent();
            });
            waitForIdleSync();
            Thread.sleep(400);
            long t=android.os.SystemClock.uptimeMillis();
            for(int action:new int[]{0,1}){
                android.view.MotionEvent e=android.view.MotionEvent.obtain(t,android.os.SystemClock.uptimeMillis(),action,890,1425,0);
                e.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                sendPointerSync(e);e.recycle();
            }
            long end=t+30000;
            String[] output={""};
            boolean[] done={false};
            boolean[] presented={false};
            do{
                Thread.sleep(130);
                runOnMainSync(()->{
                    output[0]=ui.console.getText().toString();
                    done[0]=!a.deviceActive();
                    presented[0]=output[0].contains("vkQueuePresentKHR=0");
                });
            }while(!done[0]&&!presented[0]&&android.os.SystemClock.uptimeMillis()<end);
            Thread.sleep(240);
            android.graphics.Bitmap[] image={null};
            runOnMainSync(()->{
                output[0]=ui.console.getText().toString();
                a.capture(b->image[0]=b);
                if(id.equals("cube")&&presented[0]){
                    a.projects();
                    check(ui.onPage(StudioUi.Page.PROJECTS)&&a.deviceActive(),"projects interrupted viewport");
                    a.samples();
                    check(ui.onPage(StudioUi.Page.SAMPLES)&&a.deviceActive(),"samples interrupted viewport");
                    a.ai();
                    check(ui.onPage(StudioUi.Page.AI)&&a.deviceActive(),"AI interrupted viewport");
                    var frame=a.currentFrame();
                    check(frame!=null&&Math.max(frame.getWidth(),frame.getHeight())<=1280,"AI screenshot");
                    try{
                        String png=AiScreenshot.dataUrl(frame);
                        ChatGptResponses.requestBody("example","","test",png);
                    }catch(Exception e){throw new AssertionError(e);}
                    frame.recycle();
                    a.codePage();
                }
                a.stopButton();
            });
            java.nio.file.Files.write(new java.io.File(folder,id+".txt").toPath(),output[0].getBytes(UTF_8));
            boolean visible=false;
            var bmp=image[0];
            if(bmp!=null){
                int bg=bmp.getPixel(0,0);
                for(int y=0;y<bmp.getHeight()&&!visible;y+=4)
                    for(int x=0;x<bmp.getWidth();x+=4)
                        if(bmp.getPixel(x,y)!=bg){visible=true;break;}
                try(var file=new java.io.FileOutputStream(new java.io.File(folder,id+".png"))){
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,file);
                }
                bmp.recycle();
            }
            boolean ok=output[0].contains("LLD exit=0")&&
                (p.graphics()?presented[0]&&visible:done[0]&&a.report().optInt("exitCode",-1)==0);
            if(tree)ok&=output[0].contains("TREE answer=42 GLB=glTF bytes=48 sum=3067");
            if(id.equals("hello"))runOnMainSync(()->{
                check(a.hasLog(),"missing output");
                a.clearLog();
                check(!a.hasLog()&&a.debugText().isEmpty()&&ui.console.length()==0,"clear log");
            });
            Bundle progress=new Bundle();
            progress.putString("sample",id+" "+(ok?"PASS":"FAIL")+" "+(android.os.SystemClock.uptimeMillis()-t)+"ms"+
                (ok?"":" "+output[0].substring(Math.max(0,output[0].length()-260))));
            sendStatus(2,progress);
            if(ok)passed++;
        }
        check(passed==rows.length+1,"passed "+passed+"/"+(rows.length+1));
    }
}
