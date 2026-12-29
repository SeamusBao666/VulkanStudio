package dev.vklab.lab;

import android.graphics.Bitmap;
import android.widget.TextView;

/** UI-only. These methods are never exposed to a tool registry. */
class WebPanel {
    void attach(TextView link){}
    void openPersonal(){}
    void beforeTask(){}
    boolean requested(String prompt){return false;}
    boolean explicit(String prompt){return false;}
    String suggested(String prompt){return "";}
    record Plan(DeviceControlBackend backend,String review,Runnable bind){}
    Plan plan(String url,boolean create)throws java.io.IOException{throw new java.io.IOException("无网页服务");}
    org.json.JSONObject tabs(String target,int tab)throws java.io.IOException{throw new java.io.IOException("没有公开标签");}
    org.json.JSONObject window(String target)throws java.io.IOException{throw new java.io.IOException("没有网页窗口");}
    void blank()throws java.io.IOException{throw new java.io.IOException("没有网页窗口");}
    void destroy(){}
    void observed(DeviceExecutor task, Bitmap copy){}
    boolean paused(){return false;}
    void finished(){reset();}
    void reset(){}
    boolean back(){return false;}
}
