package dev.vklab.lab;

import android.content.*;
import android.graphics.*;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.view.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioUi.*;

/** One immutable editor snapshot per build. All UI and binder events are serialized on main. */
final class DeviceRunner implements SurfaceHolder.Callback {
    private static final Pattern ERROR = Pattern.compile(
        "(?m)^([^:\\r\\n]+):(\\d+):(?:(\\d+):)?[ \\t]*(?:fatal )?error:?[ \\t]*([^\\r\\n]*)");
    private final StudioActivity host;
    private final StudioUi ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Task current;
    private boolean editorVisible,keepAwake;
    private Preview screen;
    // An IME changes editor space, not the program's render target. Scale the
    // whole SurfaceView uniformly so Android also inverts the transform for input.
    // Paused/stopped frames need the same treatment until rendering resumes.
    private final class Preview extends SurfaceView {
        private boolean held;
        Preview(Context context){super(context);}
        void hold(){held=true;}
        void resumeSize(){held=false;requestLayout();}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            super.onMeasure(widthSpec,heightSpec);
            if((held||ui.ime||getMeasuredWidth()==0||getMeasuredHeight()==0)&&getWidth()>0&&getHeight()>0)
                setMeasuredDimension(getWidth(),getHeight());
        }
        void fit(){
            // Android can restore cached measurements without invoking onMeasure.
            if(getWidth()<=0||getHeight()<=0||!isShown())return;
            float scale=Math.min((float)ui.canvas.getWidth()/getWidth(),(float)ui.canvas.getHeight()/getHeight());
            setScaleX(scale);
            setScaleY(scale);
        }
        @Override protected void onWindowVisibilityChanged(int visibility){
            super.onWindowVisibilityChanged(visibility);
            if(screen==this)refreshViewport();
        }
    }
    // Keep the Vulkan producer alive when Android destroys just the host window on Home.
    // The SurfaceView-owned parent is valid only between surfaceCreated and surfaceDestroyed.
    private SurfaceControl layer;
    private Surface buffer;
    private boolean attached;
    @Override public void surfaceCreated(SurfaceHolder holder) {}
    @Override public void surfaceChanged(SurfaceHolder holder,int format,int w,int h){
        if(screen==null||holder!=screen.getHolder()||w<1||h<1)return;
        SurfaceControl parent=screen.getSurfaceControl();
        if(parent==null||!parent.isValid())return;
        try{
            if(layer==null){
                layer=new SurfaceControl.Builder().setName("Studio Vulkan").setParent(parent)
                    .setBufferSize(w,h).setHidden(false).build();
                buffer=new Surface(layer);
            }
            try(var transaction=new SurfaceControl.Transaction()){
                transaction.reparent(layer,parent).setLayer(layer,1).setBufferSize(layer,w,h).apply();
            }
            attached=true;
        }catch(RuntimeException error){
            if(current!=null)current.finish(126,host.getString(R.string.ui_cannot_attach_graphics_window)+error.getMessage());
            return;
        }
        if(current!=null&&current.graphics){
            current.requestRate();
            refreshViewport();
            if(current!=null&&current.viewport!=null)current.bind();
            resumeAfterDocument();
        }
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder){
        if(screen==null||holder!=screen.getHolder())return;
        if(running()&&!inXr())current.pause();
        detachLayer();
        refreshViewport();
    }
    private void detachLayer(){
        if(attached&&layer!=null&&layer.isValid()){
            try(var transaction=new SurfaceControl.Transaction()){transaction.reparent(layer,null).apply();}
        }
        attached=false;
    }

    DeviceRunner(StudioActivity host, StudioUi ui) {
        this.host=host;
        this.ui=ui;
        keepAwake=StudioActivity.keepAwake(host);
        var tree=ui.root.getViewTreeObserver();
        tree.addOnGlobalLayoutListener(()->{
            if(screen!=null)screen.fit();
            refreshViewport();
        });
        // Android can pan the window after layout while a focused editor
        // repositions its cursor, especially when rotating with the IME open.
        tree.addOnScrollChangedListener(this::refreshViewport);
    }
    void manualDisplay(boolean full){
        if(current!=null&&current.graphics)current.exitedFull=!full;
    }
    void refreshViewport(){
        if(current!=null&&current.graphics&&screen!=null)current.updateViewport();
        updateAwake();
    }
    void keepAwake(boolean enabled){
        keepAwake=enabled;
        updateAwake();
    }
    void updateAwake(){
        // The editor and its XR visit follow a submitted AI turn. A preview,
        // an idle connection or an unread reply has no screen policy of its own.
        boolean requested=keepAwake&&!host.isFinishing()&&!host.isDestroyed()&&
            (host.operator!=null&&host.operator.chatting()||AiRequestService.request()!=null);
        // In-app dialogs can take focus while the task still needs the visible window.
        boolean visible=requested&&!inXr()&&editorVisible&&host.foreground();
        if(ui.root.getKeepScreenOn()!=visible)ui.root.setKeepScreenOn(visible);
        // The XR activity gates the request by its own resume/pause lifecycle.
        if(visit!=null)visit.requestAwake(requested);
    }
    JSONObject viewport(){
        refreshViewport();
        if(current!=null&&current.viewport!=null){
            JSONObject result=current.viewport.json(current.generation);
            try{
                result.put("windowRequest",ui.window.json());
                if((current.windowState&WindowSettings.INSETS_KNOWN)!=0){
                    result.put("statusBarVisible",(current.windowState&WindowSettings.STATUS_VISIBLE)!=0);
                    result.put("navigationBarVisible",(current.windowState&WindowSettings.NAVIGATION_VISIBLE)!=0);
                }
            }catch(org.json.JSONException e){throw new AssertionError(e);}
            return result;
        }
        return Viewport.capture(host,ui.root,screen!=null?screen:ui.canvas,screen!=null&&attached,ui.full,host.foreground()).json(0);
    }
    Object runToken(){return current;}
    boolean compilingOnly(){return current!=null&&current.compileOnly;}
    private String completedOutput,completedReport;
    // Keep the full identity across natural exit and a late PixelCopy callback.
    String latestRunId(){return current==null?completedReport:current.runId;}
    boolean ownsReport(Object owner){
        return owner instanceof Task task && (current==null?task.runId.equals(completedReport):current==task);
    }
    RunFiles outputs(Object owner,String id)throws java.io.IOException{
        if(current!=null||!(owner instanceof Task task)||!task.runId.equals(completedOutput)||
                !task.p.key().equals(host.current().key())||!id.equals(task.runId.substring(0,8)))
            throw new java.io.IOException("本任务无匹配的已完成运行，请先核对 execution_status");
        task.files.outputRoot();
        return task.files;
    }
    JSONObject executionStatus(){
        if(current==null)return null;
        String phase=running()?(paused()?"paused":"running"):(current.compiled==0?"building":"starting");
        return obj("id",previewRunId(),"operation",current.compileOnly?"build":"run","phase",phase,
            "executed",current.started,"pauseRequested",current.started?current.wantPause:null,
            "runMs",current.executionTime(SystemClock.elapsedRealtime()));
    }
    String previewRunId(){return current==null?"":current.runId.substring(0,8);}
    boolean active() { return current != null; }
    boolean running() { return current!=null && current.started; }
    // Synthetic events go straight to the current project's touch encoder. They never enter the Android window.
    private Gesture gesture;
    void gesture(Object owner,JSONObject command,java.util.function.BooleanSupplier valid,Consumer<Boolean> done){
        refreshViewport();
        if(!running()||!current.graphics||inXr()||screen==null||!host.foreground()||!screen.hasWindowFocus()
                ||!screen.isShown()||screen.getWidth()<1||screen.getHeight()<1||current.pointers.active()
                ||gesture!=null||!valid.getAsBoolean()){
            done.accept(false);return;
        }
        gesture=new Gesture(owner,command,valid,done);
        gesture.start();
    }
    void cancelGesture(Object owner){
        if(gesture!=null&&gesture.owner==owner)gesture.finish(false);
    }
    private final class Gesture implements Runnable {
        final Task task=current;
        final long down=SystemClock.uptimeMillis();
        final Object owner;
        final java.util.function.BooleanSupplier valid;
        final Consumer<Boolean> done;
        final int duration,count;
        final boolean drag;
        final MotionEvent.PointerProperties[] properties;
        final MotionEvent.PointerCoords[] points;
        final float[] startX,startY,endX,endY;
        int held;

        Gesture(Object owner,JSONObject c,java.util.function.BooleanSupplier valid,Consumer<Boolean> done){
            this.owner=owner;this.valid=valid;this.done=done;
            count=c.has("x2")?2:1;
            drag=c.has("endX")||c.has("endX2");
            duration=c.optInt("durationMs",drag?288:75);
            properties=new MotionEvent.PointerProperties[count];
            points=new MotionEvent.PointerCoords[count];
            startX=new float[count];startY=new float[count];endX=new float[count];endY=new float[count];
            for(int i=0;i<count;i++){
                String suffix=i==0?"":"2";
                var prop=properties[i]=new MotionEvent.PointerProperties();
                prop.id=i;prop.toolType=MotionEvent.TOOL_TYPE_FINGER;
                var point=points[i]=new MotionEvent.PointerCoords();
                point.pressure=1;point.size=.1f;
                int x=c.optInt("x"+suffix),y=c.optInt("y"+suffix);
                float sx=(screen.getWidth()-1)/1000f,sy=(screen.getHeight()-1)/1000f;
                point.x=startX[i]=x*sx;point.y=startY[i]=y*sy;
                endX[i]=c.optInt("endX"+suffix,x)*sx;endY[i]=c.optInt("endY"+suffix,y)*sy;
            }
        }
        boolean send(int action){
            if(current!=task||screen==null)return false;
            MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,held,properties,points,
                0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
            try{return task.motion(screen,event,true);}
            finally{event.recycle();}
        }
        void start(){
            held=1;
            if(!send(MotionEvent.ACTION_DOWN)){finish(false);return;}
            if(count==2){
                held=2;
                if(!send(MotionEvent.ACTION_POINTER_DOWN|(1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT))){finish(false);return;}
            }
            main.postDelayed(this,Math.min(duration/2,20));
        }
        @Override public void run(){
            if(gesture!=this)return;
            if(current!=task||!task.pointers.active()||inXr()||!host.foreground()||!valid.getAsBoolean()){
                finish(false);return;
            }
            long elapsed=SystemClock.uptimeMillis()-down;
            if(drag){
                float f=Math.min(1f,(float)elapsed/duration);
                for(int i=0;i<count;i++){
                    points[i].x=startX[i]+(endX[i]-startX[i])*f;
                    points[i].y=startY[i]+(endY[i]-startY[i])*f;
                }
                if(!send(MotionEvent.ACTION_MOVE)){finish(false);return;}
            }
            if(elapsed<duration){main.postDelayed(this,Math.min(20,duration-elapsed));return;}
            if(held==2){
                points[1].pressure=0;
                if(!send(MotionEvent.ACTION_POINTER_UP|(1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT))){finish(false);return;}
                held=1;
            }
            points[0].pressure=0;
            finish(send(MotionEvent.ACTION_UP));
        }
        void finish(boolean sent){
            if(gesture!=this)return;
            gesture=null;
            main.removeCallbacks(this);
            if(!sent&&current==task&&task.pointers.active())send(MotionEvent.ACTION_CANCEL);
            main.post(()->done.accept(sent));
        }
    }
    private Visit visit;
    boolean inXr(){return visit!=null;}
    boolean vrReady(){return visit!=null && visit.ready();}
    private int vrWindowState(){
        if(!ui.xrAvailable)return 0;
        return vrReady()?2:1;
    }
    void enterXr(){
        if(inXr() || !running() || !host.foreground())return;
        if(!ui.xrAvailable){host.vrUnavailable();return;}
        visit=new Visit();
        updateAwake();
        ui.vrState(VrState.ENTERING);
        visit.open();
    }
    void exitXr(){
        if(inXr()){
            ui.vrState(VrState.LEAVING);
            visit.leave();
        }
    }

    private final class Visit extends XrVisit {
        Visit(){super(DeviceRunner.this.host,true);}
        void attach(){
            if(running()&&current.events&&!current.wantPause)attach(current.runId);
        }
        @Override void onReady(){
            ui.vrState(VrState.ACTIVE);
            updateAwake();
            if(current!=null)current.notifyVrWindow();
            attach();
        }
        @Override void onClosed(String issue,boolean disconnected){
            if(visit!=this)return;
            visit=null;
            updateAwake();
            ui.vrState(VrState.IDLE);
            if(current!=null)current.notifyVrWindow();
            if(issue!=null&&!host.isDestroyed())host.hint(issue);
        }
    }
    boolean paused() { return running() && current.pausedAt!=0; }
    void visibilityLost() {
        if (inXr()) return; // The XR Activity now owns the foreground lifecycle.
        if (running()) current.pause();
        else if(!host.operator.ownsBuild())stop();
    }
    void toggle() {
        if (running()) requestPause(!current.wantPause);
    }
    // PAUSED/RESUMED arrive asynchronously. Repeated explicit requests must
    // follow the requested state even while paused() still reports the old one.
    void requestPause(boolean pause) {
        if (!running() || current.wantPause == pause) return;
        if (pause) current.pause();
        else {
            if (current.graphics && ui.collapsed) ui.setCollapsed(false);
            current.resume();
        }
    }
    boolean hasFrame(){return screen!=null&&attached&&buffer!=null&&buffer.isValid();}
    // A late callback must not attach another project's image.
    void snapshot(int longest,Consumer<Bitmap> sink) {
        SurfaceView source=screen;
        if(!hasFrame()){sink.accept(null);return;}
        int width=source.getWidth(),height=source.getHeight();
        if(width<1||height<1){sink.accept(null);return;}
        float ratio=longest<=0?1f:Math.min(1f,(float)longest/Math.max(width,height));
        Bitmap bitmap=Bitmap.createBitmap(Math.max(1,Math.round(width*ratio)),
            Math.max(1,Math.round(height*ratio)),Bitmap.Config.ARGB_8888);
        try{
            PixelCopy.request(buffer,bitmap,result->{
                if(result==PixelCopy.SUCCESS&&source==screen&&!host.isDestroyed())sink.accept(bitmap);
                else {bitmap.recycle();sink.accept(null);}
            },main);
        }catch(IllegalArgumentException e){bitmap.recycle();sink.accept(null);}
    }
    void reset() {
        stop();
        completedOutput=null;
        completedReport=null;
        if (screen != null) {
            screen.setOnTouchListener(null);
            screen.setOnGenericMotionListener(null);
            screen.getHolder().removeCallback(this);
            detachLayer();
            if(buffer!=null){buffer.release();buffer=null;}
            if(layer!=null){layer.release();layer=null;}
            ui.canvas.removeView(screen);
            screen = null;
        }
    }
    void editorVisible(boolean visible){
        if(editorVisible==visible)return;
        editorVisible=visible;
        updateAwake();
        if(current!=null)current.updateMonitoring();
    }
    void rateChanged(){
        ui.showRate();
        if(current==null||!current.graphics||screen==null)return;
        current.requestRate();
        current.syncRate();
    }
    void clearOutput() {
        Task task=current;
        if(task==null)return;
        task.diagnostics.setLength(0);
        if(task.runner!=null){
            try{task.runner.send(Message.obtain(null,NativeRunService.CLEAR_OUTPUT,++task.outputEpoch,0));}
            catch(RemoteException e){task.lost();}
        }
    }
    // Distinct codes prevent a late result from being delivered to a replacement run.
    private int nextDocument=0x4000;
    void permissionResult(int request){
        if(current!=null&&current.permissions!=null&&current.permissions.result(request)){
            current.returning=true;
            resumeAfterDocument();
        }
    }
    boolean documentResult(int request,Intent data){
        if(request<0x4000||request>=0x8000)return false;
        if(current!=null&&current.document==request){
            current.document=0;
            current.returning=true;
            current.files.picker.receive(host.current().key().equals(current.p.key())?data:null);
            resumeAfterDocument();
        }
        return true;
    }
    void resumeAfterDocument(){
        if(current==null||!current.returning||!host.foreground()||current.graphics&&!attached)return;
        current.returning=false;
        current.resume();
    }
    void stop() {
        if (current != null) current.finish(130, null);
    }
    void start(Project source, String input, Consumer<JSONObject> done) {
        start(source,input,false,done);
    }
    void start(Project source,String input,boolean authorized,Consumer<JSONObject> done) {
        start(source,input,authorized,false,done);
    }
    void start(Project source,String input,boolean authorized,boolean manual,Consumer<JSONObject> done) {
        start(source,input,authorized,manual,false,done);
    }
    void start(Project source,String input,boolean authorized,boolean manual,boolean force,Consumer<JSONObject> done) {
        start(source,input,authorized,manual,force,false,done);
    }
    void start(Project source,String input,boolean authorized,boolean manual,boolean force,boolean compileOnly,Consumer<JSONObject> done) {
        reset();
        Task task = current = new Task(source, input, authorized, manual, compileOnly, done);
        task.compiler.forceRebuild(force);
        if(!host.operator.chatting())ui.setConsolePage(true);
        ui.busy(true);
        ui.report(host.getString(R.string.ui_compiling_status), "", LILAC);
        ui.device.setTextColor(LILAC);
        ui.idle.setVisibility(View.VISIBLE);
        ui.idle.setText(task.graphics ? host.getString(R.string.ui_building_c_and_graphics_assets) : host.getString(R.string.ui_building_c));
        // Bound individual compiler invocations. Large builds may have many translation units.
        // The startup timeout is armed after compilation in prepare().
        task.tick();
        new Thread(task::build, "Studio-Clang").start();
    }

    private final class Task implements ServiceConnection, DisplayManager.DisplayListener {
        final Project p;
        final boolean compileOnly;
        final String runId=UUID.randomUUID().toString();
        boolean events, eventsOnly, spatial;
        boolean graphics;
        android.app.AlertDialog permission;
        final byte[] input;
        final Consumer<JSONObject> done;
        final LocalClang compiler = new LocalClang(host);
        final long start = SystemClock.elapsedRealtime();
        final Runnable timeout = () -> finish(124,host.getString(R.string.ui_timed_out_and_stopped));
        final IBinder.DeathRecipient death = () -> main.post(this::lost);
        final StringBuilder diagnostics = new StringBuilder();
        final Messenger inbox = new Messenger(new Handler(Looper.getMainLooper(), this::receive));
        Messenger runner;
        final NativeRunService.Binding binding=new NativeRunService.Binding();
        boolean sent, started;
        int outputEpoch;
        long compiled,runStart,pausedAt,pausedMs;
        boolean wantPause;
        long executionTime(long now){
            return started?Math.max(0,(pausedAt==0?now:pausedAt)-runStart-pausedMs):0;
        }
        void pause(){
            if(wantPause||!started)return;
            wantPause=true;
            updateAwake();
            resetSample();
            if(screen!=null)screen.hold();
            pointers.reset();
            requestRate();
            ui.paused(true);
            ui.device.setText(host.getString(R.string.ui_pausing));
            try{runner.send(Message.obtain(null,NativeRunService.PAUSE));}
            catch(RemoteException e){lost();}
        }
        void resume(){
            if(!wantPause||(!host.foreground()&&!inXr()))return;
            wantPause=false;
            if(screen!=null)screen.resumeSize();
            requestRate();
            syncRate();
            if(current!=this)return;
            try{runner.send(Message.obtain(null,NativeRunService.RESUME));}
            catch(RemoteException e){lost();}
        }
        final TouchPacket pointers=new TouchPacket(host);
        final DisplayManager displays=host.getSystemService(DisplayManager.class);
        boolean following;
        @Override public void onDisplayAdded(int id){}
        @Override public void onDisplayRemoved(int id){}
        @Override public void onDisplayChanged(int id){
            if(current!=this||!following||id!=host.getDisplay().getDisplayId())return;
            refreshViewport(); // Includes 90 <-> 270, even with a fixed frame rate.
            if(host.ratePreference()==0)syncRate();
        }
        Viewport viewport;
        int windowState,priorOrientation;
        boolean exitedFull,projectDisplay,windowPrepared;
        void windowRequest(int op,int value){
            if(!started||!graphics||wantPause||pausedAt!=0||!host.foreground()||inXr()||
                (op==WindowSettings.DISPLAY&&exitedFull))return;
            var next=ui.window.change(op,value);
            if(next.equals(ui.window))return;
            ui.window=next;
            if(op==WindowSettings.ORIENTATION)next.orient(host);
            if(op==WindowSettings.DISPLAY){
                projectDisplay=true;
                host.presentWindow(next.display());
            }
            ui.root.requestApplyInsets();
            refreshViewport();
        }
        int generation;
        int sentRate,lastCount=-1,lastVrCount=-1;
        long sampleStart;
        String metric="",vrMetric=NO_VR_RATE;
        void requestRate(){
            if(screen==null)return;
            int preference=host.ratePreference();
            boolean follow=current==this;
            if(follow!=following){
                following=follow;
                if(follow)displays.registerDisplayListener(this,main);
                else displays.unregisterDisplayListener(this);
            }
            Surface surface=buffer;
            if(surface!=null&&surface.isValid()){
                try { surface.setFrameRate(wantPause?0:preference,Surface.FRAME_RATE_COMPATIBILITY_DEFAULT); }
                catch(IllegalStateException | IllegalArgumentException ignored){}
            }
        }
        void syncRate(){
            if(!graphics||runner==null)return;
            int fps=host.targetFps();
            if(sentRate==fps)return;
            try{
                runner.send(Message.obtain(null,NativeRunService.FRAME_RATE,fps,0));
                sentRate=fps;
                lastCount=-1;
                metric="";
            }catch(RemoteException e){lost();}
        }
        void resetSample(){
            sampleStart=0;
            metric="";
            vrMetric=NO_VR_RATE;
            if(vrReady())ui.showVrMetric(NO_VR_RATE);
        }
        void sample(int count,int vrCount,long now){
            if(!editorVisible||wantPause||pausedAt!=0){resetSample();return;}
            // Use the producer's clock so a busy editor can't inflate either rate.
            if(sampleStart!=0&&now>sampleStart){
                double perSecond=1000.0/(now-sampleStart);
                if(graphics&&count>0&&lastCount>=0)metric=String.format(java.util.Locale.ROOT,host.getString(R.string.ui_fps_2d),(count-lastCount)*perSecond);
                if(vrReady()&&lastVrCount>=0&&vrCount>0&&vrCount>=lastVrCount)
                    vrMetric=String.format(java.util.Locale.ROOT,"VR %.1f FPS",(vrCount-lastVrCount)*perSecond);
                else vrMetric=NO_VR_RATE;
            }
            lastCount=count;
            lastVrCount=vrCount;
            sampleStart=now;
        }
        final Runnable timer=this::tick;
        void updateMonitoring(){
            main.removeCallbacks(timer);
            resetSample();
            if((graphics||events) && runner!=null && sent){
                try{runner.send(Message.obtain(null,NativeRunService.MONITOR,editorVisible?1:0,0));}
                catch(RemoteException e){lost();return;}
            }
            if(editorVisible)tick();
        }
        void tick(){
            if(current!=this)return;
            if(!editorVisible&&pausedAt==0)return;
            if(wantPause&&pausedAt==0)return;
            long now=SystemClock.elapsedRealtime();
            long elapsed=(started?executionTime(now):now-start)/1000;
            String time=elapsed<60?elapsed+"s":(elapsed/60)+"m "+(elapsed%60)+"s";
            String status=(pausedAt!=0?host.getString(R.string.ui_paused_prefix):started?host.getString(R.string.ui_running):compiled==0?host.getString(R.string.ui_compiling_prefix):host.getString(R.string.ui_starting))+time;
            if(started&&!wantPause&&pausedAt==0){
                if(graphics){
                    status+=metric;
                    if(vrReady())ui.showVrMetric(vrMetric);
                }else if(events&&vrReady())status+="\n"+vrMetric;
            }
            ui.device.setText(status);
            if(pausedAt==0)main.postDelayed(timer,1000);
        }
        File program;
        String failure;

        final RunFiles files;
        int document;
        RunPermissions permissions;
        private boolean canPrompt(){
            return current==this&&host.foreground()&&!host.isFinishing()&&!wantPause&&!inXr()&&
                !host.operator.active()&&!host.controls.clicking()&&host.current().key().equals(p.key());
        }
        boolean returning;
        boolean openDocument(Intent intent){
            if(!canPrompt()||(permissions!=null&&permissions.pending()))return false;
            if(nextDocument>=0x8000)nextDocument=0x4000;
            document=nextDocument++;
            try{host.startActivityForResult(intent,document);}
            catch(RuntimeException error){document=0;throw error;}
            return true;
        }
        Task(Project p, String input, boolean authorized, boolean manual, boolean compileOnly, Consumer<JSONObject> done) {
            this.compileOnly=compileOnly;
            files=new RunFiles(host,p,authorized,manual?new RunPicker.Launcher(){
                public boolean open(Intent intent){return openDocument(intent);}
                public void saved(android.net.Uri uri){
                    if(!host.isDestroyed())host.runFiles.saved(RunFiles.base(host,p),uri);
                }
            }:null);
            this.p = p;
            this.input = input.getBytes(StandardCharsets.UTF_8);
            this.done = done;
            graphics = p.graphics();
        }
        void build() {
            try {
                File elf = compiler.build(p, text -> main.post(() -> {
                    if (current != this) return;
                    if (diagnostics.length() < 65536 || text.contains("error:")) diagnostics.append(text);
                    ui.note(text, text.contains("error:") ? RED : MUTED,"C");
                }));
                var entries=ElfEntry.read(elf);
                dependencies=compiler.linked(elf,LocalClang.targetAbi());
                main.post(() -> {
                    if (current != this) return;
                    if(compileOnly){
                        compiled=SystemClock.elapsedRealtime();
                        finish(0,null);
                        return;
                    }
                    program = elf;
                    var launch=ElfEntry.launch(entries,ui.spatialAvailable);
                    boolean window=launch.window();
                    spatial=launch.spatial();
                    eventsOnly=launch.eventsOnly();
                    compiled = SystemClock.elapsedRealtime();
                    if(launch.spatialOnly()&&!spatial){
                        ui.note(host.getString(R.string.ui_no_pico_spatial_runtime_skipping_spatial),MUTED);
                        finish(0,null);
                        return;
                    }
                    if(eventsOnly&&!ui.xrAvailable){
                        finish(126,host.getString(R.string.ui_build_succeeded_vr_callbacks_only_run));
                        return;
                    }
                    events=launch.events();
                    if ((window && !graphics) || (eventsOnly && !p.vr() && !graphics) || (spatial && !p.spatial())) {
                        // A newly discovered graphics entry point changes the program's isolation.
                        host.resetRunConfirmation();
                        permission = new android.app.AlertDialog.Builder(host).setTitle(host.getString(R.string.ui_graphics_spatial_or_vr_entry_point))
                            .setMessage(host.getString(R.string.ui_graphics_and_spatial_processes_can_access)+"\n"+host.getString(R.string.permission_scope))
                            .setNegativeButton(host.getString(R.string.ui_cancel),(d,i)->finish(130,null))
                            .setOnCancelListener(d->finish(130,null))
                            .setPositiveButton(host.getString(R.string.ui_trust_and_run),(d,i)->{
                                if(current!=this||!host.foreground()||host.controls.clicking()||!host.unchanged(p)){
                                    finish(130,null);return;
                                }
                                prepare(window);
                            }).show();
                        permission.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
                    } else prepare(window);
                });
            } catch (Exception | LinkageError e) {
                main.post(() -> finish(126, e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }
        void prepare(boolean window) {
            if(current!=this||(!host.foreground()&&!inXr()))return;
            main.removeCallbacks(timeout);
            main.postDelayed(timeout,15000);
            graphics=window;
            if(graphics||events||spatial){
                permissions=new RunPermissions(host,files.picker!=null,()->canPrompt()&&document==0);
                files.permissions=permissions;
            }
            if(ui.graphics!=window){
                if(ui.full&&!window)host.full(false);
                ui.graphics=window;
                ui.canvas.setVisibility(window?View.VISIBLE:View.GONE);
                ui.collapsed=!window;
                ui.layout();
            }
            if(!window){bind();return;}
            windowPrepared=true;
            priorOrientation=host.getRequestedOrientation();
            ui.window=p.window;
            if(p.window.orientation()!=WindowSettings.SYSTEM)p.window.orient(host);
            if(p.window.display()!=WindowSettings.NORMAL){
                projectDisplay=true;
                host.presentWindow(p.window.display());
            }else if(ui.full)ui.window=p.window.change(WindowSettings.DISPLAY,WindowSettings.IMMERSIVE);
            ui.root.requestApplyInsets();
            ui.canvas.removeAllViews();
            screen=new Preview(host);
            // Keep the producer connected across temporary hiding, including collapse and app background.
            screen.setSurfaceLifecycle(SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT);
            screen.setContentDescription(host.getString(R.string.ui_vulkan_view));
            screen.getHolder().addCallback(DeviceRunner.this);
            screen.setOnTouchListener(this::touch);
            screen.setOnGenericMotionListener((view,event)->
                event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)&&motion(view,event,false));
            ui.canvas.addView(screen,new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT,Gravity.CENTER));
        }
        void bind() {
            if (current != this || binding.requested() || program == null || (graphics && !attached)) return;
            try {
                binding.request(host,this,runId,graphics||events,spatial);
            } catch (RuntimeException e) {
                finish(126,host.getString(R.string.ui_cannot_start_process)+"\n"+e);
            }
        }
        private java.util.List<File> dependencies=java.util.List.of();
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (current != this || sent) return;
            sent = true;
            File pack=new File(program.getParentFile(),NativeAssets.PACK);
            try (ParcelFileDescriptor elf = ParcelFileDescriptor.open(program, ParcelFileDescriptor.MODE_READ_ONLY);
                 ParcelFileDescriptor assets = pack.exists()?ParcelFileDescriptor.open(pack,ParcelFileDescriptor.MODE_READ_ONLY):null) {
                binder.linkToDeath(death, 0);
                runner = new Messenger(binder);
                Message m = Message.obtain(null, NativeRunService.RUN);
                m.replyTo = inbox;
                m.getData().putParcelable("elf", elf);
                m.getData().putBinder("files",files);
                if(assets!=null)m.getData().putParcelable("assets",assets);
                m.getData().putByteArray("stdin", input);
                if(graphics||events){
                    m.getData().putInt("vrState",vrWindowState());
                    m.getData().putBoolean("monitor",editorVisible);
                }
                if(events)m.getData().putString("runId",runId);
                if(eventsOnly)m.getData().putBoolean("eventsOnly",true);
                if(spatial)m.getData().putBoolean("spatial",true);
                if (graphics) {
                    sentRate=host.targetFps();
                    m.getData().putInt("targetFps",sentRate);
                    m.getData().putInt("windowState",windowState);
                    m.getData().putIntArray("viewport",viewport.packet(generation));
                    m.getData().putParcelable("surface",buffer);
                }
                var libraries=new java.util.ArrayList<ParcelFileDescriptor>();
                try{
                    for(var file:dependencies)libraries.add(ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY));
                    if(!libraries.isEmpty())m.getData().putParcelableArrayList("libraries",libraries);
                    runner.send(m);
                }finally{
                    for(var fd:libraries)try{fd.close();}catch(java.io.IOException ignored){}
                }
            } catch (Exception e) { finish(126, e.toString()); }
        }
        void notifyVrWindow(){
            lastVrCount=-1;
            vrMetric=NO_VR_RATE;
            if(runner==null||(!graphics&&!events))return;
            try{runner.send(Message.obtain(null,NativeRunService.VR_STATE,vrWindowState(),0));}
            catch(RemoteException e){lost();}
        }
        boolean receive(Message m) {
            if (current != this) return true;
            String text = m.getData().getString("text", "");
            switch (m.what) {
                case NativeRunService.WINDOW_REQUEST -> {
                    if(m.sendingUid==android.os.Process.myUid())windowRequest(m.arg1,m.arg2);
                }
                case NativeRunService.VR_REQUEST -> {
                    if(!started||wantPause||(!graphics&&!events)||
                            m.sendingUid!=android.os.Process.myUid())return true;
                    boolean open=m.arg1!=0;
                    if(open==inXr() || (open&&!host.foreground()))return true;
                    android.util.Log.i("VS",open?"[XR] App enter":"[XR] App exit");
                    if(open)enterXr();else exitXr();
                }
                case NativeRunService.STARTED -> {
                    main.removeCallbacks(timeout);
                    started = true;
                    if(visit!=null)visit.attach();
                    runStart = SystemClock.elapsedRealtime();
                    main.removeCallbacks(timer);
                    tick();
                    ui.note(text, LILAC);
                    ui.playing();
                    updateAwake();
                    ui.device.setTextColor(MINT);
                    ui.report(host.getString(R.string.ui_running_status), "", MINT);
                    if(graphics)ui.idle.setVisibility(View.GONE);
                    else if(spatial&&!eventsOnly)ui.idle.setText(host.getString(R.string.ui_spatial_running));
                    else if(events)ui.note(inXr()?host.getString(R.string.ui_vr_ready):host.getString(R.string.ui_vr_callbacks_ready_tap_vr_to), MINT);
                    else ui.idle.setText(host.getString(R.string.ui_console_running));
                }
                case NativeRunService.PAUSED -> {
                    if(wantPause&&pausedAt==0){
                        pausedAt=SystemClock.elapsedRealtime();
                        main.removeCallbacks(timer);
                        tick();
                        ui.paused(false);
                        ui.device.setTextColor(LILAC);
                        android.util.Log.i("VS","[S] paused");
                        ui.report(host.getString(R.string.ui_paused),"",LILAC);
                    }
                }
                case NativeRunService.RESUMED -> {
                    if(!wantPause){
                        android.util.Log.i("VS","[S] resumed");
                        if(visit!=null)visit.attach();
                        if(pausedAt!=0)pausedMs+=SystemClock.elapsedRealtime()-pausedAt;
                        pausedAt=0;
                        resetSample();
                        main.removeCallbacks(timer);
                        tick();
                        ui.playing();
                        updateAwake();
                        ui.device.setTextColor(MINT);
                        ui.report(host.getString(R.string.ui_running_status),"",MINT);
                    }
                }
                case NativeRunService.OUTPUT -> {
                    if(m.arg2==outputEpoch)ui.programOutput(text,m.arg1==2);
                }
                case NativeRunService.FRAMES -> sample(m.arg1,m.arg2,m.getData().getLong("sampleMs"));
                case NativeRunService.ERROR -> failure = text;
                case NativeRunService.EXIT -> finish(m.arg1, failure);
            }
            return true;
        }
        boolean touch(View view,MotionEvent e){
            // A real finger takes precedence, even in the middle of a two-finger drag.
            if(e.getActionMasked()==MotionEvent.ACTION_DOWN&&gesture!=null)gesture.finish(false);
            return motion(view,e,true);
        }
        boolean motion(View view,MotionEvent e,boolean touch){
            if(current!=this||!started||wantPause||pausedAt!=0||!attached||!host.foreground())return false;
            if(ui.ime)updateViewport();
            if(current!=this||viewport==null||!viewport.visible()||!viewport.focused())return false;
            Message message=Message.obtain(null,NativeRunService.TOUCH);
            if(touch){
                // A resize/cancel terminates the entire stream, including later
                // POINTER_DOWN events until a fresh Android DOWN.
                if(!pointers.active()&&e.getActionMasked()!=MotionEvent.ACTION_DOWN)return false;
                message.getData().putLongArray("p",pointers.encode(e,view.getWidth(),view.getHeight()));
            }
            message.getData().putIntArray("events",TouchPacket.events(e,generation));
            try{runner.send(message);return true;}
            catch(RemoteException ignored){lost();return false;}
        }
        void lost() { finish(125, host.getString(R.string.ui_process_exited_unexpectedly_check_code_and)); }
        @Override public void onServiceDisconnected(ComponentName name) { lost(); }
        @Override public void onBindingDied(ComponentName name) { lost(); }
        @Override public void onNullBinding(ComponentName name) { finish(126, host.getString(R.string.ui_run_service_rejected_connection)); }
        void updateViewport(){
            if(screen.getWidth()<1||screen.getHeight()<1)return;
            Viewport next=Viewport.capture(host,ui.root,screen,attached,ui.full,host.foreground());
            int state=ui.window.state(ui.root.getRootWindowInsets());
            if(exitedFull)state&=~WindowSettings.capability(WindowSettings.DISPLAY);
            if(next.equals(viewport)&&state==windowState)return;
            windowState=state;
            boolean reset=viewport!=null&&!next.sameInputSpace(viewport);
            if(reset)pointers.reset();
            viewport=next;
            generation++;
            if(runner==null)return;
            Message message=Message.obtain(null,NativeRunService.RESIZE,reset?1:0,0);
            message.getData().putInt("windowState",windowState);
            message.getData().putIntArray("viewport",viewport.packet(generation));
            try{runner.send(message);}
            catch(RemoteException e){lost();}
        }
        void finish(int code, String issue) {
            if (current != this) return;
            resetSample();
            current = null;
            // Close the run's VR window before releasing its one-shot graphics process.
            if(started)exitXr();
            if(windowPrepared){
                if(projectDisplay&&ui.full)host.presentWindow(WindowSettings.NORMAL);
                if(host.getRequestedOrientation()!=priorOrientation)host.setRequestedOrientation(priorOrientation);
                ui.window=WindowSettings.DEFAULT;
                ui.root.requestApplyInsets();
            }
            if(permission!=null)permission.dismiss();
            main.removeCallbacks(timeout);
            main.removeCallbacks(timer);
            compiler.cancel();
            if (runner != null) {
                try { runner.getBinder().unlinkToDeath(death, 0); } catch (RuntimeException ignored) {}
            }
            // Spatial gets a bounded cleanup interval. All processes are single-use.
            if (binding.requested()) binding.release(host);
            if (screen != null){
                screen.hold();
                screen.setOnTouchListener(null);
                screen.setOnGenericMotionListener(null);
                wantPause=true;
                requestRate();
            }
            long now = SystemClock.elapsedRealtime();
            long ms = (compiled == 0 ? now : compiled) - start;
            boolean stopped = code == 130 && issue == null;
            boolean ok = code == 0 && issue == null;
            String result = ok ? host.getString(R.string.ui_finished_status) : stopped ? host.getString(R.string.ui_stopped) : compiled == 0 ? host.getString(R.string.ui_build_failed) : host.getString(R.string.ui_run_failed);
            if(ok&&compileOnly)result=host.getString(R.string.ai_compiled_only);
            int color = ok ? MINT : stopped ? MUTED : RED;
            JSONArray errors = new JSONArray();
            if (!ok && !stopped) {
                Matcher m = ERROR.matcher(diagnostics);
                while (errors.length() < 12 && m.find()) {
                    String path = compiler.diagnosticPath(m.group(1));
                    if (path == null || !p.files.containsKey(path) || Project.binaryFile(path)) continue;
                    if (errors.length() == 0) result = path + host.getString(R.string.ui_line_number_prefix) + m.group(2) + host.getString(R.string.ui_go_to_line);
                    errors.put(obj("file", path, "line", m.group(2),
                        "column", m.group(3) == null ? "1" : m.group(3), "message", m.group(4)));
                }
                if (ui.full) host.full(false);
                if(!host.operator.chatting())ui.setConsolePage(true);
            }
            long runMs=executionTime(now);
            String summary = host.getString(compiler.reused()?R.string.build_check:R.string.ui_build) + ms + " ms" + (started ? host.getString(R.string.ui_run_time_prefix) + runMs + " ms" : "")
                + (started ? "  ·  exit=" + code : "");
            if(ok&&started&&!compileOnly)completedOutput=runId;
            if(files.finish(ok))ui.note(host.getString(R.string.ui_files_output_path)+files.run.getFileName()+(ok?"":host.getString(R.string.ui_possibly_incomplete))+"\n",LILAC);
            ui.busy(false);
            ui.note((ui.console.getText().toString().endsWith("\n") ? "" : "\n") + summary, color);
            ui.report(result, issue == null ? "" : issue, color);
            ui.device.setTextColor(color);
            ui.device.setText(ok ? host.getString(R.string.ui_finished) : stopped ? host.getString(R.string.ui_stopped) : host.getString(R.string.ui_view_error));
            if(!started||!graphics||issue!=null){
                ui.idle.setText(result);
                ui.idle.setVisibility(View.VISIBLE);
            }
            completedReport=runId;
            done.accept(obj("status", ok ? "ok" : stopped ? "stopped" : "error", "backend", "native",
                "mode", p.mode, "buildReused",compiler.reused(),"compiledUnits",compiler.compiledUnits(),"reusedUnits",compiler.reusedUnits(), "compileMs", compiler.reused()?0:ms, "runMs", runMs,
                "operation",compileOnly?"build":"run","id",runId.substring(0,8),"executed",started,
                "exitCode",started?code:null,"diagnostics", errors));
        }
    }
}
