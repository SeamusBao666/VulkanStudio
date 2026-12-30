package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.os.*;
import android.widget.*;
import java.util.Base64;
import static dev.vklab.lab.StudioAiChecks.*;

/** Actual app-rendered pixels only. No network, instrumentation never clicks Send. */
final class FeedbackFrameChecks {
    static void run(StudioAiChecks test,Bundle out)throws Exception{
        var ctx=test.getTargetContext();
        check("dev.vklab.lab.feedback".equals(ctx.getPackageName())&&"x86_64".equals(Build.SUPPORTED_ABIS[0])
            &&!new ChatGptAuth(ctx).signedIn(),"disposable feedback AVD required");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(a::foreground,"editor");
        Project original=a.current().copy();
        var triangle=Project.sample(a,"ondevice/triangle","Feedback"+Long.toHexString(SystemClock.elapsedRealtimeNanos())).check();
        check(!a.getFileStreamPath(triangle.key()).exists(),"fixture collision");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        try{
            test.runOnMainSync(()->{a.loadDraft(triangle);a.runCurrent();});
            test.awaitUi(()->runner.hasFrame()&&a.previewRun()!=null,"rendering sample");
            Thread.sleep(1200);
            test.runOnMainSync(()->a.deviceUi().bridge.performClick());
            test.awaitUi(()->a.controls.focusedWindow()!=null&&!a.hasWindowFocus(),"overflow");
            test.runOnMainSync(()->{
                ListView list=a.controls.focusedWindow().findViewById(android.R.id.list);
                if(list==null)list=find(a.controls.focusedWindow());
                check(list!=null,"menu list");
                int i=list.getCount()-1;
                check(a.getString(R.string.feedback_title).equals(list.getItemAtPosition(i)),"feedback row");
                list.performItemClick(list.getChildAt(i-list.getFirstVisiblePosition()),i,list.getItemIdAtPosition(i));
            });
            Thread.sleep(450);
            var panel=(FeedbackPanel)field(a,"feedback");
            var dialog=(AlertDialog)field(panel,"dialog");
            var description=(EditText)field(panel,"description");
            var frame=(CheckBox)field(panel,"frame");
            test.runOnMainSync(()->{
                check(!frame.isChecked(),"image not optional");
                description.setText("Synthetic triangle render");
                frame.performClick();
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            test.awaitUi(()->dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isShown(),"image preview");
            var data=(byte[])field(panel,"body");
            check(data!=null&&data.length<FeedbackClient.MAX_BYTES,"empty preview");
            var json=new org.json.JSONObject(new String(data,java.nio.charset.StandardCharsets.UTF_8));
            check(json.length()==6&&json.getString("nonce").matches("[0-9a-f]{32}")
                &&"feedback".equals(json.getString("kind"))&&json.getString("steps").isEmpty(),"unexpected frame report");
            byte[] png=Base64.getDecoder().decode(json.getString("frame"));
            var bitmap=BitmapFactory.decodeByteArray(png,0,png.length);
            int w=bitmap.getWidth(),h=bitmap.getHeight();
            int center=bitmap.getPixel(w/2,h/2),corner=bitmap.getPixel(2,2);
            check(w<=768&&h<=768&&center!=corner&&png.length<=384*1024,"frame pixels");
            bitmap.recycle();
            // Synthetic fixture for the local Worker round trip, never a production facility.
            if(data.length<=100000)out.putString("fixture",Base64.getEncoder().encodeToString(data));
            test.runOnMainSync(()->{
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                frame.performClick();
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            check(!new org.json.JSONObject(new String((byte[])field(panel,"body"),
                java.nio.charset.StandardCharsets.UTF_8)).has("frame"),"removed image survived");
            out.putString("render","PASS "+w+"x"+h+" "+Integer.toHexString(center)+"/"+Integer.toHexString(corner)
                +" PNG="+png.length+" bytes, removed after edit");
        }finally{
            test.runOnMainSync(()->{
                a.stop();a.loadDraft(original);a.persist();a.finish();
            });
        }
    }
    private static ListView find(android.view.View v){
        if(v instanceof ListView list)return list;
        if(v instanceof android.view.ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            var child=find(group.getChildAt(i));
            if(child!=null)return child;
        }
        return null;
    }
}
