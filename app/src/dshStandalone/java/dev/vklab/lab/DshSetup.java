package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Context;
import java.lang.ref.WeakReference;

/** User-selected standalone SDK. No implicit downloads, setup commands or sign-in. */
final class DshSetup {
    private DshSetup(){}
    private static WeakReference<AlertDialog> visible=new WeakReference<>(null);
    static boolean firstUse(StudioActivity a){return DshPeer.firstUse(a);}
    static AutoCloseable probe(StudioActivity a)throws Exception{
        return DshPeer.connect(a,DshPeer.inspect(a),()->!a.isFinishing()&&!a.isDestroyed());
    }
    static void resume(StudioActivity a){}
    private static boolean idle(StudioActivity a){
        return BuildConfig.CLI_RUNTIME&&!BuildConfig.PLAY&&!a.isFinishing()&&!a.isDestroyed()&&
            a.foreground()&&!a.controls.clicking()&&!a.operator.active()&&ApiVendor.selected!=null;
    }
    static boolean ready(StudioActivity a){
        if(!idle(a))return false;
        var peer=DshPeer.inspect(a);
        return peer!=null&&peer.supports(ApiVendor.selected);
    }
    static void show(StudioActivity a){
        if(!idle(a))return;
        var peer=DshPeer.inspect(a);
        if(peer==null||!peer.supports(ApiVendor.selected))
            visible=new WeakReference<>(a.components.required("dsh",
                peer==null?R.string.dsh_component_required:R.string.dsh_other_account));
    }
    static AgentDriver open(Context context){
        if(!(context instanceof StudioActivity editor)||!ready(editor))throw new IllegalStateException();
        return new DshDriver(new DshPeer(editor));
    }
}
