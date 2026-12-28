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
        if(c.getString("action").equals("device_text")){
            String text=c.getString("text");
            if(!text.matches("[a-zA-Z0-9]{1,32}"))throw new IOException("仅支持 1 至 32 位英文字母或数字");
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
                return "仅查看已选导出应用的私有屏并将图片发给本次任务的模型？首次查看会启动应用。";
            Input action=input(c);
            String details=action instanceof Tap t?"点击 ("+t.x()+", "+t.y()+")":
                action instanceof Swipe s?"从 ("+s.x()+", "+s.y()+") 滑至 ("+s.endX()+", "+s.endY()+")，"+s.durationMs()+" ms":
                "向当前已聚焦控件输入「"+((Text)action).value()+"」";
            return "在刚查看的私有屏上"+details+"？"+(action instanceof Text?"":
                "\n若未聚焦，会先在 (60, 72) 按下并取消。按下本身可能触发操作。");
        }catch(Exception invalid){throw new IOException("设备操作参数无效");}
    }

    // Called only after Koog's image admission checks (vision, revision, byte budget).
    synchronized boolean shared(String reference){
        return shared=active()&&reference.equals(frame)&&pixels!=null;
    }
    Result execute(JSONObject c)throws Exception{
        if(!active())throw new IOException("设备授权已失效");
        if(c.getString("action").equals("device_view")){
            Bitmap image=backend.view();
            if(!active()||image.getWidth()!=WIDTH||image.getHeight()!=HEIGHT)throw new IOException();
            synchronized(this){
                pixels=image;
                seen=SystemClock.elapsedRealtime();
                frame=java.util.UUID.randomUUID().toString().substring(0,8);
                shared=false;
                return new Result(obj("source","导出应用私有屏","deviceFrame",frame,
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
