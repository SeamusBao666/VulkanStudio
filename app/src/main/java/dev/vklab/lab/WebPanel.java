package dev.vklab.lab;

import android.graphics.Bitmap;

/** UI-only. These methods are never exposed to a tool registry. */
class WebPanel {
    void starting(DeviceExecutor task){}
    void foreground(){}
    void openPersonal(){}
    void beforeTask(){}
    boolean continuing(String receiver){return false;}
    boolean sameAddress(String url,String layout){return false;}
    void remember(String receiver){}
    void forgetContinuation(){}
    boolean demo(String prompt){return false;}
    boolean requested(String prompt){return false;}
    boolean currentRequest(String prompt){return false;}
    Plan currentPlan()throws java.io.IOException{throw new java.io.IOException("没有可共享的标签");}
    boolean explicit(String prompt){return false;}
    String layout(String prompt){return "";}
    String suggested(String prompt){return "";}
    record Plan(DeviceControlBackend backend,String review,Runnable bind){}
    Plan plan(String url,boolean create)throws java.io.IOException{return plan(url,create,"");}
    Plan plan(String url,boolean create,String layout)throws java.io.IOException{throw new java.io.IOException("无网页服务");}
    org.json.JSONObject tabs(String target,int tab)throws java.io.IOException{throw new java.io.IOException("没有公开标签");}
    org.json.JSONObject window(String target)throws java.io.IOException{throw new java.io.IOException("没有网页窗口");}
    org.json.JSONObject window(String target,int x,int y)throws java.io.IOException{return window(target);}
    Plan bookmarkPlan(int id)throws java.io.IOException{throw new java.io.IOException("书签不可用");}
    org.json.JSONObject bookmarks(String op,int id,int offset)throws java.io.IOException{throw new java.io.IOException("书签不可用");}
    boolean localTab(int id){return false;}
    Plan layoutPlan(String layout)throws java.io.IOException{throw new java.io.IOException("没有网页窗口");}
    void requestHistory(String direction)throws java.io.IOException{throw new java.io.IOException("没有网页窗口");}
    void requestReload()throws java.io.IOException{throw new java.io.IOException("没有网页窗口");}
    void blank()throws java.io.IOException{throw new java.io.IOException("没有网页窗口");}
    void destroy(){}
    void observed(DeviceExecutor task, Bitmap copy){}
    boolean paused(){return false;}
    void finished(){reset();}
    void reset(){}
    boolean back(){return false;}
}
