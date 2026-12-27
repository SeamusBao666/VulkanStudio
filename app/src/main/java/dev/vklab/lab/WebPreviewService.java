package dev.vklab.lab;

import android.app.Application;
import android.app.Service;
import android.content.*;
import android.os.*;
import android.os.Process;
import android.system.OsConstants;
import dev.vklab.lab.web.Media;
import dev.vklab.lab.web.WebFailure;
import java.io.*;
import java.util.UUID;
import java.util.concurrent.*;

/** Only a read-only, unlinked file descriptor and bounded options cross into the decoder.
 * An isolated UID can render documents but cannot contact Android's media services. The
 * non-exported video worker uses its own app process and only the platform FD APIs. */
public class WebPreviewService extends Service {
    public static final class Frames extends WebPreviewService {}
    private static final int TIMEOUT_MS=10_000;
    private final Handler main=new Handler(Looper.getMainLooper(),this::receive);
    private final Runnable deadline=this::stopWorker;
    private volatile boolean complete=true;

    private boolean correctProcess(){
        return this instanceof Frames?Application.getProcessName().equals(getPackageName()+":webFrames"):
            Process.isIsolated();
    }
    @Override public IBinder onBind(Intent intent){
        return correctProcess()?new Messenger(main).getBinder():null;
    }
    private void stopWorker(){
        if(!complete&&correctProcess())Process.killProcess(Process.myPid());
    }
    @Override public boolean onUnbind(Intent intent){
        main.removeCallbacksAndMessages(null);
        stopWorker();
        return false;
    }
    private boolean receive(Message request){
        if(!complete||request.replyTo==null||!correctProcess())return true;
        var reply=request.replyTo;
        var args=request.getData();
        // A service instance may be rebound before Android tears down its process.
        main.removeCallbacks(deadline);
        complete=false;
        main.postDelayed(deadline,TIMEOUT_MS);
        new Thread(()->{
            try(var file=args.getParcelable("input",ParcelFileDescriptor.class)){
                String type=args.getString("mime","");
                if(file==null||this instanceof Frames!=type.equals("video/mp4"))throw WebPreview.invalid();
                var preview=WebPreview.decode(file,type,args.getInt("page"),args.getBoolean("clip"));
                try(var png=share(preview.png());var clip=share(preview.clip())){
                    var result=Message.obtain();
                    var data=result.getData();
                    data.putParcelable("png",png);
                    data.putParcelable("video",clip);
                    data.putLong("clipMs",preview.clipMs());
                    data.putLong("duration",preview.durationMs());
                    data.putString("text",preview.text());
                    data.putBoolean("truncated",preview.truncated());
                    data.putInt("pages",preview.pages());
                    data.putBoolean("plain",preview.plainPdf());
                    reply.send(result);
                }
            }catch(Exception|LinkageError|OutOfMemoryError invalid){
                var failure=Message.obtain();
                failure.getData().putString("failure",invalid instanceof WebFailure f?f.getReason():"invalid_media");
                try{reply.send(failure);}catch(RemoteException ignored){}
            }finally{complete=true;}
        },"Studio-preview").start();
        return true;
    }

    // Do not place large encoded images in Binder transactions.
    private static SharedMemory share(byte[] bytes)throws Exception{
        if(bytes==null)return null;
        var memory=SharedMemory.create("preview",bytes.length);
        try{
            var map=memory.mapReadWrite();
            try{map.put(bytes);}finally{SharedMemory.unmap(map);}
            if(!memory.setProtect(OsConstants.PROT_READ))throw WebPreview.invalid();
            return memory;
        }catch(Exception failure){memory.close();throw failure;}
    }
    private static byte[] copy(SharedMemory memory,int limit)throws Exception{
        if(memory==null||memory.getSize()<1||memory.getSize()>limit)throw WebPreview.invalid();
        var bytes=new byte[memory.getSize()];
        var map=memory.mapReadOnly();
        try{map.get(bytes);}finally{SharedMemory.unmap(map);}
        return bytes;
    }
    private static WebPreview unpack(Bundle data)throws Exception{
        if(data.containsKey("failure"))throw new WebFailure(data.getString("failure","invalid_media"),200);
        try(var png=data.getParcelable("png",SharedMemory.class);var clip=data.getParcelable("video",SharedMemory.class)){
            String text=data.getString("text","");
            int pages=data.getInt("pages");
            long duration=data.getLong("duration"),end=data.getLong("clipMs");
            if(text.length()>WebPreview.TEXT_LIMIT||pages<0||pages>WebPreview.MAX_PAGES||duration<0||
                    duration>WebVideo.MAX_MS||end<0||end>Math.min(duration/2,3000)||(clip!=null)!=(end>0))
                throw WebPreview.invalid();
            return new WebPreview(copy(png,AiImage.MAX_PNG),text,data.getBoolean("truncated"),pages,
                data.getBoolean("plain"),duration,clip==null?null:copy(clip,AgentDriver.Attachment.LIMIT),end);
        }
    }

    /** Run on WebRequest's interruptible worker. The connection owns the decode lifetime. */
    static WebPreview open(Context app,Media media,int page,boolean clip)throws WebFailure{
        var ready=new CompletableFuture<IBinder>();
        var result=new CompletableFuture<Bundle>();
        var connection=new ServiceConnection(){
            @Override public void onServiceConnected(ComponentName name,IBinder binder){ready.complete(binder);}
            @Override public void onServiceDisconnected(ComponentName name){ready.cancel(false);result.cancel(false);}
            @Override public void onBindingDied(ComponentName name){onServiceDisconnected(name);}
            @Override public void onNullBinding(ComponentName name){onServiceDisconnected(name);}
        };
        boolean bound=false;
        try{
            boolean video="video/mp4".equals(media.mime());
            bound=video?app.bindService(new Intent(app,Frames.class),Context.BIND_AUTO_CREATE,app.getMainExecutor(),connection):
                app.bindIsolatedService(new Intent(app,WebPreviewService.class),Context.BIND_AUTO_CREATE,
                    "preview"+UUID.randomUUID().toString().replace("-",""),app.getMainExecutor(),connection);
            if(!bound)throw new WebFailure("preview_unavailable",200);
            var service=new Messenger(ready.get(5,TimeUnit.SECONDS));
            File temp=File.createTempFile("preview-",null,app.getCacheDir());
            try(var output=new FileOutputStream(temp);
                var input=ParcelFileDescriptor.open(temp,ParcelFileDescriptor.MODE_READ_ONLY)){
                if(!temp.delete())throw WebPreview.invalid();
                output.write(media.bytes());
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                var request=Message.obtain();
                request.replyTo=new Messenger(new Handler(Looper.getMainLooper(),message->result.complete(message.getData())));
                var args=request.getData();
                args.putParcelable("input",input);
                args.putString("mime",media.mime());
                args.putInt("page",page);
                args.putBoolean("clip",clip);
                service.send(request);
            }finally{if(temp.exists()&&!temp.delete())throw WebPreview.invalid();}
            return unpack(result.get(TIMEOUT_MS,TimeUnit.MILLISECONDS));
        }catch(WebFailure failure){throw failure;}
        catch(InterruptedException stopped){
            Thread.currentThread().interrupt();
            throw new WebFailure("cancelled",200);
        }catch(TimeoutException late){throw new WebFailure("timeout",200);}
        catch(Exception|LinkageError unavailable){throw new WebFailure("preview_unavailable",200);}
        finally{
            result.cancel(false);
            if(bound)try{app.unbindService(connection);}catch(IllegalArgumentException ignored){}
        }
    }
}
