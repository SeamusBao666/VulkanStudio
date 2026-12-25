package dev.vklab.lab;

import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.widget.EditText;
import org.json.JSONObject;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.StudioAiChecks.field;

/** Opt-in phone AVD regression, including the composed display and the producer buffer. */
final class ViewportChecks {
    private final StudioAiChecks test;
    int unfocused;

    ViewportChecks(StudioAiChecks test){this.test=test;}

    // Compile only the test fixture and in-memory copies of bundled projects.
    void run(Context ctx)throws Exception{
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&android.os.Build.MODEL.contains("sdk_gphone"),
            "use a phone AVD");
        for(String name:List.of("window_info(","poll_motion(")){
            var hits=SdkHeaders.query(ctx.getAssets(),Protocol.obj("action","sdk_search","path","studio_input.hpp","text",name));
            var hit=hits.getJSONArray("matches").getJSONObject(0);
            var page=SdkHeaders.query(ctx.getAssets(),Protocol.obj("action","sdk_read","path","studio_input.hpp",
                "line",hit.getInt("line")));
            check(page.getString("text").contains(name),"SDK missing "+name);
        }
        Project p=Project.sample(ctx,"ondevice/touch","Viewport");
        p.files.compute("main.cpp",(k,v)->v.replace("studio::frame_presented();","""
            studio::frame_presented();
            static unsigned last = 0;
            auto w = studio::window_info();
            if (w.generation != last && size.width == w.width && size.height == w.height) {
                printf("view %u %dx%d rot%d ime%d full%d dpi%d shown%dx%d bottom%d\\n",
                       w.generation,w.width,w.height,w.rotation,w.ime,w.fullscreen,w.density_dpi,
                       w.view_width,w.view_height,w.ime_insets.bottom);
                last = w.generation;
                fflush(stdout);
            }
            studio::MotionEvent e;
            while (studio::poll_motion(e)) {
                auto point = e.count ? e.points[e.action_index] : studio::MotionPoint{};
                printf("event%d n%d id%d tool%d g%u at %.2f %.2f pressure%.1f\\n",
                       e.action,e.count,point.id,point.tool_type,e.generation,
                       point.x/w.width,point.y/w.height,point.pressure);
                fflush(stdout);
            }
            """));
        p.files.compute("main.frag",(k,v)->v.substring(0,v.indexOf("void main"))+"""
            void main() {
                vec2 uv = gl_FragCoord.xy / vec2(pc.width, pc.height);
                color = vec4(step(.5, uv.x), step(.5, uv.y), .4+.3*sin(pc.time*5.), 1.);
            }
            """);
        var automation=test.getUiAutomation();
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        var folder=ctx.getCacheDir();
        try{
            check(automation.setRotation(UiAutomation.ROTATION_FREEZE_0),"portrait");
            test.awaitUi(()->!ui.wide&&a.hasWindowFocus(),"foreground");
            var minimal=new Project("Input","cpp",Map.of("main.cpp","""
                #include <studio_input.hpp>
                #include <android/native_window.h>
                extern "C" int studio_main(ANativeWindow*) {
                    auto w=studio::window_info();
                    auto legacy=studio::window_size();
                    return w.generation && w.width>0 && w.height>0 && legacy.width==w.width &&
                        legacy.height==w.height && !studio::touch().down && !studio::touches().count ? 0 : 1;
                }
                """)).check();
            var result=new ArrayBlockingQueue<JSONObject>(1);
            test.runOnMainSync(()->{
                a.codePage();
                ui.setCollapsed(false);
                runner.start(minimal,"",result::offer);
            });
            var exit=result.poll(35,TimeUnit.SECONDS);
            check(exit!=null&&exit.optInt("exitCode",-1)==0,"standalone header "+exit+" "+ui.console.getText());
            test.runOnMainSync(()->{
                runner.start(p,"",out->android.util.Log.i("Viewport",out.toString()));
            });
            test.awaitUi(()->runner.running()||!runner.active(),"compile fixture");
            check(runner.running(),ui.console.getText().toString());
            test.waitLog(ui,"vkQueuePresentKHR=0");
            Object token=runner.runToken();
            test.verifyWindow(a,ui,folder);
            String events=test.waitLog(ui,"event3 n1 id9");
            for(String edge:List.of("event0 n1 id7 tool1","event5 n2 id2","event2 n2","event6 n2 id7","event1 n1 id2"))
                check(events.contains(edge),"missing "+edge);
            verifyMotion(ui,runner);
            test.runOnMainSync(a::ai);
            var message=(EditText)field(field(field(a,"assistant"),"codex"),"input");
            for(int turn:new int[]{0,2,1,3}){
                check(automation.setRotation(turn),"rotation "+turn);
                test.awaitUi(()->ui.wide==(turn%2!=0)&&runner.viewport().optInt("rotation")==90*turn,"rotation");
                JSONObject before=checkFrame(a,ui,runner,"r"+turn);
                if(turn==3)break;
                if(turn==2)continue;
                test.runOnMainSync(()->{
                    message.requestFocus();
                    a.getWindow().getInsetsController().show(android.view.WindowInsets.Type.ime());
                });
                test.awaitUi(()->ui.ime,"enable IME on AVD with hardware keyboard");
                String original=message.getText().toString();
                test.runOnMainSync(()->{
                    var input=message.onCreateInputConnection(new android.view.inputmethod.EditorInfo());
                    message.setSelection(message.length());
                    check(input.commitText("viewport",1),"IME commit");
                });
                JSONObject during=checkFrame(a,ui,runner,"ime"+turn);
                check(message.getText().toString().equals(original+"viewport"),"lost input");
                test.runOnMainSync(()->message.setText(original));
                check(during.getBoolean("ime")&&during.getJSONObject("imeInsets").getInt("bottom")>0,"missing IME");
                check(during.getInt("viewHeight")<before.getInt("viewHeight"),"IME did not shrink view");
                test.runOnMainSync(a::hideKeyboard);
                test.awaitUi(()->!ui.ime,"dismiss IME");
                JSONObject after=checkFrame(a,ui,runner,"back"+turn);
                for(String key:List.of("width","height")){
                    check(before.getInt(key)==during.getInt(key)&&during.getInt(key)==after.getInt(key),"IME changed "+key);
                }
                check(before.getInt("viewHeight")==after.getInt("viewHeight"),"preview not restored");
            }
            test.runOnMainSync(()->{
                message.requestFocus();
                a.getWindow().getInsetsController().show(android.view.WindowInsets.Type.ime());
            });
            test.awaitUi(()->ui.ime,"keyboard before rotation");
            check(automation.setRotation(0),"rotate with IME");
            test.awaitUi(()->!ui.wide,"portrait with IME");
            checkFrame(a,ui,runner,"ime-rotation");
            test.runOnMainSync(a::hideKeyboard);
            test.awaitUi(()->!ui.ime,"hide after rotation");
            checkFrame(a,ui,runner,"ime-restored");
            check(automation.setRotation(1),"landscape before fullscreen");
            test.awaitUi(()->ui.wide,"wide again");
            test.runOnMainSync(()->a.full(true));
            checkFrame(a,ui,runner,"wide-full");
            test.runOnMainSync(runner::toggle);
            test.awaitUi(runner::paused,"pause");
            check(automation.setRotation(0),"portrait after pause");
            test.awaitUi(()->!ui.wide,"portrait");
            test.runOnMainSync(runner::toggle);
            test.awaitUi(()->!runner.paused(),"resume");
            checkFrame(a,ui,runner,"portrait-full");
            check(runner.runToken()==token,"run replaced");
            test.runOnMainSync(()->{a.full(false);runner.reset();});
            var cube=Project.sample(ctx,"ondevice/cube","Cube");
            test.runOnMainSync(()->{ui.console.setText("");runner.start(cube,"",out->{});});
            test.awaitUi(()->runner.running()||!runner.active(),"compile cube");
            check(runner.running(),ui.console.getText().toString());
            test.waitLog(ui,"vkQueuePresentKHR=0");
            var cubeToken=runner.runToken();
            check(automation.setRotation(1),"landscape cube");
            test.awaitUi(()->ui.wide,"wide cube");
            Thread.sleep(900);
            var target=sample(a,ui,runner);
            test.waitLog(ui,"size="+target.getInt("width")+"x"+target.getInt("height")+" presented");
            float x=target.getInt("left")+target.getInt("width")*.5f;
            float y=target.getInt("top")+target.getInt("height")*.5f;
            long time=android.os.SystemClock.uptimeMillis();
            test.inputEvent(time,0,new int[]{13},x,y);
            test.waitLog(ui,"touch down x=0.500 y=0.500");
            var first=test.screenCopy(a,false);
            test.inputEvent(time,2,new int[]{13},x+220,y+100);
            Thread.sleep(320);
            var second=test.screenCopy(a,false);
            check(first!=null&&second!=null&&!first.sameAs(second),"cube drag did not change image");
            first.recycle();second.recycle();
            test.inputEvent(time,1,new int[]{13},x+220,y+100);
            test.saveScreen(a,folder,"viewport-cube");
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_HOME);
            test.awaitUi(()->!a.foreground()&&runner.paused(),"background pause");
            ctx.startActivity(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            test.awaitUi(()->a.hasWindowFocus()&&a.foreground(),"return to editor");
            test.runOnMainSync(runner::toggle);
            test.awaitUi(()->!runner.paused(),"cube resume");
            Thread.sleep(550);
            test.runOnMainSync(()->check(runner.runToken()==cubeToken&&runner.running()&&runner.viewport().optBoolean("focused"),"cube lost on Home"));
            var resumed=test.screenCopy(a,false);
            check(resumed!=null,"missing resumed frame");
            resumed.recycle();
            check(automation.setRotation(0),"reset orientation");
            test.awaitUi(()->!ui.wide,"upright editor");
        }finally{
            test.runOnMainSync(()->{a.hideKeyboard();runner.reset();if(ui.full)a.full(false);a.finish();});
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE);
        }
    }
    private ArrayBlockingQueue<Boolean> play(DeviceRunner runner,JSONObject command)throws Exception{
        var parsed=StudioActions.parse(command.toString());
        var result=new ArrayBlockingQueue<Boolean>(1);
        test.runOnMainSync(()->runner.gesture(this,parsed,()->true,result::offer));
        return result;
    }
    private void verifyMotion(StudioUi ui,DeviceRunner runner)throws Exception{
        var view=ui.canvas.getChildAt(0);
        long t=android.os.SystemClock.uptimeMillis();
        test.runOnMainSync(()->{
            // Deliver two samples in a single MOVE and allow dragging past the edge.
            var event=android.view.MotionEvent.obtain(t,t,0,50,50,0);
            try{
                check(view.dispatchTouchEvent(event),"down");
                event.setAction(2);
                event.addBatch(t+1,-.10f*view.getWidth(),.14f*view.getHeight(),.6f,.1f,0);
                check(view.dispatchTouchEvent(event),"batched move");
            }finally{event.recycle();}
        });
        String log=test.waitLog(ui,"at -0.10 0.14 pressure0.6");
        check(log.split("event2 n1 id0 ",-1).length==3,"lost historical move");
        test.runOnMainSync(()->{
            // The FIFO must not drop an UP silently, even with a slow consumer.
            var move=android.view.MotionEvent.obtain(t,t,2,50,50,0);
            try{
                for(int i=1;i<=270;i++)move.addBatch(t+i,50,50,1,.1f,0);
                check(view.dispatchTouchEvent(move),"overflow");
            }finally{move.recycle();}
        });
        test.waitLog(ui,"event3 n0");
        test.runOnMainSync(()->{
            var up=android.view.MotionEvent.obtain(t,t+271,1,50,50,0);
            try{view.dispatchTouchEvent(up);}finally{up.recycle();}
            var pointer=new android.view.MotionEvent.PointerProperties();
            pointer.id=4;pointer.toolType=android.view.MotionEvent.TOOL_TYPE_MOUSE;
            var pos=new android.view.MotionEvent.PointerCoords();
            pos.x=10;pos.y=11;pos.setAxisValue(android.view.MotionEvent.AXIS_VSCROLL,-1);
            var scroll=android.view.MotionEvent.obtain(t,t+280,8,1,
                new android.view.MotionEvent.PointerProperties[]{pointer},new android.view.MotionEvent.PointerCoords[]{pos},
                0,0,1,1,0,0,android.view.InputDevice.SOURCE_MOUSE,0);
            try{
                check(view.dispatchGenericMotionEvent(scroll),"mouse scroll");
                scroll.setAction(android.view.MotionEvent.ACTION_HOVER_MOVE);
                check(view.dispatchGenericMotionEvent(scroll),"mouse hover");
            }finally{scroll.recycle();}
        });
        test.waitLog(ui,"event8 n1 id4 tool3");
        test.waitLog(ui,"event7 n1 id4 tool3");
        // Real pause terminates a held stream; a stale MOVE must not revive it.
        var held=play(runner,obj("action","tap","x",300,"y",300,"durationMs",3000));
        test.waitLog(ui,"at 0.30 0.30");
        test.runOnMainSync(runner::toggle);
        test.awaitUi(runner::paused,"input pause");
        test.runOnMainSync(runner::toggle);
        test.awaitUi(()->!runner.paused(),"input resume");
        check(Boolean.FALSE.equals(held.poll(2,TimeUnit.SECONDS)),"stale drag");
        test.waitLog(ui,"event3 n0",2);

        // A physical DOWN supersedes the synthetic stream. Late synthetic
        // moves and cancels must not affect this real pointer.
        long now=android.os.SystemClock.uptimeMillis();
        var pending=play(runner,obj("action","tap","x",400,"y",400,"x2",700,"y2",300,"durationMs",3000));
        test.waitLog(ui,"at 0.40 0.40");
        int[] origin=new int[2];
        test.runOnMainSync(()->view.getLocationOnScreen(origin));
        test.inputEvent(now,0,new int[]{8},origin[0]+100,origin[1]+100);
        test.waitLog(ui,"event0 n1 id8 tool1");
        check(Boolean.FALSE.equals(pending.poll(2,TimeUnit.SECONDS)),"stale synthetic cancel");
        check(Boolean.FALSE.equals(play(runner,obj("action","tap","x",0,"y",0)).poll(2,TimeUnit.SECONDS)),"overrode physical finger");
        test.inputEvent(now,1,new int[]{8},origin[0]+100,origin[1]+100);
        test.waitLog(ui,"event1 n1 id8 tool1");

        check(Boolean.TRUE.equals(play(runner,obj("action","tap","x",170,"y",780)).poll(2,TimeUnit.SECONDS)),"tap");
        test.waitLog(ui,"at 0.17 0.78 pressure0.0");
        test.waitLog(ui,"tap id=0 x=0.170");
        var pair=play(runner,obj("action","tap","x",200,"y",800,"endX",370,"endY",710,
            "x2",820,"y2",280,"endX2",630,"endY2",450,"durationMs",350));
        check(Boolean.TRUE.equals(pair.poll(2,TimeUnit.SECONDS)),"two finger drag");
        String pairLog=test.waitLog(ui,"at 0.37 0.71 pressure0.0");
        for(String part:List.of("event5 n2 id1 tool1","event2 n2 id0 tool1","event6 n2 id1 tool1",
                "at 0.63 0.45 pressure0.0","event1 n1 id0 tool1"))
            check(pairLog.contains(part),"missing "+part);
        var allowed=new java.util.concurrent.atomic.AtomicBoolean(true);
        var revoked=new ArrayBlockingQueue<Boolean>(1);
        test.runOnMainSync(()->runner.gesture(this,obj("x",530,"y",660,"durationMs",2000),allowed::get,revoked::offer));
        test.waitLog(ui,"at 0.53 0.66");
        allowed.set(false);
        check(Boolean.FALSE.equals(revoked.poll(2,TimeUnit.SECONDS)),"expired gesture");
        test.waitLog(ui,"event3 n1 id0 tool1");
    }
    private JSONObject sample(StudioActivity a,StudioUi ui,DeviceRunner runner){
        JSONObject[] sample={null};
        test.runOnMainSync(()->{
            sample[0]=a.status().optJSONObject("viewport");
            var state=new StudioActions(a,ui,runner,false).state(false);
            check(sample[0].toString().equals(state.optJSONObject("viewport").toString()),"state disagreement");
        });
        return sample[0];
    }
    private static boolean channel(int value,boolean lit,int high){
        return lit?value>=high-12:value<=12;
    }
    private JSONObject checkFrame(StudioActivity a,StudioUi ui,DeviceRunner runner,String tag)throws Exception{
        Thread.sleep(950);
        JSONObject v=sample(a,ui,runner);
        android.util.Log.i("Viewport",tag+" "+v);
        int w=v.getInt("viewWidth"),h=v.getInt("viewHeight"),x=v.getInt("left"),y=v.getInt("top");
        int width=v.getInt("width"),height=v.getInt("height"),generation=v.getInt("generation");
        check(w>0&&h>0&&Math.abs(w*height-h*width)<=Math.max(width,height),"aspect "+v);
        test.waitLog(ui,"view "+generation+" "+width+"x"+height+" rot"+v.getInt("rotation")+
            " ime"+(v.getBoolean("ime")?1:0)+" full"+(v.getBoolean("fullscreen")?1:0)+" dpi"+v.getInt("densityDpi")+
            " shown"+w+"x"+h+" bottom"+v.getJSONObject("imeInsets").getInt("bottom"));
        var display=test.getUiAutomation().takeScreenshot();
        var frame=test.screenCopy(a,false);
        try(var out=new java.io.FileOutputStream(new java.io.File(a.getCacheDir(),"viewport-"+tag+".png"))){
            display.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
            check(frame!=null&&frame.getWidth()==width&&frame.getHeight()==height,"PixelCopy "+tag);
            for(int i:new int[]{1,3})for(int j:new int[]{1,3}){
                int buffer=frame.getPixel(width*i/4,height*j/4);
                // A system immersive tutorial can cover the upper center and take focus.
                // Still verify all four quadrants on the producer and on the display.
                int screen=v.getBoolean("fullscreen")
                    ?display.getPixel(x+w*(i==1?1:9)/10,y+h*(j==1?4:7)/10)
                    :display.getPixel(x+w*i/4,y+h*j/4);
                // System UI dims the display while it owns focus. Producer pixels remain undimmed.
                int high=v.getBoolean("focused")?255:127;
                boolean rendered=android.graphics.Color.red(buffer)==(i==3?255:0)&&android.graphics.Color.green(buffer)==(j==3?255:0);
                boolean composed=channel(android.graphics.Color.red(screen),i==3,high)&&
                    channel(android.graphics.Color.green(screen),j==3,high);
                check(rendered&&composed,"orientation "+tag+" "+i+","+j+" buffer="+
                    Integer.toHexString(buffer)+" screen="+Integer.toHexString(screen));
            }
        }finally{display.recycle();if(frame!=null)frame.recycle();}
        if(!v.getBoolean("focused")||!sample(a,ui,runner).getBoolean("focused")){
            check(v.getBoolean("fullscreen"),"unexpected focus loss "+tag);
            android.util.Log.i("Viewport","No touch injected into unfocused window "+tag);
            unfocused++;
            return v;
        }
        long time=android.os.SystemClock.uptimeMillis();
        float px=x+w*.75f,py=y+h*.65f;
        test.inputEvent(time,0,new int[]{11},px,py);
        test.inputEvent(time,1,new int[]{11},px,py);
        test.waitLog(ui,"event0 n1 id11 tool1 g"+generation+" at 0.75 0.65 pressure1.0");
        return v;
    }
}
