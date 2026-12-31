package dev.vklab.lab;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceControl;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One run per service process. The graphics process also hosts windowless Spatial runs. The controller must bind with a
 * fresh instance name, observe Binder death and unbind on all terminal paths.
 * RUN carries "elf" (read-only PFD) and, for a window, either "surface" or "layer".
 * The foreground binding owns the run lifetime.
 * replyTo receives OUTPUT (arg1 1/2), ERROR ("text"), then EXIT (arg1 status).
 */
public class NativeRunService extends Service {
    public static final class Graphics extends NativeRunService {}

    /** One pending or connected registration. Both hosts bound the wait with a startup timeout. */
    static final class Binding {
        private ServiceConnection registration;
        boolean requested(){return registration!=null;}

        void request(Context host,ServiceConnection connection,String id,boolean graphics,boolean spatial){
            if(requested())throw new IllegalStateException("Run already bound");
            int flags=Context.BIND_AUTO_CREATE;
            boolean accepted;
            if(graphics||spatial){
                accepted=host.bindService(new Intent(host,Graphics.class),flags,host.getMainExecutor(),connection);
            }else{
                accepted=host.bindIsolatedService(new Intent(host,NativeRunService.class),flags,
                        "run"+id.replace("-",""),host.getMainExecutor(),connection);
            }
            // A delayed cold start can return false and still deliver onServiceConnected.
            // Keep the one registration until a callback, cancellation or timeout.
            registration=connection;
            if(!accepted)android.util.Log.w("NativeRun","Bind returned false, awaiting service callback");
        }

        void release(Context host){
            var connection=registration;
            registration=null;
            if(connection==null)return;
            try{host.unbindService(connection);}
            catch(IllegalArgumentException absent){
                android.util.Log.w("NativeRun","No registered service to unbind");
            }
        }
    }

    private boolean allowedProcess() {
        if (this instanceof Graphics) {
            return !Process.isIsolated() && android.app.Application.getProcessName()
                    .equals(getPackageName() + ":graphics");
        }
        return Process.isIsolated();
    }
    public static final int RUN = 1, STOP = 2, OUTPUT = 3, EXIT = 4, ERROR = 5, STARTED = 6, TOUCH = 7;
    static final int PAUSE=8, RESUME=9, PAUSED=10, RESUMED=11, CLEAR_OUTPUT=12, FRAME_RATE=13, RESIZE=14, FRAMES=15;
    static final int VR_REQUEST=16, VR_STATE=17, MONITOR=18, WINDOW_REQUEST=19;
    static final int MAX_CHARS = 65536;
    private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
    private final Messenger inbox = new Messenger(main);
    private final AtomicBoolean finished = new AtomicBoolean();
    private volatile Messenger reply;
    private int owner = -1, emitted, outputEpoch;

    private IBinder files;
    private volatile int windowState;
    private final int[] pendingWindow=new int[5];
    private int pendingMask;
    // JNI, including project worker threads. Bound the queue to one request per field.
    private synchronized int windowControl(int op,int value){
        if(windowState==0||finished.get()||!(this instanceof Graphics))return 0;
        if(op==0)return windowState;
        if(!WindowSettings.valid(op,value))return -1;
        if((windowState&WindowSettings.capability(op))==0)return 0;
        pendingWindow[op]=value;
        if(pendingMask==0)main.post(this::flushWindow);
        pendingMask|=1<<op;
        return 1;
    }
    private synchronized void flushWindow(){
        for(int op=1;op<pendingWindow.length;op++)
            if((pendingMask&(1<<op))!=0&&!finished.get())
                send(Message.obtain(null,WINDOW_REQUEST,op,pendingWindow[op]));
        pendingMask=0;
    }
    // Called by native_runner on the entry thread or a project worker.
    private long fileRequest(int op,byte[] path,int flags,byte[] page){
        return RunFiles.request(files,op,path,flags,page);
    }
    private native int runLibrary(int elf, int[] libraries, int assets, Surface surface, int out, int err, byte[] input, boolean eventsOnly, Class<?> spatialActivity);
    private static native void stopSpatial();
    // Only the current bound graphics service can supply Activity callbacks.
    private static volatile String loadedRun;
    private String runId;
    private boolean eventsOnly, spatial, stoppingSpatial;
    private final java.util.concurrent.CountDownLatch untilStop = new java.util.concurrent.CountDownLatch(1);
    static boolean loaded(String id) { return id!=null && id.equals(loadedRun); }

