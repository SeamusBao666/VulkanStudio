package dev.vklab.lab;

import android.app.Dialog;
import android.view.View;
import android.widget.EditText;
import java.util.List;
import static dev.vklab.lab.StudioAiChecks.*;
import static dev.vklab.lab.CaptureChecks.protectedWindow;

/** CaptureChecks' disposable AVD only. Local blank document, no network or saved page. */
final class WebCaptureChecks {
    private static Dialog sheet(WebDock dock){
        try{return (Dialog)field(dock,"sheet");}
        catch(Exception error){throw new AssertionError(error);}
    }
    static void run(StudioAiChecks test,StudioActivity a)throws Exception{
        var dock=(WebDock)a.operator.browser.pages;
        check(((List<?>)field(dock,"tabs")).isEmpty(),"requires unused browser");
        check(!PersonalWindow.privateUrl("https://studio.invalid/help")&&
            PersonalWindow.privateUrl("https://studio.invalid/#access_token=fixture")&&
            PersonalWindow.privateUrl("https://studio.invalid/%6cogin"),"URL signals");
        test.runOnMainSync(()->{
            try{dock.blank();}catch(java.io.IOException err){throw new AssertionError(err);}
        });
        var shell=(Dialog)field(dock,"shell");
        var tab=(PersonalWindow)field(dock,"active");
        var address=(EditText)field(dock,"address");
        var fold=(View)field(dock,"fold");
        var close=(View)field(dock,"end");
        try{
            test.awaitUi(()->tab.progress==100&&tab.view.isShown()&&shell.getWindow().getDecorView().hasWindowFocus(),"local blank tab");
            test.runOnMainSync(()->{
                check(!protectedWindow(shell.getWindow()),"ordinary browser locked");
                check(address.requestFocus()&&protectedWindow(shell.getWindow()),"address focus");
                address.setText("https://studio.invalid/?code=fixture");
                tab.view.requestFocus();
                check(!address.hasFocus()&&tab.address.contentEquals(address.getText()),"blur retained query");
                check(address.requestFocus(),"refocus");
            });
            test.waitForUiFrame();
            test.runOnMainSync(()->{
                check(protectedWindow(shell.getWindow())&&!protectedWindow(a.getWindow()),"late clear or Activity lock");
                tab.view.requestFocus();
            });
            test.awaitUi(()->!protectedWindow(shell.getWindow()),"blurred browser released");
            test.runOnMainSync(()->tab.view.evaluateJavascript("window.prompt('Fixture','')",null));
            test.awaitUi(()->sheet(dock)!=null&&sheet(dock).isShowing(),"page prompt");
            test.runOnMainSync(()->{
                check(protectedWindow(sheet(dock).getWindow())&&!protectedWindow(shell.getWindow()),"prompt window scope");
                sheet(dock).cancel();
            });
            test.awaitUi(()->sheet(dock)==null,"dismiss page prompt");
            test.runOnMainSync(()->{
                tab.sensitive=true;dock.changed(tab);
                check(protectedWindow(shell.getWindow()),"sensitive browser unlocked");
                check(fold.performClick(),"fold");
            });
            test.awaitUi(()->!tab.view.isShown()&&!protectedWindow(shell.getWindow()),"folded browser released");
            test.runOnMainSync(()->check(fold.performClick()&&protectedWindow(shell.getWindow())&&
                !protectedWindow(a.getWindow()),"restore protected before drawing"));
        }finally{test.runOnMainSync(close::performClick);}
        test.awaitUi(a::hasWindowFocus,"closed browser");
    }
}
