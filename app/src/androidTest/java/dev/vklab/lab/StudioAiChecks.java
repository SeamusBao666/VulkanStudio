package dev.vklab.lab;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.widget.*;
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
    private String runtime,agentTrial,deviceTrial,review;
    private boolean playOnly,gitOnly,gitCatalog,terminalOnly;
    boolean gitBoundaries;
    private boolean captureOnly;
    private String gitTestCert;
    private boolean skillsOnly,boundaries,loginOnly,webMedia;
    private String webCheck;
    private boolean chat,preview,foregroundPreview,slowChat,speechOnly,editorOnly,capabilitiesOnly,confirmationOnly,operatorOnly;
    private boolean settingsOnly,viewportOnly,exercise,glbOnly,largeOnly,treeOnly,windowOnly,framesOnly,layoutOnly,audioOnly;
    private int largeMiB,wifiPort;
    private boolean providers,functions,localMcp,idleMcp,taskMcp,scopeMcp,sdkMcp,adkMcp,nativeWifi,adbPair,autoAdb,phoneWifi,sdkHeaders,gltfSdk;
    private String xrExercise,spatialExercise,upgrade;
    private String apkCheck;
    boolean offlineClipboard;
    private boolean browserLab;
    private String browserMode;
    private int xrDisplay;
    @Override public void onCreate(Bundle extras){
        super.onCreate(extras);
        String mode=extras==null?null:extras.getString("exercise");
        offlineClipboard=extras!=null&&"true".equals(extras.getString("offlineClipboard"));
        browserMode=mode;
        browserLab="browser-lab".equals(mode)||"browser-profile".equals(mode)||"browser-restore".equals(mode)||"browser-panel".equals(mode)||"browser-launch".equals(mode);
        if(mode!=null&&mode.startsWith("review-"))review=mode;
        if("device-tools".equals(mode)||"device-screen".equals(mode)||"device-live".equals(mode)||
            "device-input".equals(mode)||"device-display".equals(mode))deviceTrial=mode;
        if(extras!=null)xrDisplay=Integer.parseInt(extras.getString("xrDisplay","0"));
        if("apk".equals(mode)||"apk-archive-pair".equals(mode)||"apk-export-ui".equals(mode)||"apk-permissions".equals(mode)||"apk-window".equals(mode)||"apk-xr".equals(mode))apkCheck=mode;
        playOnly="play".equals(mode);
        gitCatalog="git-catalog".equals(mode);
        gitBoundaries="git-boundaries".equals(mode);
        gitOnly="git".equals(mode)||gitCatalog||gitBoundaries;
        terminalOnly="terminal".equals(mode);
        captureOnly="capture".equals(mode);
        if(gitOnly)gitTestCert=extras.getString("localCert");
        if(mode!=null&&mode.startsWith("runtime-"))runtime=mode;
        webMedia="web-media".equals(mode);
        if("web-live".equals(mode)||"web-search".equals(mode))webCheck=mode;
        skillsOnly="skills".equals(mode);
        boundaries="boundaries".equals(mode);
        gltfSdk="gltf-sdk".equals(mode);
        if(mode!=null&&Set.of("spatial","spatial-single","spatial-double","spatial-close","spatial-sdk","spatial-ui","spatial-xr",
            "spatial-console","spatial-mixed","spatial-vr","spatial-fallback","spatial-phone","spatial-phone-loader","spatial-centers").contains(mode))spatialExercise=mode;
        if(mode!=null && Set.of("xr-sdk","vr-switch","vr-playback","vr-rate","vr-fps","vr-panel","glb-pinch","xr-stick","xr-unavailable","vr-only",
                "vr-plain","vr-events","xr","xr-flat","xr-edit").contains(mode))xrExercise=mode;
        confirmationOnly="confirmation".equals(mode);
        operatorOnly="operator".equals(mode);
        sdkHeaders="sdk-headers".equals(mode);
        providers="providers".equals(mode);
        if(mode!=null&&(mode.startsWith("driver-")||mode.startsWith("approval-")||mode.equals("manual-run")||
            Set.of("agent-draft","agent-flow","agent-run","agent-permissions","draft-undo").contains(mode)))agentTrial=mode;
        functions="functions".equals(mode);
        idleMcp="mcp-idle".equals(mode);
        taskMcp="mcp-tasks".equals(mode);
        scopeMcp="mcp-scope".equals(mode);
        sdkMcp="mcp-sdk".equals(mode);
        adkMcp="adk-mcp".equals(mode);
        localMcp=idleMcp||taskMcp||scopeMcp||sdkMcp||adkMcp||"mcp".equals(mode);nativeWifi="mcp-wifi".equals(mode);
        autoAdb="mcp-usb".equals(mode);phoneWifi="mcp-phone".equals(mode);
        adbPair=autoAdb||"mcp-adb".equals(mode);
        nativeWifi|=phoneWifi;
        if(adbPair||nativeWifi||"wifi".equals(mode))wifiPort=Integer.parseInt(extras.getString("port"));
        if("upgrade-seed".equals(mode)||"upgrade".equals(mode))upgrade=mode;
        capabilitiesOnly="capabilities".equals(mode);
        editorOnly="editor".equals(mode);
        slowChat="chat-long".equals(mode)||"preview-long".equals(mode);
        speechOnly="speech".equals(mode);
        foregroundPreview="preview-foreground".equals(mode);
        preview=foregroundPreview||"preview".equals(mode)||"preview-long".equals(mode);
        chat="chat-long".equals(mode)||"chat".equals(mode);
        glbOnly="glb".equals(mode);
        largeMiB="large512".equals(mode)?512:24;
        largeOnly="large".equals(mode)||"large512".equals(mode);
        treeOnly=largeOnly||"tree".equals(mode);
        settingsOnly="common-settings".equals(mode);
        viewportOnly="viewport".equals(mode);
        windowOnly="window".equals(mode);
        framesOnly="frames".equals(mode);
        layoutOnly="layout".equals(mode);
        loginOnly="login-stop".equals(mode);
        audioOnly="audio".equals(mode);
        exercise=glbOnly||treeOnly||windowOnly||framesOnly||"true".equals(mode);
        start();
    }
    static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}

    // Android dispatches actual task removal to the app's services. No headset SDK
    // or synthetic service callback is involved. Only remove the task we created.
    void removeRunTask(StudioActivity editor,Class<? extends Activity> root)throws Exception{
        var manager=editor.getSystemService(ActivityManager.class);
        var size=manager.getAppTaskThumbnailSize();
        var image=android.graphics.Bitmap.createBitmap(size.getWidth(),size.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
        int id;
        try{
            id=manager.addAppTask(editor,new Intent(editor,root).setAction(Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
                new ActivityManager.TaskDescription.Builder().setLabel("Runtime test").build(),image);
        }finally{image.recycle();}
        check(id>=0&&id!=editor.getTaskId(),"could not create auxiliary task "+root);
        var task=manager.getAppTasks().stream().filter(t->t.getTaskInfo().taskId==id).findFirst().orElseThrow();
        check(new ComponentName(editor,root).equals(task.getTaskInfo().baseIntent.getComponent()),"wrong task root");
        task.finishAndRemoveTask();
        awaitUi(()->manager.getAppTasks().stream().noneMatch(t->t.getTaskInfo().taskId==id),"remove "+root);
        waitForIdleSync();
    }
    static void reject(String raw,Project ctx)throws Exception{
        try{Project.chatReply(raw,ctx);throw new AssertionError("unexpected edit");}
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
            if(!BuildConfig.CHATGPT_PLAN){
                check(launches.isEmpty()&&ctx.getString(R.string.plan_not_available).equals(results.poll())&&
                    !ChatGptAuth.authorizing()&&!auth.planGranted(),"plan login did not fail closed");
                try{auth.accessToken();throw new AssertionError("plan token in direct build");}
                catch(IOException expected){check(ctx.getString(R.string.plan_not_available).equals(expected.getMessage()),
                    "wrong disabled-plan error");}
                continue;
            }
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
        AiPackageChecks.run(tree);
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
        String deepest="a/".repeat(Project.MAX_DEPTH-1)+"h";
        deep.files.put(deepest+"/ok.hpp","");
        check(deep.check().folders.contains(deepest),"maximum depth");
        for(String name:List.of("/root.hpp","../x.hpp","x/../y.hpp","src/./x.hpp","src//x.hpp","a\\b.hpp",
                "C:/bad.hpp","src/studio_assets.hpp","lib/studio.hpp","main.cpp/nested.hpp","assets_box.glb",
                deepest+"/i/deep.hpp","a".repeat(65)+"/x.hpp",("a".repeat(64)+"/").repeat(3)+"file.hpp")){
            Project bad=fixture.copy();
            bad.files.put(name,name.endsWith(".glb")?BOX:"");
            invalid(name,bad::check);
        }
        for(String path:List.of("../unsafe","/bad","empty//sub","empty/../sub","bad\\folder",
                "main.cpp","assets/box.glb","src/math/answer.cpp/sub",deepest+"/i")){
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
        for(String bad:List.of(
                "{\"files\":{\"main.cpp\":\"first\",\"main.cpp\":\"last\"}}",
                "{\"files\":{\"main.cpp\":\"\"},\"files\":{\"main.cpp\":\"other\"}}",
                "{\"files\":{\"main.cpp\":\"\"},\"name\":42}",
                "{\"files\":{\"main.cpp\":\"\"},\"version\":1.5}",
                "{\"files\":{\"main.cpp\":123}}",
                "{\"files\":{\"main.cpp\":\"\"}} trailing")){
            invalid("ambiguous project JSON",()->Project.read(bad.getBytes(UTF_8)));
        }
        sameTree(fixture,Project.read(fixture.shareData().put("extra",new JSONObject().put("x",true))
            .toString().getBytes(UTF_8)),"unknown metadata");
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
            if(browserMode!=null&&browserMode.startsWith("vf-upgrade-")){
                UpgradeFixture.run(this,status,browserMode);
                finish(Activity.RESULT_OK,status);return;
            }
            if(browserMode!=null&&browserMode.startsWith("cli-proof-")){
                check(BuildConfig.CLI_RUNTIME&&"dev.vklab.lab.cliproof".equals(ctx.getPackageName()),"test identity");
                if("cli-proof-components".equals(browserMode))ComponentManagerChecks.run(this,status);
                else if("cli-proof-rg-before".equals(browserMode)||"cli-proof-rg-after".equals(browserMode))
                    SearchCostChecks.retention(this,status,browserMode.endsWith("-before"));
                else if("cli-proof-rg-snapshot".equals(browserMode))SearchCostChecks.run(this,status);
                else if("cli-proof-draft".equals(browserMode))CliDraftChecks.run(this,status);
                else CliDeviceChecks.run(this,status,browserMode);
                finish(Activity.RESULT_OK,status);return;
            }
            if("project-tags".equals(browserMode)||"project-tags-read".equals(browserMode)){
                ProjectTagChecks.run(this,status,"project-tags-read".equals(browserMode));
                finish(Activity.RESULT_OK,status);return;
            }
            if("project-selection".equals(browserMode)){
                LibraryChecks.savedSelection(this,status);
                finish(Activity.RESULT_OK,status);return;
            }
            if("project-copy".equals(browserMode)){
                LibraryChecks.savedCopy(this,status);
                finish(Activity.RESULT_OK,status);return;
            }
            if("more-menu".equals(browserMode)){
                var a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                try{
                    awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor");
                    CommonSettingsChecks.options(this,a);
                    CommonSettingsChecks.languages(this,a);
                    status.putString("more-menu","PASS · two columns and accessible actions");
                }finally{runOnMainSync(a::finish);}
                finish(Activity.RESULT_OK,status);return;
            }
            if("project-controls".equals(browserMode)){
                new CommonSettingsChecks(this).controls(ctx);
                status.putString("project-controls","PASS · project and console buttons");
                finish(Activity.RESULT_OK,status);return;
            }
            if("feedback-ime".equals(browserMode)){
                FeedbackChecks.ime(this,status);
                finish(Activity.RESULT_OK,status);return;
            }
            if("feedback-frame".equals(browserMode)){
                FeedbackFrameChecks.run(this,status);
                finish(Activity.RESULT_OK,status);return;
            }
            if("feedback".equals(browserMode)){
                FeedbackChecks.run(this,status);
                finish(Activity.RESULT_OK,status);return;
            }
            if(browserLab){
                check(BuildConfig.CONTROL_LAB&&"dev.vklab.lab.review.dec28".equals(ctx.getPackageName()),"Control Lab only");
                if(!"browser-lab".equals(browserMode)){
                    Class.forName("dev.vklab.lab.PersonalChecks").getDeclaredMethod("run",StudioAiChecks.class,String.class,Bundle.class)
                        .invoke(null,this,browserMode,status);
                    finish(Activity.RESULT_OK,status);return;
                }
                Class.forName("dev.vklab.lab.BrowserChecks").getDeclaredMethod("run",android.content.Context.class,Bundle.class)
                    .invoke(null,ctx,status);
                finish(Activity.RESULT_OK,status);return;
            }
            if(review!=null){
                check("dev.vklab.lab.review.dec28".equals(ctx.getPackageName())&&android.os.Build.MODEL.startsWith("sdk_gphone")&&
                    android.os.Build.SUPPORTED_ABIS[0].equals("x86_64")&&!new ChatGptAuth(ctx).signedIn(),"review AVD only");
                var kind=Class.forName("dev.vklab.lab.ReviewChecks");
                status.putString(review,(String)kind.getDeclaredMethod("run",StudioAiChecks.class,String.class).invoke(null,this,review));
                finish(Activity.RESULT_OK,status);return;
            }
            if("awake".equals(browserMode)){
                AwakeChecks.run(this,ctx);
                status.putString("awake","PASS · manual run, AI task display, settings and stop");
                finish(Activity.RESULT_OK,status);return;
            }
            if(captureOnly){
                CaptureChecks.run(this,ctx);
                status.putString("capture","PASS · editor, feedback pixels, browser, synthetic Agent events, protected input and ordinary grant");
                finish(Activity.RESULT_OK,status);return;
            }
            if(terminalOnly){
                GitChecks.terminal(this,ctx);
                status.putString("terminal","PASS · console, keyboard, project, Git, privacy, build");
                finish(Activity.RESULT_OK,status);return;
            }
            if(gitOnly){
                if(gitBoundaries){
                    new LinkChecks(this).gitBoundaries();
                    status.putString("gitBoundaries","PASS · driver, denied MCP operations, App Functions cancellation");
                    finish(Activity.RESULT_OK,status);return;
                }
                if(gitCatalog){
                    status.putString("gitCatalog","PASS · "+GitChecks.catalog(this,ctx)+" Git → ZIP → C++ projects");
                    finish(Activity.RESULT_OK,status);return;
                }
                GitChecks.run(ctx,gitTestCert);
                GitChecks.editor(this,ctx);
                status.putString("git","PASS · UI, C++17, offline"+(gitTestCert==null?"":" + local smart HTTPS"));
                finish(Activity.RESULT_OK,status);return;
            }
            if(apkCheck!=null){
                if(apkCheck.equals("apk-archive-pair"))ApkExportUiChecks.pair(this,ctx);
                else if(apkCheck.equals("apk-export-ui"))ApkExportUiChecks.run(this,ctx);
                else if(apkCheck.equals("apk-window"))WindowChecks.run(this,ctx);
                else if(apkCheck.equals("apk-permissions"))status.putString("permissions",ApkChecks.permissions(ctx));
                else ApkChecks.run(ctx,apkCheck.equals("apk-xr"));
                if(apkCheck.equals("apk"))DeliveryChecks.run(this,ctx);
                status.putString("apk","PASS "+apkCheck);
                finish(Activity.RESULT_OK,status);return;
            }
            if(playOnly){
                PlayChecks.run(this,ctx);
                status.putString("play","PASS · policies, report privacy, offline console, ZIP, Vulkan, store screenshots");
                finish(Activity.RESULT_OK,status);return;
            }
            if(webCheck!=null){
                check(android.os.Build.MODEL.contains("sdk_gphone"),"use a disposable emulator");
                status.putString(webCheck,WebProjectChecks.live(this,webCheck.equals("web-search")));
                finish(Activity.RESULT_OK,status);return;
            }
            if(webMedia){
                WebMediaChecks.run(this);
                status.putString("web-media","PASS · platform FD/IPC, PNG, PDF pages, three MP4 frames and muted excerpt");
                finish(Activity.RESULT_OK,status);return;
            }
            if(skillsOnly){
                SkillChecks.run(this,ctx);
                AiPackageChecks.run(treeFixture());
                status.putString("skills","PASS · YAML, isolation, archive round trips, preview, MCP, C++ console");
                finish(Activity.RESULT_OK,status);return;
            }
            if(boundaries){
                new LinkChecks(this).boundaries();
                status.putString("boundaries","PASS · 40 AppFunctions bindings, import revalidation, edit parity, protected inputs and authority actions");
                finish(Activity.RESULT_OK,status);return;
            }
            if(settingsOnly){
                new CommonSettingsChecks(this).run(ctx);
                status.putString("settings","PASS · task counters, general settings, navigation, rotation, four model catalogs, OpenAI access");
                finish(Activity.RESULT_OK,status);return;
            }
            if(viewportOnly){
                var checks=new ViewportChecks(this);
                checks.run(ctx);
                status.putString("viewport","PASS · native events, rotation, IME, fullscreen, PixelCopy and display"+
                    (checks.unfocused==0?"":" · skipped touch on "+checks.unfocused+" unfocused fullscreen views"));
                finish(Activity.RESULT_OK,status);return;
            }
            if(runtime!=null){
                new RuntimeChecks(this).run(runtime);
                status.putString("runtime","PASS "+runtime);
                finish(Activity.RESULT_OK,status);return;
            }
            if(gltfSdk){
                verifyGltf(ctx);
                status.putString("gltf","PASS · TinyGLTF header, glTF/GLB round-trip, ship geometry");
                finish(Activity.RESULT_OK,status);return;
            }
            if(speechOnly){
                SpeechChecks.systemVoice(this);
                status.putString("speech","PASS · Android TTS completed a multi-part reply");
                finish(Activity.RESULT_OK,status);return;
            }
            if(sdkHeaders){
                verifySdkHeaders(ctx);
                status.putString("headers","PASS · "+ctx.getPackageName()+" · SDK lookup, pagination, isolation, Agent and native compile");
                finish(Activity.RESULT_OK,status);return;
            }
            if(spatialExercise!=null){
                verifySpatial(ctx,spatialExercise);
                status.putString("spatial","PASS · "+spatialExercise);
                finish(Activity.RESULT_OK,status);return;
            }
            if(deviceTrial!=null){
                if("device-tools".equals(deviceTrial)){
                    DeviceChecks.run(this);
                    status.putString(deviceTrial,"PASS · ADK synthetic vision, mock input, scope and cancellation");
                }else{
                    String fixture=switch(deviceTrial){
                        case "device-input" -> "DeviceInputChecks";
                        case "device-live" -> "LiveDeviceChecks";
                        case "device-display","device-screen" -> "DirectDeviceChecks";
                        default -> throw new AssertionError("unknown device test");
                    };
                    String method="device-display".equals(deviceTrial)?"display":"run";
                    Object result=Class.forName("dev.vklab.lab."+fixture).getDeclaredMethod(method,StudioAiChecks.class).invoke(null,this);
                    status.putString(deviceTrial,"device-screen".equals(deviceTrial)?
                        "PASS · export identity, unpaired launch denied, protected pairing UI, transport restrictions":(String)result);
                }
                finish(Activity.RESULT_OK,status);return;
            }
            if(agentTrial!=null){
                if(agentTrial.equals("draft-undo")){
                    new DraftUndoChecks(this).run(status);
                    finish(Activity.RESULT_OK,status);return;
                }
                if(agentTrial.equals("manual-run")){
                    ManualRunChecks.run(this);
                    status.putString(agentTrial,"PASS · manual run trust and revocation");
                    finish(Activity.RESULT_OK,status);return;
                }
                if(agentTrial.startsWith("approval-")){
                    ApprovalChecks.run(this,agentTrial);
                    status.putString(agentTrial,"PASS · approval and restart");
                    finish(Activity.RESULT_OK,status);return;
                }
                if(agentTrial.startsWith("driver-")){
                    new DriverChecks(this).run(agentTrial,status);
                    finish(Activity.RESULT_OK,status);return;
                }
                new AgentChecks(this).run(agentTrial);
                status.putString(agentTrial,"PASS · signed-out synthetic API, Studio UI and actual project");
                finish(Activity.RESULT_OK,status);return;
            }
            if(providers){
                new ApiChecks(this).run();
                status.putString("providers","PASS · five synthetic HTTPS adapters, tools, images, SSE and JSON, error and cancellation, key isolation, Agent pause/resume, OpenAI Agent and no-code manual preview, retained chat mode");
                finish(Activity.RESULT_OK,status);return;
            }
            if(functions||wifiPort!=0||localMcp){
                var links=new LinkChecks(this);
                if(adkMcp){
                    status.putString("links",links.kotlinClient());
                    finish(Activity.RESULT_OK,status);return;
                }
                if(scopeMcp){
                    links.workspaceGrant();
                    status.putString("links","PASS · global project management, manual switch recheck, same MCP session, read-only isolation");
                    finish(Activity.RESULT_OK,status);return;
                }
                if(sdkMcp){
                    links.sdkLifecycle();
                    status.putString("links","PASS · SDK overlap, stop, manual edits, reload, revocation, background and timeout");
                    finish(Activity.RESULT_OK,status);return;
                }
                if(taskMcp){
                    links.tasks();
                    status.putString("links","PASS · same MCP stream after auxiliary tasks, closed on editor removal");
                    finish(Activity.RESULT_OK,status);return;
                }
                if(idleMcp){
                    status.putString("links",links.backgroundIdle());
                    finish(Activity.RESULT_OK,status);
                    return;
                }
                if(functions)links.functions();else if(localMcp)links.mcp();else if(adbPair)links.adb(wifiPort,autoAdb);else links.wifi(wifiPort,nativeWifi,phoneWifi);
                status.putString("links",functions?"PASS · AppFunctionManager grouped reads, state, list, read, separate edit, log, reject, cancel, auto scope and UI":adbPair?"PASS · loopback pairing, consent and close":localMcp?"PASS · on-device MCP handshake, combined and read-only grants, stale consent rejection, read, edit, background, revoke, client exit, fresh paths, session isolation, cancelled invitation, UI controls, background signal, activity recreation, protected global approval":"PASS · Wi-Fi");
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(upgrade!=null){
                verifyUpgrade(ctx,"upgrade-seed".equals(upgrade));
                status.putString("upgrade","PASS · "+upgrade+" · workspace, saved projects, encrypted history");
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(operatorOnly){
                verifyOperator(ctx);
                status.putString("operator","PASS · native tools, compile, repair, console, gesture, rollback, concurrent edit, on-demand frame, question and answer");
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(audioOnly){
                verifyAudio(ctx);
                status.putString("audio",BuildConfig.PLAY?"PASS · preview, assets, ZIP and unused audio dependency":
                    "PASS · preview, assets, raw PCM, AAudio, game pause and resume");
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(loginOnly){
                var fixture=new ApiChecks(this);
                fixture.launch(fixture.signedOut());
                try{
                    awaitUi(fixture.activity::foreground,"editor foreground");
                    press("AI");
                    awaitUi(()->{
                        try{return field(fixture.panel,"send") instanceof TextView button&&button.isShown();}
                        catch(Exception e){throw new AssertionError(e);}
                    },"signed-out composer");
                    var send=(TextView)field(fixture.panel,"send");
                    verifyLoginStop(fixture.activity,fixture.panel,send);
                    status.putString("login",BuildConfig.CHATGPT_PLAN?
                        "PASS · signed-out browser handoff intercepted, stop, draft, retry, stop":
                        "PASS · signed-out provider selection, no plan login");
                }finally{runOnMainSync(fixture.activity::finish);}
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(layoutOnly){
                verifyLayout(ctx);
                status.putString("layout","PASS · viewport sizing, signed-out controls, draft, sample cover, rail, editor, files, console, projects, examples, AI, rotation, fullscreen");
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(xrExercise!=null){
                verifyXr(ctx,xrExercise);
                status.putString("xr","PASS · "+xrExercise);
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(confirmationOnly){
                verifyConfirmation(ctx);
                status.putString("confirmation","PASS · no run policy menu, unsaved cancel, stale confirmation, save and restore");
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(capabilitiesOnly){
                verifyReport(ctx);
                status.putString("capabilities","PASS · about, single Vulkan and OpenXR reports, OpenXR loader and unavailable runtime, rotation, independent copy and failure view");
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(editorOnly){
                verifyEditor(ctx);
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(preview){
                new PreviewChecks(this).run(slowChat,foregroundPreview);
                status.putString("preview",foregroundPreview?"PASS · default cancellation, opted-in background completion and unapplied draft":"PASS");
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(chat){
                new ConversationChecks(this).run(slowChat);
                status.putString("chat","PASS · conversation and account controls");
                finish(Activity.RESULT_OK,status);
                return;
            }
            if(exercise&&!treeOnly&&!framesOnly){
                var dirs=ctx.getNoBackupFilesDir().listFiles((d,n)->n.equals("ai-history")||n.startsWith("ai-history-CHATGPT-"));
                check(dirs!=null&&java.util.Arrays.stream(dirs).allMatch(d->d.list()!=null&&d.list().length==0),
                    "requires an empty chat history on the dedicated AVD");
            }
            authChecks(ctx);
            status.putString("auth",BuildConfig.CHATGPT_PLAN?
                "PASS · Keystore, browser intent, PKCE, random state, loopback rejection and access_denied twice":
                "PASS · plan login and token access refused twice without browser handoff");
            Project cube=Project.sample(ctx,"ondevice/cube","cube");
            check(cube.graphics()&&cube.files.size()==6,"cube");
            check(!Project.read("// studio_main(nullptr)\nint main(){return 0;}".getBytes(UTF_8)).graphics(),"entry in comment");
            check(!Project.read("int main(){puts(\"studio_main()\");}".getBytes(UTF_8)).graphics(),"entry in text");
            Project unused=Project.read("// studio.hpp\nint main(){return 0;}".getBytes(UTF_8));
            unused.files.put("unused.hpp","extern \"C\" int studio_main(void*);");
            check(unused.onDevice()&&!unused.graphics(),"unused prototype and comment");
            String rules=SharePrompt.chat(new AiPackage("",cube,"",java.util.List.of()));
            check(rules.contains("vkstudio")&&!rules.contains("wasm32")&&!rules.contains("drawRect"),"rules");
            check(rules.contains("studio_vr_enter")&&rules.contains("studio::enter_vr()")&&
                  rules.contains("XrInstanceCreateInfoAndroidKHR"),"missing XR authoring guidance");
            var response=Project.chatReply("{\"action\":\"cpp\",\"files\":[{\"path\":\"main.cpp\",\"source\":\"int main(){}\"}]}",cube);
            check(response.project().onDevice(),"AI program");
            reject("{\"action\":\"game\",\"files\":[]}",cube);
            reject("{\"action\":\"cpp\",\"files\":[{\"path\":\"main.cpp\",\"source\":null}]}",cube);
            reject("{\"action\":\"edit\",\"edits\":[{\"path\":\"main.cpp\",\"old\":\"studio_main\",\"new\":false}]}",cube);
            reject("{\"action\":\"answer\",\"message\":{}}",cube);
            reject("{\"action\":\"cpp\",\"files\":[{\"path\":\"../bad\",\"source\":\"\"}]}",cube);
            reject("{\"action\":\"edit\",\"edits\":[{\"path\":\"bad\",\"old\":\"foo\",\"new\":\"\"}]}",cube);
            for(String name:new String[]{"../a.cpp","studio_assets.hpp","payload.so","a.png"}){
                Project invalid=cube.copy();
                invalid.files.put(name,"broken");
                try{invalid.check();throw new AssertionError("accepted "+name);}catch(IOException ok){}
            }
            Project tree=treeChecks(cube);
            if(largeOnly){
                tree=LargeProjectChecks.run(ctx,tree,largeMiB);
                status.putString("large","PASS · 126 files, "+largeMiB+" MiB GLB, 2K texture, >1 MiB source, saves, patch, ZIP");
            }
            status.putString("external","PASS · verbatim prompt, selected ZIP contents, size fallback, checked edits and whole replies");
            status.putString("tree","PASS · nested paths, empty folders, image/model bytes, ZIP, JSON, conflicts");
            String[] rows=Project.asset(ctx,"examples.tsv").strip().split("\n");
            int expected=Arrays.stream(rows).anyMatch(x->x.contains("\tspatial\t"))?34:31;
            check(rows.length==expected-(BuildConfig.PLAY?1:0),"catalog size");
            for(String row:rows){
                String[] cols=row.split("\t");
                Project p=Project.sample(ctx,"ondevice/"+cols[1],cols[0]).check();
                check(p.onDevice()&&p.mode.equals("cpp"),"C++ "+cols[1]);
                check(p.id().equals(Project.read(p.archive()).id()),"ZIP "+cols[1]);
                if(!p.needsZip()){
                    ByteArrayOutputStream document=new ByteArrayOutputStream();
                    p.writeDocument(document);
                    sameTree(p,Project.read(document.toByteArray()),"JSON "+cols[1]);
                }
            }
            ResponseChecks.run();
            status.putString("responses","PASS · text, image, SSE, JSON and failure handling");
            status.putString("catalog","PASS · "+rows.length+" projects, JSON, ZIP, AI instructions, entry points, invalid files");
            sendStatus(1,status);
            if(glbOnly)rows=Arrays.stream(rows).filter(s->s.contains("\tglb\t")).toArray(String[]::new);
            if(windowOnly)rows=Arrays.stream(rows).filter(s->s.contains("\ttouch\t")).toArray(String[]::new);
            if(framesOnly)rows=Arrays.stream(rows).filter(s->s.contains("\tcube\t")||s.contains("\tfullscreen\t")).toArray(String[]::new);
            if(exercise)exerciseCatalog(ctx,treeOnly?new String[0]:rows,tree);
            finish(Activity.RESULT_OK,status);
        }catch(Throwable e){
            if(browserMode!=null&&browserMode.startsWith("cli-proof-")||browserLab||gitOnly||terminalOnly||captureOnly||"awake".equals(browserMode)||agentTrial!=null||adkMcp||loginOnly||
                "feedback-ime".equals(browserMode)||"feedback".equals(browserMode)||"feedback-frame".equals(browserMode)){
                // Class and line numbers only, including failures inside Android transport adapters.
                StringBuilder trace=new StringBuilder();
                for(Throwable t=e;t!=null&&trace.length()<1500;t=t.getCause()){
                    if(trace.length()>0)trace.append(" / ");
                    trace.append(t.getClass().getName()).append(" at ");
                    Arrays.stream(t.getStackTrace()).filter(f->f.getClassName().startsWith("dev.vklab.lab."))
                        .limit(5).forEach(f->trace.append(f).append(' '));
                }
                status.putString("failure",e.getClass().getName());
                status.putString("location",trace.toString());
            }else status.putString("failure",e.toString());
            if((deviceTrial!=null||review!=null)&&e.getCause()!=null)e=e.getCause();
            if(review!=null)status.putString("failure",e.toString());
            if(boundaries||preview||skillsOnly||deviceTrial!=null||review!=null||webMedia||webCheck!=null||"runtime-web-libraries".equals(runtime))
                status.putString("location",Arrays.stream(e.getStackTrace()).limit(5).toList().toString());
            if(providers)status.putString("location",Arrays.stream(e.getStackTrace()).filter(f->f.getClassName().contains("ApiChecks")).limit(3).toList().toString());
            finish(Activity.RESULT_CANCELED,status);
        }
    }
    // Seed a previous preview, then install -r and run upgrade on the same offline test AVD.
    private void verifyUpgrade(Context ctx,boolean seed)throws Exception{
        var pkg=ctx.getPackageManager().getPackageInfo(ctx.getPackageName(),0);
        check("dev.vklab.lab".equals(ctx.getPackageName())&&"x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])
            &&(seed?"Vulkan Studio":"VicoFun").contentEquals(ctx.getApplicationInfo().loadLabel(ctx.getPackageManager()))
            &&(seed?(pkg.getLongVersionCode()==30||pkg.getLongVersionCode()>=35&&pkg.getLongVersionCode()<=48||
                pkg.getLongVersionCode()==56||pkg.getLongVersionCode()==57):pkg.getLongVersionCode()>30),"unexpected upgrade target");
        var auth=new ChatGptAuth(ctx);
        var history=new AiHistory(ctx);
        Project draft=Project.load(ctx,"work.json");
        check(draft!=null&&draft.check()!=null,"unreadable workspace");
        int saved=0;
        for(String file:ctx.fileList())if(file.startsWith("saved-")&&file.endsWith(".json")){
            Project p=Project.load(ctx,file);
            check(p!=null&&p.check().key().equals(file),"could not reopen saved project");
            saved++;
        }
        check(saved>0,"seed requires saved projects");
        String key=draft.key(),prompt="offline-upgrade-"+draft.id();
        if(seed){
            check(!auth.signedIn()&&history.enabled()&&history.list().isEmpty()&&!history.hasReply(),"needs signed-out AVD with empty history");
            fixtureLogin(ctx,false);
            history.append(history.begin(key),prompt,"legacy reply");
            // Instrumentation.finish kills this process before queued apply() writes may drain.
            check(ctx.getSharedPreferences("ai-conversations",0).edit().commit(),"flush selected conversation");
        }else{
            String id=history.selected(key);
            check(history.enabled()&&history.list().size()==1&&!history.hasReply(),"history preferences");
            check(!id.isEmpty(),"legacy selection was not persisted");
            var rows=history.turns(id);
            check(rows.length()==1&&prompt.equals(rows.getJSONObject(0).getString("user"))&&
                "legacy reply".equals(rows.getJSONObject(0).getString("assistant")),"legacy turn or draft changed");
            StudioActivity a=(StudioActivity)startActivitySync(new Intent(Intent.ACTION_MAIN).setClass(ctx,StudioActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            waitForIdleSync();
            StudioUi ui=(StudioUi)field(a,"ui");
            runOnMainSync(()->{
                check(a.unchanged(draft)&&ui.onPage(StudioUi.Page.AI)&&!a.operator.active(),"startup changed workspace");
                a.finish();
            });
            waitForIdleSync();
            history.delete(id);
            auth.deleteAccount();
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
        check(a.discardDraft()&&!a.unsaved()&&a.current().id().equals(sample.id()),"restore save");
        check(!a.discardDraft(),"clean workspace");
        a.example("ondevice/hello","Copy Test","");
        check(a.unsaved()&&!a.getFileStreamPath(a.current().key()).exists(),"unsaved example copy");
        check(a.discardDraft()&&!a.unsaved()&&a.current().name.equals(name),"restore after copy discard");
        a.open(draft);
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
        a.open(sample);
        check(a.discardDraft()&&a.current().name.equals("Hello World"),"undo draft switch");
        if(a.unsaved()){
            check(a.discardDraft()&&!a.unsaved()&&a.current().source().isEmpty(),"empty fallback");
            check(!a.getFileStreamPath(a.current().key()).exists(),"empty draft wrote a named save");
        }
    }

    void inputEvent(long t,int action,int[] ids,float... positions){
        inputEventAt(t,android.os.SystemClock.uptimeMillis(),action,ids,positions);
    }
    private void inputEventAt(long t,long at,int action,int[] ids,float... positions){
        var properties=new android.view.MotionEvent.PointerProperties[ids.length];
        var coords=new android.view.MotionEvent.PointerCoords[ids.length];
        for(int i=0;i<ids.length;i++){
            var pointer=properties[i]=new android.view.MotionEvent.PointerProperties();
            pointer.id=ids[i];pointer.toolType=android.view.MotionEvent.TOOL_TYPE_FINGER;
            var point=coords[i]=new android.view.MotionEvent.PointerCoords();
            point.x=positions[2*i];point.y=positions[2*i+1];point.size=.2f;point.pressure=1;
        }
        var event=android.view.MotionEvent.obtain(t,at,action,ids.length,
            properties,coords,0,0,1,1,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0);
        try{sendPointerSync(event);}finally{event.recycle();}
    }
    String waitLog(StudioUi ui,String text)throws Exception{
        return waitLog(ui,text,1);
    }
    String waitLog(StudioUi ui,String text,int count)throws Exception{
        String[] log={""};
        for(int i=0;i<90;i++){
            runOnMainSync(()->log[0]=ui.console.getText().toString());
            if(log[0].split(java.util.regex.Pattern.quote(text),-1).length>count)return log[0];
            Thread.sleep(80);
        }
        throw new AssertionError(text+" missing: "+log[0].substring(Math.max(0,log[0].length()-400)));
    }
    void saveScreen(StudioActivity a,java.io.File folder,String name)throws Exception{
        var bitmap=screenCopy(a,true);
        check(bitmap!=null,"copy "+name);
        try(var file=new java.io.FileOutputStream(new java.io.File(folder,name+".png"))){
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,file);
        }
        bitmap.recycle();
    }
    void verifyWindow(StudioActivity a,StudioUi ui,java.io.File folder)throws Exception{
        int[] pos=new int[2],small=new int[2],large=new int[2];
        runOnMainSync(()->{
            check(ui.canvas.getChildAt(0) instanceof android.view.SurfaceView,"SurfaceView");
            ui.canvas.getLocationOnScreen(pos);
            small[0]=ui.canvas.getWidth();small[1]=ui.canvas.getHeight();
        });
        float l=pos[0]+small[0]*.18f,r=pos[0]+small[0]*.82f,y=pos[1]+small[1]*.5f;
        long t=android.os.SystemClock.uptimeMillis();
        inputEvent(t,0,new int[]{7},l,y);
        waitLog(ui,"id=7 ball=");
        inputEvent(t,5|(1<<8),new int[]{7,2},l,y,r,y);
        waitLog(ui,"active=2");
        inputEvent(t,2,new int[]{7,2},l,y-110,r,y+110);
        Thread.sleep(320);
        saveScreen(a,folder,"dual-touch");
        inputEvent(t,6,new int[]{7,2},l,y-110,r,y+110);
        String after=waitLog(ui,"release id=7");
        check(!after.contains("release id=2"),"remaining finger prematurely released");
        inputEvent(t,2,new int[]{2},r,y-100);
        Thread.sleep(150);
        inputEvent(t,1,new int[]{2},r,y-100);
        waitLog(ui,"release id=2");
        // A synchronous injection can block on the emulator for longer than a tap.
        // Use a known gesture duration, independent of delivery latency.
        t=android.os.SystemClock.uptimeMillis()-40;
        inputEventAt(t,t,0,new int[]{5},l,y);
        inputEventAt(t,t+40,1,new int[]{5},l,y);
        waitLog(ui,"tap id=5");
        t=android.os.SystemClock.uptimeMillis();
        inputEvent(t,0,new int[]{9},r,y);
        waitLog(ui,"id=9 ball=");
        inputEvent(t,3,new int[]{9},r,y);
        waitLog(ui,"release id=9");
        // Keep the left contact down while tapping twice with a reused ID on the right.
        t=android.os.SystemClock.uptimeMillis();
        inputEvent(t,0,new int[]{12},l,y);
        waitLog(ui,"id=12 ball=");
        for(int count=1;count<=2;count++){
            long tap=Math.max(t,android.os.SystemClock.uptimeMillis()-40);
            inputEventAt(t,tap,5|(1<<8),new int[]{12,4},l,y,r,y);
            inputEventAt(t,tap+40,6|(1<<8),new int[]{12,4},l,y,r,y);
            waitLog(ui,"tap id=4 ",count);
        }
        inputEvent(t,2,new int[]{12},l,y-60);
        String held=waitLog(ui,"tap id=4 ");
        check(held.split("tap id=4 ",-1).length==3&&!held.contains("release id=12"),
            "lost tap or released held contact");
        inputEvent(t,1,new int[]{12},l,y-60);
        waitLog(ui,"release id=12");

        // A MOVE delivered after a pause/resize must not recreate a discarded drag.
        var tracker=new TouchPacket(a);
        android.view.MotionEvent down=android.view.MotionEvent.obtain(t,t,0,l,y,0);
        android.view.MotionEvent move=android.view.MotionEvent.obtain(t,t+30,2,r,y,0);
        try{
            check(tracker.encode(down,small[0],small[1]).length==1,"start tracking");
            tracker.reset();
            check(tracker.encode(move,small[0],small[1]).length==0,"stale drag after reset");
        }finally{down.recycle();move.recycle();}
        runOnMainSync(()->a.full(true));
        Thread.sleep(900);
        runOnMainSync(()->{large[0]=ui.canvas.getWidth();large[1]=ui.canvas.getHeight();});
        check(large[1]>small[1],"unexpected full size");
        String full=large[0]+"x"+large[1],preview=small[0]+"x"+small[1];
        waitLog(ui,"size="+full+" presented");
        saveScreen(a,folder,"resized-full");
        runOnMainSync(()->a.full(false));
        String result=waitLog(ui,"size="+preview+" presented");
        check(result.lastIndexOf("size="+preview+" presented")>result.indexOf("size="+full+" presented"),"resize back");
        saveScreen(a,folder,"resized-back");
        runOnMainSync(a::toggleViewport);
        Thread.sleep(550);
        runOnMainSync(()->{
            check(a.deviceActive()&&ui.collapsed&&ui.device.getText().toString().contains(a.getString(R.string.ui_paused_prefix)),"hidden pause");
            a.playback();
        });
        Thread.sleep(650);
        runOnMainSync(()->check(a.deviceActive()&&!ui.collapsed&&ui.device.getText().toString().contains(a.getString(R.string.ui_running)),"resume"));
        saveScreen(a,folder,"resumed");
        Bundle report=new Bundle();
        report.putString("window","PASS · two fingers 7+2, release 7 before 2, brief tap 5, cancel 9, hold 12 + tap 4 twice, reset, "+
            preview+" > "+full+" > "+preview+", collapse, resume, PixelCopy");
        sendStatus(3,report);
    }

    static Object field(Object owner,String name)throws Exception{
        if("confirmation".equals(name)){
            var getter=owner.getClass().getDeclaredMethod(name);getter.setAccessible(true);return getter.invoke(owner);
        }
        var f=owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }
    // A live Vulkan viewport can keep the main queue busy indefinitely on software GPUs.
    // Synchronize with a traversal instead of waiting for an empty message queue.
    void waitForUiFrame()throws Exception{
        if(!operatorOnly){waitForIdleSync();return;}
        var done=new java.util.concurrent.CountDownLatch(1);
        var main=new android.os.Handler(android.os.Looper.getMainLooper());
        main.post(()->android.view.Choreographer.getInstance().postFrameCallback(time->main.post(done::countDown)));
        check(done.await(15,TimeUnit.SECONDS),"UI frame timeout");
    }
    void uiScreen(String name)throws Exception{
        waitForUiFrame();
        Thread.sleep(330);
        var image=getUiAutomation().takeScreenshot();
        try(var out=new java.io.FileOutputStream(new java.io.File(getTargetContext().getCacheDir(),"editor-"+name+".png"))){
            image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
        }
        image.recycle();
    }
    // Static checkpoints only. Keep invitation URLs, user projects and provider data out of adb output.
    void checkpoint(String label){
        var stage=new Bundle();
        stage.putString("checkpoint",label);
        sendStatus(8,stage);
    }
    void press(String label)throws Exception{
        clickButton(label);
        waitForUiFrame();
    }
    // Use only in a disposable, signed-out test environment.
    private static void checkXrLink(Context ctx,Project project,ElfEntry.Entry entry,boolean usesLoader)throws Exception{
        var file=new LocalClang(ctx).build(project,s->android.util.Log.i("QA",s));
        var entries=ElfEntry.read(file);
        entries.remove(ElfEntry.Entry.VR_CONTEXT);
        check(entries.equals(Set.of(entry)),"expected "+entry+", got "+entries);
        String binary=new String(java.nio.file.Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.ISO_8859_1);
        check(binary.contains("libopenxr_loader.so")==usesLoader,"unexpected loader linkage for "+entry);
    }

    // Fixture supplied by the test APK only, independent of the app's catalog.
    private void verifySpatialContext(Context ctx,String mode)throws Exception{
        boolean mixed=mode.equals("spatial-mixed"),vr=mode.equals("spatial-vr"),fallback=mode.equals("spatial-fallback");
        String source=Project.asset(getContext(),"volume.cpp");
        var a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        var results=new ArrayBlockingQueue<JSONObject>(1);
        Project[] original={null};
        try{
            awaitUi(a::foreground,"editor foreground");
            if(fallback){
                // Simulate failed package discovery without changing the installed runtime.
                var available=StudioUi.class.getDeclaredField("spatialAvailable");
                available.setAccessible(true);
                available.setBoolean(ui,false);
                var standalone=new Project("Unsupported","cpp",Map.of("main.cpp","#include <studio_spatial.hpp>\nextern \"C\" int studio_spatial_main(const StudioSpatialContext*){return 7;}")).check();
                runOnMainSync(()->runner.start(standalone,"",results::offer));
                awaitUi(()->!runner.active(),"skip unsupported standalone");
                var skipped=results.remove();
                check("ok".equals(skipped.optString("status"))&&!skipped.optBoolean("executed",true)&&!skipped.has("exitCode")&&
                    ui.console.getText().toString().contains(a.getString(R.string.ui_no_pico_spatial_runtime_skipping_spatial)),ui.console.getText().toString());
            }else check(ui.spatialAvailable,"no spatial runtime");
            if(mixed){
                Project p=Project.sample(ctx,"ondevice/touch","Mixed");
                p.files.put("volume.cpp",source.replace("int main()", "int runVolume()"));
                p.files.compute("main.cpp",(k,v)->"""
                    #include <studio_spatial.hpp>
                    #include <thread>
                    int runVolume();
                    """+v.replace("audio::Player player;", """
                        auto* host = studio::spatial_context();
                        int volumeResult = 0;
                        std::thread worker;
                        if (host) worker = std::thread([&]{
                            JNIEnv* env = nullptr;
                            if (host->vm->AttachCurrentThread(&env, nullptr) != JNI_OK) { volumeResult=1; return; }
                            auto* local = studio::spatial_context();
                            volumeResult = local && local->env == env ? runVolume() : 1;
                            host->vm->DetachCurrentThread();
                        });
                        """).replace("int idle = scene.finish();","int idle = scene.finish(); if(worker.joinable()) worker.join();")
                        .replace("auto bounds = studio::window_size();","if(auto* h=studio::spatial_context(); h && h->stop_requested()) break; auto bounds=studio::window_size();")
                        .replace("studio::frame_presented();","studio::frame_presented(); if(frames==90) puts(\"Vulkan frame 90\");"));
                check(p.check().graphics()&&p.spatial(),"hybrid source");
                runOnMainSync(()->runner.start(p,"",results::offer));
            }else if(vr){
                check(ui.xrAvailable,"requires OpenXR runtime");
                var p=new Project("VR + Spatial","cpp",Map.of("volume.cpp",source.replace("int main()", "int runVolume()"),"main.cpp","""
                    #define XR_USE_PLATFORM_ANDROID
                    #include <studio_vr.hpp>
                    #include <studio_spatial.hpp>
                    #include <openxr/openxr.h>
                    #include <openxr/openxr_platform.h>
                    #include <cstdio>
                    int runVolume();
                    extern "C" void studio_vr_enter(const StudioVrContext* vr) {
                        auto* host = studio::spatial_context();
                        if (!host || host->env != vr->env) return;
                        PFN_xrInitializeLoaderKHR init = nullptr;
                        xrGetInstanceProcAddr(XR_NULL_HANDLE,"xrInitializeLoaderKHR",reinterpret_cast<PFN_xrVoidFunction*>(&init));
                        XrLoaderInitInfoAndroidKHR info{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR};
                        info.applicationVM=vr->vm; info.applicationContext=vr->activity;
                        if (!init || XR_FAILED(init(reinterpret_cast<XrLoaderInitInfoBaseHeaderKHR*>(&info)))) return;
                        uint32_t count = 0;
                        if (XR_FAILED(xrEnumerateInstanceExtensionProperties(nullptr,0,&count,nullptr))) return;
                        printf("OpenXR extensions=%u\\n",count);
                        runVolume();
                    }
                    """)).check();
                runOnMainSync(()->runner.start(p,"",results::offer));
                awaitUi(()->runner.running()||!runner.active(),"VR load");
                check(runner.running(),ui.console.getText().toString());
                runOnMainSync(runner::enterXr);
            }else if(fallback&&!headsetPreview(ctx)){
                // The normal app must not replace the editor draft for this runtime probe.
                var ring=new Project("Fallback","cpp",Map.of("main.cpp",source)).check();
                runOnMainSync(()->runner.start(ring,"",results::offer));
            }else{
                check(headsetPreview(ctx),"preview only");
                Project hello=Project.sample(ctx,"ondevice/hello","Hello ECS");
                runOnMainSync(()->{
                    original[0]=a.current().copy();
                    a.loadDraft(hello);
                    runner.start(hello,"",results::offer);
                });
                awaitUi(()->!runner.active(),"console before edit");
                String before=ui.console.getText().toString();
                check(results.remove().optInt("exitCode",-1)==0&&before.contains("isolated uid=")&&before.contains("Hello World"),before);
                var command=StudioActions.parse(Protocol.obj("action","write","path","main.cpp","text",source).toString());
                runOnMainSync(()->{
                    var actions=new StudioActions(a,ui,runner,false);
                    actions.backed=true; // original draft retained in memory, leave before.json untouched
                    try{actions.execute(command);}catch(Exception e){throw new AssertionError(e);}
                    Project next=a.current().copy();
                    check(next.spatial()&&!next.graphics()&&next.name.equals(hello.name)&&next.files.size()==1,"AI write");
                    runner.start(next,"",results::offer);
                });
            }
            for(int n=0;n<200;n++){
                String log=ui.console.getText().toString();
                if(!runner.active()||log.contains("ECS ring presented")&&(!mixed||log.contains("Vulkan frame 90")))break;
                Thread.sleep(100);
            }
            String log=ui.console.getText().toString();
            var report=new Bundle();report.putString("project",log);sendStatus(1,report);
            if(fallback){
                check(!runner.active()&&results.remove().optInt("exitCode",-1)==0&&log.contains("Spatial unavailable")&&log.contains("isolated uid="),log);
            }else{
                check(runner.running()&&log.contains("ECS ring presented")&&log.contains("graphics uid="),log);
                if(mixed)check(log.contains("Vulkan frame 90")&&log.contains("vkQueuePresentKHR=0"),log);
                if(vr)check(log.contains("OpenXR extensions="),log);
                Thread.sleep(3400);
                if(vr){runOnMainSync(runner::exitXr);awaitUi(()->!runner.inXr(),"exit VR");}
                check(runner.running(),"early exit");
            }
        }finally{
            runOnMainSync(()->{
                if(runner.inXr())runner.exitXr();
                runner.stop();
                if(original[0]!=null){a.loadDraft(original[0]);a.persist();}
                a.finish();
            });
        }
    }

    private void verifyGalleryGraphics(Context ctx,boolean xr)throws Exception{
        var p=Project.sample(ctx,xr?"ondevice/spatial_xr":"ondevice/spatial_ui",
            xr?"PICO Spatial · 3 混合渲染":"PICO Spatial · 2 平面交互").check();
        check(p.graphics()&&p.spatial()&&p.vr()==xr,"graphic entry");
        check(p.files.values().stream().noneMatch(v->v.contains("StageCreateArgs")),"only volume");
        check(Project.read(p.archive()).id().equals(p.id()),"hybrid ZIP");
        if(xr){
            // Confirm all three loops progress after a real non-empty xrEndFrame.
            p.files.compute("main.cpp",(k,v)->"#include <atomic>\nstd::atomic<bool> stereoSubmitted{false};\n"+
                v.replace("studio::vr_frame_presented();","studio::vr_frame_presented(); stereoSubmitted=true;"));
            for(String file:List.of("preview.cpp","volume.cpp")){
                String anchor=file.equals("preview.cpp")?"studio::frame_presented();":"program.yaw = yaw.load();";
                p.files.compute(file,(k,v)->"#include <atomic>\nextern std::atomic<bool> stereoSubmitted;\n"+
                    v.replace(anchor,anchor+" static bool counted=false; if(stereoSubmitted && !counted){counted=true;puts(\"After stereo "+file+"\");}"));
            }
        }
        var a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        Project[] original={null};
        try{
            awaitUi(a::foreground,"editor foreground");
            runOnMainSync(()->{
                original[0]=a.current().copy();
                a.loadDraft(p);
                runner.start(p,"",r->{});
            });
            awaitUi(()->!runner.active()||(ui.console.getText().toString().contains("Spatial presenting 1")&&
                ui.console.getText().toString().contains("vkQueuePresentKHR=0")),"volume loaded");
            String first=ui.console.getText().toString();
            check(runner.running()&&first.contains("graphics uid=")&&first.contains("vkQueuePresentKHR=0"),first);
            if(xr){
                check(ui.xrAvailable,"needs OpenXR");
                runOnMainSync(runner::enterXr);
                for(int i=0;i<200&&runner.active();i++){
                    Thread.sleep(100);
                    String s=ui.console.getText().toString();
                    if(s.contains("After stereo preview.cpp")&&s.contains("After stereo volume.cpp"))break;
                }
            }else{
                // A horizontal drag on the cyan track must reach the Vulkan program.
                // Creating a Volume may temporarily move focus off the preview.
                var screen=(android.view.View)field(runner,"screen");
                awaitUi(()->a.foreground()&&screen!=null&&screen.isShown()&&screen.hasWindowFocus()
                    &&screen.getWidth()>0&&screen.getHeight()>0&&runner.hasFrame(),"focused Spatial preview");
                var drag=new ArrayBlockingQueue<Boolean>(1);
                runOnMainSync(()->runner.gesture(this,Protocol.obj("x",500,"y",290,"endX",640,"endY",290,
                    "durationMs",200),()->true,drag::offer));
                check(Boolean.TRUE.equals(drag.poll(2,TimeUnit.SECONDS)),"yaw drag");
            }
            Thread.sleep(3200);
            String log=ui.console.getText().toString();
            Bundle progress=new Bundle();progress.putString("render",log);sendStatus(1,progress);
            check(runner.running()&&!runner.paused()&&!log.contains("Spatial requested Stage"),log);
            if(xr){
                check(log.contains("xrEndFrame=0 stereo=")&&log.contains("After stereo preview.cpp")&&log.contains("After stereo volume.cpp"),log);
                runOnMainSync(runner::exitXr);
                awaitUi(()->!runner.inXr(),"VR closed");
                check(runner.running(),"2D survived VR");
            }else check(log.contains("ball=0"),log);
        }finally{
            runOnMainSync(()->{
                if(runner.inXr())runner.exitXr();
                runner.stop();
                if(original[0]!=null){a.loadDraft(original[0]);a.persist();}
                a.finish();
            });
        }
    }

    private void verifyGltf(Context ctx)throws Exception{
        var hits=SdkHeaders.query(ctx.getAssets(),Protocol.obj("action","sdk_search","path","tiny_gltf_v3.h","text","tg3_write_to_memory("));
        check(hits.getJSONArray("matches").length()>0,"TinyGLTF header");
        var sample=RuntimeChecks.consoleModel(ctx,"TinyGLTF");
        check(!sample.graphics()&&!sample.spatial()&&sample.files.size()==3,"self-contained C++ example");
        var ship=Project.sample(ctx,"ondevice/glb","Dawn");
        var mesh=new Project("Mesh","cpp",Map.of("assets/dawn.glb",ship.files.get("assets/dawn.glb"),
            "glb.hpp",ship.files.get("glb.hpp"),"main.cpp","""
                #include "studio_assets.hpp"
                #include "glb.hpp"
                int main() {
                    glb::Mesh ship(studio::assets_dawn_glb,sizeof(studio::assets_dawn_glb));
                    return ship.vertices.size()!=4380 || ship.indices.size()!=2252*3;
                }
                """)).check();
        var a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        try{
            awaitUi(a::foreground,"editor foreground");
            for(var p:List.of(sample,mesh)){
                var results=new ArrayBlockingQueue<JSONObject>(1);
                runOnMainSync(()->runner.start(p,"",results::offer));
                awaitUi(()->!runner.active(),"glTF console");
                String output=ui.console.getText().toString();
                check(output.contains("isolated uid=")&&output.contains(p==sample?"TinyGLTF round-trip OK":"GLB: 4380 vertices, 2252 triangles")
                    &&results.element().optInt("exitCode",-1)==0,output);
                Bundle progress=new Bundle();
                progress.putString("console",output);
                sendStatus(1,progress);
            }
        }finally{runOnMainSync(()->{runner.stop();a.finish();});}
    }

    private void verifySdkHeaders(Context ctx)throws Exception{
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&android.os.Build.MODEL.contains("sdk_gphone")
            &&!new ChatGptAuth(ctx).signedIn(),"use the signed-out phone AVD");
        var assets=ctx.getAssets();
        check(StudioFunctions.guide(ctx.getPackageName()).contains("AppFunctions · "+ctx.getPackageName()+"\n"),"AppFunctions target package");
        for(boolean remote:List.of(true,false)){
            JSONObject catalog=StudioActions.catalog(remote);
            for(String name:List.of("sdk_list","sdk_search","sdk_read"))
                check(catalog.has(name)&&StudioActions.TOOL_GUIDE.contains(name)&&SharePrompt.DIRECT.contains(name),"missing "+name);
        }
        for(String path:List.of("../main.cpp","/proc/self/maps","lib/x86_64/libvulkan.so","sdk.version",
                "main.cpp","include/../SpatialPack.h","toolchain/studio_pause.c","assets/examples.tsv","")){
            invalid(path,()->SdkHeaders.query(assets,Protocol.obj("action","sdk_read","path",path)));
        }
        var page=SdkHeaders.query(assets,Protocol.obj("action","sdk_list","path","c++/v1/"));
        var next=SdkHeaders.query(assets,Protocol.obj("action","sdk_list","path","c++/v1/","offset",page.getInt("next")));
        check(page.getInt("total")>48&&!page.getJSONArray("paths").getString(0).equals(next.getJSONArray("paths").getString(0)),"list page");
        for(var entry:Map.of("vulkan/","vkCreateInstance(","openxr/openxr.h","xrCreateInstance(",
                "c++/v1/vector","class vector","studio_input.hpp","target_fps(","studio_spatial.hpp","spatial_context(").entrySet()){
            var hits=SdkHeaders.query(assets,Protocol.obj("action","sdk_search","path",entry.getKey(),"text",entry.getValue()));
            var hit=hits.getJSONArray("matches").getJSONObject(0);
            var text=SdkHeaders.query(assets,Protocol.obj("action","sdk_read","path",hit.getString("path"),
                "line",hit.getInt("line"),"limit",160)).getString("text");
            check(text.split("\n")[0].contains(entry.getValue()),"wrong line "+hit);
            android.util.Log.i("StudioHeaders",hit.toString());
        }
        var query=Protocol.obj("action","sdk_search","text","typedef","path","openxr/openxr.h");
        var hits=SdkHeaders.query(assets,query);
        var hit=SdkHeaders.query(assets,query.put("offset",hits.getInt("next"))).getJSONArray("matches").getJSONObject(0);
        var read=Protocol.obj("action","sdk_read","path",hit.getString("path"),"line",hit.getInt("line"),"limit",7);
        var first=SdkHeaders.query(assets,read);
        read.remove("line");
        var rest=SdkHeaders.query(assets,read.put("offset",first.getInt("next")).put("limit",300));
        check((first.getString("text")+rest.getString("text")).split("\n")[0].strip().equals(hit.getString("context")),"search / read page "+hit);
        long start=android.os.SystemClock.elapsedRealtime();
        check(SdkHeaders.query(assets,Protocol.obj("action","sdk_search","text","__studio_missing_symbol_98"))
            .getJSONArray("matches").length()==0,"absent symbol");
        android.util.Log.i("StudioHeaders","full scan ms="+(android.os.SystemClock.elapsedRealtime()-start));

        var a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Project[] before={null};
        class Script implements ProviderChecks.Reply {
            volatile int step;
            volatile boolean complete;
            volatile Throwable failure;
            public void completed(String answer){complete="verified".equals(answer);}
            public String respond(JSONObject result,android.graphics.Bitmap frame)throws Exception{
                try{
                    check(!result.has("error"),"step "+step+" "+result.optString("error"));
                    return switch(step++){
                        case 0 -> Protocol.obj("action","sdk_list","path","spatialpack").toString();
                        case 1 -> {
                            check(result.getJSONArray("paths").toString().contains("SpatialPack.h"),"Spatial missing");
                            yield Protocol.obj("action","sdk_search","path","SpatialPack.h","text","WindowContainerCreateArgs& setActivityClass(").toString();
                        }
                        case 2 -> {
                            var found=result.getJSONArray("matches").getJSONObject(0);
                            android.util.Log.i("StudioHeaders","Agent "+found);
                            yield Protocol.obj("action","sdk_read","path",found.getString("path"),"line",found.getInt("line")).toString();
                        }
                        case 3 -> {
                            String declaration=result.getString("text").split("\n")[0].strip();
                            check(declaration.contains("setActivityClass(void* activityClass"),declaration);
                            String method=declaration.substring(declaration.indexOf("& ")+2,declaration.indexOf('('));
                            String code="#include <SpatialPackLoader.h>\n#include <type_traits>\n#include <cstdio>\n"+
                                "using Args=spatialpack::WindowContainerCreateArgs;\n"+
                                "static_assert(std::is_same_v<decltype(&Args::"+method+"), Args& (Args::*)(void*)>);\n"+
                                "int main(){puts(\"SDK signature OK\");return 0;}\n";
                            yield Protocol.obj("action","write","path","main.cpp","text",code,"then","run","capture",0).toString();
                        }
                        case 4 -> {
                            check(result.getJSONObject("report").getInt("exitCode")==0&&result.getString("log").contains("SDK signature OK"),result.toString());
                            yield Protocol.obj("action","done","message","verified").toString();
                        }
                        default -> throw new AssertionError("extra step");
                    };
                }catch(Throwable t){failure=t;throw new IOException("SDK check failed");}
            }
        }
        var script=new Script();
        try{
            awaitUi(a::foreground,"foreground");
            runOnMainSync(()->{
                before[0]=a.current().copy();
                a.loadDraft(new Project("HeaderCheck","cpp",Map.of("main.cpp","int main() { return 0; }\n")));
                ProviderChecks.begin(a,"检查 SDK",new StudioOperator.Grant(false),script,null);
            });
            awaitUi(()->!a.operator.active(),"header agent");
            if(script.failure!=null)throw new AssertionError("SDK step "+script.step,script.failure);
            check(script.complete,"did not complete at step "+script.step);
        }finally{
            runOnMainSync(()->{
                a.operator.interrupt("test complete");
                if(before[0]!=null){a.loadDraft(before[0]);a.persist();}
                a.finish();
            });
        }
    }

    // Run the shipped catalog copies on a stock Android AVD, with real package
    // discovery. A successful link alone doesn't exercise the Android linker.
    private void verifyVolumePivot(Context ctx,DeviceRunner runner,StudioUi ui)throws Exception{
        var p=Project.sample(ctx,"ondevice/spatial","Volume pivot");
        byte[] glb;
        try(var in=ctx.getAssets().open("ondevice/spatial/assets/dawn.glb")){glb=in.readAllBytes();}
        var buffer=java.nio.ByteBuffer.wrap(glb).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        var doc=new JSONObject(new String(glb,20,buffer.getInt(12),UTF_8));
        int index=doc.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives").getJSONObject(0)
            .getJSONObject("attributes").getInt("POSITION");
        var positions=doc.getJSONArray("accessors").getJSONObject(index);
        String[] center=new String[3];
        for(int i=0;i<3;i++)center[i]=Float.toString((float)((positions.getJSONArray("min").getDouble(i)
            +positions.getJSONArray("max").getDouble(i))*.5))+"f";
        // Independently rotate the real asset center using Rx followed by Ry.
        p.files.put("main.cpp","""
            #include "gallery.hpp"
            int main(){
                using namespace gallery;
                Vector3f c{%s};
                constexpr float factor=.001f;
                Placement first{volumeCenter(520,factor),true}, second=first;
                Placement stage{{.55f,1.45f,-1.8f},false};
                // Early resize, unrelated ID, coalescing, invalid size, non-cubic volume.
                resizeVolume(11,600,700,300);
                resizeVolume(22,500,450,840);
                resizeVolume(11,630,320,400);
                resizeVolume(11,630,320,0);
                if (!events.empty()) return 4;
                notify(11,Event::Foreground);
                first.applyResize(11,factor);
                second.applyResize(22,factor);
                if (std::abs(first.position.z-.2f)>1e-6f || std::abs(second.position.z-.42f)>1e-6f) return 5;
                resizeVolume(33,600,300,500);
                stage.applyResize(33,factor);
                if (stage.position.z!=-1.8f) return 6;
                resizeVolume(22,300,300,100);
                notify(22,Event::Destroyed);
                second.applyResize(22,factor);
                if (std::abs(second.position.z-.42f)>1e-6f) return 7;
                for (int depth : {400,760,350,350}) {
                    resizeVolume(11,560,380,depth);
                    first.applyResize(11,factor);
                    Vector3f target=first.position;
                    if (target.x || target.y || std::abs(target.z-depth*.0005f)>1e-6f) return 8;
                    if (std::abs(c.y)<.1f || std::abs(c.z)<.05f) return 2;
                    for(float x : {0.f, .663225f, -1.2f}) for(float y : {0.f, .436332f, 1.570796f, -2.1f}){
                        float sx=std::sin(x/2), cx=std::cos(x/2), sy=std::sin(y/2), cy=std::cos(y/2);
                        Quaternionf q; q.x=cy*sx; q.y=sy*cx; q.z=-sy*sx; q.w=cy*cx;
                        auto t=centeredPosition(target,c,.23f,q);
                        float h=c.y*std::cos(x)-c.z*std::sin(x), z=c.y*std::sin(x)+c.z*std::cos(x);
                        if (std::abs(t.x+.23f*(c.x*std::cos(y)+z*std::sin(y)))>1e-6f ||
                            std::abs(t.y+.23f*h)>1e-6f ||
                            std::abs(t.z-depth*.0005f+.23f*(z*std::cos(y)-c.x*std::sin(y)))>1e-6f) return 3;
                    }
                }
                clearEvents();
                if (!pendingSizes.empty() || !events.empty()) return 9;
                puts("Dawn pivot OK");
            }
            """.formatted(String.join(",",center)));
        var results=new ArrayBlockingQueue<JSONObject>(1);
        runOnMainSync(()->runner.start(p,"",results::offer));
        awaitUi(()->!runner.active(),"volume pivot");
        String log=ui.console.getText().toString();
        check(log.contains("Dawn pivot OK")&&results.element().optInt("exitCode",-1)==0,log);
        var status=new Bundle();status.putString("pivot","Dawn "+Arrays.toString(center)+" centered at 12 rotations × 4 depth events, two volumes and Stage isolated");
        sendStatus(1,status);
    }
    private void verifySpatialPhone(Context ctx,boolean loaderOnly,boolean independent)throws Exception{
        check(Set.of("dev.vklab.lab","dev.vklab.lab.spatial").contains(ctx.getPackageName())&&
            "x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&android.os.Build.MODEL.contains("sdk_gphone"),
            "use a disposable phone AVD");
        var a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        Project[] original={null};
        try{
            awaitUi(a::foreground,"phone editor");
            check(!ui.spatialAvailable&&!ui.xrAvailable,"requires a phone without Spatial or OpenXR");
            if(loaderOnly){
                // Separate probe: supply a real JNI context despite the missing
                // runtime. Don't change the catalog test's discovery result.
                var available=StudioUi.class.getDeclaredField("spatialAvailable");
                available.setAccessible(true);
                available.setBoolean(ui,true);
                var probe=new Project("Loader probe","cpp",Map.of("main.cpp","""
                    #include <studio_spatial.hpp>
                    #include <SpatialPackLoader.h>
                    #include <cstdio>
                    int main(){
                        auto* host = studio::spatial_context();
                        if (!host) return 4;
                        bool ok = spatialpack::SpatialPackLoader::load(host->env,host->application);
                        bool pending = host->env->ExceptionCheck();
                        printf("SpatialPackLoader::load returned %d, pending JNI exception=%d\\n", int(ok), int(pending));
                        return pending ? 2 : ok ? 3 : 0;
                    }
                    """)).check();
                var results=new ArrayBlockingQueue<JSONObject>(1);
                runOnMainSync(()->runner.start(probe,"",results::offer));
                awaitUi(()->!runner.active(),"loader probe complete");
                String log=ui.console.getText().toString();
                Bundle progress=new Bundle();progress.putString("loaderProbe",log);sendStatus(1,progress);
                check(log.contains("graphics uid=")&&log.contains("returned 0, pending JNI exception=0")&&results.element().optInt("exitCode",-1)==0,log);
                return;
            }
            if(!independent)runOnMainSync(()->original[0]=a.current().copy());
            verifyVolumePivot(ctx,runner,ui);
            if(independent){
                var ring=new Project("ECS ring","cpp",Map.of("main.cpp",Project.asset(getContext(),"volume.cpp"))).check();
                var result=new ArrayBlockingQueue<JSONObject>(1);
                runOnMainSync(()->{ui.console.setText("");runner.start(ring,"",result::offer);});
                awaitUi(()->!runner.active()&&!result.isEmpty(),"standalone ring");
                String log=ui.console.getText().toString();
                check(log.contains("Spatial unavailable, skipping volume")&&result.element().optInt("exitCode",-1)==0,log);
                Bundle status=new Bundle();status.putString("ring","PASS · standalone compile, link and fallback");sendStatus(1,status);
            }
            int tested=0;
            for(String row:Project.asset(ctx,"examples.tsv").split("\n")){
                String[] cols=row.split("\t");
                String id=cols[1];
                if(!id.startsWith("spatial"))continue;
                Project p=Project.sample(ctx,"ondevice/"+id,cols[0]).check();
                var results=new ArrayBlockingQueue<JSONObject>(1);
                if(independent){
                    // Run untouched bundled sources in the test runner. Leave the user's draft and permissions alone.
                    runOnMainSync(()->{
                        a.codePage();ui.setCollapsed(false);ui.console.setText("");
                        runner.start(p,"",results::offer);
                    });
                }else{
                    runOnMainSync(()->{
                        a.loadDraft(p);a.runCurrent();
                        check(a.deviceActive(),"bundled Spatial source unexpectedly blocked");
                    });
                }
                awaitUi(()->(!runner.active()&&(independent?!results.isEmpty():a.report().has("exitCode")))||
                    ui.console.getText().toString().contains("vkQueuePresentKHR=0"),id+" launch");
                String log=ui.console.getText().toString();
                Bundle progress=new Bundle();progress.putString(id,log);sendStatus(1,progress);
                check((log.contains("LLD exit=0")||log.contains(a.getString(R.string.build_reused)))&&!log.contains("Spatial session started"),log);
                if(id.equals("spatial")){
                    check(!runner.active()&&(independent?results.element():a.report()).optInt("exitCode",-1)==0&&
                        log.contains("isolated uid=")&&log.contains("已跳过空间容器"),log);
                }else{
                    check(log.contains("Spatial unavailable. Vulkan continues.")&&log.contains("vkQueuePresentKHR=0"),log);
                    if(!independent&&id.equals("spatial_xr")){
                        runOnMainSync(ui.vr::performClick);
                        awaitUi(()->ui.console.getText().toString().contains(a.getString(R.string.ui_openxr_support)),"VR support guidance");
                    }
                    Thread.sleep(5000);
                    runOnMainSync(()->check(runner.running()&&!runner.paused()&&!runner.inXr(),id+" lost preview"));
                    saveScreen(a,ctx.getCacheDir(),id+"-viewport");
                }
                uiScreen(id+"-phone");
                runOnMainSync(a::stopButton);
                tested++;
            }
            check(tested==3,"expected three Spatial samples");
        }finally{
            runOnMainSync(()->{
                runner.stop();
                if(original[0]!=null){a.loadDraft(original[0]);a.persist();}
                a.finish();
            });
        }
    }

    private void verifySpatial(Context ctx, String mode)throws Exception{
        check(!new ChatGptAuth(ctx).signedIn(),"requires signed-out test device");
        if(mode.startsWith("spatial-phone")||mode.equals("spatial-centers")){
            verifySpatialPhone(ctx,mode.equals("spatial-phone-loader"),mode.equals("spatial-centers"));return;
        }
        if(mode.equals("spatial-ui")||mode.equals("spatial-xr")){verifyGalleryGraphics(ctx,mode.equals("spatial-xr"));return;}
        if(Set.of("spatial-console","spatial-mixed","spatial-vr","spatial-fallback").contains(mode)){
            verifySpatialContext(ctx,mode);
            return;
        }
        boolean single=mode.equals("spatial-single");
        boolean close=mode.equals("spatial-close");
        int expected=single?1:2;
        Project sample=Project.sample(ctx,"ondevice/spatial","Gallery").check();
        check(sample.spatial()&&!sample.vr()&&!sample.graphics(),"independent spatial entry");
        check(Project.read(sample.archive()).id().equals(sample.id()),"Spatial ZIP");
        if(close){
            // Finish only the first Android host. Its sibling must keep presenting.
            sample.files.compute("gallery.hpp",(k,v)->v.replace("if (!alive) break;", """
                static bool sent = false;
                if (!sent && ready == 2) {
                    sent = true;
                    auto first = activities.at(volumes[0].id);
                    auto finish = env->GetMethodID(host->activity_class, "finish", "()V");
                    env->CallVoidMethod(first, finish);
                }
                if (sent && !volumes[0].window && ready == 1 && volumes[1].bound) {
                    puts("Rhea survived");
                    break;
                }
                if (!alive) break;
                """));
        }
        var info=ctx.getPackageManager().getActivityInfo(new ComponentName(ctx,SpatialContainerActivity.class),
                android.content.pm.PackageManager.GET_META_DATA);
        check(!info.exported&&info.processName.equals(ctx.getPackageName()+":graphics")&&
                "2d".equals(info.metaData.getString("pvr.app.type")),"spatial host declaration");
        if(mode.equals("spatial-sdk")){
            var console=new Project("Includes","cpp",Map.of("main.cpp","""
                #include <studio_spatial.hpp>
                #include <SpatialPackLoader.h>
                int main(){return 0;}
                """)).check();
            check(!console.spatial(),"include only");
            var elf=new LocalClang(ctx).build(console,s->android.util.Log.i("QA",s));
            check(ElfEntry.read(elf).equals(Set.of(ElfEntry.Entry.CONSOLE)),"console isolation");
            check(!new String(java.nio.file.Files.readAllBytes(elf.toPath()),
                java.nio.charset.StandardCharsets.ISO_8859_1).contains("libspatial_pack_loader.so"),"unused loader");
            var raw=new Project("Direct","cpp",Map.of("main.cpp","""
                #include <studio_spatial.hpp>
                #include <SpatialPackLoader.h>
                extern "C" int studio_spatial_main(const StudioSpatialContext* host) {
                    return spatialpack::SpatialPackLoader::load(host->env, host->application) ? 0 : 1;
                }
                """)).check();
            elf=new LocalClang(ctx).build(raw,s->android.util.Log.i("QA",s));
            check(ElfEntry.read(elf).equals(Set.of(ElfEntry.Entry.SPATIAL)),"direct Spatial entry");
            check(new String(java.nio.file.Files.readAllBytes(elf.toPath()),
                java.nio.charset.StandardCharsets.ISO_8859_1).contains("libspatial_pack_loader.so"),"missing loader");
            return;
        }
        var a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        try{
            awaitUi(a::foreground,"editor foreground");
            // On a fresh side-by-side preview also exercise the catalog copy/restore
            // path. Never replace an edited draft or a regular Studio workspace.
            if(mode.equals("spatial")&&headsetPreview(ctx)){
                var examples=(Examples)field(a,"examples");
                runOnMainSync(()->{
                    Project initial=examples.firstCopy();
                    if(a.current().name.equals(initial.name)&&a.current().id().equals(initial.id())){
                        a.example("ondevice/spatial","PICO Spatial · 1 控制台","");
                        check(a.current().id().equals(sample.id()),"editable catalog copy");
                    }
                });
            }
            var results=new ArrayBlockingQueue<JSONObject>(1);
            String input=single?"volume":mode.equals("spatial")?"":"two";
            runOnMainSync(()->runner.start(sample,input,results::offer));
            awaitUi(()->!runner.active()||(!close&&ui.console.getText().toString().contains("Spatial presenting "+expected)),"Spatial run");
            String log=ui.console.getText().toString();
            android.util.Log.i("QA",log);
            check((log.contains("LLD exit=0")||log.contains(a.getString(R.string.build_reused)))&&log.contains("graphics uid="),log);
            check(log.contains("Spatial requested Stage Rhea")==mode.equals("spatial"),log);
            if(close){
                check(log.contains("Rhea survived")&&results.element().optInt("exitCode",-1)==0,log);
            }else{
                var ids=new HashSet<String>();
                var names=new HashSet<String>();
                var matches=java.util.regex.Pattern.compile("Spatial bound (\\w+) id=(\\d+)").matcher(log);
                while(matches.find()){names.add(matches.group(1));ids.add(matches.group(2));}
                check(runner.running()&&ids.size()==expected&&names.equals(single?Set.of("Dawn"):Set.of("Dawn","Rhea"))&&
                    log.contains("Spatial presenting "+expected),log);
                var progress=new Bundle();
                progress.putString("containers",log);
                sendStatus(1,progress);
                if(single){
                    runOnMainSync(runner::toggle);
                    awaitUi(runner::paused,"pause Spatial");
                    runOnMainSync(runner::toggle);
                    awaitUi(()->!runner.paused(),"resume Spatial");
                }
                Thread.sleep(4000);
                runOnMainSync(()->check(runner.running()&&!runner.paused(),"spatial session exited or paused early"));
            }
        }finally{
            runOnMainSync(()->{runner.stop();a.finish();});
        }
    }

    private void verifyAudio(Context ctx)throws Exception{
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&!new ChatGptAuth(ctx).signedIn(),"test AVD");
        String wav="assets/click.wav";
        Project target=Project.sample(ctx,"ondevice/target","音频测试");
        check(ProjectStorage.size(target.files.get(wav))<8192,"compact WAV");
        Project formats=target.copy();
        // Opaque fixture bytes for storage only. Only the real PCM file goes to MediaPlayer.
        byte[] large=new byte[72000];
        new java.util.Random(10).nextBytes(large);
        for(String suffix:List.of("MP3","ogg","FLAC","opus","aac","m4a")){
            String path="素材/音轨."+suffix;
            check(Project.audioFile(path)&&Project.deviceFileName(path),"audio extension "+suffix);
            formats.files.put(path,Base64.getEncoder().encodeToString(large));
        }
        formats.check();
        sameTree(formats,Project.read(formats.archive()),"audio ZIP");
        ByteArrayOutputStream json=new ByteArrayOutputStream();
        formats.writeDocument(json);
        sameTree(formats,Project.read(json.toByteArray()),"audio JSON");
        check(formats.context(true).getJSONArray("assets").length()==7,"AI inventory");
        Project plain=Project.sample(ctx,"ondevice/hello","no audio");
        var elf=new LocalClang(ctx).build(plain,s->{});
        check(!new String(java.nio.file.Files.readAllBytes(elf.toPath()),java.nio.charset.StandardCharsets.ISO_8859_1)
            .contains("libaaudio.so"),"unused audio dependency");
        StudioActivity a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        StudioUi ui=(StudioUi)field(a,"ui");
        DeviceRunner runner=(DeviceRunner)field(a,"deviceRunner");
        try{
            runOnMainSync(()->{a.open(target);a.codePage();ui.explorer.showFolder("assets");});
            awaitUi(()->ui.explorer.panel.findViewWithTag(wav)!=null,"WAV tree row");
            runOnMainSync(()->ui.explorer.panel.findViewWithTag(wav).performClick());
            Object preview=field(ui.explorer,"audio");
            check(preview!=null,"WAV details");
            TextView toggle=(TextView)field(preview,"toggle");
            awaitUi(toggle::isEnabled,"MediaPlayer prepare");
            check((int)field(preview,"duration")>0,"WAV duration");
            uiScreen("audio-preview");
            for(int i=0;i<2;i++){
                runOnMainSync(()->{toggle.performClick();check("暂停".contentEquals(toggle.getText()),"play");});
                awaitUi(()->"试听".contentEquals(toggle.getText()),"WAV completion");
            }
            press("关闭");
            check(field(preview,"player")==null,"preview release");
            runOnMainSync(ui.explorer::close);
            if(BuildConfig.PLAY)return; // The following game-specific assertions require the non-store catalog.
            // Measure samples accepted by the actual stream in a private copy of the game.
            Project game=Project.sample(ctx,"ondevice/mario","music");
            game.files.put("sound.hpp",game.files.get("sound.hpp").replace("n+=written;","""
                static int sent=0;
                for(int i=2*n;i<2*(n+written);i++)
                    if(std::abs(pcm[i])>.001f && ++sent%12000==0){puts("PCM active");fflush(stdout);}
                n+=written;
                """));
            game.files.put("main.cpp",game.source().replace("#include \"music.hpp\"","""
                #include "music.hpp"
                #include "wav.hpp"
                """).replace("Game game;","""
                // Exercise the WAV reader separately from the running music.
                audio::Mixer probe(48000);
                float pcm[480]{};
                click::play(0);probe.render(pcm,240);
                if(*std::max_element(pcm,pcm+480)<.05f)return 5;
                puts("PCM clip OK");
                Game game;
                """));
            game.files.put(wav,target.files.get(wav));
            game.files.put("wav.hpp",target.files.get("wav.hpp"));
            game.check();
            runOnMainSync(()->runner.start(game,"",r->{}));
            waitLog(ui,"PCM active");
            check(ui.console.getText().toString().contains("PCM clip OK"),"WAV playback");
            var screen=(android.view.View)field(runner,"screen");
            Runnable pauseGame=()->{
                long now=android.os.SystemClock.uptimeMillis();
                float scale=Math.min(screen.getWidth()/384.f,screen.getHeight()/240.f);
                for(int action:new int[]{0,1}){
                    var e=android.view.MotionEvent.obtain(now,now,action,
                        screen.getWidth()*.5f+173*scale,screen.getHeight()*.5f-106*scale,0);
                    try{screen.dispatchTouchEvent(e);}finally{e.recycle();}
                }
            };
            runOnMainSync(pauseGame);
            Thread.sleep(500);
            int hits=ui.console.getText().toString().split("PCM active",-1).length-1;
            Thread.sleep(600);
            check(ui.console.getText().toString().split("PCM active",-1).length-1==hits,"game pause did not silence music");
            runOnMainSync(pauseGame);
            waitLog(ui,"PCM active",hits+1);
            runOnMainSync(runner::toggle);
            awaitUi(runner::paused,"host pause");
            runOnMainSync(runner::toggle);
            awaitUi(()->!runner.paused(),"host resume");
            waitLog(ui,"PCM active",hits+3);
        }finally{runOnMainSync(()->{runner.stop();a.finish();});}
    }

    static boolean headsetPreview(Context ctx){
        return Set.of("dev.vklab.lab.spatial","dev.vklab.lab.xrtest").contains(ctx.getPackageName());
    }
    static boolean previewPresented(String log){
        // The XR compositor can return VK_SUBOPTIMAL_KHR on the first successful
        // presentation. The sample emits this line only after frame_presented().
        return log.contains("vkQueuePresentKHR=0")||log.contains("vkQueuePresentKHR=1000001003 · preview");
    }
    private void verifyXr(Context ctx,String mode)throws Exception{
        check((ctx.getPackageName().equals("dev.vklab.lab")||headsetPreview(ctx)||DriverChecks.preview(ctx))&&
            !new ChatGptAuth(ctx).signedIn(),"requires signed-out Studio test device");
        if(mode.equals("xr-sdk")){
            var info=ctx.getPackageManager().getPackageInfo(ctx.getPackageName(),android.content.pm.PackageManager.GET_PERMISSIONS);
            var permissions=Arrays.asList(info.requestedPermissions);
            check(permissions.contains("android.permission.HAND_TRACKING")
                && permissions.contains("com.picovr.permission.HAND_TRACKING"),"optional hand permissions");
            // Compile from scratch without pulling any source from the sample.
            Project raw=new Project("Direct","cpp",Map.of("main.cpp","#include \"entry.hpp\"\n","entry.hpp","""
                #include <studio_vr.hpp>
                #include <openxr/openxr.h>
                extern "C" void studio_vr_enter(const StudioVrContext*){
                    uint32_t n=0;
                    xrEnumerateInstanceExtensionProperties(nullptr,0,&n,nullptr);
                }
                """)).check();
            check(raw.xr(),"SDK header discovery");
            checkXrLink(ctx,raw,ElfEntry.Entry.VR,true);
            checkXrLink(ctx,new Project("Console","cpp",Map.of("main.cpp","""
                #include <studio_vr.hpp>
                #include <openxr/openxr.h>
                int main(){return 0;}
                """)),ElfEntry.Entry.CONSOLE,false);
            checkXrLink(ctx,new Project("Saved","cpp",Map.of("main.cpp","""
                #include <studio_xr.hpp>
                extern "C" int studio_xr_main(const StudioXrContext*){return 0;}
                """)),ElfEntry.Entry.LEGACY_XR,true);
            return;
        }
        boolean stick=mode.equals("xr-stick");
        boolean pinch=mode.equals("glb-pinch");
        boolean flat=stick||pinch||mode.equals("xr-flat"), edit=mode.equals("xr-edit"), events=mode.startsWith("vr-");
        boolean only=mode.equals("vr-only"), plain=mode.equals("vr-plain"), unavailable=mode.equals("xr-unavailable");
        boolean panel=mode.equals("vr-panel");
        Project sample=panel?Project.sample(ctx,"ondevice/glb","Ship").check():Project.sample(ctx,"ondevice/openxr","星环立方体").check();
        check(sample.xr()&&sample.graphics(),"dual entry");
        check(Project.read(sample.archive()).id().equals(sample.id()),"XR ZIP roundtrip");
        boolean switching=panel||mode.equals("vr-switch");
        if(switching){
            // Drive the unmodified preview and button on an AVD. Substitute only
            // the scene callbacks, so this test needs no OpenXR implementation.
            sample.files.put("main.cpp","""
                #include <studio_vr.hpp>
                #include "settings.hpp"
                #include <cstdio>
                extern "C" void studio_vr_enter(const StudioVrContext*){
                    immersive.store(true);
                    printf("switch open %d\\n",studio::vr_active());
                }
                extern "C" void studio_vr_exit(const StudioVrContext*){
                    immersive.store(false);
                    printf("switch closed\\n");
                }
                """);
        }else if(events)sample=new Project("Lifecycle","cpp",Map.of("main.cpp","""
            #include <studio_vr.hpp>
            #include <atomic>
            #include <unistd.h>
            #include <cstdio>
            struct ANativeWindow;
            std::atomic<int> ticks{0};
            int visits=0;
            extern "C" int studio_main(ANativeWindow*){
                printf("started once pid=%d\\n",getpid());
                for(;;){++ticks;usleep(10000);}
            }
            extern "C" void studio_vr_enter(const StudioVrContext*){
                printf("enter%d ticks=%d\\n",++visits,ticks.load());
            }
            extern "C" void studio_vr_exit(const StudioVrContext*){
                printf("exit%d ticks=%d\\n",visits,ticks.load());
            }
            """)).check();
        if(mode.equals("vr-playback")){
            sample.files.put("main.cpp","""
                #include <studio_vr.hpp>
                #include <unistd.h>
                #include <cstdio>
                extern "C" void studio_vr_enter(const StudioVrContext* ctx){
                    JNIEnv* env=ctx->env;
                    jobject local=studio::vr_activity(env);
                    jclass type=env->FindClass("android/app/Activity");
                    if(local && env->IsSameObject(local,ctx->activity) && env->IsInstanceOf(local,type)
                        && studio::java_vm()==ctx->vm) printf("Activity and VM valid\\n");
                    env->DeleteLocalRef(local);env->DeleteLocalRef(type);
                    for(int i=0;!ctx->stop_requested();++i){
                        printf("XR tick %d\\n",i);
                        usleep(50000);
                    }
                }
                extern "C" void studio_vr_exit(const StudioVrContext*){printf("XR cleanup\\n");}
                """);
        }
        if(only||plain){
            String program=sample.source();
            if(plain)program=program.substring(0,program.indexOf("extern \"C\" void studio_vr_enter"))
                    +"\n#if 0\nvoid disabled(){xrCreateInstance(nullptr,nullptr);}\n#endif\n";
            else program=program.substring(0,program.indexOf("extern \"C\" int studio_main"))+
                program.substring(program.indexOf("extern \"C\" void studio_vr_enter")).replace("ticks.load()","++ticks");
            sample.files.put("main.cpp",program);
        }
        if(!events&&!flat){
            sample.files.put("main.cpp",exitAfterFrames(sample.source(),edit));
            if(edit)sample.files.put("settings.hpp",sample.files.get("settings.hpp").replace("1.75f","2.50f"));
        }
        if(stick){
            // No XR runtime on the AVD. Exercise the real window, shaders and input path.
            String cpp=sample.files.get("preview.cpp").replace("#include \"scene.hpp\"",
                "#include \"hands.hpp\"").replace("images,false,w.gpu);","images,false,w.gpu,true);")
                .replace("bool panel=immersive.load();","static bool released=false; bool panel=!released;")
                .replace("float buttonState=studio::vr_active()?2.f:1.f;",
                         "float buttonState=panel?2.f:0.f;")
                .replace("scene.draw(i,camera,swap.acquired,panel);","""
                    static Walk walk;
                    static bool dragged=false;
                    if(stick.x>.5f){
                        if(!dragged)printf("Test drag right\\n");
                        dragged=true;
                        walk.advance(stick,.01f,0,-1);
                    }
                    if(dragged&&!released&&stick.x==0&&drag.id<0){
                        released=true;
                        printf("Test released x=%.3f z=%.3f\\n",walk.x,walk.z);
                    }
                    static Hands mock;
                    mock.bones.clear();
                    if(!panel){
                        XrHandJointLocationEXT joints[XR_HAND_JOINT_COUNT_EXT]{};
                        for(auto& j:joints){
                            j.locationFlags=XR_SPACE_LOCATION_POSITION_VALID_BIT;
                            j.pose.position={-.14f,-.04f,-.45f};
                            j.radius=.008f;
                        }
                        joints[1].pose.position.y=-.105f;
                        for(int finger=0;finger<5;finger++){
                            int start=finger==0?2:1+5*finger;
                            for(int k=0;k<(finger==0?4:5);k++)
                                joints[start+k].pose.position={-.14f+(2-finger)*(.018f+.003f*k),-.04f+.025f*k,-.45f};
                        }
                        mock.append(0,joints);
                        for(auto& j:joints)j.pose.position.x*=-1;
                        joints[5].pose.position=joints[10].pose.position;joints[5].pose.position.x-=.014f;
                        mock.append(1,joints);
                        camera.motion[0]=camera.motion[1]=0;
                    }
                    scene.draw(i,camera,swap.acquired,panel,&mock.bones);
                    """);
            sample.files.put("preview.cpp",cpp);
        }
        final Project prepared=pinch?pinchFixture(ctx):sample;
        StudioActivity a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        StudioUi ui=(StudioUi)field(a,"ui");
        DeviceRunner runner=(DeviceRunner)field(a,"deviceRunner");
        String[] log={""};
        try{
            awaitUi(()->a.foreground()&&ui.root.isShown(),"foreground");
            if(android.os.Build.MODEL.contains("sdk_gphone"))check(!ui.xrAvailable&&ui.vr.isShown(),"VR entry on phone");
            if(mode.equals("xr-flat")){
                var examples=(Examples)field(a,"examples");
                var copy=sample.copy();
                check(examples.preview(copy)==R.drawable.openxr_preview,"bundled star ring preview");
                copy.files.put("main.frag",copy.files.get("main.frag")+"\n// custom scene");
                check(examples.preview(copy)==0,"custom scene must not use stock screenshot");
                check(sample.files.containsKey("exit.png")&&!sample.files.containsKey("openxr_preview.png"),
                    "preview outside editable project");
            }
            if(unavailable){
                check(!ui.xrAvailable,"requires AVD with no broker");
                var callbacks=new Project("VR only","cpp",Map.of("main.cpp","""
                    #include <studio_vr.hpp>
                    extern "C" void studio_vr_enter(const StudioVrContext*){}
                    """)).check();
                runOnMainSync(()->runner.start(callbacks,"",r->{}));
                awaitUi(()->!runner.active(),"callback-only check");
                check(ui.console.getText().toString().contains("编译成功。此工程仅提供 VR 回调")
                    &&"运行失败".contentEquals(ui.result.getText()),"distinguish missing runtime from compiler failure");
            }
            else if(!flat&&!events)check(ui.xrAvailable,"no broker");
            if((events||unavailable)&&!ui.xrAvailable){
                // Simulate only broker discovery. Use the actual button and Activity on the AVD.
                var available=StudioUi.class.getDeclaredField("xrAvailable");
                available.setAccessible(true);
                available.setBoolean(ui,true);
                runOnMainSync(ui::layout);
                awaitUi(()->ui.vr.isShown()&&ui.vr.getWidth()>0,"visible VR toggle");
            }
            if(mode.equals("vr-playback")){
                verifyVrPlayback(a,ui,runner,prepared);
                return;
            }
            if(mode.equals("vr-rate")){
                verifyVrRate(a,ui,runner);
                return;
            }
            if(mode.equals("vr-fps")){
                verifyVrFps(a,ui,runner);
                return;
            }
            if(pinch){
                var examples=(Examples)field(a,"examples");
                Project first=examples.firstCopy();
                check(first.files.containsKey("assets/dawn.glb")&&examples.preview(first)==R.drawable.glb_preview,
                    "default ship and cover");
            }
            if(mode.equals("vr-events")){
                check(ui.bar.indexOfChild(ui.vr)==ui.bar.indexOfChild(ui.run)+1,"VR after playback");
                check(ui.expand.getParent()==ui.projectRow&&ui.projectRow.getParent()==
                    (ui.tools.getParent()==ui.body?ui.bar:ui.monitor),"fullscreen action follows project controls");
                runOnMainSync(()->verifyVrLocked(ui,runner));
            }
            // Supply only this bundled in-memory fixture. Never replace the editor draft or backup.
            runOnMainSync(()->runner.start(prepared,"",r->{}));
            awaitUi(()->{
                String output=ui.console.getText().toString();
                return !runner.active()||(only?output.contains("VR 回调已就绪"):
                    events&&!switching?output.contains("started once"):previewPresented(output));
            },"program start");
            check(runner.running(),"program stopped");
            if(panel){
                int saved=a.ratePreference();
                String prefix=a.getString(R.string.ui_fps_2d).split("%",2)[0];
                try(var display=new SecondWindow(a)){
                    runOnMainSync(()->{a.setRate(30);runner.enterXr();});
                    awaitUi(()->ui.console.getText().toString().contains("switch open 1"),"ship joystick active");
                    Thread.sleep(750);
                    if(xrDisplay!=0)tapView((android.view.View)field(runner,"screen"));
                    for(int fps:new int[]{30,60,30,0}){
                        runOnMainSync(()->a.setRate(fps));
                        checkRateDialog(a,fps==0?a.getString(R.string.ui_display_refresh_limit):fps+" FPS");
                        // Wait for the status tick to discard the previous sample and report a full interval.
                        awaitUi(()->!ui.device.getText().toString().contains(prefix),"clear old sample");
                        awaitUi(()->ui.device.getText().toString().contains(prefix),"ship viewport FPS");
                        String status=ui.device.getText().toString();
                        double actual=Double.parseDouble(status.substring(status.indexOf(prefix)+prefix.length()).split(" ")[0]);
                        Bundle info=new Bundle();info.putString("panel","choice="+fps+" target="+a.targetFps()+" measured="+actual);sendStatus(4,info);
                        check(actual>0&&actual<=a.targetFps()+3,"ship panel pacing "+status);
                    }
                    runOnMainSync(runner::exitXr);
                    awaitUi(()->!runner.inXr()&&a.foreground(),"panel exit");
                    check(a.ratePreference()==0,"retain explicit follow after exit");
                }finally{
                    runOnMainSync(()->a.setRate(saved));
                    check(a.getPreferences(0).edit().commit(),"restore panel test rate");
                }
                return;
            }
            if(pinch){
                var screen=(android.view.View)field(runner,"screen");
                for(int stage=0;stage<=5;stage++){
                    if(stage>0){
                        long start=android.os.SystemClock.uptimeMillis();
                        stickTouch(screen,start,0,.4f);
                        stickTouch(screen,start,1,.4f);
                    }
                    String marker="Pinch passed "+stage;
                    awaitUi(()->ui.console.getText().toString().contains(marker)||!runner.active(),marker);
                    check(runner.running(),marker);
                    Thread.sleep(180);
                    saveStick(ctx,runner,"ship-"+stage);
                }
                // Only the rings differ between each pair of frozen, equal ship poses.
                var dir=ctx.getFilesDir().toPath();
                byte[] held=java.nio.file.Files.readAllBytes(dir.resolve("stick-ship-2.png"));
                byte[] released=java.nio.file.Files.readAllBytes(dir.resolve("stick-ship-3.png"));
                check(!Arrays.equals(held,released),"rings hidden on release");
                check(Arrays.equals(held,java.nio.file.Files.readAllBytes(dir.resolve("stick-ship-4.png"))),"regrip with left hand");
                check(Arrays.equals(released,java.nio.file.Files.readAllBytes(dir.resolve("stick-ship-5.png"))),"tracking loss hides rings");
                return;
            }
            if(switching){
                android.view.View screen=(android.view.View)field(runner,"screen");
                Thread.sleep(350);
                saveStick(ctx,runner,"button-off");
                clickVrInGame(screen);
                awaitUi(()->ui.vr.isSelected() && ui.console.getText().toString().contains("switch open 1"),"game enter");
                // Android may detach the editor's Surface during an opaque test
                // Activity. Capture the illuminated shader separately in xr-stick.
                runOnMainSync(ui.vr::performClick);
                awaitUi(()->!runner.inXr()&&a.foreground()&&ui.console.getText().toString().contains("switch closed"),"toolbar exit");
                try(var display=new SecondWindow(a)){
                    runOnMainSync(ui.vr::performClick);
                    awaitUi(()->ui.vr.isSelected() && ui.console.getText().toString().split("switch open 1",-1).length==3,"toolbar enter");
                    if(xrDisplay!=0){
                        awaitUi(()->a.foreground()&&screen.isShown()&&runner.hasFrame(),"both windows visible");
                        tapView(screen);
                    }
                    awaitUi(()->a.foreground()&&screen.hasWindowFocus()&&runner.hasFrame(),"flat window available during VR, use -e xrDisplay on phones");
                    clickVrInGame(screen);
                    awaitUi(()->!runner.inXr()&&a.foreground()&&!ui.vr.isSelected()
                            &&ui.console.getText().toString().split("switch closed",-1).length==3,"game exit");
                }
                check(runner.running()&&!runner.paused(),"game switch interrupted playback");
                return;
            }
            if(stick){
                android.view.View screen=(android.view.View)field(runner,"screen");
                Thread.sleep(350);
                saveStick(ctx,runner,"neutral");
                long start=android.os.SystemClock.uptimeMillis();
                stickTouch(screen,start,0,.5f);
                Thread.sleep(350);
                stickTouch(screen,start,2,.76f);
                awaitUi(()->ui.console.getText().toString().contains("Test drag right"),"joystick displacement");
                Thread.sleep(350);
                saveStick(ctx,runner,"right");
                stickTouch(screen,start,1,.76f);
                awaitUi(()->ui.console.getText().toString().contains("Test released x="),"joystick release");
                Thread.sleep(600);
                saveStick(ctx,runner,"hand-fixture");
                return;
            }
            if(flat){
                var pixels=new ArrayBlockingQueue<android.graphics.Bitmap>(1);
                runOnMainSync(()->a.currentFrame(image->{if(image!=null)pixels.offer(image);}));
                var shot=pixels.poll(5,TimeUnit.SECONDS);
                check(shot!=null,"missing preview");
                try(var stream=ctx.openFileOutput("xr-flat.png",Context.MODE_PRIVATE)){
                    check(shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream),"preview not saved");
                }finally{shot.recycle();}
                if(!ui.xrAvailable){
                    clickVrInGame((android.view.View)field(runner,"screen"));
                    awaitUi(()->ui.console.getText().toString().contains(a.getString(R.string.ui_openxr_support)),"VR support guidance");
                    check(runner.running()&&!runner.inXr()&&!runner.paused(),"VR guidance preserves 2D playback");
                }
                return;
            }
            var elf=new java.io.File(ctx.getFilesDir(),"native-build/libstudio_user.so");
            var entries=ElfEntry.read(elf);
            check(entries.contains(ElfEntry.Entry.VR)!=plain && entries.contains(ElfEntry.Entry.WINDOW)!=only,"exported events");
            if(only){
                runOnMainSync(runner::toggle);
                awaitUi(runner::paused,"event-only pause");
                runOnMainSync(runner::toggle);
                awaitUi(()->!runner.paused(),"event-only resume");
            }
            if(events)check(!new String(java.nio.file.Files.readAllBytes(elf.toPath()),java.nio.charset.StandardCharsets.ISO_8859_1)
                .contains("libopenxr_loader.so"),"hooks unexpectedly linked OpenXR");
            for(int visit=1;visit<=2;visit++){
                int round=visit;
                boolean fullscreen=round==2&&mode.equals("vr-events");
                if(fullscreen){
                    runOnMainSync(ui.expand::performClick);
                    awaitUi(()->ui.fullVr.isShown()&&ui.fullVr.getWidth()>0,"full VR");
                    TextView stop=(TextView)field(ui,"fullStop");
                    check(ui.fullVr.getX()>=ui.fullRun.getX()+ui.fullRun.getWidth()&&
                        stop.getX()>=ui.fullVr.getX()+ui.fullVr.getWidth(),"full VR placement");
                }
                TextView toggle=fullscreen?ui.fullVr:ui.vr;
                if(round==1&&events)saveBar(ctx,ui,"off");
                runOnMainSync(()->{if(toggle.isShown())toggle.performClick();else runner.enterXr();});
                if(events){
                    if(plain)awaitUi(()->visitReady(runner),"plain Activity");
                    else awaitUi(()->ui.console.getText().toString().contains("enter"+round+" ticks="),"enter callback");
                    Thread.sleep(400);
                    check(toggle.isSelected()&&toggle.isEnabled()&&ctx.getString(R.string.xr_leave)
                        .contentEquals(toggle.getContentDescription()),"VR ready");
                    if(round==1)saveBar(ctx,ui,"on");
                    runOnMainSync(toggle::performClick);
                }
                awaitUi(()->!runner.inXr()&&a.foreground()&&ui.root.isShown(),"return to editor");
                check(!ui.vr.isSelected()&&!ui.fullVr.isSelected()&&toggle.isEnabled()&&ctx.getString(R.string.xr_action)
                    .contentEquals(toggle.getContentDescription()),"VR idle after exit");
                if(fullscreen)runOnMainSync(ui.exit::performClick);
                check(runner.running()&&!runner.paused(),"continuous program");
                Thread.sleep(500);
                runOnMainSync(()->log[0]=ui.console.getText().toString());
                if(plain)check(!log[0].contains(" ticks="),"unexpected callback");
                else if(events)check(log[0].contains("exit"+round+" ticks="),"exit callback");
                else {
                    if(unavailable){
                        check(log[0].split("OpenXR unavailable",-1).length==round+1,"failure callback");
                    }else{
                        check(log[0].contains("xrEndFrame=0 stereo=1 distance="+(edit?"2.50":"1.75")),"stereo");
                        check(log[0].split("stereo frames="+(edit?24:90),-1).length==round+1,"completed stereo visits");
                    }
                    var pixels=new ArrayBlockingQueue<android.graphics.Bitmap>(1);
                    runOnMainSync(()->runner.snapshot(200,image->{if(image!=null)pixels.offer(image);}));
                    var shot=pixels.poll(5,TimeUnit.SECONDS);
                    check(shot!=null,"missing preview after VR");
                    shot.recycle();
                }
            }
            check(log[0].split("graphics uid=",-1).length==2,"program restarted");
            if(plain)return;
            if(unavailable){
                check(log[0].split("VR exit t=",-1).length==3,"failed visits closed");return;
            }
            var values=java.util.regex.Pattern.compile(events?"ticks=(\\d+)":"VR (?:enter|exit) t=([\\d.]+)").matcher(log[0]);
            float previous=-1;
            int n=0;
            while(values.find()){
                float next=Float.parseFloat(values.group(1));
                check(next>previous,"simulation stopped or reset");
                previous=next;n++;
            }
            check(n==4,"two complete cycles");
        }finally{
            runOnMainSync(()->{log[0]=ui.console.getText().toString();runner.reset();a.finish();});
            Bundle info=new Bundle();info.putString("output",log[0]);sendStatus(3,info);
        }
    }
    // Exercise the shipped tracker, orbit, mesh and shaders on a Vulkan AVD.
    // Each tap advances the simulated joint locations by one stable pose.
    private Project pinchFixture(Context ctx)throws Exception{
        Project p=Project.sample(ctx,"ondevice/glb","Pinch");
        p.files.put("preview.cpp",p.files.get("preview.cpp").replace("\r\n","\n")
            .replace("#include \"scene.hpp\"","#include \"pinch.hpp\"")
            .replace("images,false,w.gpu);","images,false,w.gpu,true);")
            .replace("float h=.55f","float h=.95f")
            .replace("if(!panel)orbit.drag(points,time);\n                else orbit.id=-1;","""
                static Hands mock;
                static PinchOrbit grab;
                static int stage=0,logged=-1;
                static XrTime predicted=0;
                for(auto& p:points)if(p.pressed)++stage;
                mock.bones.clear();
                XrHandJointLocationEXT joints[XR_HAND_JOINT_COUNT_EXT]{};
                auto& thumb=joints[XR_HAND_JOINT_THUMB_TIP_EXT];
                auto& index=joints[XR_HAND_JOINT_INDEX_TIP_EXT];
                if(stage!=5)thumb.locationFlags=index.locationFlags=XR_SPACE_LOCATION_POSITION_VALID_BIT;
                float x=stage<2?0.f:stage==4?-.2f:.08f,y=stage<2?0.f:.06f;
                float halfGap=(stage==1||stage==4)?.009f:stage==2?.016f:.026f;
                thumb.pose.position={x-halfGap,y,-.4f};
                index.pose.position={x+halfGap,y,-.4f};
                mock.append(stage>=4?0:1,joints);
                grab.update(mock,Walk{},predicted+=11000000);
                auto pose=spin.load();
                float yaw=Angles{}.yaw-(stage>=2?.72f:0.f),pitch=Angles{}.pitch-(stage>=2?.42f:0.f);
                if((grab.owner>=0)!=(stage==1||stage==2||stage==4) ||
                    std::abs(pose.yaw-yaw)>.001f || std::abs(pose.pitch-pitch)>.001f)return 8;
                if(logged!=stage){logged=stage;printf("Pinch passed %d\\n",stage);}
                camera.eye[3]=0;
                camera.settings[3]=0;
                camera.orbit[2]=grab.owner>=0;
                """));
        return p.check();
    }
    private void verifyVrRate(StudioActivity a,StudioUi ui,DeviceRunner runner)throws Exception{
        Project p=new Project("Rate","cpp",Map.of("main.cpp","""
            #include "studio_input.hpp"
            #include <studio_vr.hpp>
            #include <cstdio>
            struct ANativeWindow;
            extern "C" int studio_main(ANativeWindow*){
                // No sleep or frame callback. A tight loop must still be pausable.
                unsigned last=0;
                bool open=false;
                for(;;){
                    unsigned fps=studio::target_fps();
                    bool vr=studio::vr_active();
                    if(fps!=last||vr!=open){printf("Viewport rate %u VR %d\\n",fps,vr);last=fps;open=vr;}
                }
            }
            """)).check();
        int saved=a.ratePreference(),hz=Math.round(a.getDisplay().getRefreshRate());
        int manual=hz==30?60:30,changed=hz==90?120:90;
        try{
            runOnMainSync(()->{a.setRate(manual);runner.start(p,"",r->{});});
            awaitUi(()->ui.console.getText().toString().contains("Viewport rate "+manual)||!runner.active(),"initial rate");
            check(runner.running(),"native rate fixture started");
            runOnMainSync(runner::toggle);
            awaitUi(runner::paused,"pause tight loop");
            runOnMainSync(runner::toggle);
            awaitUi(()->!runner.paused(),"resume tight loop");
            runOnMainSync(runner::enterXr);
            awaitUi(()->runner.vrReady()&&a.targetFps()==manual
                &&ui.console.getText().toString().contains("Viewport rate "+manual+" VR 1"),"preserve manual rate in VR");
            checkRateDialog(a,manual+" FPS");
            runOnMainSync(()->a.setRate(0));
            awaitUi(()->ui.console.getText().toString().contains("Viewport rate "+hz+" VR 1"),"explicit follow in VR");
            checkRateDialog(a,"跟随屏幕刷新率");
            runOnMainSync(()->a.setRate(changed));
            awaitUi(()->ui.console.getText().toString().contains("Viewport rate "+changed+" VR 1"),"change rate immediately in VR");
            checkRateDialog(a,changed+" FPS");
            runOnMainSync(runner::exitXr);
            awaitUi(()->!runner.inXr()&&a.foreground()&&a.ratePreference()==changed
                &&ui.console.getText().toString().contains("Viewport rate "+changed+" VR 0"),"keep latest preference");
            checkRateDialog(a,changed+" FPS");
            check(ui.console.getText().toString().split("graphics uid=",-1).length==2,"one renderer");
        }finally{
            runOnMainSync(()->a.setRate(saved));
            // Instrumentation may terminate immediately, before apply() has reached disk.
            check(a.getPreferences(0).edit().commit(),"flush restored FPS preference");
        }
    }
    private void verifyVrFps(StudioActivity a,StudioUi ui,DeviceRunner runner)throws Exception{
        // Drive both submission counters with a known ratio, independent of the display Hz.
        Project fixture=new Project("FPS","cpp",Map.of("main.cpp","""
            #include <studio_vr.hpp>
            #include "studio_input.hpp"
            #include <unistd.h>
            struct ANativeWindow;
            extern "C" int studio_main(ANativeWindow*){for(;;)usleep(20000);}
            extern "C" void studio_vr_enter(const StudioVrContext* ctx){
                static int visits=0;
                bool report=++visits==1;
                for(int i=0;!ctx->stop_requested();++i){
                    if(report)studio::vr_frame_presented();
                    if(i%2==0)studio::frame_presented();
                    usleep(11000);
                }
            }
            """)).check();
        TextView rate=(TextView)field(ui,"rate"),fullRate=(TextView)field(ui,"fullRate");
        runOnMainSync(()->runner.start(fixture,"",r->{}));
        awaitUi(()->runner.running()||!runner.active(),"frame counters started");
        check(runner.running(),"VR FPS fixture failed to start");
        for(int visit=0;visit<2;visit++){
            runOnMainSync(runner::enterXr);
            awaitUi(runner::vrReady,"VR window ready");
            Thread.sleep(750);
            // An opaque phone Activity hides the editor. Simulate the concurrent headset panel.
            runOnMainSync(()->runner.editorVisible(true));
            awaitUi(()->ui.device.getText().toString().contains("平面 "),"2D sample in VR");
            String[] text=new String[3];
            runOnMainSync(()->{
                text[0]=ui.device.getText().toString();
                text[1]=rate.getText().toString();
                text[2]=fullRate.getText().toString();
            });
            String preference=a.ratePreference()==0?"跟屏":a.ratePreference()+" FPS";
            check(text[1].equals(text[2])&&text[1].startsWith(preference+" ▾\nVR "),"normal and full VR rates");
            if(visit==0){
                double flat=Double.parseDouble(text[0].split("平面 ")[1].split(" ")[0]);
                double vr=Double.parseDouble(text[1].split("VR ")[1].split(" ")[0]);
                check(flat>0&&Math.abs(vr-2*flat)<3,"separate rates "+flat+" / "+vr);
                Bundle info=new Bundle();info.putString("rates","2D "+flat+" VR "+vr);sendStatus(4,info);
                var row=ui.projectRow;
                var bitmap=android.graphics.Bitmap.createBitmap(row.getWidth(),row.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
                runOnMainSync(()->{
                    int exact=android.view.View.MeasureSpec.EXACTLY;
                    row.measure(exact|bitmap.getWidth(),exact|bitmap.getHeight());
                    row.layout(row.getLeft(),row.getTop(),row.getLeft()+bitmap.getWidth(),row.getTop()+bitmap.getHeight());
                    row.draw(new android.graphics.Canvas(bitmap));
                });
                try(var stream=a.openFileOutput("vr-fps.png",Context.MODE_PRIVATE)){
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream);
                }finally{bitmap.recycle();}
                check(rate.getLayout().getLineCount()==2&&rate.getLayout().getEllipsisCount(1)==0,"unclipped VR rate");
                runOnMainSync(runner::toggle);
                awaitUi(()->runner.paused()&&rate.getText().toString().contains(StudioUi.NO_VR_RATE),"clear on pause");
                runOnMainSync(runner::toggle);
                awaitUi(()->!runner.paused()&&!rate.getText().toString().contains(StudioUi.NO_VR_RATE),"resample on resume");
            }else check(text[1].contains(StudioUi.NO_VR_RATE),"previous visit leaked into empty counter");
            runOnMainSync(runner::exitXr);
            awaitUi(()->a.foreground()&&!runner.inXr()&&!rate.getText().toString().contains("VR"),"clear when leaving VR");
        }
    }
    private void checkRateDialog(StudioActivity a,String expected){
        String[] selected={""};
        runOnMainSync(()->{
            AlertDialog dialog=a.rates();
            try{
                ListView items=dialog.getListView();
                int index=items.getCheckedItemPosition();
                if(index>=0)selected[0]=items.getItemAtPosition(index).toString();
            }finally{dialog.dismiss();}
        });
        check(expected.equals(selected[0]),"expected "+expected+" in rate menu, got "+selected[0]);
    }
    private void verifyVrLocked(StudioUi ui,DeviceRunner runner){
        check(!runner.running()&&!ui.vr.isEnabled()&&!ui.fullVr.isEnabled(),"VR disabled until program starts");
        ui.vr.performClick();
        ui.fullVr.performClick();
        runner.enterXr();
        check(!runner.inXr()&&!ui.vr.isSelected()&&!ui.fullVr.isSelected(),"idle and build cannot enter VR");
    }
    private void verifyVrPlayback(StudioActivity a,StudioUi ui,DeviceRunner runner,Project fixture)throws Exception{
        runOnMainSync(()->{
            verifyVrLocked(ui,runner);
            runner.start(fixture,"",r->{});
            check(runner.active(),"VR fixture compiling");
            verifyVrLocked(ui,runner);
        });
        awaitUi(()->runner.running()&&ui.vr.isEnabled()&&ui.fullVr.isEnabled(),"VR enabled after program start");
        tapView(ui.vr);
        awaitUi(()->ui.console.getText().toString().contains("XR tick 4")||!runner.active(),"enter after play");
        check(runner.running()&&ui.vr.isSelected()&&ui.console.getText().toString().contains("Activity and VM valid"),"VR context");
        checkpoint("VR disabled during idle and compilation, enabled on program start");
        runOnMainSync(ui.run::performClick);
        awaitUi(runner::paused,"pause VR worker");
        Thread.sleep(250);
        int frozen=ui.console.length();
        Thread.sleep(450);
        check(frozen==ui.console.length()&&ui.vr.isSelected(),"VR ticking while paused");
        runOnMainSync(ui.run::performClick);
        awaitUi(()->!runner.paused()&&ui.console.length()>frozen,"resume VR worker");
        runOnMainSync(ui.run::performClick);
        awaitUi(runner::paused,"pause before leave");
        runOnMainSync(ui.vr::performClick);
        awaitUi(()->!runner.inXr()&&a.foreground()
                &&ui.console.getText().toString().contains("XR cleanup"),"leave while paused");
        check(runner.paused(),"leave resumed program");
        runOnMainSync(ui.vr::performClick);
        awaitUi(()->ui.vr.isSelected()&&visitReady(runner),"enter while paused");
        Thread.sleep(400);
        check(ui.console.getText().toString().split("Activity and VM valid",-1).length==2,"started while paused");
        runOnMainSync(ui.run::performClick);
        awaitUi(()->ui.console.getText().toString().split("Activity and VM valid",-1).length==3,"attach after resume");
        runOnMainSync(ui.stop::performClick);
        awaitUi(()->!runner.active()&&!runner.inXr()&&a.foreground()&&!ui.vr.isSelected()
                &&!ui.fullVr.isSelected(),"stop exits VR");
        runOnMainSync(()->verifyVrLocked(ui,runner));
        int stopped=ui.console.length();
        Thread.sleep(400);
        check(stopped==ui.console.length()&&!runner.inXr(),"VR restarted after stop");
        checkpoint("Stop left VR, editor foreground, paused and resumed callbacks preserved");

        runOnMainSync(()->runner.start(fixture,"",r->{}));
        awaitUi(runner::running,"flat restart");
        runOnMainSync(()->{
            check(!runner.inXr(),"flat restart inherited VR");
            ui.vr.performClick();
            check(runner.inXr()&&!runner.vrReady(),"entering VR");
            ui.stop.performClick();
        });
        awaitUi(()->!runner.active()&&!runner.inXr()&&a.foreground(),"stop during entry");
        Thread.sleep(900);
        awaitUi(()->a.foreground()&&a.hasWindowFocus()&&!runner.inXr()&&!ui.vr.isSelected(),"late VR window closed");
        checkpoint("Stop while entering VR, no late attach or reopen");

        // Use the same native app request for Stop, a normal return and an error return.
        var automatic=new Project("VrAutoExit","cpp",Map.of(Project.ENTRY,"""
            #include <studio_vr.hpp>
            #include <atomic>
            #include <unistd.h>
            #include <cstdio>
            struct ANativeWindow;
            std::atomic<bool> entered{false};
            extern "C" void studio_vr_enter(const StudioVrContext*){
                entered=true;
            }
            extern "C" int studio_main(ANativeWindow*){
                int mode=getchar();
                studio::enter_vr();
                for(int i=0;i<1500&&!entered;i++)usleep(10000);
                if(!entered)return 42;
                printf("auto VR callback %c\\n",mode);
                if(mode=='S')sleep(15);
                usleep(800000);
                return mode=='E'?17:0;
            }
            """)).check();
        for(String mode:List.of("S","N","E")){
            int expected=mode.equals("S")?130:mode.equals("E")?17:0;
            var results=new ArrayBlockingQueue<JSONObject>(1);
            runOnMainSync(()->runner.start(automatic,mode,results::offer));
            String marker="auto VR callback "+mode;
            awaitUi(()->!results.isEmpty()||(runner.vrReady()&&ui.vr.isSelected()
                &&ui.console.getText().toString().contains(marker)),"app entered VR "+mode);
            if(mode.equals("S"))runOnMainSync(()->{
                check(runner.running()&&runner.vrReady()&&ui.vr.isSelected(),"Stop during app-requested VR");
                ui.stop.performClick();
            });
            var result=results.poll(25,TimeUnit.SECONDS);
            check(result!=null&&result.optInt("exitCode",-1)==expected&&ui.console.getText().toString().contains(marker),
                "app requested VR and exited "+expected);
            awaitUi(()->!runner.active()&&!runner.inXr()&&a.foreground()&&!ui.vr.isSelected()
                &&!ui.fullVr.isSelected(),"program exit leaves VR "+expected);
            runOnMainSync(()->verifyVrLocked(ui,runner));
            checkpoint("Program requested VR, entered callback and returned to the editor, exit="+expected);
        }
    }

    // Keep the actual flat surface interactive during the second visit. A phone's
    // fullscreen test Activity would otherwise stop and detach the view being tapped.
    private final class SecondWindow extends ActivityMonitor implements AutoCloseable {
        final android.app.Activity host;
        SecondWindow(android.app.Activity host){
            this.host=host;
            if(xrDisplay!=0)addMonitor(this);
        }
        @Override public ActivityResult onStartActivity(Intent intent){
            if(intent.getComponent()==null||!intent.getComponent().getClassName().equals(XrRunActivity.class.getName())
                    ||(intent.getFlags()&Intent.FLAG_ACTIVITY_MULTIPLE_TASK)!=0)return null;
            var another=new Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            var options=android.app.ActivityOptions.makeBasic().setLaunchDisplayId(xrDisplay);
            host.getWindow().getDecorView().post(()->host.startActivity(another,options.toBundle()));
            return new ActivityResult(android.app.Activity.RESULT_CANCELED,null);
        }
        public void close(){if(xrDisplay!=0)removeMonitor(this);}
    }
    void tapView(android.view.View view){
        int[] xy=new int[2];
        runOnMainSync(()->{
            view.getLocationOnScreen(xy);
            xy[0]+=view.getWidth()/2;
            xy[1]+=view.getHeight()/2;
        });
        long now=android.os.SystemClock.uptimeMillis();
        for(int action:new int[]{0,1}){
            var event=android.view.MotionEvent.obtain(now,now,action,xy[0],xy[1],0);
            event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            try{sendPointerSync(event);}finally{event.recycle();}
        }
    }
    private void clickVrInGame(android.view.View view){
        runOnMainSync(()->{
            long now=android.os.SystemClock.uptimeMillis();
            float side=Math.min(view.getWidth(),view.getHeight());
            float x=view.getWidth()-.2167f*side, y=.1117f*side;
            for(int action:new int[]{0,1}){
                var e=android.view.MotionEvent.obtain(now,now,action,x,y,0);
                try{view.dispatchTouchEvent(e);}finally{e.recycle();}
            }
        });
    }
    private void stickTouch(android.view.View view,long start,int action,float x){
        runOnMainSync(()->{
            var e=android.view.MotionEvent.obtain(start,android.os.SystemClock.uptimeMillis(),action,
                    view.getWidth()*x,view.getHeight()*.32f,0);
            try{view.dispatchTouchEvent(e);}finally{e.recycle();}
        });
    }
    private void saveStick(Context ctx,DeviceRunner runner,String name)throws Exception{
        var pixels=new ArrayBlockingQueue<android.graphics.Bitmap>(1);
        runOnMainSync(()->runner.snapshot(1080,image->{if(image!=null)pixels.offer(image);}));
        var bitmap=pixels.poll(5,TimeUnit.SECONDS);
        check(bitmap!=null,"missing "+name);
        try(var stream=ctx.openFileOutput("stick-"+name+".png",Context.MODE_PRIVATE)){
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream),"save "+name);
        }finally{bitmap.recycle();}
    }
    private void saveBar(Context ctx,StudioUi ui,String state)throws Exception{
        var bar=ui.bar;
        var bitmap=android.graphics.Bitmap.createBitmap(bar.getWidth(),bar.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
        try(var stream=ctx.openFileOutput("vr-"+state+".png",Context.MODE_PRIVATE)){
            runOnMainSync(()->bar.draw(new android.graphics.Canvas(bitmap)));
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream),"save VR toolbar");
        }finally{bitmap.recycle();}
    }
    private static boolean visitReady(DeviceRunner runner){
        return runner.vrReady();
    }
    void awaitUi(java.util.function.BooleanSupplier check,String label)throws Exception{
        boolean[] ready={false};
        for(int n=0;n<600;n++){
            runOnMainSync(()->ready[0]=check.getAsBoolean());
            if(ready[0])return;
            Thread.sleep(100);
        }
        throw new AssertionError("timeout: "+label);
    }

    private static String exitAfterFrames(String code,boolean edit){
        return code.replace("if(host->stop_requested()","if((host->stop_requested() || frames>="+(edit?24:90)+")");
    }
    private void clickButton(String label)throws Exception{
        waitForUiFrame();
        for(int n=0;n<50;n++){
            var root=getUiAutomation().getRootInActiveWindow();
            if(root!=null&&getTargetContext().getPackageName().contentEquals(root.getPackageName())){
                for(var node:root.findAccessibilityNodeInfosByText(label)){
                    // Search also returns main.cpp and other partial matches for the AI tab.
                    if(label.equals("AI")&&!android.text.TextUtils.equals(label,node.getContentDescription())
                            &&!android.text.TextUtils.equals(label,node.getText()))continue;
                    if(node.isVisibleToUser()&&node.isClickable()&&node.isEnabled()&&
                        node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)){
                        return;
                    }
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("missing control "+label);
    }

    void verifyProviderChoice(StudioActivity a,Object panel)throws Exception{
        var menu=(AiMenus)field(panel,"menus");
        var input=(EditText)field(panel,"input");
        var previous=input.getText().toString();
        String label=a.getString(R.string.ui_choose_built_in_ai);
        for(String control:List.of("send","account")){
            var button=(TextView)field(panel,control);
            check(button.isShown()&&label.contentEquals(button.getContentDescription()),"empty provider "+control);
            runOnMainSync(()->{input.setText("provider draft");button.performClick();});
            waitForIdleSync();
            var popup=(PopupWindow)field(menu,"popup");
            check(popup!=null&&popup.isShowing(),"provider menu");
            var rows=(LinearLayout)((ScrollView)popup.getContentView()).getChildAt(0);
            for(int i=1;i<rows.getChildCount();i++)check(!rows.getChildAt(i).isSelected(),"implicit provider");
            runOnMainSync(()->rows.getChildAt(1).performClick());
            waitForIdleSync();
            popup=(PopupWindow)field(menu,"popup");
            var choices=(LinearLayout)((ScrollView)popup.getContentView()).getChildAt(0);
            check(!choices.getChildAt(1).isEnabled()&&!choices.getChildAt(1).isSelected()&&
                choices.getChildAt(2).isEnabled()&&!choices.getChildAt(2).isSelected(),"disabled plan and available API");
            runOnMainSync(menu::dismiss);
            awaitUi(a::hasWindowFocus,"provider menu closed");
            check(ApiVendor.selected==null&&!ChatGptAuth.authorizing()&&!AiRequestService.busy()&&
                "provider draft".contentEquals(input.getText()),"unexpected account, request or draft change");
        }
        runOnMainSync(()->input.setText(previous));
    }
    private boolean popupVisible(Object panel){
        try{
            var d=(android.app.AlertDialog)field(panel,"popup");
            return d!=null&&d.isShowing()&&d.getWindow().getDecorView().hasWindowFocus()&&
                (d.getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_SECURE)==0;
        }catch(Exception e){throw new AssertionError(e);}
    }
    private void verifyLoginStop(StudioActivity a,Object panel,TextView send)throws Exception{
        if(!BuildConfig.CHATGPT_PLAN){verifyProviderChoice(a,panel);return;}
        check(send.isShown()&&a.getString(R.string.ui_sign_in_to_chatgpt).contentEquals(send.getContentDescription()),
            "signed-out ChatGPT entry");
        var input=(EditText)field(panel,"input");
        var status=(TextView)field(panel,"status");
        var area=(LinearLayout)field(panel,"activity");
        var history=(TextView)field(panel,"historyButton");
        var current=ChatGptAuth.class.getDeclaredField("current");
        current.setAccessible(true);
        // Intercept the browser before it can navigate. Exercise the real loopback callback.
        var browser=new IntentFilter(Intent.ACTION_VIEW);
        browser.addCategory(Intent.CATEGORY_BROWSABLE);
        browser.addDataScheme("https");
        browser.addDataAuthority("auth.openai.com",null);
        var monitor=addMonitor(browser,new ActivityResult(Activity.RESULT_CANCELED,null),true);
        try{
            runOnMainSync(()->{input.setText("未登录草稿");send.performClick();});
            awaitUi(()->popupVisible(panel),"recordable plan disclosure");
            check(!ChatGptAuth.authorizing()&&monitor.getHits()==0,"authorization before disclosure");
            press(a.getString(R.string.plan_continue));
            awaitUi(()->monitor.getHits()==1&&ChatGptAuth.authorizing()&&status.isShown()&&
                status.getText().toString().contains(a.getString(R.string.ai_login_browser)),"browser login");
            check(area.getParent()==field(panel,"footer")&&status.getParent()==area&&!history.isShown()
                &&send.isEnabled()&&a.getString(R.string.ui_cancel_sign_in).contentEquals(send.getContentDescription()),"login footer");
            uiScreen("login-wait");
            var attempt=current.get(null);
            var listener=(java.net.ServerSocket)field(attempt,"listener");
            try(var peer=new Socket("127.0.0.1",listener.getLocalPort())){
                for(int i=0;i<50&&field(attempt,"peer")==null;i++)Thread.sleep(10);
                var accepted=(Socket)field(attempt,"peer");
                check(accepted!=null&&!accepted.isClosed(),"callback connected");
                runOnMainSync(send::performClick);
                check(listener.isClosed()&&accepted.isClosed()&&current.get(null)==null,"login still listening");
            }
            waitForIdleSync();
            check(!ChatGptAuth.authorizing()&&!a.operator.active()&&!AiRequestService.busy()&&
                "未登录草稿".contentEquals(input.getText())&&input.isEnabled()&&!status.isShown()&&history.isShown()&&
                a.getString(R.string.ui_sign_in_to_chatgpt).contentEquals(send.getContentDescription()),"stop must retain draft and reset action");
            uiScreen("login-stopped");
            runOnMainSync(send::performClick);
            awaitUi(()->popupVisible(panel),"new plan disclosure");
            press(a.getString(R.string.plan_continue));
            awaitUi(()->monitor.getHits()==2&&ChatGptAuth.authorizing(),"new login");
            check(current.get(null)!=attempt,"old login reused");
            runOnMainSync(send::performClick);
            waitForIdleSync();
            check(!ChatGptAuth.authorizing()&&!new ChatGptAuth(a).signedIn(),"retry cancellation");
            runOnMainSync(()->input.setText(""));
        }finally{removeMonitor(monitor);}
    }

    private void verifyLayout(Context ctx)throws Exception{
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&!new ChatGptAuth(ctx).signedIn(),"test AVD");
        var automation=getUiAutomation();
        var a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        try{
            check(automation.setRotation(UiAutomation.ROTATION_FREEZE_0),"portrait");
            awaitUi(()->!ui.wide&&a.foreground(),"initial portrait");
            runOnMainSync(()->a.example("ondevice/openxr","星环立方体",""));
            uiScreen("portrait-cover");
            check(ui.canvas.getChildAt(0) instanceof ImageView image&&image.getDrawable()!=null
                &&ui.vr.isShown()&&!ui.xrAvailable&&!a.deviceActive(),"offline cover and VR entry without runtime");
            awaitUi(()->a.hasWindowFocus()&&!ui.vr.isEnabled(),"idle portrait VR disabled");
            runOnMainSync(ui.vr::performClick);
            check(!a.deviceActive()&&!ui.vr.isSelected(),"idle VR did not start a program");
            runOnMainSync(a::projects);
            uiScreen("portrait-projects");
            var projectPage=getUiAutomation().getRootInActiveWindow();
            for(String label:List.of("保存",a.getString(R.string.ui_save_as),"分享","丢弃"))
                check(projectPage.findAccessibilityNodeInfosByText(label).stream().anyMatch(node->
                    label.equals(node.getContentDescription())&&node.isVisibleToUser()&&node.isClickable()),
                    "project action "+label);
            check(projectPage.findAccessibilityNodeInfosByText("运行前确认").isEmpty(),"duplicate project confirmation");
            press("分享");
            uiScreen("portrait-export");
            var export=getUiAutomation().getRootInActiveWindow();
            for(String label:List.of("分享 .vkstudio","保存 .vkstudio","分享 .json","保存 .json","分享 .zip","保存 .zip"))
                check(!export.findAccessibilityNodeInfosByText(label).isEmpty(),"missing project action "+label);
            automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
            awaitUi(a::hasWindowFocus,"project export closed");
            check(projectPage.findAccessibilityNodeInfosByText("AI").stream().anyMatch(node->
                "AI".contentEquals(node.getContentDescription())&&node.isVisibleToUser()&&node.isClickable()),"AI navigation label");
            var panel=field(field(a,"assistant"),"codex");
            press("AI");
            uiScreen("portrait-chat");
            var send=(TextView)field(panel,"send");
            check(((TextView)field(panel,"historyButton")).getParent()==field(panel,"head")&&
                ((TextView)field(panel,"newButton")).getParent()==field(panel,"head"),"model row shortcuts");
            verifyLoginStop(a,panel,send);
            check(ui.bar.getHeight()==ui.dp(42)&&((TextView)field(ui,"rate")).getHeight()==ui.dp(38),
                "compact toolbar and FPS hit area");
            int saved=ui.dp(54)-ui.bar.getHeight();
            int baseline=Math.round((ui.body.getHeight()-saved-ui.dp(58)+ui.tools.getHeight())*.415f)-ui.projectRow.getHeight();
            int target=Math.round(ui.viewport.getWidth()*9f/16);
            check(Math.abs(ui.viewport.getHeight()-Math.max(baseline,Math.min(target,baseline+saved)))<=1,
                "portrait viewport budget");
            var wordmark=(TextView)field(ui,"brand");
            check("VicoFun".contentEquals(wordmark.getText())&&wordmark.isShown()&&
                wordmark.getLayout().getEllipsisCount(0)==0&&wordmark.getLayout().getLineWidth(0)
                    <=wordmark.getWidth()-wordmark.getCompoundPaddingLeft()-wordmark.getCompoundPaddingRight()+1,
                "full VicoFun title");
            var chat=(android.view.View)field(panel,"panel");
            var previewBounds=new android.graphics.Rect();
            var chatBounds=new android.graphics.Rect();
            check(ui.viewport.getGlobalVisibleRect(previewBounds)&&chat.getGlobalVisibleRect(chatBounds)
                &&previewBounds.bottom<=chatBounds.top&&ui.collapse.isShown()&&ui.run.isShown(),
                "chat must be below the visible viewport");
            press("收起视窗");
            uiScreen("portrait-chat-collapsed");
            check(!ui.viewport.isShown()&&chat.getHeight()>chatBounds.height(),"chat grows when preview collapses");
            for(StudioUi.Page page:StudioUi.Page.values()){
                runOnMainSync(()->ui.tools.getChildAt(page.ordinal()).performClick());
                waitForIdleSync();
                check(ui.onPage(page)&&ui.collapsed&&!ui.viewport.isShown(),"tab reopened the viewport "+page);
            }
            press("展开视窗");
            check(ui.onPage(StudioUi.Page.AI)&&ui.viewport.isShown(),"manual expand left chat");
            var tabs=(LinearLayout)field(panel,"routes");
            check(tabs.getChildCount()==6,"AI routes, common settings, approval and speech");
            for(int i=0;i<tabs.getChildCount();i++){
                var button=(TextView)tabs.getChildAt(i);
                check(button.getLineCount()==1&&button.getLayout().getEllipsisCount(0)==0&&button.getHeight()>=ui.dp(35),
                    "top tab clipped: "+button.getText());
            }
            press("分享导入");
            var input=(EditText)field(panel,"input");
            var code=(CheckBox)field(panel,"code");
            runOnMainSync(()->{input.setText("把星环的轨道改成紫色");input.setSelection(3);code.setChecked(true);});
            uiScreen("portrait-ai");
            var copy=(TextView)field(panel,"quickCopy");
            var scroller=(ScrollView)field(panel,"scroll");
            check(input.getTop()-copy.getBottom()<=ui.dp(7)&&input.getBottom()>=scroller.getHeight()-ui.dp(2)
                &&input.getHeight()>=ui.dp(38),"share editor must fill the gap after copy");
            var shot=(AiScreenshot)field(panel,"screenshot");
            var show=AiScreenshot.class.getDeclaredMethod("show",List.class);
            show.setAccessible(true);
            int top=input.getTop(),height=input.getHeight();
            var image=AiImage.freeze("测试截图",android.graphics.Bitmap.createBitmap(80,50,android.graphics.Bitmap.Config.ARGB_8888));
            runOnMainSync(()->{
                try{show.invoke(shot,List.of(image,image));}
                catch(Exception error){throw new AssertionError(error);}
            });
            check(shot.selected().size()==2,"lost image");
            uiScreen("portrait-ai-image");
            check(input.getTop()>=top+ui.dp(59)&&input.getHeight()<height&&input.getSelectionStart()==3,"screenshot above share editor");
            runOnMainSync(shot::clear);
            awaitUi(()->input.getHeight()==height&&input.getTop()==top&&input.getSelectionStart()==3,"share space restored");
            press("分享给 AI");
            uiScreen("portrait-zip");
            var exchange=automation.getRootInActiveWindow();
            check(exchange.findAccessibilityNodeInfosByText("导出工程文件").isEmpty()&&
                !exchange.findAccessibilityNodeInfosByText("保存创作包").isEmpty(),"AI creation package only");
            press(".vkstudio");
            uiScreen("portrait-vkstudio");
            press(".json");
            uiScreen("portrait-json");
            check(automation.setRotation(UiAutomation.ROTATION_FREEZE_90),"landscape");
            awaitUi(()->ui.wide&&ui.tools.getParent()==ui.body&&input.isShown(),"wide chat");
            uiScreen("wide-json");
            press("取消");
            uiScreen("wide-ai");
            check(input.isShown()&&input.getSelectionStart()==3&&code.isChecked(),"AI draft preserved");
            check(ui.projectRow.getParent()==ui.bar&&ui.body.getOrientation()==LinearLayout.HORIZONTAL
                &&ui.tools.getOrientation()==LinearLayout.VERTICAL,"chat navigation rail");
            check(ui.viewport.getGlobalVisibleRect(previewBounds)&&chat.getGlobalVisibleRect(chatBounds)
                &&previewBounds.right<=chatBounds.left,"landscape chat overlaps the viewport");
            check(ui.canvas.getWidth()>0&&ui.canvas.getWidth()<ui.body.getWidth()/2,"landscape preview width");
            press("导入回复");
            uiScreen("wide-reply");
            check(!automation.getRootInActiveWindow().findAccessibilityNodeInfosByText("选择回复文件").isEmpty(),"AI reply import");
            press("取消");
            runOnMainSync(a::projects);uiScreen("wide-projects");
            check(ui.tools.getParent()==ui.body&&ui.tools.getOrientation()==LinearLayout.VERTICAL,"workspace rail");
            runOnMainSync(a::samples);uiScreen("wide-samples");
            press("#OpenXR");
            var filtered=getUiAutomation().getRootInActiveWindow();
            check(!filtered.findAccessibilityNodeInfosByText("编辑标签 星环立方体").isEmpty()
                &&filtered.findAccessibilityNodeInfosByText("漫画爆破").isEmpty(),"OpenXR filter");
            press("#小游戏");
            check(!getUiAutomation().getRootInActiveWindow().findAccessibilityNodeInfosByText("霓虹弹球").isEmpty(),
                "switch sample categories");
            press("全部");
            runOnMainSync(a::codePage);uiScreen("wide-code");
            runOnMainSync(a::files);uiScreen("wide-files");
            check(ui.explorer.visible(),"landscape drawer");
            runOnMainSync(()->{ui.explorer.close();a.openConsole();});
            uiScreen("wide-console");
            check(ui.terminal.isShown()&&ui.terminal.getHeight()>0,"landscape console");
            runOnMainSync(()->{ui.setConsolePage(false);ui.setCollapsed(true);a.ai();});
            uiScreen("wide-collapsed");
            check(!ui.viewport.isShown()&&input.isShown()&&ui.monitor.getWidth()==0,"collapsed preview");
            runOnMainSync(()->{ui.setCollapsed(false);a.full(true);});
            uiScreen("wide-full");
            check(!ui.tools.isShown()&&ui.exit.isShown()&&ui.fullVr.isShown()
                &&ui.canvas.getWidth()==ui.body.getWidth(),"landscape fullscreen");
            // A fresh AVD displays Android's fullscreen navigation tip over the first immersive window.
            if(!a.hasWindowFocus()){
                var tip=automation.getRootInActiveWindow();
                if(tip!=null&&"com.android.systemui".contentEquals(tip.getPackageName())){
                    for(String label:List.of("Got it","知道了")){
                        for(var item:tip.findAccessibilityNodeInfosByText(label))
                            if(item.isClickable()&&item.isVisibleToUser()&&label.equalsIgnoreCase(String.valueOf(item.getText())))
                                item.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                    }
                }
            }
            awaitUi(()->a.hasWindowFocus()&&!ui.fullVr.isEnabled(),"idle fullscreen VR disabled");
            runOnMainSync(ui.fullVr::performClick);
            uiScreen("wide-vr-unavailable");
            check(a.hasWindowFocus(),"unsupported VR interrupted the flat preview");
            check(ui.full&&!ui.fullVr.isSelected(),"unsupported VR stays in fullscreen");
            runOnMainSync(()->a.full(false));
            check(automation.setRotation(UiAutomation.ROTATION_FREEZE_0),"back to portrait");
            awaitUi(()->!ui.wide&&ui.tools.getParent()==ui.main&&ui.projectRow.getParent()==ui.monitor,"bottom navigation");
            uiScreen("portrait-restored");
            check(ui.tools.getOrientation()==LinearLayout.HORIZONTAL&&input.isShown()&&code.isChecked()
                &&input.getText().toString().equals("把星环的轨道改成紫色"),"restored AI editor");
        }finally{
            automation.setRotation(UiAutomation.ROTATION_FREEZE_0);
            runOnMainSync(a::finish);
        }
    }


    private void verifySharedViewport(StudioActivity a,StudioUi ui)throws Exception{
        // Rotation updates the rail before Android has laid out its new bounds.
        awaitUi(()->!ui.body.isLayoutRequested()&&ui.viewport.getHeight()>0&&
            (ui.wide?ui.viewport.getWidth()<ui.body.getWidth()/2:ui.viewport.getWidth()==ui.body.getWidth()),
            "shared viewport layout");
        waitForUiFrame();
        DeviceRunner runner=(DeviceRunner)field(a,"deviceRunner");
        Object task=runner.runToken();
        var surface=ui.canvas.getChildAt(0);
        check(surface instanceof android.view.SurfaceView&&task!=null,"live surface");
        var bounds=new android.graphics.Rect();
        check(ui.viewport.getGlobalVisibleRect(bounds),"viewport visible");
        for(StudioUi.Page page:StudioUi.Page.values()){
            runOnMainSync(()->ui.tools.getChildAt(page.ordinal()).performClick());
            waitForUiFrame();
            var actual=new android.graphics.Rect();
            check(ui.viewport.getGlobalVisibleRect(actual)&&bounds.equals(actual),
                "viewport moved on "+page+" wide="+ui.wide+" "+bounds+" -> "+actual);
            check(ui.onPage(page)&&ui.canvas.getChildAt(0)==surface&&surface.isShown()&&
                surface.isAttachedToWindow()&&runner.running()&&!runner.paused()&&runner.runToken()==task,
                "preview changed across tabs "+page);
        }
    }

    // Deterministic model responses, all editor, compiler, service, input and frame paths are real.
    private void verifyOperator(Context ctx)throws Exception{
        verifyContextBudget(ctx);
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&ctx.getPackageName().equals("dev.vklab.lab")
            &&!new ChatGptAuth(ctx).signedIn(),"requires signed-out operator AVD");
        for(String raw:List.of("{\"action\":\"done\",\"action\":\"state\"}","{\"action\":\"run\",\"shell\":\"x\"}",
                "{\"action\":\"run\",\"x\":1001,\"y\":0}","{\"action\":\"remove\"}","{\"action\":\"run\"} {}")){
            boolean rejected=false;
            try{StudioActions.parse(raw);}catch(Exception expected){rejected=true;}
            check(rejected,"accepted invalid command");
        }
        StudioActivity a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
        StudioUi ui=(StudioUi)field(a,"ui");
        var grant=new StudioOperator.Grant(false);
        var failure=new java.util.concurrent.atomic.AtomicReference<Throwable>();
        String[] original=new String[1];
        class Script implements ProviderChecks.Reply{
            int step;
            volatile boolean completed;
            public void completed(String answer){completed="验收通过".equals(answer);}
            public String respond(JSONObject result,android.graphics.Bitmap image)throws Exception{
                String main="#include <cstdio>\nint main(){int x=0; std::scanf(\"%d\",&x); std::printf(\"RESULT=%d\\n\",x+2) return 0;}\n";
                try{
                    if(result.has("error"))throw new AssertionError("step "+step+" "+result.optString("error"));
                    return switch(step++){
                        case 0 -> Protocol.obj("action","new","name","对话测试").toString();
                        case 1 -> Protocol.obj("action","write","path","main.cpp","text",main).toString();
                        case 2 -> Protocol.obj("action","stdin","text","40\n").toString();
                        case 3,5 -> Protocol.obj("action","run").toString();
                        case 4 -> {
                            JSONObject report=result.getJSONObject("report");
                            check(report.getString("status").equals("error")&&report.getJSONArray("diagnostics").length()>0,
                                "missing real compiler diagnostic "+result);
                            yield Protocol.obj("action","edit","path","main.cpp","old","x+2) return","text","x+2); return").toString();
                        }
                        case 6 -> {
                            check(result.getJSONObject("report").getInt("exitCode")==0&&result.getString("log").contains("RESULT=42"),
                                "repaired console output "+result);
                            yield Protocol.obj("action","sample","sample","triangle").toString();
                        }
                        case 7 -> Protocol.obj("action","run","x",500,"y",400,"endX",510,"endY",530).toString();
                        case 8 -> {
                            check(result.optBoolean("gestureSent")&&image!=null&&image.getWidth()>50,"missing live frame "+result);
                            check(image.getPixel(image.getWidth()/2,image.getHeight()/2)!=image.getPixel(1,1),"blank frame");
                            try(var out=ctx.openFileOutput("operator-frame.png",0)){
                                image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
                            }
                            yield Protocol.obj("action","done","message","验收通过").toString();
                        }
                        default -> throw new AssertionError("extra model request");
                    };
                }catch(Throwable t){failure.set(t);throw new IOException("test failed");}
            }
        }
        var script=new Script();
        try{
            runOnMainSync(()->{
                a.ai();
                original[0]=a.current().id();
            });
            uiScreen("operator-entry");
            var codex=field(field(a,"assistant"),"codex");
            EditText input=(EditText)field(codex,"input");
            var panel=(OperatorPanel)field(a.operator,"panel");
            runOnMainSync(()->{
                // Pass the same intent data returned by Android speech recognition.
                try{
                    var dest=OperatorPanel.class.getDeclaredField("destination");
                    dest.setAccessible(true);dest.set(panel,input);
                }catch(Exception e){throw new AssertionError(e);}
                Intent words=new Intent().putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS,
                    new java.util.ArrayList<>(List.of("验证编译修复和图形截图")));
                a.operator.dictated(Activity.RESULT_OK,words);
                check(input.getText().toString().equals("验证编译修复和图形截图"),"dictation");
                ProviderChecks.begin(a,input.getText().toString(),grant,script,null);
            });
            uiScreen("operator-running");
            awaitUi(()->!a.operator.active(),"operator");
            if(failure.get()!=null)throw new AssertionError(failure.get().toString());
            check(script.completed,"script ended early at "+script.step);
            uiScreen("operator-done");
            press("还原草稿");press("恢复");
            runOnMainSync(()->check(original[0].equals(a.current().id()),"rollback mismatch"));
            var ready=new java.util.concurrent.CountDownLatch(1);
            var release=new java.util.concurrent.CountDownLatch(1);
            var phase=new java.util.concurrent.atomic.AtomicInteger();
            runOnMainSync(()->ProviderChecks.begin(a,"并行编辑",grant,(packet,frame)->{
                int n=phase.getAndIncrement();
                if(n==0){
                    ready.countDown();
                    release.await(8,TimeUnit.SECONDS);
                    return Protocol.obj("action","write","path","main.cpp","text","late edit").toString();
                }
                if(n==1){
                    if(!packet.optBoolean("isError"))
                        throw new IOException("stale write was not blocked");
                    return Protocol.obj("action","undo").toString();
                }
                if(n==2){
                    if(!packet.optBoolean("isError"))
                        throw new IOException("undo bypassed manual edit protection");
                    return Protocol.obj("action","read","path","main.cpp").toString();
                }
                if(n==3)return Protocol.obj("action","edit","path","main.cpp","old","// concurrent-test","text","// concurrent-test + ai").toString();
                return Protocol.obj("action","done","message","finished").toString();
            },null));
            check(ready.await(4,TimeUnit.SECONDS),"provider not invoked");
            runOnMainSync(()->{
                a.codePage();
                a.select("main.cpp");
                ui.editor.getText().append("\n// concurrent-test");
                ui.activeTab.performClick();
                ui.activeTab.performClick();
                check(a.operator.active(),"typing cancelled task");
            });
            release.countDown();
            awaitUi(()->!a.operator.active(),"collaboration");
            awaitUi(()->ui.diff.active()&&ui.diff.split&&uncheckedField(ui.diff,"diff") instanceof LineDiff d
                &&d.after.text.endsWith("// concurrent-test + ai"),"file diff refreshed after AI write");
            runOnMainSync(()->{
                check(phase.get()==5&&a.current().source().endsWith("// concurrent-test + ai"),"user edit missing at "+phase.get());
                check(ui.onPage(StudioUi.Page.CODE),"AI unexpectedly switched pages");
                check(a.operator.canUndo(),"no rollback");
                String priorInput=a.standardInput();
                a.setInput("human input");
                check(!a.operator.canUndo(),"rollback would overwrite new stdin");
                a.setInput(priorInput);
                int fps=a.ratePreference();
                a.setRate(fps==30?60:30);
                check(!a.operator.canUndo(),"rollback would overwrite new fps");
                a.setRate(fps);
                a.operator.undo();
                check(a.current().source().endsWith("// concurrent-test"),"rollback lost human edit");
                ui.editor.getText().delete(ui.editor.length()-"\n// concurrent-test".length(),ui.editor.length());
            });
            runOnMainSync(()->{
                a.example("ondevice/hello","手动运行测试","");
                ProviderChecks.begin(a,"等候输入",grant,(packet,frame)->
                    Protocol.obj("action","ask_user","message","继续吗？").toString(),null);
            });
            awaitUi(a.operator::waiting,"question before manual run");
            runOnMainSync(()->{
                a.runCurrent();
                check(a.deviceActive(),"local Run blocked during Agent question");
            });
            awaitUi(()->ui.onPage(StudioUi.Page.CODE)&&ui.consolePage&&a.operator.waiting(),"manual console hidden by chat");
            runOnMainSync(()->a.operator.interrupt("test manual run"));
            awaitUi(()->!a.deviceActive()&&a.report().optInt("exitCode",-1)==0,"manual build cancelled with chat");
            runOnMainSync(()->{
                a.example("ondevice/triangle","视口测试","");
                ProviderChecks.begin(a,"运行三角形",grant,(packet,frame)->Protocol.obj("action","play").toString(),null);
            });
            awaitUi(()->!a.operator.active()&&a.deviceActive(),"launch preview");
            Thread.sleep(800);
            verifySharedViewport(a,ui);
            check(getUiAutomation().setRotation(UiAutomation.ROTATION_FREEZE_90),"rotate live viewport");
            awaitUi(()->ui.wide&&ui.tools.getParent()==ui.body,"landscape rail");
            verifySharedViewport(a,ui);
            uiScreen("wide-live-chat");
            check(getUiAutomation().setRotation(UiAutomation.ROTATION_FREEZE_0),"rotate to portrait");
            awaitUi(()->!ui.wide,"portrait viewport");
            uiScreen("portrait-live-chat");
            DeviceRunner live=(DeviceRunner)field(a,"deviceRunner");
            Object liveToken=live.runToken();
            phase.set(0);
            runOnMainSync(()->ProviderChecks.begin(a,"看看当前画面，修改前先问我",grant,(packet,frame)->{
                switch(phase.getAndIncrement()){
                    case 0:
                        if(frame!=null)throw new IOException("initial frame state");
                        return Protocol.obj("action","frame","message","我先看看当前视口。").toString();
                    case 1:
                        if(frame==null||frame.getPixel(frame.getWidth()/2,frame.getHeight()/2)==frame.getPixel(1,1))
                            throw new IOException("missing retained frame");
                        return Protocol.obj("action","ask_user","message","三角形想换成什么颜色？",
                            "option1","日落橙","option2","天空蓝").toString();
                    case 2:
                        if(!"天空蓝".equals(packet.optString("answer")))throw new IOException("missing answer");
                        return Protocol.obj("action","view","target","collapse").toString();
                    case 3:return Protocol.obj("action","state").toString();
                    case 4:
                        if(!packet.getBoolean("collapsed")||!"AI".equals(packet.getString("page")))
                            throw new IOException("collapse did not keep chat open");
                        return Protocol.obj("action","view","target","expand").toString();
                    case 5:return Protocol.obj("action","state").toString();
                    case 6:
                        if(packet.getBoolean("collapsed"))throw new IOException("expand failed");
                        return Protocol.obj("action","done","message","已收到你的选择").toString();
                    default:throw new IOException("unexpected request");
                }
            },null));
            awaitUi(()->a.operator.waiting()||!a.operator.active(),"wait for clarification");
            uiScreen("operator-question");
            check(a.operator.waiting()&&phase.get()==2,"no pending question or no frame at step "+phase.get());
            check(live.running()&&live.runToken()==liveToken,"asking stopped the running program");
            var surface=ui.canvas.getChildAt(0);
            check(getUiAutomation().setRotation(UiAutomation.ROTATION_FREEZE_90),"wide question");
            awaitUi(()->ui.wide&&ui.viewport.isShown(),"wide question viewport");
            uiScreen("wide-question");
            int width=ui.viewport.getWidth(),height=ui.viewport.getHeight();
            runOnMainSync(a::codePage);
            uiScreen("wide-working");
            check(ui.viewport.getWidth()==width&&ui.viewport.getHeight()==height,"status strip resized viewport");
            runOnMainSync(a::ai);
            waitForUiFrame();
            check(ui.canvas.getChildAt(0)==surface&&live.running()&&live.runToken()==liveToken,"rotation restarted preview");
            if(android.provider.Settings.Secure.getInt(ctx.getContentResolver(),"show_ime_with_hard_keyboard",0)==1){
                var message=(EditText)field(codex,"input");
                runOnMainSync(()->{
                    message.setText("这是我的补充");
                    message.setSelection(3);
                    message.requestFocus();
                    a.getWindow().getInsetsController().show(android.view.WindowInsets.Type.ime());
                });
                awaitUi(()->ui.ime,"landscape keyboard");
                uiScreen("wide-keyboard");
                check(ui.canvas.getChildAt(0)==surface&&live.runToken()==liveToken&&live.running(),"keyboard restarted live preview");
                for(String control:List.of("input","send","voice")){
                    var v=(android.view.View)field(codex,control);
                    var rect=new android.graphics.Rect();
                    check(v.getGlobalVisibleRect(rect)&&rect.height()==v.getHeight()&&v.isEnabled(),"clipped "+control);
                }
                check(message.getSelectionStart()==3&&message.hasFocus(),"lost input selection");
                runOnMainSync(a::hideKeyboard);
                awaitUi(()->!ui.ime,"keyboard dismissed");
            }
            check(getUiAutomation().setRotation(UiAutomation.ROTATION_FREEZE_0),"portrait question");
            awaitUi(()->!ui.wide,"portrait question");
            uiScreen("portrait-question");
            press("收起视窗");
            check(a.operator.waiting()&&!ui.viewport.isShown(),"folding interrupted the conversation");
            runOnMainSync(a::codePage);
            uiScreen("operator-await");
            runOnMainSync(a::ai);
            press("展开视窗");
            press("天空蓝");
            awaitUi(()->!a.operator.active(),"resume after answer");
            check(phase.get()==7&&ui.onPage(StudioUi.Page.AI)&&ui.viewport.isShown(),"missing response or viewport");
            uiScreen("operator-answered");
            check(live.running()&&live.runToken()==liveToken,"question lost live renderer");
            if(live.paused()){
                runOnMainSync(live::toggle);
                awaitUi(()->!live.paused(),"resume before gestures");
            }
            phase.set(0);
            runOnMainSync(()->ProviderChecks.begin(a,"连续交互",grant,(packet,frame)->{
                int n=phase.getAndIncrement();
                if(n==1||n==2)check(packet.optBoolean("sent"),"touch rejected");
                return switch(n){
                    case 0 -> Protocol.obj("action","tap","x",420,"y",400,"durationMs",250).toString();
                    case 1 -> Protocol.obj("action","tap","x",500,"y",500,"endX",700,"endY",720).toString();
                    case 2 -> Protocol.obj("action","pause").toString();
                    default -> Protocol.obj("action","done","message","已暂停").toString();
                };
            },null));
            awaitUi(()->!a.operator.active()&&live.paused(),"two gestures and pause");
            float aspect=(float)surface.getWidth()/surface.getHeight();
            check(getUiAutomation().setRotation(UiAutomation.ROTATION_FREEZE_90),"rotate paused viewport");
            awaitUi(()->ui.wide&&!ui.body.isLayoutRequested(),"wide pause");
            waitForIdleSync();
            check(Math.abs(surface.getWidth()-aspect*surface.getHeight())<2,"distorted paused frame");
            runOnMainSync(()->ProviderChecks.begin(a,"恢复运行",grant,(packet,frame)->
                (packet.length()==0?Protocol.obj("action","resume"):
                    Protocol.obj("action","done","message","已恢复")).toString(),null));
            awaitUi(()->!a.operator.active()&&!live.paused(),"resumed");
            check(live.runToken()==liveToken,"run replaced by controls");
            runOnMainSync(a::stop);
            verifyLibraryActions(a,ui,live);
        }finally{
            getUiAutomation().setRotation(UiAutomation.ROTATION_FREEZE_0);
            runOnMainSync(()->{a.operator.interrupt("test end");a.stop();a.finish();});
        }
    }

    private void verifyLibraryActions(StudioActivity a,StudioUi ui,DeviceRunner runner)throws Exception{
        String name="qa-"+System.nanoTime(),key=Project.key(name);
        check(!a.getFileStreamPath(key).exists(),"fixture collision");
        IntentFilter export=new IntentFilter(Intent.ACTION_CREATE_DOCUMENT);
        export.addCategory(Intent.CATEGORY_OPENABLE);export.addDataType("application/zip");
        IntentFilter image=new IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        image.addCategory(Intent.CATEGORY_OPENABLE);image.addDataType("image/*");
        var zip=addMonitor(export,new ActivityResult(Activity.RESULT_CANCELED,null),true);
        var replace=addMonitor(image,new ActivityResult(Activity.RESULT_CANCELED,null),true);
        String tag="qa"+Long.toHexString(System.nanoTime());
        var script=new java.util.concurrent.atomic.AtomicInteger();
        try{
            runOnMainSync(()->{
                try{
                    a.loadDraft(Project.sample(a,"ondevice/cube",name));
                    var actions=new StudioActions(a,ui,runner,true);
                    check(actions.execute(Protocol.obj("action","read","path","main.cpp","line",19,"limit",64))
                        .getString("text").contains("spin"),"read by line");
                    check(actions.execute(Protocol.obj("action","read","path","main.cpp"))
                        .getString("text").length()==1800,"default read length");
                    check(actions.confirmation(Protocol.obj("action","remove","path","assets"))!=null,"tree confirmation");
                    actions.execute(Protocol.obj("action","save"));
                    check(actions.execute(Protocol.obj("action","tag","target","add","text",tag))
                        .getString("tags").contains(tag),"add tag");
                    actions.execute(Protocol.obj("action","tag","target","delete","text",tag));
                    actions.handoff(Protocol.obj("action","handoff","target","replace","path","assets/images/texture.png")).run();
                    actions.handoff(Protocol.obj("action","handoff","target","export","format","zip")).run();
                }catch(Exception e){throw new AssertionError(e);}
            });
            waitForIdleSync();
            check(zip.getHits()==1&&replace.getHits()==1,"picker MIME");
            runOnMainSync(()->ProviderChecks.begin(a,"覆盖测试存档",new StudioOperator.Grant(true),(packet,frame)->{
                return switch(script.getAndIncrement()){
                    case 0 -> Protocol.obj("action","edit","path","main.cpp","old","spin = -0.32f","text","spin = -0.8f").toString();
                    case 1 -> Protocol.obj("action","overwrite").toString();
                    default -> Protocol.obj("action","done","message","saved").toString();
                };
            },null));
            awaitUi(()->script.get()>=2,"overwrite confirmation");
            check(Project.load(a,key).source().contains("spin = -0.32f"),"write before confirmation");
            press("确认操作");
            awaitUi(()->!a.operator.active(),"overwrite done");
            check(Project.load(a,key).source().contains("spin = -0.8f"),"confirmed save");
            runOnMainSync(()->{
                check(!a.unsaved()&&a.operator.preview().has("main.cpp"),"save erased AI snapshot");
                a.codePage();
                check(((TextView)uncheckedField(ui,"changes")).isShown(),"missing file AI snapshot");
                ui.activeTab.performClick();
                check(ui.diff.active()&&((TextView)uncheckedField(ui.diff,"status")).getText().toString().contains("没有未保存"),
                    "saved file diff mixed with AI snapshot");
                ui.activeTab.performClick();ui.activeTab.performClick();
                ((TextView)uncheckedField(ui,"changes")).performClick();
            });
            uiScreen("task-changes");
            press("关闭");
        }finally{
            removeMonitor(zip);removeMonitor(replace);
            runOnMainSync(()->{if(a.getFileStreamPath(key).exists())a.deleteSaved(key);});
        }
    }

    private static void verifyContextBudget(Context ctx)throws Exception{
        var history=new org.json.JSONArray();
        for(int i=0;i<90;i++)history.put(Protocol.obj("user","turn"+i,"assistant","a".repeat(300)));
        JSONObject brief=AiHistory.context(history,0,"",1200);
        check(brief.toString().length()<1300&&brief.has("next")&&brief.toString().contains("turn89"),"history budget");
        check(AiHistory.context(history,0,"turn19",1200).toString().contains("turn19"),"explicit recall");
        var stats=new StudioOperator.Usage();
        stats.post();stats.record(100,50,30);stats.post();
        check(stats.label(ctx).contains(ctx.getString(R.string.ai_usage_partial))&&
            stats.label(ctx).contains(ctx.getString(R.string.ai_usage_cached,50L)),"partial accounting");
        var noReport=new StudioOperator.Usage();
        noReport.post();
        check(noReport.label(ctx).contains(ctx.getString(R.string.ai_usage_missing)),"unknown tokens shown as zero");
        var diff=new TaskChanges();
        Project a=new Project("test","cpp",java.util.Map.of("main.cpp","red\nsame\n1"));
        Project b=new Project("test","cpp",java.util.Map.of("main.cpp","blue\nsame\n2"));
        diff.record(a,b);
        check(diff.label("main.cpp").equals("+2 −2"),"line diff");
        diff.manual(List.of("main.cpp"));
        check(TaskChanges.from(diff.archive()).diff("main.cpp",0).getBoolean("manual"),"manual marker");
    }

    private void verifyConfirmation(Context ctx)throws Exception{
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&!new ChatGptAuth(ctx).signedIn(),"test AVD");
        StudioActivity a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
        StudioUi ui=(StudioUi)field(a,"ui");
        Project hello=Project.sample(ctx,"ondevice/hello","QA");
        runOnMainSync(()->{
            a.example("ondevice/hello","QA","");
            check(a.current().id().equals(hello.id()),"only test the bundled sample");
            a.projects();
        });
        runOnMainSync(ui.bridge::performClick);
        waitForIdleSync();
        check(getUiAutomation().getRootInActiveWindow().findAccessibilityNodeInfosByText("运行前确认").isEmpty(),
            "removed confirmation setting");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        waitForIdleSync();
        String name="QA-"+java.util.UUID.randomUUID();
        Project first=Project.sample(ctx,"ondevice/hello",name);
        runOnMainSync(()->{
            a.open(first);
            ui.editor.getText().append("\n// must survive");
            check(a.atRisk(),"unprotected changes");
            a.beforeSwitch("打开示例",false,()->a.example("ondevice/hello","Hello World",""));
        });
        uiScreen("unsaved");
        press("取消");
        runOnMainSync(()->{
            check(a.current().source().contains("must survive")&&a.unsaved(),"cancel lost draft");
            a.beforeSwitch("打开示例",false,()->a.example("ondevice/hello","Hello World",""));
            ui.editor.getText().append("\n// concurrent");
        });
        press("不保存，继续");
        runOnMainSync(()->{
            check(a.current().source().contains("concurrent"),"stale dialog");
            a.beforeSwitch("打开示例",false,()->a.example("ondevice/hello","Hello World",""));
        });
        press("保存并继续");
        runOnMainSync(()->{
            check(a.projectName().startsWith("Hello World")&&Project.load(a,first.key()).source().contains("concurrent"),"save before switch");
            a.restoreWorkspace();
        });
        press("恢复");
        runOnMainSync(()->{
            check(a.current().source().contains("concurrent"),"restore previous project");
            a.open(hello);
            check(a.deleteSaved(first.key()),"test cleanup");
        });
    }

    private void awaitForeground(StudioActivity a,boolean expected)throws Exception{
        boolean[] ready={false};
        for(int i=0;i<100;i++){
            runOnMainSync(()->ready[0]=a.foreground()==expected);
            if(ready[0])return;
            Thread.sleep(80);
        }
        throw new AssertionError(expected?"return from Home":"Home");
    }

    private void awaitHello(StudioActivity a,StudioUi ui)throws Exception{
        boolean[] done={false};
        for(int i=0;i<150;i++){
            runOnMainSync(()->done[0]=!a.deviceActive()&&ui.console.getText().toString().contains("Hello World"));
            if(done[0])return;
            Thread.sleep(100);
        }
        throw new AssertionError("Hello World run did not finish");
    }

    private void selectOption(String label){
        // AlertDialog list rows dispatch through their ListView, not a child button.
        waitForIdleSync();
        runOnMainSync(()->{
            var matches=new java.util.ArrayList<android.view.View>();
            for(var root:android.view.inspector.WindowInspector.getGlobalWindowViews())
                root.findViewsWithText(matches,label,android.view.View.FIND_VIEWS_WITH_TEXT);
            for(var item:matches){
                if(item instanceof TextView text&&label.contentEquals(text.getText())&&item.isShown()
                    &&item.getParent() instanceof ListView list){
                    int index=list.getPositionForView(item);
                    check(list.performItemClick(item,index,list.getItemIdAtPosition(index)),label);
                    return;
                }
            }
            throw new AssertionError("missing menu option "+label);
        });
    }

    private void verifyPlaybackBar(StudioUi ui)throws Exception{
        var brand=(TextView)field(ui,"brand");
        int[] widths={320,360,412,600,840};
        int row=ui.dp(46),exact=android.view.View.MeasureSpec.EXACTLY;
        var image=android.graphics.Bitmap.createBitmap(ui.dp(840),row*widths.length,android.graphics.Bitmap.Config.ARGB_8888);
        try(var stream=ui.a.openFileOutput("playback-widths.png",Context.MODE_PRIVATE)){
            runOnMainSync(()->{
                var canvas=new android.graphics.Canvas(image);
                var bar=ui.bar;
                int lastPlay=0,lastVr=0;
                try{
                    for(int dp:widths){
                        int w=ui.dp(dp);
                        boolean split=dp==840;
                        ui.layout(w+ui.main.getPaddingLeft()+ui.main.getPaddingRight(),ui.dp(split?420:960));
                        bar.measure(exact|w,exact|bar.getLayoutParams().height);
                        bar.layout(0,0,w,bar.getMeasuredHeight());
                        check(ui.stop.getRight()<=ui.run.getLeft()&&ui.run.getRight()<ui.vr.getLeft()&&
                            ui.vr.getRight()<=ui.bridge.getLeft()&&ui.bridge.getRight()<=w,"toolbar bounds "+dp);
                        if(!split){
                            check(brand.getLayout().getEllipsisCount(0)==0&&brand.getWidth()<=ui.dp(128),"title "+dp);
                            if(dp>360)check(ui.run.getWidth()>lastPlay&&ui.vr.getWidth()>lastVr,"controls expand "+dp);
                        }else check(ui.projectRow.getParent()==bar,"landscape project row");
                        lastPlay=ui.run.getWidth();lastVr=ui.vr.getWidth();
                        bar.draw(canvas);
                        canvas.translate(0,row);
                    }
                }finally{ui.layout();}
            });
            check(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream),"toolbar snapshots");
        }finally{image.recycle();}
    }
    private void verifyReport(Context ctx)throws Exception{
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&!new ChatGptAuth(ctx).signedIn(),"test AVD");
        StudioActivity a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
        StudioUi ui=(StudioUi)field(a,"ui");
        var automation=getUiAutomation();
        verifyPlaybackBar(ui);
        waitForUiFrame();
        runOnMainSync(ui.bridge::performClick);
        uiScreen("more");
        selectOption("关于 VicoFun");
        uiScreen("about");
        var about=getUiAutomation().getRootInActiveWindow();
        check(!about.findAccessibilityNodeInfosByText("VicoFun").isEmpty()&&
            !about.findAccessibilityNodeInfosByText("体验 Vibe Coding 的乐趣").isEmpty(),"about branding");
        check(about.findAccessibilityNodeInfosByText("OpenXR").isEmpty()&&
            !about.findAccessibilityNodeInfosByText("查看源码").isEmpty(),"about without duplicate capability link");
        press("关闭");
        for(String api:List.of("Vulkan","OpenXR")){
            runOnMainSync(ui.bridge::performClick);
            selectOption(api+" 兼容性");
            uiScreen("menu-"+api);
            var root=getUiAutomation().getRootInActiveWindow();
            check(root!=null&&root.findAccessibilityNodeInfosByText(api+" 兼容性").stream()
                .anyMatch(node->(api+" 兼容性").contentEquals(node.getText())),api+" direct report");
            for(String name:List.of("Vulkan","OpenXR"))
                check(root.findAccessibilityNodeInfosByText(name).stream().noneMatch(node->
                    name.contentEquals(node.getText())&&node.isClickable()),"unexpected report tab "+name);
            press("关闭");
        }
        JSONObject data=StudioActivity.queryCapabilities();
        var sections=data.getJSONArray("sections");
        check(sections.length()>=7,"missing sections");
        for(int i=0;i<sections.length();i++){
            var group=sections.getJSONObject(i);
            int cols=group.getJSONArray("columns").length();
            var rows=group.getJSONArray("rows");
            check(cols==0||cols==4,"column headings");
            for(int j=0;j<rows.length();j++)check(rows.getJSONArray(j).length()==(cols==0?2:cols),"aligned row");
        }
        var report=new CapabilityReport[1];
        var dialog=new AlertDialog[1];
        var copied=new String[1];
        runOnMainSync(()->{
            report[0]=new CapabilityReport(a,ui,false);
            dialog[0]=report[0].show(text->copied[0]=text);
        });
        awaitUi(()->dialog[0].getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled(),"Vulkan query");
        uiScreen("gpu");
        var scroll=report[0].scroll;
        var body=(LinearLayout)scroll.getChildAt(0);
        check(body.getHeight()>scroll.getHeight()&&scroll.getHeight()>0,"report scroll");
        for(String label:List.of("功能支持","队列族","内存堆","Vulkan 实例")){
            int index=0;
            while(index<body.getChildCount()&&!(body.getChildAt(index) instanceof TextView v&&
                v.getText().toString().startsWith(label)))index++;
            check(index<body.getChildCount(),label);
            int y=body.getChildAt(index).getTop();
            runOnMainSync(()->scroll.scrollTo(0,y));
            uiScreen("gpu-"+index);
        }
        try{
            check(automation.setRotation(UiAutomation.ROTATION_FREEZE_90),"request landscape");
            for(int i=0;i<60&&!ui.wide;i++){waitForIdleSync();Thread.sleep(100);}
            check(ui.wide&&dialog[0].isShowing(),"keep report when rotated");
            runOnMainSync(()->scroll.scrollTo(0,0));
            uiScreen("landscape-device");
            check(scroll.getWidth()>scroll.getHeight()&&scroll.getHeight()>0,"landscape table");
            for(int i=0;i<body.getChildCount();i++){
                if(!(body.getChildAt(i) instanceof TextView v&&v.getText().toString().startsWith("队列族")))continue;
                runOnMainSync(()->scroll.scrollTo(0,v.getTop()));
                uiScreen("landscape-queues");
                break;
            }
        }finally{
            automation.setRotation(UiAutomation.ROTATION_FREEZE_0);
            for(int i=0;i<60&&ui.wide;i++){waitForIdleSync();Thread.sleep(100);}
        }
        check(!ui.wide,"back to portrait");
        runOnMainSync(()->dialog[0].getButton(AlertDialog.BUTTON_NEUTRAL).performClick());
        check(dialog[0].isShowing()&&report[0].plain().equals(copied[0]),"copy without dismiss");
        for(String label:List.of("设备 API","VK_KHR_swapchain","功能支持","编号\t数量\t能力\t标志",
            "计算工作组总调用数","编号\t容量\t位置\t可见类型","VK_KHR_android_surface","VK_LAYER_KHRONOS_validation"))
            check(copied[0].contains(label),"report copy "+label);
        runOnMainSync(()->{
            dialog[0].dismiss();
            report[0]=new CapabilityReport(a,ui,true);
            dialog[0]=report[0].show(text->copied[0]=text);
        });
        awaitUi(()->dialog[0].getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled(),"XR query");
        runOnMainSync(()->dialog[0].getButton(AlertDialog.BUTTON_NEUTRAL).performClick());
        check(copied[0].startsWith("设备兼容性 · OpenXR")&&copied[0].contains("OpenXR 头文件")
            &&copied[0].contains("Android 加载器")&&copied[0].contains("手部追踪")&&copied[0].contains("未检测到"),
            "OpenXR report on phone: "+copied[0]);
        uiScreen("openxr-device");
        runOnMainSync(()->{
            check(dialog[0].isShowing()&&copied[0].equals(report[0].plain()),"copy XR without dismiss");
            dialog[0].dismiss();
            report[0].render(Protocol.obj("error","probe failed"));
        });
        check(report[0].plain().contains("probe failed"),"readable probe failure");
    }
    private void verifyFileDiff(StudioActivity a,StudioUi ui)throws Exception{
        var distant=new LineDiff("a\nb\nc\nd\n","a\nx\nb\nc\n");
        check(distant.added==1&&distant.removed==1&&distant.edits.size()==2,"two separate changes");
        var eof=new LineDiff("中\n","中");
        check(eof.added==1&&eof.removed==1&&eof.after.display(0,true).contains("无行尾换行"),"EOF edit");
        var rewrite=new LineDiff("old\n".repeat(600),"new\n".repeat(600));
        check(rewrite.coarse&&rewrite.added==600&&rewrite.removed==600,"bounded rewrite");
        CodeEditor editor=ui.editor;
        runOnMainSync(()->a.example("ondevice/cube","纹理立方体",""));
        String key=Project.key(a.projectName());
        check(!a.getFileStreamPath(key).exists(),"diff fixture collision");
        try{
            String base=editor.getText().toString();
            runOnMainSync(()->{
                editor.append("// demo\n");
                ui.activeTab.performClick();
            });
            awaitUi(()->uncheckedField(ui.diff,"diff") instanceof LineDiff d&&d.before.text.equals(base),
                "unsaved example starts from opened text");
            runOnMainSync(()->{
                ui.activeTab.performClick();ui.activeTab.performClick();
                ui.undo.performClick();
                check(base.contentEquals(editor.getText()),"diff destroyed undo");
                check(a.save(),"save baseline");
                ui.activeTab.performClick();
                check(ui.diff.active()&&((TextView)uncheckedField(ui.diff,"status")).getText().toString().contains(a.getString(R.string.ui_no_unsaved_changes)),"clean state");
                a.openConsole();ui.activeTab.performClick();
                check(!ui.consolePage&&!ui.diff.active()&&editor.isShown(),"console to editor");
            });
            int start=base.indexOf("camera.yaw += dt * spin;");
            String first=base.replace("camera.yaw += dt * spin;","camera.yaw += dt * spin * 2.f;");
            String changed=first.replace("double rest = 1.0","double rest = 0.5");
            check(start>=0&&!first.equals(changed),"cube changed");
            runOnMainSync(()->{
                editor.getText().replace(0,editor.length(),first);
                a.persist();
                editor.getText().replace(0,editor.length(),changed);
                editor.reveal(start,start+6);
            });
            Thread.sleep(2900); // Let the baseline save notification disappear.
            uiScreen("diff-edit");
            int scroll=editor.getScrollY();
            runOnMainSync(ui.activeTab::performClick);
            awaitUi(()->uncheckedField(ui.diff,"diff") instanceof LineDiff d&&d.added==2&&d.removed==2&&
                d.edits.size()==2&&d.before.text.equals(base)&&d.after.text.equals(changed),"cumulative unsaved changes");
            uiScreen("diff-inline");
            check(!editor.isShown()&&ui.diff.active()&&!ui.diff.split&&!ui.undo.isEnabled(),"read-only inline");
            runOnMainSync(()->{
                ((TextView)uncheckedField(ui.diff,"next")).performClick();
                check((int)uncheckedField(ui.diff,"index")==1,"next change");
                ((TextView)uncheckedField(ui.diff,"previous")).performClick();
                ui.activeTab.performClick();
            });
            uiScreen("diff-split");
            check(ui.diff.split&&((ListView)field(ui.diff,"lower")).isShown(),"stacked comparison");
            runOnMainSync(ui.activeTab::performClick);
            waitForIdleSync();
            check(editor.isShown()&&editor.getSelectionStart()==start&&editor.getSelectionEnd()==start+6&&
                scroll>0&&editor.getScrollY()==scroll&&changed.contentEquals(editor.getText()),"preserve editor position");
            runOnMainSync(()->{ui.activeTab.performClick();ui.activeTab.performClick();});
            check(getUiAutomation().setRotation(UiAutomation.ROTATION_FREEZE_90),"rotate diff");
            awaitUi(()->ui.wide&&ui.diff.active()&&ui.diff.split&&uncheckedField(ui.diff,"diff")!=null,"landscape diff");
            uiScreen("diff-wide");
            runOnMainSync(()->{
                a.persist();
                a.loadDraft(Project.load(a,"work.json"));
                ui.activeTab.performClick();
            });
            awaitUi(()->uncheckedField(ui.diff,"diff") instanceof LineDiff d&&d.before.text.equals(base)
                &&d.after.text.equals(changed),"reopened autosave moved the saved baseline");
            runOnMainSync(()->{
                check(a.save()&&!a.unsaved()&&!ui.diff.active(),"save from diff");
                editor.append("// fresh\n");
                ui.activeTab.performClick();
            });
            awaitUi(()->uncheckedField(ui.diff,"diff") instanceof LineDiff d&&d.before.text.equals(changed)
                &&d.edits.size()==1,"new baseline");
            runOnMainSync(()->{
                a.select("src/mesh.hpp");
                check(!ui.diff.active()&&editor.isShown(),"switch file to edit");
                var p=a.current().copy();
                p.files.put("test.hpp","#pragma once\n");
                check(a.modify(p,"test.hpp"),"new file");
                ui.activeTab.performClick();
            });
            awaitUi(()->uncheckedField(ui.diff,"diff") instanceof LineDiff d&&d.added==1&&d.removed==0,"new file diff");
            runOnMainSync(()->{
                ui.activeTab.performClick();
                a.select(Project.ENTRY);
                ui.activeTab.performClick();ui.activeTab.performClick();ui.activeTab.performClick();
            });
            waitForIdleSync();
            check(!ui.diff.active()&&editor.isShown(),"rapid taps must cancel queued comparison");
        }finally{
            getUiAutomation().setRotation(UiAutomation.ROTATION_FREEZE_0);
            runOnMainSync(()->a.deleteSaved(key));
            awaitUi(()->!ui.wide,"portrait after diff");
        }
    }
    private void verifyEditor(Context ctx)throws Exception{
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&!new ChatGptAuth(ctx).signedIn(),"test AVD");
        StudioActivity a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
        StudioUi ui=(StudioUi)field(a,"ui");
        CodeEditor editor=ui.editor;
        verifyFileDiff(a,ui);
        runOnMainSync(()->{
            a.example("ondevice/cube","QA full","");
            a.full(true);
            a.example("ondevice/input","QA input","");
            check(!ui.full&&ui.workspace.isShown(),"console project hidden by former fullscreen");
            Project modified=a.current().copy();
            modified.files.put("helper.hpp","");
            check(a.modify(modified,Project.ENTRY)&&a.getString(R.string.ui_input_present).contentEquals(ui.stdin.getText()),
                "file operations should not hide existing stdin");
        });
        Project nearLimit=new Project("Editor limit","cpp",Map.of("main.cpp","abc",
            "other.cpp","x".repeat(262144),"mesh.bin",BOX)).check();
        runOnMainSync(()->{
            a.open(nearLimit);
            editor.sourceBudget(6);
            editor.append("中");
            check("abc中".contentEquals(editor.getText()),"UTF-8 byte budget at limit");
            editor.append("x");
            editor.getText().replace(0,2,"中");
            check("abc中".contentEquals(editor.getText()),"oversize edit must not truncate a selection");
            editor.getText().replace(0,3,"文");
            check("文中".contentEquals(editor.getText()),"same-size replacement at limit");
            a.select("other.cpp");
            check(editor.length()==262144,"budget updated for next tab");
            a.select("main.cpp");
            check("文中".contentEquals(editor.getText()),"tab round trip at limit");
        });
        String fixtureName="Ed-"+java.util.UUID.randomUUID();
        Project fixture=Project.sample(ctx,"ondevice/cube",fixtureName);
        check(!a.getFileStreamPath(fixture.key()).exists(),"fixture collision");
        try{
            runOnMainSync(()->{a.open(fixture);a.save();a.select("src/mesh.hpp");});
            waitForIdleSync();
            String before=editor.getText().toString();
            runOnMainSync(()->editor.getText().append("\n// local edit"));
            check(a.unsaved()&&ui.activeTab.getText().toString().startsWith("* ")&&
                ui.title.getText().toString().startsWith("* ")&&a.fileLabel("src",false).startsWith("* ")&&
                !a.fileLabel(Project.ENTRY,false).startsWith("*"),"only changed paths marked");
            runOnMainSync(ui.undo::performClick);
            check(!a.unsaved()&&editor.getText().toString().equals(before),"undo restores saved text and removes star");
            runOnMainSync(ui.redo::performClick);
            check(a.unsaved()&&editor.getText().toString().endsWith("// local edit"),"redo restores edit");
            runOnMainSync(()->{a.select(Project.ENTRY);a.files();});
            uiScreen("changed");
            check(!ui.activeTab.getText().toString().startsWith("*")&&ui.title.getText().toString().startsWith("*"),
                "clean file in modified project");
            runOnMainSync(()->{ui.explorer.close();a.save();});
            check(!a.unsaved()&&!a.fileLabel("src/mesh.hpp",false).startsWith("*"),"save removes markers");
        }finally{
            runOnMainSync(()->a.deleteSaved(fixture.key()));
        }
        runOnMainSync(()->a.example("ondevice/cube","纹理立方体",""));
        uiScreen("full");
        int[] pos=new int[2];
        runOnMainSync(()->editor.getLocationOnScreen(pos));
        check(editor.getWidth()==ui.workspace.getWidth()&&!ui.explorer.visible(),"hidden drawer width");
        float x=pos[0]+editor.getWidth()-20,y=pos[1]+40;
        long t=android.os.SystemClock.uptimeMillis();
        inputEvent(t,0,new int[]{0},x,y);
        for(int i=1;i<=8;i++)inputEvent(t,2,new int[]{0},x,y+(editor.getHeight()-100)*i/8f);
        uiScreen("drag");
        inputEvent(t,1,new int[]{0},x,y+editor.getHeight()-100);
        waitForIdleSync();
        int scrolled=editor.getScrollY();
        check(scrolled>editor.getLayout().getHeight()*.85&&editor.getSelectionStart()==0,"thumb drag "+scrolled);
        runOnMainSync(a::files);
        uiScreen("files");
        check(ui.explorer.visible()&&editor.getWidth()==ui.workspace.getWidth(),"overlay");
        runOnMainSync(ui.explorer::close);
        waitForIdleSync();
        check(!ui.explorer.visible()&&editor.getScrollY()==scrolled,"close preserved scroll");
        CodeSearch[] dialog={null};
        runOnMainSync(()->{
            editor.append("\n// QA_liveEdit\n");
            (dialog[0]=new CodeSearch(a,ui)).show("qa_liveedit",false);
        });
        uiScreen("file-search");
        List<?> local=(List<?>)field(dialog[0],"hits");
        check(local.size()==1,"unsaved current file");
        runOnMainSync(()->((AlertDialog)uncheckedField(dialog[0],"dialog")).dismiss());
        runOnMainSync(()->(dialog[0]=new CodeSearch(a,ui)).show("mesh",true));
        uiScreen("project-search");
        List<?> hits=(List<?>)field(dialog[0],"hits");
        int pick=-1;
        boolean path=false;
        for(int i=0;i<hits.size();i++){
            var hit=(CodeSearch.Hit)hits.get(i);
            if(hit.path().equals("src/mesh.cpp")){
                if(hit.line()==0)path=true;
                else if(pick<0)pick=i;
            }
        }
        check(path&&pick>=0,"nested path and code hits");
        int index=pick;
        ListView list=(ListView)field(dialog[0],"list");
        runOnMainSync(()->list.performItemClick(null,index,index));
        uiScreen("jump");
        check(a.activePath().equals("src/mesh.cpp")&&editor.getText().subSequence(editor.getSelectionStart(),
            editor.getSelectionEnd()).toString().equalsIgnoreCase("mesh"),"jump and select");
        runOnMainSync(()->a.select(Project.ENTRY));
        check(editor.getText().toString().contains("QA_liveEdit"),"lost edit");
        runOnMainSync(()->{
            editor.setSelection(0);
            (dialog[0]=new CodeSearch(a,ui)).show("QA_liveEdit",false);
        });
        waitForIdleSync();Thread.sleep(400);
        TextView replace=(TextView)field(dialog[0],"replace");
        EditText value=(EditText)field(dialog[0],"replacement");
        runOnMainSync(()->{replace.performClick();value.setText("QA_replaced");replace.performClick();});
        waitForIdleSync();
        check(editor.getText().toString().contains("QA_replaced")&&!editor.getText().toString().contains("QA_liveEdit"),"replace");
        runOnMainSync(()->{a.example("ondevice/cube","纹理立方体","");a.projects();});
        uiScreen("projects");
        runOnMainSync(a::options);
        uiScreen("menu");
        Bundle report=new Bundle();
        report.putString("editor","PASS · inline and stacked unsaved diff, rotation, selection, baseline, per-file stars, undo, redo, save, full width, thumb to bottom, overlay, unsaved file search, recursive paths, jump, replace");
        sendStatus(7,report);
    }
    private static Object uncheckedField(Object owner,String key){
        try{return field(owner,key);}catch(Exception e){throw new AssertionError(e);}
    }

    private void checkModelUi(StudioActivity a)throws Exception{
        // Test the real dialogs with an in-memory catalog. No query, login or inference is issued.
        var codex=(CodexPanel)field(field(a,"assistant"),"codex");
        var choose=CodexPanel.class.getDeclaredMethod("chooseModel",List.class,boolean.class,String.class);
        choose.setAccessible(true);
        var prefs=a.getPreferences(0);
        boolean external=prefs.getBoolean("external-ai",false);
        try{
            prefs.edit().putBoolean("external-ai",false).apply();
            runOnMainSync(a::ai);
            Thread.sleep(400);
            var picker=(android.widget.TextView)field(codex,"modelPicker");
            check(picker.isShown(),"model selector");
            var model=new ModelProvider.Model("test-example","Test Example",List.of("low","high"),"low");
            runOnMainSync(()->{
                try{choose.invoke(codex,List.of(model),false,"");}
                catch(Exception e){throw new AssertionError(e);}
            });
            for(int index:new int[]{1,2}){
                Thread.sleep(400);
                var dialog=(AlertDialog)field(codex,"popup");
                runOnMainSync(()->{
                    var list=dialog.getListView();
                    list.performItemClick(list.getChildAt(index),index,list.getItemIdAtPosition(index));
                });
            }
            Thread.sleep(400);
            check(a.getString(R.string.ai_selected_model,model.title(),a.getString(R.string.ui_high))
                .contentEquals(picker.getText()),"choice not shown");
            var button=(android.widget.TextView)field(codex,"account");
            runOnMainSync(button::performClick);
            press(a.getString(R.string.ui_chatgpt_account));
            Thread.sleep(400);
            var dialog=(AlertDialog)field(codex,"popup");
            runOnMainSync(()->dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
            Thread.sleep(400);
            check(!new ChatGptAuth(a).signedIn(),"logout");
            runOnMainSync(a::codePage);
        }finally{
            prefs.edit().putBoolean("external-ai",external).apply();
        }
    }
    void fixtureLogin(Context ctx,boolean rotate)throws Exception{
        check(BuildConfig.CHATGPT_PLAN,"synthetic ChatGPT login requires the personal plan test build");
        var auth=new ChatGptAuth(ctx);
        var write=ChatGptAuth.class.getDeclaredMethod("write",JSONObject.class);
        write.setAccessible(true);
        String marker=rotate?"test-rotation":"test-login";
        write.invoke(auth,new JSONObject().put("subject","qa-only").put("access",marker).put("scope","chatgpt.tokens.use.direct")
            .put("expires",System.currentTimeMillis()/1000+600));
        check(auth.signedIn()&&auth.planGranted()&&marker.equals(new ChatGptAuth(ctx).accessToken()),"local test session");
        var file=new java.io.File(ctx.getNoBackupFilesDir(),"chatgpt.session");
        check(file.exists()!=rotate&&auth.temporary()==rotate,"unexpected session storage");
        if(rotate){
            try{checkModelUi((StudioActivity)ctx);}
            finally{if(auth.signedIn())auth.deleteAccount();}
            check(!auth.signedIn()&&!auth.temporary(),"remove local test session");
        }
    }

    android.graphics.Bitmap screenCopy(StudioActivity a,boolean ai)throws Exception{
        var result=new java.util.concurrent.CompletableFuture<android.graphics.Bitmap>();
        runOnMainSync(()->{
            if(ai)a.currentFrame(result::complete);
            else a.capture(result::complete);
        });
        return result.get(3,TimeUnit.SECONDS);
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
        if(framesOnly){
            runOnMainSync(()->check(a.ratePreference()==60,"set target to 60 FPS first"));
            check(rows.length==2,"frame workloads");
        }else{
            runOnMainSync(()->checkSavedProjects(a));
            Bundle saved=new Bundle();
            saved.putString("saves","PASS · discard copy, restore named and previous workspace, delete and re-save");
            sendStatus(2,saved);
        }
        java.io.File folder=new java.io.File(ctx.getCacheDir(),"qa06");
        folder.mkdirs();
        int passed=0;
        int total=rows.length+(framesOnly?0:1);
        for(int i=0;i<total;i++){
            boolean tree=i==rows.length;
            String[] cols=tree?new String[]{fixture.name,"tree"}:rows[i].split("\t");
            String id=cols[1];
            Project p=tree?fixture:Project.sample(ctx,"ondevice/"+id,cols[0]);
            if(framesOnly)FrameChecks.timed(p);
            if(id.equals("touch")&&BuildConfig.CHATGPT_PLAN)fixtureLogin(ctx,false);
            runOnMainSync(()->{
                if(tree){
                    a.open(p.copy());
                    a.select("src/math/answer.cpp");
                    check(ui.editor.getText().toString().equals(p.files.get("src/math/answer.cpp")),"nested source tab");
                    a.select(Project.ENTRY);
                }else if(framesOnly)a.open(p.copy());
                else a.example("ondevice/"+id,cols[0],"");
                check(a.current().id().equals(p.id()),"unexpected editor contents");
                if(!tree&&!framesOnly){
                    check(a.current().name.startsWith(p.name+" · 副本"),"example must open as a copy");
                    check(!a.getFileStreamPath(a.current().key()).exists(),"copy overwrites a save");
                }
                a.runCurrent();
                check(a.deviceActive(),"local sample should start without a trust prompt");
            });
            // The running indicator keeps invalidating the view. Wait for the actual program result.
            long t=android.os.SystemClock.uptimeMillis();
            long end=t+30000;
            String[] output={""};
            boolean[] done={false};
            boolean[] presented={false};
            do{
                Thread.sleep(130);
                runOnMainSync(()->{
                    output[0]=ui.console.getText().toString();
                    // Require a terminal result for this particular run.
                    done[0]=!a.deviceActive()&&a.report().has("exitCode");
                    presented[0]=output[0].contains("vkQueuePresentKHR=0");
                });
            }while(!done[0]&&!presented[0]&&android.os.SystemClock.uptimeMillis()<end);
            Thread.sleep(240);
            if(framesOnly){
                check(presented[0],"benchmark did not present: "+output[0]);
                try{new FrameChecks(this,a,ui).measure(id);}
                finally{runOnMainSync(a::stopButton);}
                passed++;
                continue;
            }
            if(id.equals("touch")){
                check(presented[0],"touch did not present: "+output[0]);
                var auth=new ChatGptAuth(ctx);
                if(BuildConfig.CHATGPT_PLAN)
                    check(auth.signedIn()&&auth.temporary()&&"test-login".equals(auth.accessToken()),"login lost during execution");
                else check(!auth.signedIn()&&!auth.planGranted()&&!ChatGptAuth.authorizing(),"unexpected plan session");
                check(!new java.io.File(ctx.getNoBackupFilesDir(),"chatgpt.session").exists(),"credential file retained");
                try{
                    verifyWindow(a,ui,folder);
                    if(BuildConfig.CHATGPT_PLAN)fixtureLogin(a,true);
                }finally{if(BuildConfig.CHATGPT_PLAN&&auth.signedIn())auth.deleteAccount();}
                Bundle session=new Bundle();
                session.putString("session",BuildConfig.CHATGPT_PLAN?
                    "PASS · local signed-in fixture, no disk token during run, rotation in RAM, model picker + high, sign out":
                    "PASS · no plan session or stored token during run");
                sendStatus(4,session);
            }
            runOnMainSync(()->output[0]=ui.console.getText().toString());
            var capture=screenCopy(a,false);
            if(id.equals("glb")&&presented[0]){
                DeviceRunner runner=(DeviceRunner)field(a,"deviceRunner");
                android.view.View screen=(android.view.View)field(runner,"screen");
                long start=android.os.SystemClock.uptimeMillis();
                stickTouch(screen,start,0,.5f);
                Thread.sleep(130);
                stickTouch(screen,start,2,.88f);
                Thread.sleep(240);
                stickTouch(screen,start,1,.88f);
                var rotated=screenCopy(a,false);
                check(rotated!=null&&capture!=null,"GLB frames");
                int changed=0,totalPixels=0;
                for(int y=0;y<capture.getHeight();y+=5)for(int x=0;x<capture.getWidth();x+=5){
                    int red=android.graphics.Color.red(capture.getPixel(x,y));
                    if(Math.abs(red-android.graphics.Color.red(rotated.getPixel(x,y)))>50)changed++;
                    totalPixels++;
                }
                check(changed>totalPixels/20,"GLB rotation changed too few pixels");
                try(var outputFile=new java.io.FileOutputStream(new java.io.File(folder,"glb-rotated.png"))){
                    rotated.compress(android.graphics.Bitmap.CompressFormat.PNG,100,outputFile);
                }
                rotated.recycle();
                if(!ui.xrAvailable){
                    clickVrInGame(screen);
                    awaitUi(()->ui.console.getText().toString().contains(a.getString(R.string.ui_openxr_support)),"VR support guidance");
                    check(runner.running()&&!runner.inXr()&&!runner.paused(),"VR guidance preserves GLB preview");
                }
            }
            if(id.equals("cube")&&presented[0]){
                runOnMainSync(()->{
                    a.projects();
                    check(ui.onPage(StudioUi.Page.PROJECTS)&&a.deviceActive(),"projects interrupted viewport");
                    a.samples();
                    check(ui.onPage(StudioUi.Page.SAMPLES)&&a.deviceActive(),"samples interrupted viewport");
                    a.ai();
                    check(ui.onPage(StudioUi.Page.AI)&&a.deviceActive(),"AI interrupted viewport");
                });
                var frame=screenCopy(a,true);
                check(frame!=null&&Math.max(frame.getWidth(),frame.getHeight())<=1280,"AI screenshot");
                String png=AiScreenshot.dataUrl(frame);
                ChatGptResponses.requestBody("example","","test",List.of(png));
                frame.recycle();
                runOnMainSync(a::codePage);
            }
            runOnMainSync(a::stopButton);
            java.nio.file.Files.write(new java.io.File(folder,id+".txt").toPath(),output[0].getBytes(UTF_8));
            boolean visible=false;
            var bmp=capture;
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
            boolean ok=(output[0].contains("LLD exit=0")||output[0].contains(a.getString(R.string.build_reused)))&&
                (p.graphics()?presented[0]&&visible:done[0]&&a.report().optInt("exitCode",-1)==0);
            if(id.equals("spatial"))ok=ok&&
                output[0].contains("已跳过空间容器");
            if(id.equals("glb"))ok&=output[0].contains("GLB: 4380 vertices, 2252 triangles");
            if(id.equals("gltf"))ok&=output[0].contains("TinyGLTF round-trip OK");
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
        check(passed==total,"passed "+passed+"/"+total);
    }
}
