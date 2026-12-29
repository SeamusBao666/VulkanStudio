package dev.vklab.lab;

import android.content.Intent;
import android.graphics.*;
import android.os.*;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** Shared Koog fixture with synthetic replies. The default test uses a memory-only display. */
final class DeviceChecks {
    private static final class Memory implements DeviceControlBackend {
        int count;
        boolean closed;
        public boolean alive(){return !closed;}
        public void close(){closed=true;}
        public Bitmap view(){
            var b=Bitmap.createBitmap(WIDTH,HEIGHT,Bitmap.Config.ARGB_8888);
            b.eraseColor(count==0?Color.BLUE:Color.GREEN);
            return b;
        }
        public void send(Input action,Bitmap expected){
            check(!closed&&count==0&&expected.sameAs(view()),"stale frame");
            check(action.equals(new Tap(360,240)),"tap translation");
            count++;
        }
    }
    static void run(StudioAiChecks test)throws Exception{
        var a=(StudioActivity)test.startActivitySync(new Intent(test.getTargetContext(),StudioActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor");
        check(!a.operator.devices.open()&&a.approvalMode()==Approval.MANUAL,"unexpected device session");
        check(!StudioActionSchema.available("device_view",true),"external tool");
        var memory=new Memory();
        var executor=new DeviceExecutor(memory);
        class Script implements ProviderChecks.Reply {
            int turn;
            String id;
            public boolean deviceTools(){return true;}
            public String respond(JSONObject result,Bitmap image)throws Exception{
                return switch(turn++){
                    case 0 -> obj("action","device_view").toString();
                    case 1 -> {
                        check(image.getPixel(0,0)==Color.BLUE,"before attachment");
                        id=result.getString("deviceFrame");
                        yield obj("action","device_tap","deviceFrame",id,"x",500,"y",500).toString();
                    }
                    case 2 -> {
                        check(result.getBoolean("dispatched")&&!result.getBoolean("effectVerified"),"premature success");
                        yield obj("action","device_view").toString();
                    }
                    case 3 -> {
                        check(image.getPixel(0,0)==Color.GREEN&&!result.getString("deviceFrame").equals(id),"after attachment");
                        yield ProviderContract.DONE;
                    }
                    default -> throw new AssertionError("extra request");
                };
            }
        }
        var script=new Script();
        try{
            exercise(a,executor,script,(task,answer)->{
                check(script.turn==4&&memory.count==1&&answer.contains("离线完成"),"vision round trip");
                String stale=obj("op","device_tap","deviceFrame",script.id,"x",500,"y",500).toString();
                check(task.call("device",stale).error()&&memory.count==1,"replay");
                executor.close();
                check(task.call("device",obj("op","device_view").toString()).error()&&memory.closed,"revocation");
                check(task.definitions().stream().noneMatch(t->t.name().equals("device")||StudioActionSchema.device(t.name())),"retained grant");
            });
        }finally{test.runOnMainSync(a::finish);}
    }

    interface Verify {void check(TaskActions actions,String answer)throws Exception;}

    /** The APK under test owns the Koog driver and tool schemas. Only test inputs and transport vary. */
    static void exercise(StudioActivity a,DeviceExecutor executor,ProviderChecks.Reply script,Verify verify)throws Exception{
        var studio=new StudioActions(a,(StudioUi)field(a,"ui"),(DeviceRunner)field(a,"deviceRunner"),false);
        var main=new Handler(Looper.getMainLooper());
        var failure=new java.util.concurrent.atomic.AtomicReference<Throwable>();
        try(var driver=AgentDriver.open();var provider=new ProviderChecks(script,new ModelProvider.Observer(){});
            var task=new TaskActions(main,(cmd,pending)->new Thread(()->{
                try{
                    var out=studio.device(executor,cmd);
                    if(out.image()!=null)pending.preview(out.details(),out.image());
                    else pending.json(out.details());
                }catch(Exception|AssertionError e){
                    failure.set(e);
                    pending.error("declined");
                }
            },"Device-fixture").start(),(metadata,png)->executor.shared(metadata.optString("deviceFrame")),executor::active)){
            var host=new AgentDriver.Host(){
                public AgentDriver.Actions actions(){return task;}
                public void post(String json,Consumer<String> event)throws Exception{
                    var error=failure.getAndSet(null);
                    if(error!=null)throw new AssertionError(error);
                    provider.stream(ModelProvider.Selection.AUTO,json,event,(characters,image)->{});
                }
                public void text(String delta){}
                public void tool(String id,String name,AgentDriver.Phase phase){}
                public AgentDriver.Turn update(){return null;}
            };
            var answer=driver.run(host,provider.agentSpec(ModelProvider.Selection.AUTO,true),StudioActions.TOOL_GUIDE,
                "Offline fixture",List.of());
            verify.check(task,answer);
        }finally{executor.close();}
    }
}
