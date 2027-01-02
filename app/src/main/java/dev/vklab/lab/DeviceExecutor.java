package dev.vklab.lab;

import android.graphics.Bitmap;
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.IOException;
import static dev.vklab.lab.DeviceControlBackend.*;
import static dev.vklab.lab.Protocol.obj;

/** One serial task. Each input consumes the last approved frame or its web control references. */
final class DeviceExecutor implements AutoCloseable {
    record Result(JSONObject details,Bitmap image){}
    private final DeviceControlBackend backend;
    private final java.util.List<String> slots;
    private boolean executing,detached;
    private volatile boolean revoked;
    private String frame;
    private Bitmap pixels;
    private long seen;
    private boolean shared;

    DeviceExecutor(DeviceControlBackend backend){this(backend,java.util.List.of("primary","secondary"));}
    DeviceExecutor(DeviceControlBackend backend,java.util.List<String> slots){
        this.backend=backend;
        this.slots=java.util.List.copyOf(slots);
    }
    java.util.List<String> slots(){return slots;}
    synchronized boolean release(){
        if(executing||revoked)return false;
        revoked=true;
        invalidate();
        return detached=backend.releaseTask();
    }
    String publicStart(){return backend.publicStart();}
    boolean active(){return !revoked&&backend.alive();}
    synchronized void invalidate(){pixels=null;frame=null;shared=false;}
    synchronized boolean hasSharedFrame(){return shared&&active();}
    @Override public synchronized void close(){revoked=true;invalidate();if(!detached)backend.close();}

    private static int pixel(int value,int size){
        if(value<0||value>1000)throw new IllegalArgumentException();
        return Math.min(size-1,(value*size)/1000);
    }
    static Input input(JSONObject c)throws Exception{return input(c,null,PrivateViewport.STANDARD);}
    private static Input input(JSONObject c,java.util.List<String> hint,PrivateViewport size)throws Exception{
        int ref=StudioActionSchema.browser(hint)?c.optInt("ref"):0;
        if(c.getString("action").equals("device_key"))return new Key(c.getString("target"));
        if(c.getString("action").equals("device_text")){
            String text=c.getString("text");
            if(!(StudioActionSchema.browser(hint)?StudioActionSchema.webInput(text):
                hint==null?StudioActionSchema.publicInput(text):StudioActionSchema.adbLabInput(text)))
                throw new IOException("仅限当前模式支持的公开文字，不要输入密码或验证码");
            return new Text(text,ref);
        }
        if(ref>0&&c.getString("action").equals("device_tap"))return new Tap(0,0,"right".equals(c.optString("target")),ref);
        int x=pixel(c.getInt("x"),size.width),y=pixel(c.getInt("y"),size.height);
        return switch(c.getString("action")){
            case "device_tap" -> new Tap(x,y,StudioActionSchema.browser(hint)&&"right".equals(c.optString("target")));
            case "device_swipe" -> new Swipe(x,y,pixel(c.getInt("endX"),size.width),
                pixel(c.getInt("endY"),size.height),c.getInt("durationMs"));
            default -> throw new IOException("未知设备操作");
        };
    }
    static String warning(JSONObject c)throws IOException{return warning(c,null);}
    String warningForTask(JSONObject c)throws IOException{return warning(c,slots,backend.viewport());}
    static String warning(JSONObject c,java.util.List<String> slots)throws IOException{return warning(c,slots,PrivateViewport.STANDARD);}
    private static String warning(JSONObject c,java.util.List<String> slots,PrivateViewport size)throws IOException{
        try{
            boolean web=StudioActionSchema.browser(slots);
            if(web&&c.getString("action").equals("device_view"))
                return "查看本次确认的内置网页并将画面发送给任务模型？首次查看会打开页面。";
            if(c.getString("action").equals("device_view"))
                return "查看本人已授权的"+switch(c.optString("target")){case "secondary"->"第二个应用";case "primary"->"第一个应用";case ""->"当前应用";default->"应用 "+c.getString("target")+" ";}+"私有屏并将图片发给本次任务模型？首次查看会启动，切换会关闭前一个私有屏。";
            Input action=input(c,slots,size);
            String details=action instanceof Key k?"导航 "+k.value():action instanceof Tap t?(t.secondary()?"长按 (":"点击 (")+t.x()+", "+t.y()+")":
                action instanceof Swipe s?"从 ("+s.x()+", "+s.y()+") 滑至 ("+s.endX()+", "+s.endY()+")，"+s.durationMs()+" ms":
                "向当前已聚焦控件输入「"+((Text)action).value()+"」";
            if(web&&action instanceof Tap t&&t.ref()>0)details=(t.secondary()?"长按":"点击")+"控件 #"+t.ref();
            if(web&&action instanceof Text t&&t.ref()>0)details="聚焦并填写控件 #"+t.ref()+"「"+t.value()+"」";
            return (web?"在刚查看的网页上":"在刚查看的私有屏上")+details+"？"+(!web&&(action instanceof Tap||action instanceof Swipe)?
                "\n未聚焦的 VicoFun 导出程序会先在 (60,72) 按下再取消，按下可能触发动作。":"");
        }catch(Exception invalid){throw new IOException("设备操作参数无效");}
    }

    // Called only after editor admission for the image or a filtered, text-only browser control list.
    synchronized boolean shared(String reference){
        return shared=active()&&reference.equals(frame)&&pixels!=null;
    }
    Result execute(JSONObject c)throws Exception{
        synchronized(this){
            if(revoked||executing)throw new IOException("设备操作已失效");
            executing=true;
        }
        try{return dispatch(c);}
        finally{synchronized(this){executing=false;}}
    }
    private Result dispatch(JSONObject c)throws Exception{
        if(!active())throw new IOException("设备授权已失效");
        if(c.getString("action").equals("device_view")){
            invalidate();
            if(c.has("target")){
                int index=slots.indexOf(c.getString("target"));
                if(index<0)throw new IOException("未授权的目标");
                backend.select(index);
            }
            var size=backend.viewport();
            Bitmap image=backend.view();
            if(!active()||size!=backend.viewport()||image.getWidth()!=size.width||image.getHeight()!=size.height)throw new IOException();
            synchronized(this){
                pixels=image;
                seen=SystemClock.elapsedRealtime();
                frame=java.util.UUID.randomUUID().toString().substring(0,8);
                shared=false;
                var details=obj("source",StudioActionSchema.browser(slots)?"内置网页":"指定应用私有屏","target",backend.target(),"untrusted",true,"deviceFrame",frame,
                    "width",size.width,"height",size.height,"imageAttached",true);
                backend.describeFrame(details);
                return new Result(details,image.copy(Bitmap.Config.ARGB_8888,false));
            }
        }
        var size=backend.viewport();
        Input request=input(c,slots,size);
        Bitmap expected;
        synchronized(this){
            if(!shared||pixels==null||pixels.getWidth()!=size.width||pixels.getHeight()!=size.height||
                !c.getString("deviceFrame").equals(frame)||SystemClock.elapsedRealtime()-seen>45000)
                throw new Changed();
            expected=pixels;
            pixels=null;
            shared=false;
        }
        backend.send(request,expected);
        var result=obj("dispatched",true,"effectVerified",false,"next","device_view");
        backend.describeInput(request,result);
        return new Result(result,null);
    }
}
