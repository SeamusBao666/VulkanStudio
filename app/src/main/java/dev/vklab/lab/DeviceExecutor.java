package dev.vklab.lab;

import android.graphics.Bitmap;
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.IOException;
import static dev.vklab.lab.DeviceControlBackend.*;
import static dev.vklab.lab.Protocol.obj;

/** One serial task. Each input consumes the reference to the last successfully shared image. */
final class DeviceExecutor implements AutoCloseable {
    record Result(JSONObject details,Bitmap image){}
    private final DeviceControlBackend backend;
    private volatile boolean revoked;
    private String frame;
    private Bitmap pixels;
    private long seen;
    private boolean shared;

    DeviceExecutor(DeviceControlBackend backend){this.backend=backend;}
    boolean active(){return !revoked&&backend.alive();}
    synchronized void invalidate(){pixels=null;frame=null;shared=false;}
    @Override public void close(){revoked=true;invalidate();backend.close();}

    private static int pixel(int value,int size){
        if(value<0||value>1000)throw new IllegalArgumentException();
        return Math.min(size-1,(value*size)/1000);
    }
    static Input input(JSONObject c)throws Exception{
        if(c.getString("action").equals("device_key"))return new Key(c.getString("target"));
        if(c.getString("action").equals("device_text")){
            String text=c.getString("text");
            if(!StudioActionSchema.publicInput(text))throw new IOException("请输入公开英文、数字、空格或 .,:/_-，不要输入密码或验证码");
            return new Text(text);
        }
        int x=pixel(c.getInt("x"),WIDTH),y=pixel(c.getInt("y"),HEIGHT);
        return switch(c.getString("action")){
            case "device_tap" -> new Tap(x,y);
            case "device_swipe" -> new Swipe(x,y,pixel(c.getInt("endX"),WIDTH),
                pixel(c.getInt("endY"),HEIGHT),c.getInt("durationMs"));
            default -> throw new IOException("未知设备操作");
        };
    }
    static String warning(JSONObject c)throws IOException{
        try{
            if(c.getString("action").equals("device_view"))
                return "查看本人已授权的"+switch(c.optString("target")){case "secondary"->"第二个应用";case "primary"->"第一个应用";default->"当前应用";}+"私有屏并将图片发给本次任务模型？首次查看会启动，切换会关闭前一个私有屏。";
            Input action=input(c);
            String details=action instanceof Key k?"导航 "+k.value():action instanceof Tap t?"点击 ("+t.x()+", "+t.y()+")":
                action instanceof Swipe s?"从 ("+s.x()+", "+s.y()+") 滑至 ("+s.endX()+", "+s.endY()+")，"+s.durationMs()+" ms":
                "向当前已聚焦控件输入「"+((Text)action).value()+"」";
            return "在刚查看的私有屏上"+details+"？"+(action instanceof Tap||action instanceof Swipe?
                "\n未聚焦的 Studio 导出程序会先在 (60,72) 按下再取消，按下可能触发动作。":"");
        }catch(Exception invalid){throw new IOException("设备操作参数无效");}
    }

    // Called only after Koog's image admission checks (vision, revision, byte budget).
    synchronized boolean shared(String reference){
        return shared=active()&&reference.equals(frame)&&pixels!=null;
    }
    Result execute(JSONObject c)throws Exception{
        if(!active())throw new IOException("设备授权已失效");
        if(c.getString("action").equals("device_view")){
            invalidate();
            if(c.has("target"))backend.select(switch(c.getString("target")){
                case "primary"->0; case "secondary"->1; default->throw new IOException("未授权的目标");
            });
            Bitmap image=backend.view();
            if(!active()||image.getWidth()!=WIDTH||image.getHeight()!=HEIGHT)throw new IOException();
            synchronized(this){
                pixels=image;
                seen=SystemClock.elapsedRealtime();
                frame=java.util.UUID.randomUUID().toString().substring(0,8);
                shared=false;
                return new Result(obj("source","指定应用私有屏","target",backend.target(),"untrusted",true,"deviceFrame",frame,
                    "width",WIDTH,"height",HEIGHT,"imageAttached",true),image.copy(Bitmap.Config.ARGB_8888,false));
            }
        }
        Input request=input(c);
        Bitmap expected;
        synchronized(this){
            if(!shared||!c.getString("deviceFrame").equals(frame)||SystemClock.elapsedRealtime()-seen>45000)
                throw new Changed();
            expected=pixels;
            pixels=null;
            shared=false;
        }
        backend.send(request,expected);
        return new Result(obj("dispatched",true,"effectVerified",false,"next","device_view"),null);
    }
}
