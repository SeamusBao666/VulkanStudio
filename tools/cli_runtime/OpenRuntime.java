package dev.vklab.lab;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.*;
import android.view.Gravity;
import android.widget.TextView;

/** A foreground handoff works on devices which block third-party service cold starts. */
public final class OpenRuntime extends Activity {
    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);
        if(!RuntimePackage.HOST.equals(getCallingPackage())
            ||getPackageManager().checkSignatures(RuntimePackage.HOST,getPackageName())!=PackageManager.SIGNATURE_MATCH){
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        var view=new TextView(this);
        view.setTextSize(21);
        view.setGravity(Gravity.CENTER);
        view.setText("VicoFun · 正在连接本机 Codex");
        setContentView(view);
        view.postDelayed(()->{
            if(isFinishing()||isDestroyed())return;
            var extras=new Bundle();
            extras.putBinder("endpoint",new RuntimeEndpoint(getApplicationContext(),
                    saved==null&&getIntent().getBooleanExtra("stopped",false)));
            setResult(RESULT_OK,new Intent().putExtras(extras));
            finish();
        },300);
    }
}
