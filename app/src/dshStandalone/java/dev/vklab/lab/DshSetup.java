package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Context;
import java.lang.ref.WeakReference;

/** User-selected standalone SDK. No implicit downloads, setup commands or sign-in. */
final class DshSetup {
    private DshSetup(){}
    private static WeakReference<AlertDialog> visible=new WeakReference<>(null);
    static boolean firstUse(StudioActivity a){return DshPeer.firstUse(a);}
    static void activate(StudioActivity a){DshPeer.open(a);}
    static void resume(StudioActivity a){}
    private static boolean idle(StudioActivity a){
        return BuildConfig.CLI_RUNTIME&&!BuildConfig.PLAY&&!a.isFinishing()&&!a.isDestroyed()&&
            a.foreground()&&!a.controls.clicking()&&!a.operator.active()&&ApiVendor.selected!=null;
    }
    static boolean ready(StudioActivity a){
        if(!idle(a))return false;
        var peer=DshPeer.inspect(a);
        return peer!=null&&peer.supports(ApiVendor.selected)&&!DshPeer.firstUse(a);
    }
    static void show(StudioActivity a){standalone(a,false);}
    private static void standalone(StudioActivity a,boolean recover){
        if(!idle(a))return;
        var peer=DshPeer.inspect(a);
        var dialog=new AlertDialog.Builder(a).setTitle("DeepSeek Harness · 本机组件");
        if(peer==null){
            dialog.setMessage(R.string.dsh_component_required)
                .setPositiveButton(R.string.manage_components,(d,w)->a.components.show())
                .setNegativeButton(android.R.string.cancel,null);
        }else if(!peer.supports(ApiVendor.selected)){
            dialog.setMessage(R.string.dsh_other_account)
                .setPositiveButton(R.string.manage_components,(d,w)->a.components.show())
                .setNegativeButton(android.R.string.cancel,null);
        }else{
            boolean first=DshPeer.firstUse(a);
            String usage=ApiVendor.selected.title+" API · 仅文本和工程工具。每次发送启动独立会话，长回复、思考和纠正请求可能增加 API 费用。";
            if(first||recover){
                dialog.setMessage((recover?"系统未能启动 DSH 服务。":"首次使用或系统停止组件后，需要先打开一次。")+
                    "打开后自动返回，草稿保留。请核对后再点发送。\n\n"+usage)
                    .setPositiveButton(first?"首次打开组件":"重新打开组件",(d,w)->DshPeer.open(a))
                    .setNegativeButton("取消",null);
            }else{
                dialog.setMessage("已核验独立组件。若升级后启动失败，请重新打开组件，再回到编辑器发送。\n\n"+usage)
                    .setPositiveButton("确定",null)
                    .setNeutralButton("重新打开组件",(d,w)->DshPeer.open(a));
            }
        }
        var window=StudioUi.privateDialog(dialog);
        visible=new WeakReference<>(window);
        window.show();
        a.controls.protect(window.getWindow().getDecorView());
    }
    static AgentDriver open(Context context){
        if(!(context instanceof StudioActivity editor)||!ready(editor))throw new IllegalStateException();
        try{return new DshDriver(new DshPeer(editor));}
        catch(RuntimeException blocked){
            standalone(editor,true);
            throw blocked;
        }
    }
}
