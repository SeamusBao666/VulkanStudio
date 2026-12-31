package dev.vklab.lab;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import okhttp3.*;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;
import static java.util.concurrent.TimeUnit.SECONDS;

/** Only an explicit download uses the network. Inference always opens the verified private file. */
final class LocalModel {
    static final String ID="Qwen3.5-4B-Q4_K_M", NAME=ID+".gguf";
    static final String SHA="00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4";
    static final long SIZE=2740937888L;
    static final String URL="https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/"
        +"e87f176479d0855a907a41277aca2f8ee7a09523/"+NAME;
    static final int PICK=6041;
    private static final String PREFS="local-inference", RECEIPT="verified-file";
    private static final AtomicReference<Job> active=new AtomicReference<>();
    private static volatile String lastStatus="";
    private static volatile long lastBytes;
    private static final AtomicLong generation=new AtomicLong();
    static final AtomicBoolean engine=new AtomicBoolean();
    static boolean busy(){return active.get()!=null||engine.get();}
    static long epoch(){return generation.get();}
    static File file(Context c){return new File(new File(c.getFilesDir(),"local-llm"),NAME);}
    static File metrics(Context c){
        var dir=BuildConfig.LOCAL_LAB&&!BuildConfig.LOCAL_OFFLINE_TEST?c.getExternalFilesDir(null):c.getFilesDir();
        return new File(dir==null?c.getFilesDir():dir,"local-metrics.jsonl");
    }
    static boolean hasFile(Context c){
        File f=file(c);
        return f.exists()||new File(f.getParentFile(),NAME+".partial").exists();
    }

    // Private receipt is written only after SHA-256 verification. A replacement or in-place
    // write invalidates it, even with the same size and a restored modification time.
    private static String stamp(Context c){
        try{
            var s=Os.lstat(file(c).getPath());
            if(OsConstants.S_ISREG(s.st_mode)&&s.st_size==SIZE&&s.st_nlink==1)
                return SHA+":"+s.st_dev+":"+s.st_ino+":"+s.st_ctim.tv_sec+":"+s.st_ctim.tv_nsec;
        }catch(ErrnoException ignored){}
        return "";
    }
    static boolean ready(Context c){
        if(active.get()!=null)return false;
        String verified=c.getSharedPreferences(PREFS,0).getString(RECEIPT,"");
        return !verified.isEmpty()&&verified.equals(stamp(c))&&active.get()==null;
    }
    static int window(Context c){return c.getSharedPreferences(PREFS,0).getBoolean("large",false)?8192:4096;}
    static void toggle(Context c){
        if(busy())return;
        c.getSharedPreferences(PREFS,0).edit().putBoolean("large",window(c)==4096).apply();
        generation.incrementAndGet();
    }

    // Only timings and task metadata. No source, prompt, actual arguments, log or tool output.
    static synchronized void record(Context c,JSONObject data){
        if(!BuildConfig.LOCAL_LAB)return;
        try(FileOutputStream out=new FileOutputStream(metrics(c),true)){
            data.put("ms",SystemClock.elapsedRealtime()).put("wall",System.currentTimeMillis());
            out.write((data+"\n").getBytes(StandardCharsets.UTF_8));
        }catch(Exception ignored){}
    }

    static void install(Context c,Uri document,boolean remove,Consumer<String> done){
        start(c,remove?Action.DELETE:Action.IMPORT,document,done);
    }
    static void download(Context c,Consumer<String> done){start(c,Action.DOWNLOAD,null,done);}
    static void verify(Context c,Consumer<String> done){start(c,Action.VERIFY,null,done);}
    static boolean cancel(){Job j=active.get();return j!=null&&j.cancel();}
    static boolean transferring(){Job j=active.get();return j!=null&&j.cancellable();}
    static long bytes(){Job j=active.get();return j==null?lastBytes:j.total;}
    static String progress(){
        Job j=active.get();
        if(j==null)return lastStatus;
        if(j.cancelled)return "正在取消并清理临时文件";
        if(j.action==Action.DELETE)return "正在删除私有模型";
        if(j.sealed)return "正在保存校验结果";
        long count=j.total;
        return j.action.label+" · "+(count*100/SIZE)+"% · "+(count>>20)+" / "+(SIZE>>20)+" MiB";
    }

    private enum Action {
        DOWNLOAD("下载并校验"),IMPORT("导入并校验"),VERIFY("校验 SHA-256"),DELETE("删除");
        final String label;
        Action(String label){this.label=label;}
    }

    private static void start(Context c,Action action,Uri document,Consumer<String> done){
        Job job=new Job(action);
        if(engine.get()||!active.compareAndSet(null,job)){done.accept("模型正在使用，请稍后重试");return;}
        generation.incrementAndGet();
        Context app=c.getApplicationContext();
        job.worker=new Thread(()->job.run(app,document,done),"Local model storage");
        job.worker.start();
    }

    private static final class Job implements LocalModelStore.Transfer {
        final Action action;
        final CancellationSignal signal=new CancellationSignal();
        volatile Thread worker;
        volatile InputStream source;
        volatile Call call;
        volatile long total;
        volatile boolean sealed,cancelled;

