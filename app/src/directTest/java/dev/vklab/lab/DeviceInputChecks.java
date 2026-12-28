package dev.vklab.lab;

import android.app.Presentation;
import android.content.*;
import android.graphics.*;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;
import java.util.concurrent.atomic.AtomicBoolean;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/**
 * Signed test APK on an empty AVD only. Android instrumentation supplies the transport,
 * never wireless debugging. Only two fixed test actions on a private test window.
 */
final class DeviceInputChecks implements DeviceControlBackend,ProviderChecks.Reply {
    private static final Swipe SWIPE=new Swipe(360,408,360,144,420);
    private static final Text TEXT=new Text("Hi42");
    private final PrivateScreen screen=new PrivateScreen();
    private final StudioAiChecks test;
    private final StudioActivity activity;
    private final AtomicBoolean live=new AtomicBoolean(true);
    private Presentation presentation;
    private EditText field;
    private ScrollView scroll;
    private int id,turn,sent;
    private volatile int moved;
    private volatile boolean exactText;
    private Bitmap last;

    private DeviceInputChecks(StudioAiChecks test,StudioActivity activity){
        this.test=test;
        this.activity=activity;
    }

    static String run(StudioAiChecks test)throws Exception{
        Context ctx=test.getTargetContext();
        check("x86_64".equals(Build.SUPPORTED_ABIS[0])&&Build.MODEL.startsWith("sdk_gphone")
            &&java.util.Set.of("dev.vklab.lab","dev.vklab.lab.review.dec28").contains(ctx.getPackageName()),"dedicated phone AVD required");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor");
        check(!a.operator.devices.open()&&!a.operator.active()&&a.approvalMode()==Approval.MANUAL,"active session");
        try(var probe=new DeviceInputChecks(test,a)){
            probe.open();
            DeviceChecks.exercise(a,new DeviceExecutor(probe),probe,(actions,answer)->
                check(probe.turn==6&&probe.sent==2&&answer.contains("离线完成"),"missing tool result"));
            return "PASS · AVD instrumentation, private display "+probe.id+", scrollY="+probe.moved+
                ", field=Hi42, three actual images, synthetic Koog replies, no wireless ADB";
        }finally{test.runOnMainSync(a::finish);}
    }
    private void open()throws Exception{
        screen.open(activity,()->live.set(false));
        id=screen.id();
        check(id>0,"private display");
        test.runOnMainSync(()->{
            var display=activity.getSystemService(DisplayManager.class).getDisplay(id);
            presentation=new Presentation(activity,display);
            Context c=presentation.getContext();
            var layout=new LinearLayout(c){
                @Override protected void dispatchDraw(Canvas canvas){
                    super.dispatchDraw(canvas);
                    if(live.get())postInvalidateOnAnimation(); // Keep the static sample presenting.
                }
            };
            layout.setOrientation(LinearLayout.VERTICAL);
            field=new EditText(c);
            field.setHint("Input test");
            field.setTextSize(30);
            field.setSingleLine();
            field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            field.setShowSoftInputOnFocus(false);
            field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            field.setCursorVisible(false);
            field.setBackgroundColor(Color.WHITE);
            field.setTextColor(Color.BLACK);
            field.setHintTextColor(Color.GRAY);
            field.setPadding(40,0,0,0);
            layout.addView(field,-1,96);
            scroll=new ScrollView(c);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            scroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->moved=y);
            var content=new LinearLayout(c);
            content.setOrientation(LinearLayout.VERTICAL);
            for(int i=0;i<3;i++){
                var label=new TextView(c);
                label.setText("Row "+(i+1));
                label.setGravity(Gravity.CENTER);
                label.setTextSize(38);
                label.setTextColor(Color.WHITE);
                label.setBackgroundColor(new int[]{0xff2257ce,0xff08765e,0xff563591}[i]);
                content.addView(label,-1,320);
            }
            scroll.addView(content);
            layout.addView(scroll,-1,-1);
            presentation.setContentView(layout);
            presentation.show();
            field.requestFocus();
        });
        test.awaitUi(()->presentation.isShowing()&&field.isShown()&&scroll.getHeight()>0,"test window");
        // Wait for actual composed private frames before attempting the focus contact.
        screen.stable();
        Thread.sleep(300);
        if(!focused()){
            inject(null,false);
            inject(null,true);
        }
        for(int i=0;i<30&&!focused();i++)Thread.sleep(100);
        check(focused(),"private field focus");
        test.checkpoint("Private window owns focus on display "+id);
    }
    private boolean focused(){
        var result=new AtomicBoolean();
        test.runOnMainSync(()->result.set(presentation.isShowing()&&presentation.getDisplay().getDisplayId()==id
            &&field.hasWindowFocus()&&field.isFocused()));
        return result.get();
    }
    @Override public boolean alive(){return live.get()&&activity.foreground()&&id>0&&screen.id()==id;}
    @Override public void close(){
        live.set(false);
        if(presentation!=null)test.runOnMainSync(presentation::dismiss);
        presentation=null;
        screen.close();
    }
    @Override public Bitmap view()throws Exception{
        check(alive(),"lost display");
        return screen.stable();
    }
    private void inject(Input action,boolean cancel)throws Exception{
        check(alive()&&presentation.isShowing()&&presentation.getDisplay().getDisplayId()==id,"wrong display");
        String command;
        if(action==null)command=AdbPolicy.focusGesture(id,cancel);
        else{
            check(focused(),"wrong focus");
            check(sent==0&&SWIPE.equals(action)||sent==1&&TEXT.equals(action),"unexpected input");
            command=AdbPolicy.command(id,action);
            sent++;
        }
        check(command.startsWith("shell:/system/bin/input -d "+id+" "),"destination");
        try(var result=new ParcelFileDescriptor.AutoCloseInputStream(
                test.getUiAutomation().executeShellCommand(command.substring("shell:".length())))){
            check(result.read()==-1,"Android rejected test input");
        }
    }
    @Override public void send(Input action,Bitmap expected)throws Exception{
        check(expected.sameAs(view()),"stale test image");
        inject(action,false);
        if(action instanceof Swipe){
            Thread.sleep(1000); // Wait for the actual ScrollView fling to settle.
            check(moved>0,"swipe did not move ScrollView");
        }else{
            // The input process may finish before the view has consumed all key events.
            for(int i=0;i<20;i++){
                test.runOnMainSync(()->exactText=TEXT.value().contentEquals(field.getText()));
                if(exactText)break;
                Thread.sleep(50);
            }
            check(exactText,"text mismatch");
        }
    }
    @Override public boolean deviceTools(){return true;}
    @Override public String respond(JSONObject result,Bitmap frame)throws Exception{
        int n=turn++;
        if(n==0)return obj("action","device_view").toString();
        if(n==2||n==4){
            check(result.getBoolean("dispatched")&&!result.getBoolean("effectVerified"),"unverified input");
            return obj("action","device_view").toString();
        }
        check(frame!=null&&frame.getWidth()==WIDTH&&frame.getHeight()==HEIGHT,"size");
        try(var out=activity.openFileOutput("input-proof-"+n+".png",Context.MODE_PRIVATE)){
            check(frame.compress(Bitmap.CompressFormat.PNG,100,out),"proof");
        }
        if(last!=null)check(!last.sameAs(frame),"no visible effect");
        if(n==3)check(last.getPixel(40,220)!=frame.getPixel(40,220),"row pixels unchanged");
        if(n==5)check(!Bitmap.createBitmap(last,0,0,WIDTH,96).sameAs(
            Bitmap.createBitmap(frame,0,0,WIDTH,96)),"field pixels unchanged");
        last=frame;
        String ref=result.getString("deviceFrame");
        return switch(n){
            case 1 -> obj("action","device_swipe","deviceFrame",ref,"x",500,"y",850,
                "endX",500,"endY",300,"durationMs",420).toString();
            case 3 -> obj("action","device_text","deviceFrame",ref,"text","Hi42").toString();
            case 5 -> ProviderContract.DONE;
            default -> throw new AssertionError("extra call");
        };
    }
}
