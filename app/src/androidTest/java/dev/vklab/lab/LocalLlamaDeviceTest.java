package dev.vklab.lab;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.EditText;
import android.widget.PopupWindow;
import android.view.ViewGroup;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Opt-in acceptance tests on an isolated installation. Never signs in or grants permissions. */
public final class LocalLlamaDeviceTest extends Instrumentation {
    private static final String PKG="dev.vklab.lab.local4br2";
    private String scenario,screenNonce;
    private StudioActivity a;
    private StudioUi ui;
    private CodexPanel panel;
    private long start,offset;
    private File metrics;
    private Thread sampler;
    // Android counts an entire UID. These are observed byte deltas, not attribution to a host.
    private record Traffic(int uid,long ms,long tx,long rx){
        static long delta(long from,long to){return from>=0&&to>=from?to-from:-1;}
    }
    private Traffic appTraffic,modelTraffic;
    private Traffic traffic(){
        int uid=getTargetContext().getApplicationInfo().uid;
        long tx=-1,rx=-1;
        try{tx=android.net.TrafficStats.getUidTxBytes(uid);}catch(RuntimeException|LinkageError ignored){}
        try{rx=android.net.TrafficStats.getUidRxBytes(uid);}catch(RuntimeException|LinkageError ignored){}
        return new Traffic(uid,now(),tx,rx);
    }
    private void trafficStart(String scope,Traffic point){
        LocalModel.record(a,Protocol.obj("event","uid_start","scope",scope,"uid",point.uid(),
            "startMs",point.ms(),"txBytes",point.tx(),"rxBytes",point.rx()));
    }
    private void trafficEnd(String scope,Traffic from,boolean complete){
        if(from==null||a==null)return;
        var to=traffic();
        long tx=Traffic.delta(from.tx(),to.tx()),rx=Traffic.delta(from.rx(),to.rx());
        LocalModel.record(a,Protocol.obj("event","uid_traffic","scope",scope,"uid",from.uid(),
            "startMs",from.ms(),"endMs",to.ms(),"txBefore",from.tx(),"txAfter",to.tx(),
            "rxBefore",from.rx(),"rxAfter",to.rx(),"txDeltaBytes",tx,"rxDeltaBytes",rx,"complete",complete));
    }
    private void modelTrafficStart(){
        check(modelTraffic==null,"overlapping model measurement");
        modelTraffic=traffic();
        trafficStart("model",modelTraffic);
    }
    private void beginSamples(){
        Context ctx=a.getApplicationContext();
        android.app.ActivityManager manager=ctx.getSystemService(android.app.ActivityManager.class);
        var power=ctx.getSystemService(android.os.PowerManager.class);
        var mainHandler=new android.os.Handler(android.os.Looper.getMainLooper());
        sampler=new Thread(()->{
            try{
                while(!Thread.interrupted()){
                    long ping=now();
                    var delivered=new java.util.concurrent.CountDownLatch(1);
                    var latency=new java.util.concurrent.atomic.AtomicLong(-1);
                    mainHandler.post(()->{latency.set(now()-ping);delivered.countDown();});
                    var mem=new android.app.ActivityManager.MemoryInfo();
                    manager.getMemoryInfo(mem);
                    long pss=android.os.Debug.getPss();
                    var status=new String(Files.readAllBytes(new File("/proc/self/status").toPath()),UTF_8);
                    var high=java.util.regex.Pattern.compile("VmHWM:\\s*(\\d+)").matcher(status);
                    var battery=ctx.registerReceiver(null,new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                    boolean arrived=delivered.await(750,java.util.concurrent.TimeUnit.MILLISECONDS);
                    var network=traffic();
                    LocalModel.record(ctx,Protocol.obj("event","sample","case",scenario,"pssKiB",pss,
                        "uidTxBytes",network.tx(),"uidRxBytes",network.rx(),
                        "peakRssKiB",high.find()?Long.parseLong(high.group(1)):-1,"available",mem.availMem,
                        "thermal",power.getCurrentThermalStatus(),"batteryDeciC",battery==null?-1:
                            battery.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE,-1),
                        "uiQueueMs",arrived?latency.get():-1,"uiPingTimeout",!arrived));
                    Thread.sleep(Math.max(1,1000-(now()-ping)));
                }
            }catch(InterruptedException stopped){Thread.currentThread().interrupt();}
            catch(Exception|LinkageError unavailable){LocalModel.record(ctx,Protocol.obj("event","sample_unavailable","type",unavailable.getClass().getSimpleName()));}
        },"Local experiment stats");
        sampler.start();
    }
    private void toggleWindow()throws Exception{
        check(main(LocalProfile::active),"local selection lost over restart");
        openAi();
        check(LocalModel.ready(a),"import first");
        int initial=LocalModel.window(a);
        File proof=a.getFileStreamPath("local-window-test.txt");
        if(proof.exists()){
            String previous=new String(Files.readAllBytes(proof.toPath()),UTF_8);
            check(previous.equals(Integer.toString(initial)),"window not preserved over restart");
        }
        if(scenario.equals("restart")){
            stage("restored local; window="+initial+" privateBytes="+LocalModel.file(a).length());return;
        }
        if(scenario.equals("window8"))check(initial==4096,"window8 requires 4K");
        if(scenario.equals("window4"))check(initial==8192,"window4 requires 8K");
        main(()->{click((View)field(panel,"modelPicker"),"model picker");return null;});
        await("context menu",15,()->popup()!=null&&popup().isShowing()&&popup().getListView()!=null&&popup().getListView().getChildCount()>0);
        main(()->{
            var list=popup().getListView();
            check(list.getItemAtPosition(0).toString().startsWith(a.getString(R.string.local_window)),"wrong menu");
            check(list.performItemClick(list.getChildAt(0),0,list.getItemIdAtPosition(0)),"toggle context");
            return null;
        });
        await("context changed",10,()->LocalModel.window(a)!=initial);
        // An instrumentation process may be killed immediately upon finish. A no-op
        // commit on this worker is a barrier for the earlier asynchronous UI apply().
        check(a.getSharedPreferences("local-inference",0).edit().commit(),"preference flush failed");
        int actual=LocalModel.window(a);
        check(actual==(initial==4096?8192:4096),"wrong context");
        Files.write(proof.toPath(),Integer.toString(actual).getBytes(UTF_8));
        stage("initial="+initial+" window="+actual);
    }