        Job(Action action){this.action=action;}
        boolean cancellable(){return action!=Action.DELETE&&!sealed&&!cancelled;}
        // Cancellation and publication have a single ordering. After seal() the file is
        // committed and the UI cannot promise to cancel it.
        synchronized boolean cancel(){
            if(!cancellable())return false;
            cancelled=true;
            if(worker!=null)worker.interrupt();
            new Thread(()->{
                Call request=call;
                if(request!=null)request.cancel();
                signal.cancel();
                InputStream stream=source;
                if(stream!=null)try{stream.close();}catch(IOException ignored){}
            },"Cancel local model input").start();
            return true;
        }
        @Override public void check()throws IOException{
            if(cancelled||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        }
        @Override public void progress(long bytes){total=bytes;}
        @Override public synchronized void seal()throws IOException{check();sealed=true;}

        void run(Context c,Uri uri,Consumer<String> done){
            long start=SystemClock.elapsedRealtime();
            LocalModelStore store=new LocalModelStore(file(c),SIZE,SHA);
            String status;
            try{
                check();
                if(engine.get())throw new LocalModelStore.Problem("请先停止当前任务");
                var prefs=c.getSharedPreferences(PREFS,0);
                if(action==Action.DELETE){
                    store.delete();
                    prefs.edit().remove(RECEIPT).apply();
                    record(c,obj("event","delete","bytesLeft",store.target.length()));
                    status="已删除私有模型文件，外部原件不受影响";
                }else{
                    String before="";
                    long free=c.getFilesDir().getUsableSpace();
                    if(action==Action.VERIFY){
                        before=stamp(c);
                        prefs.edit().remove(RECEIPT).apply();
                        store.verify(this);
                    }else{
                        store.install(()->source=action==Action.DOWNLOAD?network(c,store):document(c,uri,store),this);
                    }
                    String verified=stamp(c);
                    if(verified.isEmpty()||(action==Action.VERIFY&&!verified.equals(before)))
                        throw new LocalModelStore.Problem("模型文件已变化，请重新校验");
                    if(!prefs.edit().putString(RECEIPT,verified).commit()){
                        prefs.edit().remove(RECEIPT).apply();
                        throw new LocalModelStore.Problem("未能保存校验记录，请检查存储空间后重新校验");
                    }
                    record(c,obj("event",action.name().toLowerCase(java.util.Locale.ROOT),"bytes",total,
                        "sha256",SHA,"availableBefore",free,"availableAfter",c.getFilesDir().getUsableSpace(),
                        "elapsedMs",SystemClock.elapsedRealtime()-start));
                    status="SHA-256 校验通过，可离线使用"+(action==Action.IMPORT?"，外部原件已保留":"");
                }
            }catch(Exception error){
                synchronized(this){sealed=true;}
                String reason=error instanceof LocalModelStore.Problem?error.getMessage():
                    action==Action.DOWNLOAD?"请检查网络和存储空间后重试":
                    action==Action.IMPORT?"请检查读取授权和存储空间，重新选择文件":
                    "请检查私有存储后重试";
                status=cancelled?"已取消模型操作":action.label+"失败 · "+reason;
                if(store.partial.exists())status+="。临时文件仍占用空间，可删除或重试";
                record(c,obj("event",cancelled?"model_cancelled":"model_failed","operation",action.name(),"bytes",total));
            }
            lastStatus=status;
            lastBytes=total;
            active.compareAndSet(this,null);
            done.accept(status);
        }

        private InputStream document(Context c,Uri uri,LocalModelStore store)throws IOException{
            if(uri==null){
                if(!BuildConfig.LOCAL_LAB)
                    throw new LocalModelStore.Problem("请通过文件选择器导入 GGUF");
                File dir=c.getExternalFilesDir(null);
                if(dir==null)throw new LocalModelStore.Problem("测试目录不可用");
                File staged=new File(dir,NAME);
                store.requireLength(staged.length());
                return new FileInputStream(staged);
            }
            if(!"content".equals(uri.getScheme()))throw new LocalModelStore.Problem("请选择 GGUF 文档");
            var fd=c.getContentResolver().openAssetFileDescriptor(uri,"r",signal);
            if(fd==null)throw new LocalModelStore.Problem("无法打开所选文件");
            try{
                store.requireLength(fd.getLength());
                return fd.createInputStream(); // owns the descriptor
            }catch(IOException|RuntimeException error){fd.close();throw error;}
        }

        private InputStream network(Context c,LocalModelStore store)throws IOException{
            if(BuildConfig.LOCAL_OFFLINE_TEST||c.checkSelfPermission(android.Manifest.permission.INTERNET)
                    !=PackageManager.PERMISSION_GRANTED)
                throw new LocalModelStore.Problem("该版本不联网，请选择本地文件");
            var client=new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).connectTimeout(20,SECONDS).readTimeout(60,SECONDS)
                .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE).build();
            HttpUrl url=HttpUrl.get(URL);
            for(int hop=0;hop<=6;hop++){
                String host=url.host();
                if(!url.isHttps()||url.port()!=443||!url.username().isEmpty()||!url.password().isEmpty()
                        ||!(host.equals("huggingface.co")||host.equals("cdn-lfs.huggingface.co")||host.endsWith(".hf.co")))
                    throw new LocalModelStore.Problem("下载地址未通过检查，请改用本地导入");
                call=client.newCall(new Request.Builder().url(url).header("Accept-Encoding","identity").build());
                check();
                Response r=call.execute();
                if(r.isRedirect()){
                    try(r){
                        String location=r.header("Location");
                        if(location==null||(url=url.resolve(location))==null)break;
                    }
                    continue;
                }
                try{
                    if(r.code()!=200||r.body()==null)throw new LocalModelStore.Problem("HTTP "+r.code()+"，请重试或导入本地文件");
                    store.requireLength(r.body().contentLength());
                    return r.body().byteStream(); // closing this stream closes the response
                }catch(IOException|RuntimeException error){r.close();throw error;}
            }
            throw new LocalModelStore.Problem("下载重定向异常，请改用本地导入");
        }
    }
}
