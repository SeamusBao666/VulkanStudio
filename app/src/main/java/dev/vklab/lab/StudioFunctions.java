package dev.vklab.lab;

import android.app.AlertDialog;
import android.app.appfunctions.*;
import android.app.appsearch.GenericDocument;
import android.content.pm.SigningInfo;
import android.os.*;
import java.util.Set;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;
import static android.app.appfunctions.AppFunctionException.*;

/** Android 16 platform endpoint. No generic command forwarding or implicit grants. */
public final class StudioFunctions extends AppFunctionService {
    static final String PREFIX="dev.vklab.lab.StudioFunctions#",STATE=PREFIX+"state";
    static String guide(){
        return "Android AppFunctions · dev.vklab.lab\n标识前缀 "+PREFIX+
            "\nstate() · listFiles([offset]) · readFile(path,[offset]) · diagnostics([offset]) · edit(path,old,text)"+
            "\n参数为字符串，offset 为从 0 开始的 Long。edit 仅替换唯一匹配，每段最多 1200 字符。"+
            "返回 JSON 字符串。每次调用需 Studio 在前台并逐次确认，跨应用须获平台授权。";
    }
    private static final Set<String> FUNCTIONS=Set.of(STATE,PREFIX+"listFiles",PREFIX+"readFile",PREFIX+"diagnostics",PREFIX+"edit");
    private record Call(JSONObject action,String title,String detail){}
    private static String string(GenericDocument args,String key)throws Exception{
        if(!(args.getProperty(key) instanceof String[] values)||values.length!=1||values[0].length()>1200||
                values[0].codePoints().anyMatch(c->Character.getType(c)==Character.FORMAT))throw new IllegalArgumentException();
        return values[0];
    }
    private static Call parse(String id,GenericDocument args)throws Exception{
        JSONObject command;
        String detail,title;
        var names=new java.util.HashSet<>(args.getPropertyNames());
        String name=id.substring(PREFIX.length());
        switch(name){
            case "state" -> {
                command=obj("action","state");title="允许读取一次工程状态？";detail="工程名、文件名和运行状态，不含源码。";
            }
            case "listFiles" -> {
                command=obj("action","list");title="允许列出文件？";detail="当前工程的文件名和目录名。";
            }
            case "diagnostics" -> {
                command=obj("action","log","limit",1800);title="允许读取日志？";detail="最多 1800 字符，可能包含输入、诊断和部分源码。";
            }
            case "readFile","edit" -> {
                names.remove("path");
                String path=string(args,"path");
                if(!Project.deviceFileName(path)||Project.binaryFile(path))throw new IllegalArgumentException();
                if(name.equals("edit")){
                    String old=string(args,"old"),text=string(args,"text");
                    if(old.isEmpty())throw new IllegalArgumentException();
                    names.remove("old");names.remove("text");
                    command=obj("action","edit","path",path,"old",old,"text",text);
                    title="确认修改草稿？";
                    detail="仅替换唯一匹配，不保存或运行。\n\n文件  "+path+"\n\n原文\n"+old+"\n\n替换为\n"+(text.isEmpty()?"（删除原文）":text);
                }else{
                    command=obj("action","read","path",path,"limit",1800);
                    title="允许读取源码？";detail="文件  "+path+"，最多 1800 字符。";
                }
            }
            default -> throw new IllegalArgumentException();
        }
        if(names.remove("offset")){
            if(!(args.getProperty("offset") instanceof long[] values)||values.length!=1||values[0]<0||
                    values[0]>Integer.MAX_VALUE)throw new IllegalArgumentException();
            command.put("offset",values[0]);
            detail+="\n起始位置  "+values[0];
        }
        if(!names.isEmpty())throw new IllegalArgumentException();
        return new Call(StudioActions.parse(command.toString()),title,detail);
    }
    private static StudioActivity visible;
    private static AlertDialog pending;
    static void enter(StudioActivity a){visible=a;}
    static void leave(StudioActivity a){
        if(visible==a){
            visible=null;
            if(pending!=null)pending.cancel();
        }
    }
    @Override public void onExecuteFunction(ExecuteAppFunctionRequest request,String caller,SigningInfo signing,
            CancellationSignal cancel,OutcomeReceiver<ExecuteAppFunctionResponse,AppFunctionException> reply){
        new Handler(Looper.getMainLooper()).post(()->{
            if(cancel.isCanceled()){reply.onError(new AppFunctionException(ERROR_CANCELLED,"已取消"));return;}
            if(!FUNCTIONS.contains(request.getFunctionIdentifier())||!getPackageName().equals(request.getTargetPackageName())){
                reply.onError(new AppFunctionException(ERROR_FUNCTION_NOT_FOUND,"未知操作"));return;
            }
            Call call;
            try{call=parse(request.getFunctionIdentifier(),request.getParameters());}
            catch(Exception invalid){reply.onError(new AppFunctionException(ERROR_INVALID_ARGUMENT,"参数无效"));return;}
            StudioActivity a=visible;
            if(a==null||pending!=null||!a.acceptsFunction()){
                reply.onError(new AppFunctionException(ERROR_DENIED,"请回到 Studio 前台"));return;
            }
            Handler main=new Handler(Looper.getMainLooper());
            Project approved=a.current().copy();
            AlertDialog dialog=new AlertDialog.Builder(a).setTitle(call.title())
                .setMessage("调用方  "+caller+"\n当前工程  "+approved.name+"\n\n"+call.detail())
                .setNegativeButton("拒绝",(d,i)->d.cancel())
                .setPositiveButton("允许一次",(d,i)->{
                    if(pending!=d)return;
                    pending=null;
                    if(cancel.isCanceled()){reply.onError(new AppFunctionException(ERROR_CANCELLED,"已取消"));return;}
                    try{
                        var result=new GenericDocument.Builder<>("","","studioState")
                            .setPropertyString(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE,a.functionCall(call.action(),approved).toString()).build();
                        reply.onResult(new ExecuteAppFunctionResponse(result));
                    }catch(Exception denied){reply.onError(new AppFunctionException(ERROR_DENIED,"当前不可用"));}
                }).setOnCancelListener(d->{
                    if(pending!=d)return;
                    pending=null;
                    reply.onError(new AppFunctionException(cancel.isCanceled()?ERROR_CANCELLED:ERROR_DENIED,"已取消"));
                }).create();
            pending=dialog;
            Runnable timeout=dialog::cancel;
            dialog.setOnDismissListener(d->{main.removeCallbacks(timeout);cancel.setOnCancelListener(null);});
            dialog.show();
            main.postDelayed(timeout,20_000);
            cancel.setOnCancelListener(()->main.post(timeout));
        });
    }
}