    private boolean noNetwork;
    @Override public void onCreate(Bundle extras){
        super.onCreate(extras);
        scenario=extras==null?"":extras.getString("case","");
        noNetwork=extras!=null&&"1".equals(extras.getString("no_network"));
        screenNonce=extras==null?"":extras.getString("screen_nonce","");
        start();
    }
    @Override public void onStart(){
        var result=new Bundle();
        int code=Activity.RESULT_CANCELED;
        start=now();
        try{
            Context ctx=getTargetContext();
            String id=ctx.getPackageName();
            boolean sim=(PKG+".sim").equals(id);
            check((PKG.equals(id)||sim)&&(id+".test").equals(getContext().getPackageName())
                &&BuildConfig.LOCAL_LAB&&BuildConfig.LOCAL_4B&&!BuildConfig.LOCAL_OFFLINE_TEST,"isolated R2 lab APK required");
            check(sim?Set.of("picker","vendors","xr-sim","xr-sim-nohands","store-fault").contains(scenario):
                !scenario.startsWith("xr-sim")&&
                ctx.getPackageManager().checkPermission(android.Manifest.permission.INTERNET,id)==
                    (noNetwork?PackageManager.PERMISSION_DENIED:PackageManager.PERMISSION_GRANTED)
                &&(!noNetwork||!scenario.startsWith("download")),
                "unsupported lab variant or permission");
            check(Set.of("import","cancel-import","chat","repair","cancel","cancel-decode","flat","delete","window","window8","window4",
                "restart","vendors","long","long-pair","overflow","picker","download-cancel","download",
                "download-arm","import-arm","partial-safe","crash-arm","restart-safe",
                "background","screen","multi","discover","undo","cancel-loading","xr","xr-sim","xr-nohands","xr-sim-nohands","store-fault").contains(scenario),"explicit case required");
            if(scenario.equals("screen"))check(screenNonce.matches("[0-9a-f]{16}"),"exclusive host probe required");
            appTraffic=traffic();
            a=(StudioActivity)startActivitySync(new Intent(ctx,StudioActivity.class)
                .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            ui=a.deviceUi();
            panel=(CodexPanel)field(field(a,"assistant"),"codex");
            await("foreground",30,()->a.foreground()&&a.hasWindowFocus()&&!panel.busy());
            check(main(()->!a.operator.active()&&!a.deviceActive()),"workspace busy");
            metrics=LocalModel.metrics(a);
            offset=metrics.length();
            LocalModel.record(a,Protocol.obj("event","case_start","case",scenario,"noNetwork",noNetwork,"pid",android.os.Process.myPid(),
                "window",LocalModel.window(a),"restoredLocal",main(LocalProfile::active)));
            trafficStart("case",appTraffic);
            beginSamples();
            if(scenario.startsWith("window")||scenario.equals("restart"))toggleWindow();
            else if(scenario.equals("vendors"))vendors();
            else if(scenario.equals("store-fault"))storeFault();
            else if(scenario.equals("picker"))picker();
            else if(scenario.equals("partial-safe"))partialSafe();
            else if(scenario.equals("restart-safe"))restartSafe();
            else if(scenario.startsWith("download"))download();
            else if(scenario.startsWith("import")||scenario.equals("cancel-import")||scenario.equals("delete"))
                manageModel(!scenario.equals("delete"));
            else exercise();
            AiRequestService.DISK.submit(()->{}).get();
            check(a.getSharedPreferences("local-inference",0).edit().commit(),"provider preference flush failed");
            result.putString("local4b","PASS "+scenario+" "+(now()-start)+"ms");
            code=Activity.RESULT_OK;
        }catch(Skip skipped){
            result.putString("local4b","SKIP "+scenario+" "+skipped.getMessage());
            if(a!=null)LocalModel.record(a,Protocol.obj("event","skip","reason",skipped.getMessage()));
        }catch(Throwable error){
            result.putString("local4b","FAIL "+scenario+" "+android.util.Log.getStackTraceString(error));
        }finally{
            if(sampler!=null){
                sampler.interrupt();
                try{sampler.join(1500);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            }
            trafficEnd("model",modelTraffic,false);
            trafficEnd("case",appTraffic,code==Activity.RESULT_OK);
            if(a!=null)runOnMainSync(a::finish);
            finish(code,result);
        }
    }
    private static long now(){return SystemClock.elapsedRealtime();}
    private static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    private void stage(String text){
        var status=new Bundle();
        status.putString("local4b",scenario+" +"+(now()-start)+"ms "+text);
        sendStatus(8,status);
    }
    private static Object field(Object owner,String name)throws ReflectiveOperationException{
        var f=owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }
    private <T> T main(Callable<T> action)throws Exception{
        var task=new FutureTask<>(action);
        runOnMainSync(task);
        return task.get();
    }
    private void await(String label,int seconds,Callable<Boolean> condition)throws Exception{
        long until=now()+seconds*1000L;
        do{
            if(main(condition))return;
            Thread.sleep(100);
        }while(now()<until);
        throw new AssertionError("timeout: "+label);
    }
    private static boolean visible(View v){return v!=null&&v.isShown()&&v.isEnabled()&&v.getWidth()>0;}
    private static void click(View v,String label){
        check(visible(v)&&v.performClick(),"unavailable: "+label);
    }
    private void openAi()throws Exception{openAi(false);}
    private void openAi(boolean select)throws Exception{
        if(!main(()->ui.onPage(StudioUi.Page.AI))){
            main(()->{
                var tab=ui.tools.getChildAt(StudioUi.Page.AI.ordinal());
                check("AI".contentEquals(tab.getContentDescription()),"AI tab");
                click(tab,"AI");
                return null;
            });
        }
        await("provider picker",15,()->ui.onPage(StudioUi.Page.AI)&&!panel.busy()
            &&visible((View)field(panel,"builtinTab")));
        if(select||!main(LocalProfile::active)){
            selectProvider(a.getString(R.string.local_model_title));
            stage("selected local via provider menu");
        }
        await("AI panel",15,()->LocalProfile.active()&&!panel.busy()&&visible((View)field(panel,"modelPicker")));
    }
    private void selectProvider(String name)throws Exception{
        main(()->{click((View)field(panel,"builtinTab"),"provider");return null;});
        chooseRow(name);
        if(name.equals("OpenAI"))chooseRow("API Key");
        await("provider changed",10,()->a.hasWindowFocus()&&!panel.busy()&&
            (name.equals(a.getString(R.string.local_model_title))?LocalProfile.active():!LocalProfile.active()
                &&ApiVendor.selected!=null&&name.equals(ApiVendor.selected.title)));
    }
    private void vendors()throws Exception{
        var approval=main(a::approvalMode);
        var driver=main(panel::engine);
        openAi(true);
        for(String name:List.of("OpenAI","Claude","Gemini","DeepSeek","GLM")){
            selectProvider(name);
            check(main(()->!LocalProfile.active()&&!ApiVendor.selected.ready()&&!a.operator.active()
                &&!AiRequestService.available()&&a.approvalMode()==approval&&panel.engine()==driver
                &&!labeled(R.string.ui_send)),name+" unexpected authorization or mode change");
            stage("unconfigured "+name);
        }
        selectProvider(a.getString(R.string.local_model_title));
        check(main(()->a.approvalMode()==approval&&panel.engine()==driver&&!a.operator.active()
            &&!AiRequestService.available())&&!has(events(),"request"),"request or permission change during selection");
        stage("five unconfigured providers, local reselected, no request");
    }
    private AlertDialog popup()throws Exception{return (AlertDialog)field(panel,"popup");}
    private void modelAction(String label)throws Exception{
        main(()->{click((View)field(panel,"modelPicker"),"model picker");return null;});
        await(label,15,()->popup()!=null&&popup().isShowing()&&popup().getListView()!=null
            &&popup().getListView().getChildCount()>0);
        main(()->{
            var list=popup().getListView();
            for(int i=0;i<list.getCount();i++){
                if(!label.equals(list.getItemAtPosition(i)))continue;
                var row=list.getChildAt(i-list.getFirstVisiblePosition());
                check(visible(row)&&list.performItemClick(row,i,list.getItemIdAtPosition(i)),label);
                return null;
            }
            throw new AssertionError("missing "+label);
        });
    }
    private void confirmAction(int action)throws Exception{
        String label=a.getString(action);
        await("confirmation",10,()->popup()!=null&&popup().isShowing()&&visible(popup().getButton(AlertDialog.BUTTON_POSITIVE))
            &&label.contentEquals(popup().getButton(AlertDialog.BUTTON_POSITIVE).getText()));
        main(()->{click(popup().getButton(AlertDialog.BUTTON_POSITIVE),label);return null;});
    }
    // Observe only the originating app's OPEN_DOCUMENT dispatch. Never inspect or operate another window.
    private void picker()throws Exception{
        openAi(true);
        check(!LocalModel.hasFile(a)&&!LocalModel.busy(),"picker requires no installed model");
        modelAction(a.getString(R.string.local_import));
        var request=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        boolean resolved=request.resolveActivity(a.getPackageManager())!=null;
        var filter=new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        filter.addDataType("*/*");
        var monitor=addMonitor(filter,null,false);
        try{
            confirmAction(R.string.local_import_start);
            long deadline=now()+15_000;
            while(now()<deadline&&main(()->a.foreground()&&(long)field(panel,"picking")>=0))Thread.sleep(100);
            boolean left=main(()->!a.foreground());
            boolean dispatched=monitor.getHits()>0;
            LocalModel.record(a,Protocol.obj("event","picker","resolved",resolved,"dispatched",dispatched,"leftApp",left));
            stage("OPEN_DOCUMENT resolved="+resolved+" dispatched="+dispatched+" leftApp="+left+"; no system interaction");
            check(dispatched&&left,"no confirmed transition to document picker");
            check(!LocalModel.busy()&&!LocalModel.hasFile(a)&&!has(events(),"import"),"unexpected file operation");
        }finally{removeMonitor(monitor);}
    }
    private void cancelTransfer(String operation)throws Exception{
        await("in progress",10,()->LocalModel.transferring()&&popup()!=null&&popup().isShowing()
            &&popup()==field(panel,"transferDialog")&&visible(popup().getButton(AlertDialog.BUTTON_NEGATIVE)));
        main(()->{
            check(LocalModel.transferring()&&LocalModel.bytes()<LocalModel.SIZE,"transfer already complete");
            var cancel=popup().getButton(AlertDialog.BUTTON_NEGATIVE);
            check(a.getString(R.string.ui_cancel).contentEquals(cancel.getText()),"wrong transfer action");
            click(cancel,"Cancel "+operation);
            return null;
        });
        await("cancel transfer",30,()->!LocalModel.busy()&&!panel.busy()&&a.hasWindowFocus());
        var rows=events();
        check(rows.stream().anyMatch(row->"model_cancelled".equals(row.optString("event"))
            &&operation.equals(row.optString("operation"))&&row.optLong("bytes")>0)
            &&!has(rows,"import")&&!has(rows,"download")&&!has(rows,"request"),"missing transfer cancellation receipt");
        check(!LocalModel.ready(a)&&!LocalModel.hasFile(a)
            &&!a.getSharedPreferences("local-inference",0).contains("verified-file"),"private model, partial or receipt left");
        stage("cancelled "+operation+" at "+LocalModel.bytes()+" bytes; no private file or receipt");
    }
    private android.content.SharedPreferences proof(){
        return a.getSharedPreferences("local-r2-safety",0);
    }
    private File partial(){
        return new File(LocalModel.file(a).getParentFile(),LocalModel.NAME+".partial");
    }
    // Arm cases never kill a process. A separate owner may stop only this test installation
    // after receiving the precise marker. If that does not happen, this case cannot pass.
    private void armPartial(String operation)throws Exception{
        long bytes=partial().length();
        check(LocalModel.transferring()&&bytes>0&&bytes<LocalModel.SIZE,"no transfer in flight");
        check(proof().edit().putString("operation",operation).putInt("writer",android.os.Process.myPid())
            .putLong("written",bytes).remove("retry").commit(),"missing transfer proof");
        LocalModel.record(a,Protocol.obj("event","partial_armed","operation",operation,"bytes",bytes));
        check(LocalModel.transferring()&&!LocalModel.ready(a),"too late to arm transfer");
        stage("KILL_READY="+operation+" bytes="+bytes);
        Thread.sleep(15_000);
        if(LocalModel.transferring())cancelTransfer(operation.toUpperCase(java.util.Locale.ROOT));
        throw new AssertionError("external termination missed transfer window");
    }
    private void partialSafe()throws Exception{
        String operation=proof().getString("operation","");
        long bytes=partial().length();
        check(Set.of("download","import").contains(operation)&&proof().getInt("writer",-1)!=android.os.Process.myPid()
            &&proof().getLong("written",0)>0&&bytes>=proof().getLong("written",0)&&bytes<=LocalModel.SIZE,
            "no interrupted transfer from prior process");
        check(main(LocalProfile::active),"selection lost across transfer interruption");
        openAi();
        Thread.sleep(3000);
        var rows=events();
        check(!LocalModel.ready(a)&&!LocalModel.file(a).exists()&&partial().length()==bytes&&!LocalModel.busy()
            &&!a.getSharedPreferences("local-inference",0).contains("verified-file")
            &&!has(rows,"request")&&!has(rows,"import")&&!has(rows,"download")
            &&main(()->!a.operator.active()&&!labeled(R.string.ui_send)),"partial treated as model or silently resumed");
        check(proof().edit().putLong("retry",bytes).commit(),"retry proof");
        LocalModel.record(a,Protocol.obj("event","partial_safe","operation",operation,"bytes",bytes));
        stage("untrusted partial retained, no request, explicit retry required; bytes="+bytes);
    }
    private void checkRetry(){
        if(!partial().exists())return;
        check(Set.of("import","download").contains(scenario)&&partial().length()>0
            &&partial().length()==proof().getLong("retry",-1),"unverified leftover; run partial-safe first");
        stage("retry after interrupted transfer, previous bytes="+partial().length());
    }
    private void transferComplete(){
        check(!partial().exists(),"partial still present");
        check(proof().edit().remove("writer").remove("operation").remove("written").remove("retry").commit(),
            "transfer proof cleanup");
    }
    // Synthetic transport and capacity values. No network, disk pressure or model directory access.
    private void storeFault()throws Exception{
        var dir=Files.createTempDirectory(a.getCacheDir().toPath(),"r2-store-");
        byte[] data=new byte[2048];
        String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        var store=new LocalModelStore(dir.resolve("fixture.bin").toFile(),data.length,hash);
        var transfer=new LocalModelStore.Transfer(){
            long bytes;
            boolean sealed;
            public void check(){}
            public void progress(long count){bytes=count;}
            public void seal(){sealed=true;}
        };
        try{
            long minimum=(128L<<20)+data.length;
            try{
                store.requireSpace(minimum-1);
                throw new AssertionError("insufficient synthetic capacity accepted");
            }catch(LocalModelStore.Problem expected){store.requireSpace(minimum);}
            var disconnect=new java.io.IOException("synthetic interrupted transport");
            try{
                store.install(()->new java.io.InputStream(){
                    private boolean first=true;
                    @Override public int read()throws java.io.IOException{throw disconnect;}
                    @Override public int read(byte[] buffer,int start,int count)throws java.io.IOException{
                        if(!first)throw disconnect;
                        first=false;
                        int copied=Math.min(count,data.length/2);
                        System.arraycopy(data,0,buffer,start,copied);
                        return copied;
                    }
                },transfer);
                throw new AssertionError("incomplete stream accepted");
            }catch(java.io.IOException expected){check(expected==disconnect,"unexpected storage failure");}
            check(transfer.bytes==data.length/2&&!transfer.sealed&&!store.target.exists()&&!store.partial.exists(),
                "partial data retained or published");
            store.install(()->new java.io.ByteArrayInputStream(data),transfer);
            check(transfer.sealed&&transfer.bytes==data.length&&!store.partial.exists()
                &&java.util.Arrays.equals(data,Files.readAllBytes(store.target.toPath())),"synthetic retry failed");
            LocalModel.record(a,Protocol.obj("event","store_fault","synthetic",true,"spaceRejected",true,
                "interruptedBytes",data.length/2,"partialAbsent",true,"retryBytes",data.length));
            stage("synthetic low space rejected, interrupted stream cleaned, 2048 byte retry verified");
        }finally{
            store.delete();
            Files.delete(dir);
        }
    }

    private void download()throws Exception{
        boolean cancelling=scenario.equals("download-cancel");
        openAi(true);
        boolean arm=scenario.equals("download-arm");
        check(!LocalModel.file(a).exists()&&!LocalModel.ready(a)&&!LocalModel.busy(),"download requires no installed model");
        checkRetry();
        modelAction(a.getString(R.string.local_download));
        confirmAction(R.string.local_download_start);
        await("download start",10,()->LocalModel.busy()||has(events(),"model_failed"));
        long deadline=now()+((cancelling||arm)?120_000L:3_600_000L),next=now()+15_000;
        while(LocalModel.busy()){
            if(arm&&LocalModel.bytes()>0&&partial().length()>0)armPartial("download");
            if(cancelling&&LocalModel.bytes()>0){
                cancelTransfer("DOWNLOAD");
                return;
            }
            if(now()>=deadline){
                if(LocalModel.transferring())cancelTransfer("DOWNLOAD");
                throw new AssertionError("download timeout");
            }
            if(now()>=next){
                stage("downloaded="+LocalModel.bytes()+" expected="+LocalModel.SIZE);
                next=now()+15_000;
            }
            Thread.sleep(cancelling||arm?80:500);
        }
        await("download settled",10,()->!panel.busy()&&a.hasWindowFocus());
        var rows=events();
        File target=LocalModel.file(a);
        check(!cancelling&&!arm&&LocalModel.ready(a)&&target.length()==LocalModel.SIZE
            &&!new File(target.getParentFile(),LocalModel.NAME+".partial").exists()
            &&rows.stream().anyMatch(row->"download".equals(row.optString("event"))
                &&LocalModel.SHA.equals(row.optString("sha256"))&&row.optLong("bytes")==LocalModel.SIZE)
            &&!has(rows,"request")&&!has(rows,"import"),"download not verified; bytes="+LocalModel.bytes());
        transferComplete();
        stage("download verified bytes="+target.length()+" SHA-256="+LocalModel.SHA);
    }
    private void manageModel(boolean importing)throws Exception{
        File target=LocalModel.file(a);
        openAi(true);
        boolean cancelling=scenario.equals("cancel-import");
        if(cancelling)check(!LocalModel.hasFile(a)&&!LocalModel.ready(a),"cancel-import requires a clean model directory");
        if(importing&&LocalModel.ready(a)){
            check(target.isFile(),"model missing");
            stage("already imported, skipped");return;
        }
        check(importing?!target.exists():LocalModel.ready(a)&&target.isFile(),"unexpected model state");
        var root=a.getExternalFilesDir(null);
        if(importing)check(root!=null&&new File(root,LocalModel.NAME).length()==LocalModel.SIZE,"staged model missing");
        String label=importing?"导入已传入文件":a.getString(R.string.local_delete_model);
        checkRetry();
        modelAction(label);
        if(scenario.equals("import-arm")){
            await("partial import",30,()->LocalModel.transferring()&&LocalModel.bytes()>0&&partial().length()>0);
            armPartial("import");
        }
        if(cancelling){
            await("import in progress",30,()->LocalModel.transferring()&&LocalModel.bytes()>0);
            cancelTransfer("IMPORT");
            check(new File(root,LocalModel.NAME).length()==LocalModel.SIZE,"staged source damaged");
            return;
        }
        if(!importing)confirmAction(R.string.local_delete);
        await(label,300,()->LocalModel.ready(a)==importing&&target.exists()==importing&&!LocalModel.busy()&&!panel.busy()&&a.hasWindowFocus());
        check(events().stream().anyMatch(row->scenario.equals(row.optString("event"))&&(importing?
            LocalModel.SHA.equals(row.optString("sha256"))&&row.optLong("bytes")==LocalModel.SIZE:row.optLong("bytesLeft",-1)==0)),
            "missing model storage receipt");
        transferComplete();
        stage("ready="+LocalModel.ready(a)+" privateBytes="+target.length());
    }

    private static final String CRASH_BACKUP="local-r2-before-crash.json";
    private void armAgent(Project fixture,Project original)throws Exception{
        check(!a.getFileStreamPath(CRASH_BACKUP).exists(),"prior interruption requires restart-safe");
        original.store(a,CRASH_BACKUP);
        try{
            main(()->{a.persist();return null;});
            var saved=Project.load(a,"work.json");
            check(saved!=null&&saved.id().equals(fixture.id())&&saved.key().equals(fixture.key()),"draft not persisted");
            check(proof().edit().putString("fixture",fixture.id()).putString("key",fixture.key())
                .putInt("agentPid",android.os.Process.myPid()).putLong("offset",offset).commit(),"agent proof");
            submit("先阅读 main.cpp，检查编译错误，说明问题，再修复并运行。");
            awaitPhase("prefill",180);
            check(!has(events(),"tool")&&main(()->a.operator.chatting()&&a.unchanged(fixture)),"agent already ran");
            LocalModel.record(a,Protocol.obj("event","agent_armed"));
            stage("KILL_READY=agent");
            Thread.sleep(15_000);
            throw new AssertionError("external termination missed agent window");
        }finally{clearCrash();}
    }
    private void clearCrash(){
        check(a.deleteFile(CRASH_BACKUP),"backup retained");
        check(proof().edit().remove("fixture").remove("key").remove("agentPid").remove("offset").commit(),
            "agent proof cleanup");
    }
    private void restartSafe()throws Exception{
        String id=proof().getString("fixture",""),key=proof().getString("key","");
        var original=Project.load(a,CRASH_BACKUP);
        var fixture=main(()->a.current().copy());
        check(original!=null&&!original.key().equals(key)&&fixture.key().equals(key)&&fixture.id().equals(id)
            &&fixture.name.startsWith("LocalTrial-")&&proof().getInt("agentPid",-1)!=android.os.Process.myPid(),
            "unexpected draft or missing crash proof");
        long boundary=offset;
        offset=proof().getLong("offset",-1);
        check(offset>=0&&offset<boundary,"missing prior events");
        check(main(LocalProfile::active)&&LocalModel.ready(a),"local profile not restored");
        openAi();
        Thread.sleep(4000);
        var rows=events();
        check(has(rows,"prefill")&&has(rows,"agent_armed")&&rows.stream()
            .filter(r->"request".equals(r.optString("event"))).count()==1&&!has(rows,"tool")
            &&!LocalModel.busy()&&main(()->a.unchanged(fixture)&&!a.operator.active()&&!a.deviceActive()
            &&!a.operator.canUndo()&&!AiRequestService.available()),"unexpected replay, task, run or edit");
        main(()->{a.loadDraft(original);a.persist();return null;});
        check(main(()->a.unchanged(original)),"original draft not restored");
        var base=RunFiles.base(a,fixture);
        if(Files.exists(base))RunFiles.erase(base);
        a.deleteFile(fixture.key());
        clearCrash();
        LocalModel.record(a,Protocol.obj("event","restart_safe","replayed",false));
        stage("new process; no automatic retry, tool or edit; original draft restored");
    }
    private void awaitPhase(String boundary,int seconds)throws Exception{
        long deadline=now()+seconds*1000L;
        while(!has(events(),boundary)){
            check(now()<deadline&&main(a.operator::chatting),"no active model request at "+boundary);
            Thread.sleep(20);
        }
    }

    private void exercise()throws Exception{
        boolean chat=scenario.equals("chat"),flat=scenario.equals("flat"),longLog=scenario.startsWith("long");
        boolean sim=scenario.startsWith("xr-sim"),noHands=scenario.endsWith("-nohands");
        boolean xr=sim||noHands||scenario.equals("xr");
        if(xr)xrPreflight(sim,noHands);
        check(sim||LocalModel.ready(a),"import first");
        check(sim||chat||main(()->panel.engine()==AgentDriver.Engine.ADK&&a.approvalMode()==Approval.AUTO),
            "requires existing ADK + automatic mode; no approval changes made");
        boolean discover=scenario.equals("discover");
        String token=discover?"volume":UUID.randomUUID().toString().substring(0,8);
        int n=discover?5:longLog?43:10+Math.floorMod(token.hashCode(),80);
        String prefix="result-"+(longLog?"extended":token)+"=";
        String source="#include <cstdio>\nint main() {\n    const int answer = "+n+" * 7;\n"
            +"    std::printf(\""+prefix+"%d\\n\", anser);\n    return 0;\n}\n";
        String project=discover?"LocalTrial-体积计算器":"LocalTrial-"+token;
        Map<String,String> files=Map.of(Project.ENTRY,source);
        boolean multi=scenario.equals("multi");
        String replacement=multi?"charge_"+UUID.randomUUID().toString().substring(0,6):"answer";
        if(discover){
            String path="计费/体积/rates.hpp";
            String header="#pragma once\nconstexpr int unitRate = 7;\n"
                +"inline int volumeFee(int cubicMeters) { return cubicMeters * unitRate; }\n";
            String calculator="#include <cstdio>\n#include \""+path+"\"\nint main() {\n"
                +"    const int volume = "+n+" * 2 * 3;\n"
                +"    std::printf(\""+prefix+"%d\\n\", volumeFee(volume));\n    return 0;\n}\n";
            files=new java.util.LinkedHashMap<>();
            files.put(Project.ENTRY,calculator);
            files.put(path,header);
        }
        if(multi){
            String header="#pragma once\ninline int "+replacement+"(int units) { return units * 7; }\n"
                +"inline int rebate(int units) { return units / 2; }\n";
            String billing="#include <cstdio>\n#include \"rates.hpp\"\nint main() {\n"
                +"    const int packages = "+(n-1)+";\n    const int units = packages + 1;\n"
                +"    std::printf(\""+prefix+"%d\\n\", anser(units));\n    return 0;\n}\n";
            files=Map.of(Project.ENTRY,billing,"rates.hpp",header);
        }
        if(longLog){
            // Generate real Clang diagnostics without expanding main.cpp's edit target.
            var notes=new StringBuilder();
            for(int i=0;i<10;i++)notes.append("#pragma message(\"fixture notice ").append(i)
                .append(" optional rendering extension is unavailable for this build; keeping the default console output\")\n");
            files=Map.of(Project.ENTRY,source+"#include \"details.hpp\"\n","details.hpp",notes.toString());
        }
        var sample=(flat||xr)?Project.sample(a,"ondevice/openxr",project).check():new Project(project,"cpp",files).check();
        var fixture=noHands?noHandsFixture(sample):sample;
        boolean wasChat=main(()->(boolean)field(panel,"previewOnly"));
        var base=RunFiles.base(a,fixture);
        var old=main(()->a.current().copy());
        check(!old.key().equals(fixture.key())&&!a.getFileStreamPath(fixture.key()).exists()
            &&!Files.exists(base),"project collision");
        try{
            for(int attempt=1;attempt<=(scenario.equals("long-pair")?2:1);attempt++){
                LocalModel.record(a,Protocol.obj("event","trial","index",attempt,"pid",android.os.Process.myPid(),
                    "sourceId",fixture.id(),"window",LocalModel.window(a)));
                stage("trial="+attempt+" window="+LocalModel.window(a));
                main(()->{a.loadDraft(fixture.copy());return null;});
                if(discover){
                    prepare(false);
                    check(main(()->!((android.widget.CheckBox)field(panel,"code")).isChecked()
                        &&!((android.widget.CheckBox)field(panel,"log")).isChecked()
                        &&Project.ENTRY.equals(a.activePath())&&a.unchanged(fixture)),"unexpected attachment or draft");
                    String prior=main(()->a.report().optString("id"));
                    submit("请把当前 3D 计算器的体积计费标准从每立方米 7 元改为 9 元。只改费率，保持原来的体积计算和输出格式。改好后编译运行，核对实际输出。");
                    verifyRepair(fixture,prior,prefix+(n*2*3*9),"9");
                    return;
                }
                if(scenario.equals("screen")){
                    screen(fixture);
                    return;
                }
                if(scenario.equals("background")){
                    background(fixture);
                    return;
                }
                if(scenario.equals("crash-arm")){
                    prepare(false);
                    armAgent(fixture,old);
                    return;
                }
                if(scenario.equals("overflow")){
                    prepare(false);
                    verifyOverflow(fixture);
                    return;
                }
            if(chat){
                prepare(true);
                verifyChat(fixture);
                return;
            }
            await("editor Run",15,()->a.foreground()&&a.hasWindowFocus()&&visible(ui.run));
            main(()->{click(ui.run,"Run");return null;});
            if(xr){
                verifyXr(fixture,sim,noHands);
                return;
            }
            if(flat){
                verifyFlat(fixture);
                return;
            }
            await("compiler result",120,()->!a.deviceActive()&&a.report().has("operation"));
            var before=main(a::report);
            check("error".equals(before.optString("status"))&&!before.optBoolean("executed",true)
                &&before.getJSONArray("diagnostics").toString().contains("anser"),"expected Clang diagnostic");
            String log=main(()->ui.console.getText().toString());
            if(longLog)check(log.contains("fixture notice 9")&&log.length()>1400,"extended diagnostic missing");
            LocalModel.record(a,Protocol.obj("event","diagnostic","failedRun",before.getString("id"),
                "bytes",log.getBytes(UTF_8).length,"extended",longLog));
            stage("project="+fixture.name+" failedRun="+before.getString("id")+" clang=anser bytes="+log.getBytes(UTF_8).length);
            prepare(false);
            submit(multi?"先用 log 查看编译日志，再分别用 read 读取 main.cpp 和 rates.hpp。主程序应输出按单价计算的总费用而不是折扣。"
                +"只用 edit 把 main.cpp 中不存在的函数名换成头文件中正确的计费函数名，其他内容保持不变。再用 run 编译运行并核对退出码和输出。":
                "当前工程编译失败。先查看编译日志并读取 main.cpp，只用 edit 修复拼写错误，保持计算和输出格式。"
                +"然后编译并运行，核对退出码和实际输出后简短报告。");
            if(scenario.startsWith("cancel"))verifyStop(fixture,before.getString("id"));
            else verifyRepair(fixture,before.getString("id"),prefix+(n*7),replacement);
            }
        }finally{
            main(()->{
                if(!a.isDestroyed()&&a.current().key().equals(fixture.key())){
                    if(a.operator.chatting())a.operator.interrupt(a.getString(R.string.ui_task_stopped));
                    a.stop();a.loadDraft(old);a.persist();
                }
                return null;
            });
            if(Files.exists(base))RunFiles.erase(base);
            a.deleteFile(fixture.key());
            if(main(()->!panel.busy()&&a.foreground()&&wasChat!=(boolean)field(panel,"previewOnly"))){
                openAi();
                chooseMode(wasChat);
            }
        }
    }
    private View send()throws Exception{return (View)field(panel,"send");}
    private boolean labeled(int id)throws Exception{
        return visible(send())&&a.getString(id).contentEquals(send().getContentDescription());
    }
    private void prepare(boolean chat)throws Exception{
        openAi();
        // Agent and Chat retain the selected conversation across project changes.
        await("New chat",10,()->visible((View)field(panel,"newButton")));
        main(()->{click((View)field(panel,"newButton"),"New chat");return null;});
        chooseMode(chat);
        await("composer",15,()->labeled(R.string.ui_send)&&visible((View)field(panel,"input")));
        offset=metrics.length();
    }
    private View menuRow(String title)throws Exception{
        var menu=(PopupWindow)field(field(panel,"menus"),"popup");
        if(menu==null||!menu.isShowing())return null;
        var options=(ViewGroup)((ViewGroup)menu.getContentView()).getChildAt(0);
        for(int i=0;i<options.getChildCount();i++){
            var row=options.getChildAt(i);
            String label=String.valueOf(row.getContentDescription());
            if(label.equals(title)||label.startsWith(title+" · "))return row;
        }
        return null;
    }
    private void chooseRow(String label)throws Exception{
        await(label,10,()->visible(menuRow(label)));
        main(()->{
            var row=menuRow(label);
            row.requestRectangleOnScreen(new android.graphics.Rect(0,0,row.getWidth(),row.getHeight()),true);
            return null;
        });
        await("visible "+label,5,()->menuRow(label).getGlobalVisibleRect(new android.graphics.Rect()));
        main(()->{click(menuRow(label),label);return null;});
    }
    private void chooseMode(boolean chat)throws Exception{
        if(main(()->(boolean)field(panel,"previewOnly")==chat))return;
        String label=chat?a.getString(R.string.ui_chat_mode):"Agent · ADK";
        await("mode picker",10,()->visible((View)field(panel,"modePicker")));
        main(()->{click((View)field(panel,"modePicker"),"mode");return null;});
        chooseRow(label);
        await(label,10,()->(boolean)field(panel,"previewOnly")==chat&&a.hasWindowFocus());
    }
    private void submit(String prompt)throws Exception{
        modelTrafficStart();
        main(()->{
            check(panel.engine()==AgentDriver.Engine.ADK&&!panel.externalMode()&&!(boolean)field(panel,"previewOnly"),"ADK mode");
            var input=(EditText)field(panel,"input");
            input.setText(prompt);
            click(send(),"Send");
            check(a.operator.chatting(),"ADK session missing");
            return null;
        });
        stage("ADK sent");
    }

    // Only this run's completed JSON lines count. Never accept a prior run or copy model text to adb.
    private List<JSONObject> events()throws Exception{
        var rows=new ArrayList<JSONObject>();
        if(!metrics.exists())return rows;
        try(var file=new RandomAccessFile(metrics,"r")){
            file.seek(offset);
            var bytes=new byte[Math.toIntExact(file.length()-offset)];
            file.readFully(bytes);
            var data=new String(bytes,UTF_8);
            for(var line:data.substring(0,data.lastIndexOf('\n')+1).split("\n"))
                if(!line.isBlank())rows.add(new JSONObject(line));
        }
        return rows;
    }
    private static boolean has(List<JSONObject> rows,String type){
        return rows.stream().anyMatch(row->type.equals(row.optString("event")));
    }
    private void released()throws Exception{
        await("release",60,()->!LocalModel.busy());
        check(has(events(),"release"),"no release event");
        trafficEnd("model",modelTraffic,true);
        modelTraffic=null;
    }
    private void verifyChat(Project fixture)throws Exception{
        modelTrafficStart();
        main(()->{
            var input=(EditText)field(panel,"input");
            input.setText("只回答问题，不改工程。C++ 表达式 7 * 13 的值是多少？答案只写数字。");
            click(send(),"Send chat");
            check(AiRequestService.available()&&!a.operator.active(),"not a Chat request");
            return null;
        });
        await("Chat reply",240,()->!AiRequestService.available()&&!panel.busy());
        released();
        var rows=events();
        check(has(rows,"request")&&has(rows,"response")&&!has(rows,"tool")&&!has(rows,"finish"),"expected Chat only");
        for(var row:rows)switch(row.optString("event")){
            case "request" -> check(row.getBoolean("chat")&&row.getInt("toolsChars")==0,"tools sent to Chat");
            case "response" -> check(row.getJSONArray("tools").length()==0&&"stop".equals(row.getString("finish")),
                "Chat attempted a tool or truncated");
        }
        check(main(()->send()==null&&field(panel,"draft")==null&&"91".equals(((String)field(panel,"lastSummary")).strip())
            &&!a.operator.active()&&!a.deviceActive()&&a.unchanged(fixture)),"missing correct Chat answer or unexpected action");
        stage("Chat answer=91; no tools, no edit");
    }
    // Flat, bundled Vulkan preview only; no VR launch, hand permissions, system dialogs or synthetic grants.
    private void verifyFlat(Project fixture)throws Exception{
        var runner=(DeviceRunner)field(a,"deviceRunner");
        await("Vulkan preview",120,()->!runner.active()||StudioAiChecks.previewPresented(ui.console.getText().toString()));
        check(main(()->runner.running()&&!runner.inXr()&&!runner.paused()),"flat preview not running");
        Object token=main(runner::runToken);
        prepare(false);
        sampleMemory("before request");
        submit("只简短回答 C++ 中 int 的作用。不要使用工具，不要改动工程或操作正在运行的程序。");
        long deadline=now()+90_000;
        while(!has(events(),"load")){
            check(now()<deadline&&main(a.operator::chatting),"no model load");
            Thread.sleep(100);
        }
        sampleMemory("loaded");
        await("short ADK answer",90,()->!a.operator.active());
        released();
        var rows=events();
        check(has(rows,"response")&&!has(rows,"tool")&&rows.stream().anyMatch(r->"finish".equals(r.optString("event"))
            &&r.optBoolean("ok")),"unexpected tools or incomplete answer");
        check(main(()->runner.running()&&runner.runToken()==token&&!runner.paused()&&!runner.inXr()
            &&a.unchanged(fixture)),"Vulkan session replaced, stopped or modified");
        stage("flat preview remained active; no immersive XR");
    }
    private static final class Skip extends Exception{
        Skip(String reason){super(reason);}
    }
    // Keep the bundled example and the app's manifest untouched. Only the disposable
    // copy omits the optional extension, hand initialization and hand-only export metadata.
    private Project noHandsFixture(Project sample)throws Exception{
        var copy=sample.copy();
        String file="xr_device.hpp";
        String device=copy.files.get(file).replace("\r\n","\n");
        String optional="""
            #if !__has_include("pico_volume.hpp")
                    for(const auto& p:props)if(!strcmp(p.extensionName,XR_EXT_HAND_TRACKING_EXTENSION_NAME)){
                        extensions.push_back(XR_EXT_HAND_TRACKING_EXTENSION_NAME);
                        break;
                    }
            #endif
            """;
        check(device.contains(optional)&&copy.source().contains("hands.init(d);"),"unexpected OpenXR sample layout");
        device=device.replace(optional,"");
        check(!device.contains("XR_EXT_HAND_TRACKING_EXTENSION_NAME")
            &&device.contains("XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME,XR_KHR_VULKAN_ENABLE2_EXTENSION_NAME"),
            "unexpected extension selection");
        copy.files.put(file,device);
        copy.files.put(Project.ENTRY,copy.source().replace("hands.init(d);",""));
        var manifest=new JSONObject(copy.files.get(ApkManifest.FILE));
        var permissions=manifest.getJSONArray("permissions");
        check(manifest.length()==1&&permissions.length()==2
            &&Set.of(permissions.getString(0),permissions.getString(1)).equals(
                Set.of(RunPermissions.ANDROID_HAND,RunPermissions.PICO_HAND)),"unexpected export manifest");
        copy.files.remove(ApkManifest.FILE);
        check(copy.xr()&&copy.graphics()&&copy.source().contains("xrEndFrame(")
            &&!copy.source().contains("hands.init("),"missing stereo entry or remaining hand initialization");
        LocalModel.record(a,Protocol.obj("event","xr_nohands_fixture","projectOnly",true,"handExtension",false));
        return copy.check();
    }
    private void xrPreflight(boolean sim,boolean noHands)throws Exception{
        if(!ui.xrAvailable||!XrRunActivity.available(a))throw new Skip("OpenXR runtime unavailable");
        if(!a.getSystemService(android.os.PowerManager.class).isInteractive()
            ||a.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked())
            throw new Skip("screen is locked or inactive");
        // The sample enables optional hand tracking if offered by the runtime. Do not
        // start a session on a platform that may prompt for an ungranted permission.
        var permissions=new RunPermissions(a,false,()->false);
        int androidHand=permissions.query(4,false),picoHand=permissions.query(8,false);
        LocalModel.record(a,Protocol.obj("event","xr_preflight","sim",sim,"noHands",noHands,
            "androidHand",androidHand,"picoHand",picoHand));
        if(!noHands){
            for(int status:new int[]{androidHand,picoHand})if(status!=0&&status!=android.system.OsConstants.ENOTSUP)
                throw new Skip("hand permission unavailable; no grant requested");
        }
        if(!sim&&!StudioActivity.backgroundTasks(a))throw new Skip("background model tasks disabled");
    }
    private void verifyXr(Project fixture,boolean sim,boolean noHands)throws Exception{
        var runner=(DeviceRunner)field(a,"deviceRunner");
        await("Vulkan prerequisite",180,()->!runner.active()||StudioAiChecks.previewPresented(ui.console.getText().toString()));
        check(main(()->runner.running()&&!runner.inXr()&&!runner.paused()&&visible(ui.vr)),"VR entry unavailable");
        Object token=main(runner::runToken);
        if(!sim){
            prepare(false);
            submit("不要调用工具，不要更改工程或控制正在运行的程序。用约一百个汉字解释 Vulkan 双目渲染如何生成左右眼画面。");
            awaitPhase("prefill",180);
        }
        long entered=now();
        try{
            main(()->{
                check(a.foreground()&&a.hasWindowFocus()&&runner.runToken()==token&&(sim||a.operator.chatting()),
                    "lost XR launch preconditions");
                click(ui.vr,"VR");
                check(runner.inXr(),"VR entry rejected");
                return null;
            });
            String stereo="xrEndFrame=0 stereo=1 distance=1.75m";
            await("OpenXR stereo frame",60,()->!runner.inXr()||ui.console.getText().toString().contains(stereo));
            check(main(()->runner.inXr()&&runner.runToken()==token&&ui.console.getText().toString().contains(stereo)),
                "no successful stereo submission");
            long first=now();
            if(noHands){
                String output=main(()->ui.console.getText().toString());
                check(output.contains("XR_EXT_hand_tracking enabled=0 supported=0")
                    &&!output.contains("xrCreateHandTrackerEXT"),"runtime did not confirm hands disabled");
                stage("runtime confirms hand extension off; no tracker created");
            }
            LocalModel.record(a,Protocol.obj("event","xr_stereo","sim",sim,"noHands",noHands,
                "launchToObservedFrameMs",first-entered));
            stage(stereo+" observed after "+(first-entered)+"ms");
            sampleMemory("first stereo frame");
            if(!sim){
                awaitPhase("decode",60);
                var rows=events();
                check(!has(rows,"response")&&!has(rows,"tool")&&LocalModel.busy()
                    &&main(()->runner.inXr()&&runner.running()&&a.operator.chatting()),"no observed XR and decode overlap");
                LocalModel.record(a,Protocol.obj("event","xr_decode_overlap","stereoObservedMs",first));
                sampleMemory("XR plus decode");
            }
            Thread.sleep(1200);
            check(main(()->runner.inXr()&&runner.running()&&!runner.paused()&&runner.runToken()==token),
                "XR session ended prematurely");
        }finally{
            main(()->{if(runner.runToken()==token&&runner.inXr())runner.exitXr();return null;});
            await("XR exit",60,()->!runner.inXr()&&a.foreground()&&a.hasWindowFocus());
        }
        if(!sim){
            await("model completion",240,()->!a.operator.active());
            released();
            var rows=events();
            check(has(rows,"response")&&rows.stream().anyMatch(r->"finish".equals(r.optString("event"))&&r.optBoolean("ok"))
                &&rows.stream().filter(r->"request".equals(r.optString("event"))).count()==1
                &&!has(rows,"tool"),"model failed, used tools or retried during XR");
        }else check(!has(events(),"request"),"simulator invoked model");
        check(main(()->runner.running()&&runner.runToken()==token&&!runner.paused()&&a.unchanged(fixture)),
            "return to original preview failed");
        stage(sim?"XR stereo verified, no inference":"XR stereo and local generation overlapped, original preview restored");
    }

    private void sampleMemory(String label){
        var info=new ActivityManager.MemoryInfo();
        a.getSystemService(ActivityManager.class).getMemoryInfo(info);
        stage(label+" appPssKiB="+android.os.Debug.getPss()+" availableMiB="+(info.availMem>>20)
            +" thresholdMiB="+(info.threshold>>20)+" low="+info.lowMemory);
        check(!info.lowMemory,"low memory");
    }

    private void verifyOverflow(Project fixture)throws Exception{
        submit("只读测试，不要操作工具或修改工程。请数出下列数字数量："+" 1".repeat(LocalModel.window(a)+1024));
        await("overlong request",180,()->!a.operator.active()&&!a.deviceActive());
        released();
        var rows=events();
        check(rows.stream().anyMatch(e->"error".equals(e.optString("event"))&&"context_exceeded".equals(e.optString("kind")))
            &&rows.stream().anyMatch(e->"finish".equals(e.optString("event"))&&!e.optBoolean("ok",true))
            &&!has(rows,"tool")&&main(()->a.unchanged(fixture)),"overflow not safely rejected");
        stage("context limit rejected without edits or tools");
    }
    private void verifyStop(Project fixture,String failedId)throws Exception{
        boolean decode=scenario.equals("cancel-decode");
        boolean loading=scenario.equals("cancel-loading");
        String boundary=loading?"loading":decode?"decode":"load";
        awaitPhase(boundary,180);
        long stop=main(()->{
            check(a.operator.chatting()&&labeled(R.string.ui_stop),"no Stop during inference");
            long pressed=now();
            click(send(),"Stop");
            return pressed;
        });
        await("Stop",10,()->!a.operator.active()&&!a.deviceActive());
        LocalModel.record(a,Protocol.obj("event","stop","boundary",boundary,"pressedMs",stop,"inactiveMs",now()));
        stage("stopped after "+boundary+" in "+(now()-stop)+"ms");
        released();
        Thread.sleep(3000);
        var rows=events();
        check(has(rows,"request")&&!has(rows,"response")
            &&rows.stream().anyMatch(r->"load".equals(r.optString("event"))&&r.optLong("ms")<=stop)!=loading
            &&rows.stream().anyMatch(r->"decode".equals(r.optString("event"))&&r.optLong("ms")<=stop)==decode,
            "cancellation boundary not proven");
        check(!has(rows,"tool")&&rows.stream().anyMatch(r->"finish".equals(r.optString("event"))&&!r.optBoolean("ok",true)),
            "unexpected execution after Stop");
        check(main(()->!a.operator.active()&&!a.deviceActive()&&!a.operator.canUndo()&&a.unchanged(fixture)
            &&failedId.equals(a.report().optString("id"))),"late edit or run");
        stage("released; original source and failed run intact");
    }
    private View undoButton()throws Exception{return (View)field(field(panel,"feed"),"undo");}
    // Limit the lookup to dialogs created by this Activity's StudioControls. No system windows.
    private View restoreButton()throws Exception{
        String title=a.getString(R.string.ui_restore_the_draft_from_before_these);
        for(var entry:((Map<?,?>)field(a.controls,"titles")).entrySet()){
            if(!title.equals(entry.getValue())||!(entry.getKey() instanceof AlertDialog d)||!d.isShowing())continue;
            var button=d.getButton(AlertDialog.BUTTON_POSITIVE);
            if(visible(button)&&a.getString(R.string.ui_restore).contentEquals(button.getText()))return button;
        }
        return null;
    }
    private void verifyUndo(Project fixture,Project repaired)throws Exception{
        openAi();
        await("restore draft",15,()->a.operator.canUndo()&&visible(undoButton()));
        main(()->{
            check(a.unchanged(repaired)&&a.current().key().equals(fixture.key())&&a.operator.canUndo()
                &&fixture.name.startsWith("LocalTrial-")
                &&a.foreground()&&!a.operator.active(),"draft changed before undo");
            click(undoButton(),"restore draft");
            return null;
        });
        await("restore confirmation",10,()->visible(restoreButton()));
        main(()->{
            check(a.operator.canUndo()&&a.unchanged(repaired)&&a.current().key().equals(fixture.key())
                &&a.foreground()&&!a.operator.active(),"stale undo confirmation");
            click(restoreButton(),"confirm restore test draft");
            return null;
        });
        await("original files",10,()->a.unchanged(fixture)&&!a.operator.canUndo()&&!a.operator.active());
        Thread.sleep(1000);
        check(main(()->fixture.key().equals(a.current().key())&&fixture.files.equals(a.current().files)
            &&!a.deviceActive()&&!a.operator.active()&&!a.operator.canUndo()),"undo was not stable");
        LocalModel.record(a,Protocol.obj("event","undo","files",fixture.files.size(),"restored",true));
        stage("draft restored via task receipt, all files exact");
    }

    private boolean screenReady(){
        var guard=a.getSystemService(android.app.KeyguardManager.class);
        return guard!=null&&!guard.isDeviceSecure()&&!guard.isKeyguardSecure()
            &&!guard.isDeviceLocked()&&!guard.isKeyguardLocked()
            &&a.getSystemService(android.os.PowerManager.class).isInteractive()
            &&a.foreground()&&a.hasWindowFocus();
    }
    // External input is confined to the opt-in, serial-bound host probe. This side
    // only observes the power service and never requests a wake lock or keyguard action.
    private void screen(Project fixture)throws Exception{
        if(!main(this::screenReady))throw new Skip("screen must be active and focused with no secure lock");
        boolean enabled=StudioActivity.backgroundTasks(a);
        int task=main(a::getTaskId);
        var power=a.getSystemService(android.os.PowerManager.class);
        prepare(false);
        submit("只用约一百个汉字说明 C++ 的值语义。不要读取或修改工程，不要运行程序，不要调用任何工具。");
        awaitPhase("prefill",180);
        int epoch=main(()->(int)field(a,"foregroundEpoch"));
        if(!main(()->screenReady()&&a.operator.chatting()&&a.unchanged(fixture)&&!a.deviceActive()))
            throw new Skip("screen or agent no longer ready");
        long deadline=now()+5000;
        stage("SCREEN_READY "+screenNonce+" pid="+android.os.Process.myPid()+" until="+deadline);
        while(power.isInteractive()&&now()<deadline+2000)Thread.sleep(25);
        check(!power.isInteractive(),"device did not report isInteractive=false");
        long off=now();
        LocalModel.record(a,Protocol.obj("event","screen_state","interactive",false,"observedMs",off));
        while(!power.isInteractive()&&now()<off+15_000)Thread.sleep(25);
        check(power.isInteractive(),"device did not report wake");
        long on=now();
        LocalModel.record(a,Protocol.obj("event","screen_state","interactive",true,"observedMs",on));
        await("unlocked foreground after wake",20,()->screenReady()&&a.getTaskId()==task);
        long resumed=now();
        boolean paused=main(()->(int)field(a,"foregroundEpoch")!=epoch);
        check(on-off>=2000&&on-off<=6000,"unexpected observed dark interval "+(on-off)+"ms");
        await("agent after wake",240,()->!a.operator.active()&&!a.deviceActive());
        released();
        Thread.sleep(3000);
        var rows=events();
        long sent=rows.stream().filter(r->"request".equals(r.optString("event"))).count();
        var finishes=rows.stream().filter(r->"finish".equals(r.optString("event"))).toList();
        check(sent==1&&finishes.size()==1&&has(rows,"release")&&!has(rows,"tool")
            &&!has(rows,"resource_stop")&&!has(rows,"load_error")
            &&rows.stream().noneMatch(r->"error".equals(r.optString("event"))&&!r.optBoolean("cancelled")),
            "unexpected retry, tool, error or missing release");
        var finish=finishes.get(0);
        boolean done=finish.getBoolean("ok");
        check(finish.getLong("ms")>=off-100&&(done?has(rows,"response")&&has(rows,"decode"):
            paused||rows.stream().anyMatch(r->"error".equals(r.optString("event"))&&r.optBoolean("cancelled"))),
            "request did not span sleep or lacks completion/cancellation evidence");
        check(!LocalModel.busy()&&main(()->screenReady()&&a.getTaskId()==task&&a.unchanged(fixture)
            &&!a.operator.active()&&!a.operator.canUndo()&&!a.deviceActive()&&!AiRequestService.available()
            &&StudioActivity.backgroundTasks(a)==enabled&&LocalProfile.active()),"late action, changed draft or lost focus");
        LocalModel.record(a,Protocol.obj("event","screen","allowed",enabled,"paused",paused,"completed",done,
            "offMs",on-off,"wakeToForegroundMs",resumed-on,"requests",sent,"unchanged",true));
        stage("observed interactive=false then true, offMs="+(on-off)+" paused="+paused+" completed="+done+" unchanged");
    }

    private void background(Project fixture)throws Exception{
        boolean enabled=StudioActivity.backgroundTasks(a);
        int task=main(a::getTaskId);
        var own=a.getSystemService(ActivityManager.class).getAppTasks().stream()
            .filter(t->t.getTaskInfo().taskId==task).findFirst().orElseThrow();
        prepare(false);
        submit("只用两句话解释 C++ 的 const 和 constexpr，不读取或修改工程，不要调用任何工具。");
        awaitPhase("prefill",180);
        long left=now();
        check(main(()->a.operator.chatting()&&a.moveTaskToBack(true)),"failed to background the test task");
        try{
            await("background",12,()->!a.foreground());
            Thread.sleep(2000);
            check(main(()->!a.foreground()&&a.unchanged(fixture)&&!a.deviceActive()),"unexpected background change");
        }finally{
            check(own.getTaskInfo().taskId==task,"task identity changed");
            own.moveToFront();
        }
        await("foreground restored",20,()->a.foreground()&&a.hasWindowFocus());
        long restored=now();
        await("agent after background",240,()->!a.operator.active()&&!a.deviceActive());
        released();
        Thread.sleep(2000);
        var rows=events();
        long sent=rows.stream().filter(r->"request".equals(r.optString("event"))).count();
        boolean done=rows.stream().anyMatch(r->"finish".equals(r.optString("event"))&&r.optBoolean("ok"));
        check(sent==1&&!has(rows,"tool")&&has(rows,"finish")&&(!done||enabled&&has(rows,"response"))
            &&main(()->a.unchanged(fixture)&&!a.operator.active()&&!a.operator.canUndo()&&!a.deviceActive()
                &&StudioActivity.backgroundTasks(a)==enabled&&LocalProfile.active()),"unexpected replay, edit or mode change");
        LocalModel.record(a,Protocol.obj("event","background","allowed",enabled,"completed",done,
            "awayMs",restored-left,"requests",sent));
        stage("background setting="+enabled+" completed="+done+" requests="+sent+" unchanged");
    }

    private void verifyRepair(Project fixture,String failedId,String expected,String replacement)throws Exception{
        await("ADK repair",900,()->!a.operator.active()&&!a.deviceActive());
        released();
        var report=main(a::report);
        var rows=events();
        boolean discover=scenario.equals("discover");
        var started=new java.util.HashSet<String>();
        var finished=new java.util.HashSet<String>();
        var calls=new HashMap<String,String>();
        var paths=new HashMap<String,Integer>();
        var readBeforeEdit=new java.util.HashSet<Integer>();
        var completed=new ArrayList<String>();
        for(var row:rows){
            if("response".equals(row.optString("event"))){
                var tools=row.optJSONArray("tools");
                if(tools!=null)for(int i=0;i<tools.length();i++){
                    var tool=tools.getJSONObject(i);
                    String id=tool.getString("id");
                    if(discover)check(!id.isBlank()&&!calls.containsKey(id),"missing or repeated tool ID");
                    calls.put(id,tool.getString("name"));
                    if(tool.has("readPathHash"))paths.put(tool.getString("id"),tool.getInt("readPathHash"));
                }
            }else if(discover&&"tool".equals(row.optString("event"))&&"STARTED".equals(row.optString("phase"))){
                String id=row.getString("id");
                check(row.getString("name").equals(calls.get(id))&&started.add(id),"unmatched tool start");
            }else if("tool".equals(row.optString("event"))&&"COMPLETED".equalsIgnoreCase(row.optString("phase"))){
                if(discover)check(started.contains(row.getString("id"))&&finished.add(row.getString("id")),"unmatched tool end");
                String name=row.getString("name");
                check(name.equals(calls.get(row.getString("id"))),"unmatched model/tool ID");
                if(name.equals("read")&&!completed.contains("edit"))readBeforeEdit.add(paths.get(row.getString("id")));
                completed.add(name);
            }
        }
        stage("tools="+completed+" status="+report.optString("status"));
        check(has(rows,"request")&&rows.stream().anyMatch(r->"finish".equals(r.optString("event"))&&r.optBoolean("ok")),
            "agent did not finish successfully");
        check((discover||completed.contains("log")&&completed.indexOf("log")<completed.indexOf("edit"))
            &&java.util.Collections.frequency(completed,"edit")==1
            &&completed.contains("read")&&completed.indexOf("read")<completed.indexOf("edit")
            &&completed.lastIndexOf("run")>completed.indexOf("edit"),"missing read → edit → run");
        check("ok".equals(report.optString("status"))&&"run".equals(report.optString("operation"))
            &&"native".equals(report.optString("backend"))&&report.getBoolean("executed")
            &&!failedId.equals(report.getString("id"))&&report.getInt("exitCode")==0,"native run failed");
        if(scenario.equals("multi")){
            check(readBeforeEdit.contains(Project.ENTRY.hashCode())&&readBeforeEdit.contains("rates.hpp".hashCode())
                &&rows.stream().noneMatch(r->"receipt".equals(r.optString("event"))&&r.optBoolean("error")),
                "expected successful reads of both files before edit");
            LocalModel.record(a,Protocol.obj("event","multi_read","entry",true,"header",true));
        }
        Project repaired=fixture.copy();
        if(discover){
            String path=fixture.files.keySet().stream().filter(p->p.endsWith("/rates.hpp")).findFirst().orElseThrow();
            check(calls.keySet().equals(finished)&&readBeforeEdit.contains(path.hashCode())&&!completed.contains("write")
                &&rows.stream().noneMatch(r->"receipt".equals(r.optString("event"))&&r.optBoolean("error")),
                "expected nested header read, successful tool IDs and edit");
            repaired.files.put(path,fixture.files.get(path).replace("unitRate = 7","unitRate = "+replacement));
            LocalModel.record(a,Protocol.obj("event","discover_read","readPathHash",path.hashCode(),"matchedIds",finished.size()));
        }else repaired.files.put(Project.ENTRY,fixture.source().replace("anser",replacement));
        check(main(()->fixture.key().equals(a.current().key())&&a.operator.canUndo()
            &&a.unchanged(repaired)&&repaired.files.equals(a.current().files)
            &&ui.console.getText().toString().contains(expected)),
            "missing draft change, undo or computed output");
        LocalModel.record(a,Protocol.obj("event","verified_run","run",report.getString("id"),"exitCode",0,
            "compileMs",report.optLong("compileMs"),"runMs",report.optLong("runMs"),"outputMatched",true));
        stage("run="+report.getString("id")+" exit=0 "+expected+" compileMs="+report.optLong("compileMs")
            +" runMs="+report.optLong("runMs"));
        if(discover||scenario.equals("undo"))verifyUndo(fixture,repaired);
    }
}
