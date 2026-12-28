package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.view.Window;
import android.view.WindowManager;
import java.util.*;
import static dev.vklab.lab.StudioAiChecks.*;

/** Disposable AVD only. Exercise the real feed callbacks without a provider, pairing or execution grant. */
final class CaptureChecks {
    static boolean protectedWindow(Window window){
        return (window.getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0;
    }
    static void run(StudioAiChecks test,Context ctx)throws Exception{
        check(android.os.Build.MODEL.contains("sdk_gphone"),"phone AVD only");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var assistant=(Assistant)field(a,"assistant");
        var panel=(OperatorPanel)field(a.operator,"panel");
        var feed=assistant.codex;
        var old=new Project[1];
        var demo=new Project("Capture "+UUID.randomUUID().toString().substring(0,8),"cpp",
            Map.of("main.cpp","int main(){return 0;}\n")).check();
        try{
            test.awaitUi(a::hasWindowFocus,"activity");
            check(!assistant.connected()&&!a.operator.active()&&!assistant.busy(),"idle fixture");
            test.runOnMainSync(()->{
                old[0]=a.current().copy();
                a.loadDraft(demo);
            });
            test.uiScreen("capture-code");
            check(!protectedWindow(a.getWindow()),"editor locked");
            test.runOnMainSync(()->{
                a.ai();
                feed.started("Summarize this C++ project.",List.of());
                feed.tool("demo","read_file",AgentDriver.Phase.STARTED);
                feed.running("Agent · reading main.cpp");
            });
            test.uiScreen("capture-agent");
            check(!protectedWindow(a.getWindow()),"Agent locked");
            test.runOnMainSync(()->{
                feed.tool("demo","read_file",AgentDriver.Phase.COMPLETED);
                feed.partial("This project has a single entry point.");
            });
            test.uiScreen("capture-reply");
            test.runOnMainSync(()->panel.authorize(false,"Synthetic private prompt",Approval.MANUAL,null,
                ignored->{throw new AssertionError("unexpected authorization");}));
            var dialog=(AlertDialog)field(panel,"dialog");
            test.awaitUi(()->dialog.isShowing()&&dialog.getWindow().getDecorView().hasWindowFocus(),"grant");
            check(protectedWindow(dialog.getWindow())&&!protectedWindow(a.getWindow()),"window scope");
            test.uiScreen("capture-private");
            test.runOnMainSync(dialog::cancel);
            test.awaitUi(a::hasWindowFocus,"dismiss");
            check(!protectedWindow(a.getWindow())&&!a.operator.active(),"editor remains unlocked");
            test.runOnMainSync(()->feed.reply("main.cpp returns 0."));
            test.uiScreen("capture-resumed");
        }finally{
            test.runOnMainSync(()->{
                if(old[0]!=null){a.loadDraft(old[0]);a.persist();}
                a.finish();
            });
        }
    }
}