    // Called by the entry thread once dlsym and all input bindings have completed.
    private void graphicsReady() {
        loadedRun=runId;
        started();
        if(eventsOnly) {
            try { untilStop.await(); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }
    private void started(){
        String process=Process.isIsolated()?"isolated":"graphics";
        post(STARTED,Process.myPid(),process+" uid="+Process.myUid()+" pid="+Process.myPid());
    }
    private static native void setTargetFps(int fps);
    private static native void setVrWindowState(int state);
    // Called from a project thread. Only the editor may start or close the Activity.
    private void requestVrWindow(boolean open){
        if(this instanceof Graphics && !finished.get())post(VR_REQUEST,open?1:0,null);
    }
    private static native void requestPause(boolean pause);
    private static native boolean reachedPause();
    private boolean pausePending;
    private final Runnable confirmPause=new Runnable(){
        @Override public void run(){
            if(!pausePending||finished.get())return;
            // Event-only projects wait on the service latch between visits.
            if(eventsOnly||reachedPause()){pausePending=false;post(PAUSED,0,null);}
            else main.postDelayed(this,40);
        }
    };
    private static native void touch(long[] packet,int[] events);
    private static native void resizeWindow(int[] viewport,boolean reset);
    private static native long frameCounts();
    private boolean monitoring, paused, vrOpen;
    private boolean shouldReportFrames(){
        return monitoring&&!paused&&!finished.get()&&(!eventsOnly||vrOpen);
    }
    private void updateMonitoring(){
        main.removeCallbacks(frames);
        if(shouldReportFrames())main.postDelayed(frames,1000);
    }
    private final Runnable frames=new Runnable(){
        @Override public void run(){
            if(!shouldReportFrames())return;
            long counts=frameCounts();
            Message sample=Message.obtain(null,FRAMES,(int)counts,(int)(counts>>>32));
            sample.getData().putLong("sampleMs",SystemClock.elapsedRealtime());
            send(sample);
            main.postDelayed(this,1000);
        }
    };

    @Override public IBinder onBind(Intent intent) {
        // A missing manifest flag must never turn this into in-process execution.
        return allowedProcess() ? inbox.getBinder() : null;
    }

    private void terminate() {
        if (allowedProcess()) Process.killProcess(Process.myPid());
    }

    @Override public boolean onUnbind(Intent intent) {
        if (spatial && !finished.get()) {
            // Let the SDK release the AppForms on the entry thread. Bound the wait
            // even if the project never polls stop_requested or is blocked in IPC.
            stoppingSpatial = true;
            stopSpatial();
            requestPause(false);
            main.postDelayed(this::terminate, 1000);
        } else terminate();
        return false;
    }

    @Override public void onDestroy() {
        if (!stoppingSpatial) terminate();
        super.onDestroy();
    }

    private boolean receive(Message msg) {
        if (!allowedProcess()) return true;
        if(producerLayer!=null){
            // The reply binder identifies this run, even across same-UID rebinds.
            if(msg.sendingUid!=owner||!reply.equals(msg.replyTo))return true;
            if((msg.what==TOUCH||msg.what==PAUSE||msg.what==RESUME)&&msg.arg2!=generation)return true;
        }
        if (msg.what == STOP && (owner == -1 || msg.sendingUid == owner)) {
            untilStop.countDown();
            if (reply == null) terminate();
            else complete(130, null, 100);
            return true;
        }
        if (msg.what==FRAME_RATE && this instanceof Graphics && msg.sendingUid==owner && !finished.get()){
            setTargetFps(msg.arg1);
            return true;
        }
        if(msg.what==MONITOR && this instanceof Graphics && msg.sendingUid==owner && !finished.get()){
            monitoring=msg.arg1!=0;
            updateMonitoring();
            return true;
        }
        if (msg.what==CLEAR_OUTPUT && msg.sendingUid==owner && !finished.get()){
            // Serialize with both pipe readers. Discard the previous output budget as well.
            synchronized(this){ emitted=0; outputEpoch=msg.arg1; }
            return true;
        }
        if ((msg.what==PAUSE||msg.what==RESUME) && msg.sendingUid==owner && !finished.get()){
            main.removeCallbacks(confirmPause);
            pausePending=msg.what==PAUSE;
            paused=pausePending;
            updateMonitoring();
            requestPause(pausePending);
            if(pausePending)confirmPause.run();
            else post(RESUMED,0,null);
            return true;
        }
        if(msg.what==VR_STATE && this instanceof Graphics && msg.sendingUid==owner && !finished.get()){
            setVrWindowState(msg.arg1);
            vrOpen=msg.arg1==2;
            if(eventsOnly)updateMonitoring();
            return true;
        }
        if (msg.what == TOUCH && this instanceof Graphics && msg.sendingUid == owner && !finished.get()) {
            touch(msg.getData().getLongArray("p"),msg.getData().getIntArray("events"));
            return true;
        }
        if(msg.what==RESIZE && this instanceof Graphics && msg.sendingUid==owner && !finished.get()){
            try {
                updateWindow(msg.getData(),msg.arg1!=0);
            } catch (RuntimeException e) {
                complete(126,"窗口尺寸更新失败",1500);
            }
            return true;
        }
        if (msg.what != RUN || msg.replyTo == null || reply != null || finished.get()) return true;
        owner = msg.sendingUid;
        reply = msg.replyTo;
        Surface pending = null;
        try {
            reply.getBinder().linkToDeath(this::terminate, 0);
            Bundle data = msg.getData();
            files=data.getBinder("files");
            ParcelFileDescriptor elf = data.getParcelable("elf", ParcelFileDescriptor.class);
            ParcelFileDescriptor assets = data.getParcelable("assets", ParcelFileDescriptor.class);
            if (elf == null) {
                complete(126, "缺少程序文件描述符", 1500);
                return true;
            }
            byte[] input = data.getByteArray("stdin");
            if (input != null && input.length > 16384) throw new IllegalArgumentException();
            System.loadLibrary("native_runner");
            pending = runSurface(data);
            Surface surface = pending;
            if(surface!=null){
                setTargetFps(data.getInt("targetFps",60));
                updateWindow(data,false);
            }
            if(this instanceof Graphics){
                runId=data.getString("runId");
                setVrWindowState(data.getInt("vrState"));
                spatial=data.getBoolean("spatial");
                if(spatial)SpatialContainerActivity.startRun();
                eventsOnly=surface==null && data.getBoolean("eventsOnly");
                vrOpen=data.getInt("vrState")==2;
                monitoring=data.getBoolean("monitor");
                updateMonitoring();
            } else started();
            var libraries=data.getParcelableArrayList("libraries",ParcelFileDescriptor.class);
            if(libraries!=null&&libraries.size()>32)throw new IllegalArgumentException();
            new Thread(() -> execute(elf,libraries,assets,surface,input), "Native-entry").start();
            pending = null; // execute now owns the reference, including on failure.
        } catch (RemoteException e) {
            terminate();
        } catch (RuntimeException | LinkageError e) {
            complete(126, "运行参数无效", 1500);
        } finally {
            if(pending!=null)pending.release();
        }
        return true;
    }

    // Only used by flat exports. A parcelled SurfaceControl does not share the
    // producer's local BLAST queue. Resize the creating handle on this Looper
    // before exposing the new dimensions to ANativeWindow and Vulkan callers.
    private SurfaceControl producerLayer;
    private int bufferWidth,bufferHeight,generation;

    private void updateWindow(Bundle data,boolean resetInput) {
        int[] viewport=data.getIntArray("viewport");
        if(producerLayer!=null){
            if(viewport==null||viewport.length!=23)throw new IllegalArgumentException("Invalid viewport");
            int next=viewport[22];
            if(bufferWidth!=0&&next-generation<=0)return;
            int w=viewport[0],h=viewport[1];
            if(w<=0||h<=0)throw new IllegalArgumentException("Invalid producer size");
            if(w!=bufferWidth||h!=bufferHeight){
                try(var tx=new SurfaceControl.Transaction()){
                    tx.setBufferSize(producerLayer,w,h).apply();
                }
                bufferWidth=w;
                bufferHeight=h;
            }
            generation=next;
        }
        windowState=data.getInt("windowState");
        resizeWindow(viewport,resetInput);
    }

    private Surface runSurface(Bundle data) {
        boolean fromSurface=data.containsKey("surface"), fromLayer=data.containsKey("layer");
        if(!fromSurface&&!fromLayer&&!data.containsKey("viewport"))return null;
        if(!(this instanceof Graphics)||fromSurface==fromLayer||!data.containsKey("viewport"))
            throw new IllegalArgumentException("Invalid window target");
        if(fromSurface){
            // The editor retains this producer for PixelCopy, including after the run exits.
            Surface surface=data.getParcelable("surface",Surface.class);
            if(surface==null)throw new IllegalArgumentException("Missing surface");
            return surface;
        }
        // Construct BLAST here so buffer dequeue/queue stay in the graphics process.
        SurfaceControl layer=data.getParcelable("layer",SurfaceControl.class);
        if(layer==null)throw new IllegalArgumentException("Missing layer");
        producerLayer=layer;
        if(!layer.isValid())throw new IllegalArgumentException("Invalid layer");
        return new Surface(layer);
    }

    private void execute(ParcelFileDescriptor elf, java.util.List<ParcelFileDescriptor> libraries, ParcelFileDescriptor assets, Surface surface, byte[] input) {
        int status = 126;
        String error = null;
        Thread stdout = null, stderr = null;
        try (ParcelFileDescriptor program = elf; assets) {
            if (surface != null && !surface.isValid()) throw new IllegalArgumentException("画面已失效");
            ParcelFileDescriptor[] out = ParcelFileDescriptor.createPipe();
            try (ParcelFileDescriptor outWriter = out[1]) {
                stdout = pump(out[0], 1);
                ParcelFileDescriptor[] err = ParcelFileDescriptor.createPipe();
                try (ParcelFileDescriptor errWriter = err[1]) {
                    stderr = pump(err[0], 2);
                    Class<?> activity=spatial?SpatialContainerActivity.class:null;
                    int[] inputs=libraries==null?new int[0]:libraries.stream().mapToInt(ParcelFileDescriptor::getFd).toArray();
                    status = runLibrary(program.getFd(), inputs, assets==null?-1:assets.getFd(), surface, outWriter.getFd(), errWriter.getFd(), input, eventsOnly, activity);
                }
            }
        } catch (IllegalArgumentException e) {
            error = "无法运行原生程序\n" + e.getMessage();
        } catch (IOException e) {
            error = "无法建立原生输出管道";
        } catch (LinkageError | RuntimeException e) {
            error = "无法初始化原生运行器，请检查 ABI 和安装包\n" + e;
        } finally {
            if(libraries!=null)for(var library:libraries)try{library.close();}catch(IOException ignored){}
            if (spatial) main.post(() -> {
                SpatialContainerActivity.endRun();
                if (stoppingSpatial) terminate();
            });
            // A program may keep duplicate descriptors. Never wait indefinitely for EOF.
            try {
                if (stdout != null) stdout.join(600);
                if (stderr != null) stderr.join(600);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (surface != null) surface.release();
            loadedRun=null;
            complete(status,error,1500);
        }
    }

    private Thread pump(ParcelFileDescriptor reader, int stream) {
        Thread t = new Thread(() -> {
            try (InputStreamReader input = new InputStreamReader(
                    new ParcelFileDescriptor.AutoCloseInputStream(reader), StandardCharsets.UTF_8)) {
                char[] chars = new char[2048];
                for (int count; (count = input.read(chars)) >= 0;) {
                    if (output(stream, chars, count) && !input.ready()) SystemClock.sleep(16);
                }
            } catch (IOException ignored) {
                // The isolated process closes both pipes during teardown.
            }
        }, "Native-fd-" + stream);
        t.start();
        return t;
    }

    private synchronized boolean output(int stream, char[] chars, int count) {
        if (finished.get() || count == 0 || emitted >= MAX_CHARS) return false;
        int send = Math.min(count, MAX_CHARS - emitted);
        emitted += send;
        String text = new String(chars, 0, send);
        if (emitted >= MAX_CHARS) text += "\n[输出已截断，点「清空日志」继续接收新输出]\n";
        post(OUTPUT, stream, text);
        return true;
    }

    private synchronized void complete(int code, String error, int graceMs) {
        if (!finished.compareAndSet(false, true)) return;
        main.post(()->{
            if(producerLayer!=null){
                producerLayer.release();
                producerLayer=null;
            }
        });
        if (error != null) post(ERROR, 0, error);
        post(EXIT, code, null);
        // Usually the controller unbinds first. Do not leave a loaded ELF in a cached process.
        main.postDelayed(this::terminate, graceMs);
    }

    private void post(int what, int arg, String text) {
        Message message = Message.obtain(null, what, arg, what==OUTPUT?outputEpoch:0);
        if (text != null) message.getData().putString("text", text);
        send(message);
    }
    private void send(Message message) {
        try { reply.send(message); }
        catch (RemoteException e) { terminate(); }
    }
}
