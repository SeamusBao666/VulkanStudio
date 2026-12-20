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
import static java.nio.charset.StandardCharsets.UTF_8;

/** Run on a disposable emulator only. Never sign in or access an external provider during checks. */
public final class StudioAiChecks extends Instrumentation {
    private boolean exercise;
    @Override public void onCreate(Bundle extras){
        super.onCreate(extras);
        exercise=extras!=null&&"true".equals(extras.getString("exercise"));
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
            String[] rows=Project.asset(ctx,"examples.tsv").strip().split("\n");
            check(rows.length==26,"catalog size");
            for(String row:rows){
                String[] cols=row.split("\t");
                Project p=Project.sample(ctx,"ondevice/"+cols[1],cols[0]).check();
                check(p.onDevice()&&p.mode.equals("cpp"),"C++ "+cols[1]);
                check(p.id().equals(Project.read(p.archive()).id()),"ZIP "+cols[1]);
                check(p.id().equals(Project.read(p.shareData().toString().getBytes(UTF_8)).id()),"JSON "+cols[1]);
            }
            status.putString("catalog","PASS · 26 projects, JSON, ZIP, AI instructions, entry points, invalid files");
            sendStatus(1,status);
            if(exercise)exerciseCatalog(ctx,rows);
            finish(Activity.RESULT_OK,status);
        }catch(Throwable e){
            status.putString("failure",e.toString());
            finish(Activity.RESULT_CANCELED,status);
        }
    }
    // Only the dedicated 1080x2280 API 36 AVD. Tap the actual confirmation dialog
    // for each built-in example. Never run an incoming project or a saved draft.
    private void exerciseCatalog(Context ctx,String[] rows)throws Exception{
        var dm=ctx.getResources().getDisplayMetrics();
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&dm.widthPixels==1080&&dm.densityDpi==420,"AVD");
        StudioActivity a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
        var field=StudioActivity.class.getDeclaredField("ui");field.setAccessible(true);
        StudioUi ui=(StudioUi)field.get(a);
        java.io.File folder=new java.io.File(ctx.getCacheDir(),"qa06");
        folder.mkdirs();
        int passed=0;
        for(String row:rows){
            String[] cols=row.split("\t");
            String id=cols[1];
            Project p=Project.sample(ctx,"ondevice/"+id,cols[0]);
            runOnMainSync(()->{
                a.example("ondevice/"+id,cols[0],"");
                check(a.current().id().equals(p.id()),"unexpected editor contents");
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
            Bundle progress=new Bundle();
            progress.putString("sample",id+" "+(ok?"PASS":"FAIL")+" "+(android.os.SystemClock.uptimeMillis()-t)+"ms"+
                (ok?"":" "+output[0].substring(Math.max(0,output[0].length()-260))));
            sendStatus(2,progress);
            if(ok)passed++;
        }
        check(passed==rows.length,"passed "+passed+"/"+rows.length);
    }
}
