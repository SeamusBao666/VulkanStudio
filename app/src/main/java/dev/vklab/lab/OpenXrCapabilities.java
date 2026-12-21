package dev.vklab.lab;

import android.content.Context;
import android.content.pm.PackageManager;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.*;

/** Discovery, the loader's report and Android grants answer different questions. */
final class OpenXrCapabilities {
    private static native String probe(Context application,StudioActivity activity);

    private static String permission(Context context,String name){
        try{
            context.getPackageManager().getPermissionInfo(name,0);
        }catch(PackageManager.NameNotFoundException e){return "未注册";}
        return context.checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED?"已授权":"未授权";
    }
    static synchronized JSONObject query(StudioActivity a){
        JSONArray sections=new JSONArray();
        try{
            boolean found=XrRunActivity.available(a);
            sections.put(obj("title","OpenXR 设备检测","columns",new JSONArray(),
                "rows",new JSONArray().put(new JSONArray().put("系统运行时入口").put(found?"已检测到":"未检测到")),
                "note",found?"系统入口可见，实际支持以运行时查询为准。":
                    "可在这里开发 OpenXR 工程。打开「示例 → 星环立方体」，点「运行」查看平面预览。"));
            System.loadLibrary("studio");
            var result=decode(probe(a.getApplicationContext(),a));
            var nativeSections=result.optJSONArray("sections");
            if(nativeSections==null)throw new IllegalStateException(result.optString("error","无法查询运行时"));
            for(int i=0;i<nativeSections.length();i++)sections.put(nativeSections.opt(i));
            var grants=new JSONArray();
            grants.put(new JSONArray().put("Android 手部追踪").put(permission(a,"android.permission.HAND_TRACKING")));
            grants.put(new JSONArray().put("PICO 手部追踪").put(permission(a,"com.picovr.permission.HAND_TRACKING")));
            sections.put(obj("title","应用权限","columns",new JSONArray(),"rows",grants,
                "note","这里只读取系统权限状态。未注册表示系统未提供该权限名称。"));
        }catch(RuntimeException|LinkageError e){
            sections.put(obj("title","查询未完成","columns",new JSONArray(),
                "rows",new JSONArray().put(new JSONArray().put("OpenXR").put("未检测")),"note",e.toString()));
        }
        return obj("sections",sections);
    }
}
