package dev.vklab.lab;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;

/** Main-thread, single-task transport. No View, secret or grant is persisted.
 * Android may replace StudioActivity while the client and the service stay alive. */
final class McpSession {
    private static McpSession active;
    private final Context app;
    private final int task;
    final LocalBridge bridge;
    final McpTraffic traffic=new McpTraffic();
    Assistant owner;
    WifiLink wifi;
    McpRoute route;
    String secret,copiedId,project,prompt="",requestId="";
    // A read-only grant stays on the approved project. Execution follows workspace
    // switches while the owner invalidates stale actions and checks the new target.
    boolean restoring;
    private long generation;

    static McpSession attach(StudioActivity a,Assistant next){
        McpSession old=active;
        if(old!=null&&old.task==a.getTaskId()&&old.owner==null&&old.bridge.port()!=0){
            old.owner=next;
            old.restoring=true;
            return old;
        }
        if(old!=null)old.close();
        return new McpSession(a,next);
    }
    private McpSession(StudioActivity a,Assistant next){
        app=a.getApplicationContext();
        task=a.getTaskId();owner=next;
        bridge=new LocalBridge(new Handler(Looper.getMainLooper()),this::handle);
    }
    void start(WifiLink link,McpRoute target){
        wifi=link;route=target;active=this;
        long id=++generation;
        Runnable changed=()->{if(id==generation)changed();};
        LinkService.start(app,target==McpRoute.LOCAL,()->{if(id==generation)close();});
        if(link!=null){
            secret=target!=null?bridge.startMcp(link.socket,link::sameLan,changed):
                bridge.startWifi(link.socket,link::sameLan,changed);
            link.watch(()->{if(wifi==link)close();});
        }else secret=target!=null?bridge.startMcp(null,null,changed):bridge.start(changed);
        if(target==McpRoute.ADB)AdbInvitation.offer(this);
    }
    private void changed(){
        if(active!=this)return;
        if(bridge.port()==0){close();return;}
        if(bridge.peer()!=null){secret=null;AdbInvitation.revoke(this);}
        if(owner!=null)owner.paired();
    }
    String waitMessage(){
        return "STUDIO_BACKGROUND · 连接仍有效，操作已暂停。等待用户回到 VicoFun 后用 pairing 确认状态，不要重连或自动重放写操作。";
    }
    private void handle(String op,JSONObject body,LocalBridge.Reply reply){
        if(active!=this||!reply.active()){reply.error("会话已撤销");return;}
        traffic.track(op,body,reply,()->{if(owner!=null)owner.trafficChanged();});
        boolean front=owner!=null&&owner.inForeground()&&!restoring;
        // Only the transport can bind a peer. A first request may reach the UI
        // queue before the connection indicator has processed the handshake.
        if(front&&route!=null&&bridge.peer()!=null&&!owner.canRead()){
            owner.paired();
            if(active!=this||!reply.active()){reply.error("会话已撤销");return;}
        }
        boolean read=front&&owner.canRead();
        boolean execute=read&&owner.executing();
        if(op.equals("lifecycle")){
            reply.json(obj("state",!front?"background":!read?"awaiting_consent":execute?"ready":"read_only",
                "connected",true,"canRead",read,"canExecute",execute,
                "projectChanged",execute&&owner.needsState(),
                "next",!front?"wait_for_foreground":!read?"confirm_read":execute?"continue":route!=null?"restart_to_execute":"request_execution_if_needed"));
        }else if(op.equals("catalog"))reply.json(StudioActions.catalog(true));
        else if(!front)reply.error(waitMessage());
        else owner.control(op,body,reply);
    }
    private void close(){
        if(owner!=null)owner.close();else stop();
    }
    void stop(){
        generation++;
        traffic.clear();
        bridge.close();
        secret=project=null;requestId=prompt="";restoring=false;
        if(wifi!=null){wifi.close();wifi=null;}
        AdbInvitation.revoke(this);
        route=null;
        if(active==this){active=null;LinkService.stop(app);}
    }
}
