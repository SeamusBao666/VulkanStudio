package dev.vklab.lab;

import android.app.Activity;
import android.content.*;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.window.OnBackInvokedDispatcher;
import java.io.*;
import java.nio.file.Files;
import java.util.UUID;
import static android.os.ParcelFileDescriptor.*;
import static dev.vklab.lab.NativeRunService.*;

/** A single installed program. No project imports, external launch parameters or editor services. */
public final class ProgramActivity extends Activity implements ServiceConnection, SurfaceHolder.Callback {
    private final String runId=UUID.randomUUID().toString();
    private final Messenger inbox=new Messenger(new Handler(Looper.getMainLooper(),this::receive));
    private final Handler main=new Handler(Looper.getMainLooper());
    private Messenger runner;
    private XrVisit visit;
    private RunPermissions permissions;
    private boolean picking;
    private final NativeRunService.Binding binding=new NativeRunService.Binding();
    private final Runnable startupTimeout=()->end(getString(R.string.start_timeout));
    private boolean ready,window,eventsOnly,spatial,xr,prepared,attached,visible,finished;
    private RunFiles files;
    private File program,assets;
    private SurfaceControl layer;
    private Surface surface;
    private SurfaceView view;
    private TouchPacket pointers;
    private TextView console;
    private int generation,windowState;
    private Viewport viewport;
    private WindowSettings settings=WindowSettings.DEFAULT;
    private FrameLayout root;
    private final DisplayManager.DisplayListener displayListener=new DisplayManager.DisplayListener(){
        public void onDisplayAdded(int id){}
        public void onDisplayRemoved(int id){}
        public void onDisplayChanged(int id){resize();}
    };
    private String error;

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::back);
        root=new FrameLayout(this);
        console=new TextView(this);
        console.setTypeface(Typeface.MONOSPACE);
        console.setTextIsSelectable(true);
        console.setPadding(32,32,32,32);
        var scroll=new ScrollView(this);
        scroll.addView(console);
        root.addView(scroll);
        root.setOnApplyWindowInsetsListener((v,i)->{
            var pad=settings.padding(i);
            v.setPadding(pad.left,pad.top,pad.right,pad.bottom);
            if(window)v.post(this::resize);
            return i;
        });
        setContentView(root);
        program=new File(getApplicationInfo().nativeLibraryDir,"libstudio_user.so");
        try{
            var entries=ElfEntry.read(program);
            window=entries.contains(ElfEntry.Entry.WINDOW);
            boolean callbacks=entries.contains(ElfEntry.Entry.VR)||entries.contains(ElfEntry.Entry.LEGACY_XR);
            boolean standalone=!window&&!entries.contains(ElfEntry.Entry.CONSOLE);
            boolean spatialOnly=standalone&&entries.contains(ElfEntry.Entry.SPATIAL);
            spatial=(spatialOnly||entries.contains(ElfEntry.Entry.SPATIAL_CONTEXT))&&SpatialContainerActivity.available(this);
            eventsOnly=standalone&&callbacks&&!spatialOnly;
            xr=(eventsOnly||((window||spatial)&&(callbacks||entries.contains(ElfEntry.Entry.VR_CONTEXT))))
                    &&XrRunActivity.available(this);
            if(spatialOnly&&!spatial){console.setText(R.string.spatial_missing);return;}
            if(eventsOnly&&!xr){console.setText(R.string.xr_missing);return;}
            if(window){
                try(var input=getAssets().open(WindowSettings.ASSET)){
                    settings=WindowSettings.decode(new org.json.JSONObject(
                        new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)));
                }
                settings.orient(this);
                root.setKeepScreenOn(settings.keepScreenOn());
                if(settings.display()==WindowSettings.IMMERSIVE)WindowSettings.bars(this,true);
                root.getViewTreeObserver().addOnGlobalLayoutListener(this::resize);
                getSystemService(DisplayManager.class).registerDisplayListener(displayListener,main);
                pointers=new TouchPacket(this);
                view=new SurfaceView(this);
                view.getHolder().addCallback(this);
                view.setOnTouchListener((v,e)->motion(e,true));
                view.setOnGenericMotionListener((v,e)->e.isFromSource(InputDevice.SOURCE_CLASS_POINTER)&&motion(e,false));
                root.addView(view,0);
                scroll.setVisibility(View.GONE);
            }
            files=new RunFiles(this,()->"app",false,intent->{
                if(!hasWindowFocus()||visit!=null||finished||(permissions!=null&&permissions.pending()))return false;
                startActivityForResult(intent,1);
                picking=true;
                return true;
            });
            if(window||eventsOnly||spatial){
                permissions=new RunPermissions(this,true,
                    ()->ready&&visible&&!finished&&!isFinishing()&&visit==null&&!picking);
                files.permissions=permissions;
            }
            new Thread(this::prepare,"Program-assets").start();
        }catch(Exception e){end(e.toString());}
    }
    private void prepare(){
        try{
            String pack="studio-assets.pack";
            File file=null;
            if(java.util.Arrays.asList(getAssets().list("")).contains(pack)){
                file=File.createTempFile("pack-",null,getCacheDir());
                try(var in=getAssets().open(pack);var out=new FileOutputStream(file)){in.transferTo(out);}
            }
            File result=file;
            main.post(()->{
                if(finished){if(result!=null)result.delete();return;}
                assets=result;
                prepared=true;
                bind();
            });
        }catch(IOException e){main.post(()->end(e.toString()));}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==1&&files!=null){
            picking=false;
            files.picker.receive(result==RESULT_OK?data:null);
        }
    }
    @Override public void onRequestPermissionsResult(int request,String[] names,int[] results){
        super.onRequestPermissionsResult(request,names,results);
        if(permissions!=null)permissions.result(request);
    }
    private void bind(){
        if(finished||binding.requested()||!visible||!prepared||(window&&!attached))return;
        try{
            binding.request(this,this,runId,window||eventsOnly,spatial);
            main.postDelayed(startupTimeout,15000);
        }catch(RuntimeException e){end(e.toString());}
    }
    @Override public void onServiceConnected(ComponentName name,IBinder binder){
        if(finished||runner!=null)return;
        runner=new Messenger(binder);
        try(var elf=ParcelFileDescriptor.open(program,MODE_READ_ONLY);
            var pack=assets==null?null:ParcelFileDescriptor.open(assets,MODE_READ_ONLY)){
            var m=Message.obtain(null,RUN);
            m.replyTo=inbox;
            Bundle data=m.getData();
            data.putParcelable("elf",elf);
            data.putParcelable("assets",pack);
            data.putBinder("files",files);
            data.putString("runId",runId);
            data.putBoolean("eventsOnly",eventsOnly);
            data.putBoolean("spatial",spatial);
            data.putInt("vrState",xr?1:0);
            data.putBoolean("monitor",window||eventsOnly);
            if(window){
                data.putParcelable("surface",surface);
                sample();
                data.putIntArray("viewport",viewport.packet(generation));
                data.putInt("windowState",windowState);
            }
            runner.send(m);
            if(!visible)send(PAUSE);
        }catch(Exception e){end(e.toString());}
        finally{if(assets!=null)assets.delete();}
    }
    @Override public void onServiceDisconnected(ComponentName n){end(getString(R.string.failed));}
    @Override public void onBindingDied(ComponentName n){end(getString(R.string.failed));}
    @Override public void onNullBinding(ComponentName n){end(getString(R.string.binding_rejected));}
    private boolean receive(Message m){
        if(finished)return true;
        String text=m.getData().getString("text","");
        switch(m.what){
            case WINDOW_REQUEST -> {
                if(!ready||!visible||!window||visit!=null||isFinishing()||m.sendingUid!=android.os.Process.myUid())return true;
                var next=settings.change(m.arg1,m.arg2);
                if(!next.equals(settings)){
                    settings=next;
                    if(m.arg1==WindowSettings.ORIENTATION)settings.orient(this);
                    if(m.arg1==WindowSettings.DISPLAY)WindowSettings.bars(this,settings.display()==WindowSettings.IMMERSIVE);
                    root.setKeepScreenOn(settings.keepScreenOn());
                    root.requestApplyInsets();
                    resize();
                }
            }
            case STARTED -> {
                main.removeCallbacks(startupTimeout);
                ready=true;
                if(eventsOnly)enter();
            }
            case OUTPUT -> console.append(text);
            case ERROR -> error=text;
            case EXIT -> end(error!=null?error:"exit="+m.arg1);
            case FRAMES -> {
                if(m.arg2>0)android.util.Log.i("Program","Stereo frames: "+m.arg2);
            }
            case VR_REQUEST -> {
                if(m.sendingUid==android.os.Process.myUid()){
                    if(m.arg1!=0)enter();else leave();
                }
            }
        }
        return true;
    }
    private void back(){
        if(visit!=null)leave();
        else finishAndRemoveTask();
    }
    private void enter(){
        if(!ready||visit!=null||!visible||finished||isFinishing())return;
        if(!xr){
            Toast.makeText(this,R.string.xr_missing,Toast.LENGTH_SHORT).show();
            return;
        }
        visit=new XrVisit(this,false){
            @Override void onReady(){
                send(Message.obtain(null,VR_STATE,2,0));
                attach(runId);
            }
            @Override void onClosed(String issue,boolean disconnected){
                if(visit!=this)return;
                visit=null;
                if(finished)return;
                send(Message.obtain(null,VR_STATE,1,0));
                if(eventsOnly&&issue==null){finishAndRemoveTask();return;}
                if(!visible||(window&&!attached))send(PAUSE);
                if(issue!=null)Toast.makeText(ProgramActivity.this,issue,Toast.LENGTH_LONG).show();
            }
        };
        visit.open();
    }
    private void leave(){
        if(visit!=null)visit.leave();
    }
    private void send(int what){send(Message.obtain(null,what));}
    private void send(Message m){
        if(runner!=null&&!finished)try{runner.send(m);}catch(RemoteException e){end(e.toString());}
    }
    private boolean motion(MotionEvent e,boolean touch){
        if(!ready||!attached||!visible||finished||viewport==null||!viewport.visible()||!viewport.focused())return false;
        var m=Message.obtain(null,TOUCH);
        if(touch){
            if(!pointers.active()&&e.getActionMasked()!=MotionEvent.ACTION_DOWN)return false;
            m.getData().putLongArray("p",pointers.encode(e,view.getWidth(),view.getHeight()));
        }
        m.getData().putIntArray("events",TouchPacket.events(e,generation));
        send(m);
        return true;
    }
    private boolean sample(){
        var insets=root.getRootWindowInsets();
        int state=settings.state(insets);
        boolean full=settings.display()==WindowSettings.IMMERSIVE&&insets!=null&&
            !insets.isVisible(WindowInsets.Type.statusBars())&&!insets.isVisible(WindowInsets.Type.navigationBars());
        var next=Viewport.capture(this,root,view,attached&&visible,full,visible);
        if(next.equals(viewport)&&state==windowState)return false;
        windowState=state;
        viewport=next;
        generation++;
        return true;
    }
    private void resize(){
        if(runner==null||view==null||finished)return;
        var previous=viewport;
        if(!sample())return;
        boolean reset=previous!=null&&!viewport.sameInputSpace(previous);
        if(reset)pointers.reset();
        var m=Message.obtain(null,RESIZE,reset?1:0,0);
        m.getData().putInt("windowState",windowState);
        m.getData().putIntArray("viewport",viewport.packet(generation));
        send(m);
    }
    @Override public void onWindowFocusChanged(boolean focused){super.onWindowFocusChanged(focused);resize();}
    @Override public void surfaceCreated(SurfaceHolder h){}
    @Override public void surfaceChanged(SurfaceHolder holder,int format,int w,int h){
        if(finished||w<1||h<1)return;
        var parent=view.getSurfaceControl();
        if(layer==null){
            layer=new SurfaceControl.Builder().setName("Program").setParent(parent)
                    .setBufferSize(w,h).setHidden(false).build();
            surface=new Surface(layer);
        }
        try(var tx=new SurfaceControl.Transaction()){
            tx.reparent(layer,parent).setLayer(layer,1).setBufferSize(layer,w,h).apply();
        }
        attached=true;
        resize();
        if(visible&&visit==null)send(RESUME);
        bind();
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder){
        attached=false;
        resize();
        if(visit==null)send(PAUSE);
        if(layer!=null&&layer.isValid())try(var tx=new SurfaceControl.Transaction()){
            tx.reparent(layer,null).apply();
        }
    }
    @Override protected void onStart(){
        super.onStart();visible=true;
        resize();
        if(!window||attached)send(RESUME);
        bind();
    }
    @Override protected void onStop(){
        visible=false;
        resize();
        if(visit==null)send(PAUSE);
        super.onStop();
    }
    private void end(String result){
        if(finished)return;
        finished=true;
        if(window){
            getSystemService(DisplayManager.class).unregisterDisplayListener(displayListener);
            root.setKeepScreenOn(false);
            if(!isFinishing()&&result!=null){
                if(settings.display()==WindowSettings.IMMERSIVE)WindowSettings.bars(this,false);
                settings=WindowSettings.DEFAULT;
                settings.orient(this);
                root.requestApplyInsets();
            }
        }
        main.removeCallbacks(startupTimeout);
        leave();
        binding.release(this);
        if(files!=null)files.finish("exit=0".equals(result));
        if(assets!=null)assets.delete();
        if(result!=null){
            if(view!=null)view.setVisibility(View.GONE);
            ((View)console.getParent()).setVisibility(View.VISIBLE);
            console.append("\n"+result);
        }
    }
    @Override protected void onDestroy(){
        end(null);
        if(surface!=null)surface.release();
        if(layer!=null)layer.release();
        super.onDestroy();
    }
}
