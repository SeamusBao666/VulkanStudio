package dev.vklab.lab;

import org.json.JSONArray;
import org.json.JSONObject;

/** Copy only this workspace's output and relevant diagnostics, never session credentials or logcat. */
final class DebugLog {
    static String format(Project p,String compiler,String runId,JSONObject r,String visible){
        StringBuilder out=new StringBuilder("VicoFun ").append(BuildConfig.VERSION_NAME).append("  ·  ").append(p.name).append("  ·  ").append(p.mode).append('\n');
        if(compiler!=null)out.append(compiler).append('\n');
        if(!runId.isEmpty()&&!runId.equals(p.id()))
            out.append("注意，运行后代码已修改，行列号对应上次运行时的源码。\n");
        if(r!=null){
            out.append(r.optString("status"));
            for(String k:new String[]{"compileMs","runMs","exitCode"})
                if(!r.isNull(k))out.append("  ").append(k).append('=').append(r.opt(k));
            JSONObject driver=r.optJSONObject("driver");
            if(driver!=null&&driver.has("vkResult"))out.append("  VkResult=").append(driver.opt("vkResult"));
            out.append('\n');
            JSONArray ds=r.optJSONArray("diagnostics");
            if(ds!=null&&ds.length()>0)out.append("\n[诊断]\n");
            for(int i=0;ds!=null&&i<ds.length();i++){
                JSONObject d=ds.optJSONObject(i);
                if(d==null)continue;
                out.append(d.optString("file",Project.ENTRY));
                if(d.optInt("line")>0)out.append(':').append(d.optInt("line"));
                if(d.optInt("column")>0)out.append(':').append(d.optInt("column"));
                out.append("  ").append(d.optString("message")).append('\n');
            }
            String clang=r.optString("compilerStderr",r.optString("stderr",""));
            if(!clang.isBlank()&&!visible.contains(clang))out.append("\n[Clang]\n").append(clang.stripTrailing()).append('\n');
        }
        if(!visible.isBlank())out.append("\n[控制台]\n").append(visible.stripTrailing()).append('\n');
        return out.toString();
    }
}
