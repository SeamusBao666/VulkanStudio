package dev.vklab.lab;

import java.util.regex.Pattern;
import org.json.JSONObject;

/** Main-thread, display-only projection of a validated action and its receipt.
 * Never serialize into a response, history, prompt, notification or provider trace. */
record ToolSummary(String label,String outcome) {
    private static final Pattern OBJECT=Pattern.compile("[\\p{L}\\p{N}_.-]+(?:/[\\p{L}\\p{N}_.-]+)*/?");
    private static final Pattern PRIVATE=Pattern.compile(
        "(?i)password|passwd|secret|token|credential|bearer|api[_.-]?key|private[_.-]?key|cookie|authorization|"+
        "密钥|密码|口令|(^|[./_-])(key|pwd|auth|env|pem|keystore|jks|p12|pfx|id_rsa|id_ed25519)([./_-]|$)|"+
        "(^|[./_-])sk-|gh[pousr]_|github_pat_|AIza|eyJ[A-Za-z0-9_-]{8}|[A-Za-z0-9]{32}|[0-9]{10}");
    private static String object(JSONObject source,String key){
        return source.opt(key) instanceof String value?object(value):"";
    }
    static String object(String value){
        if(value.isEmpty())return "";
        if(value.length()>200||value.contains("..")||!OBJECT.matcher(value).matches()||PRIVATE.matcher(value).find())
            return "已隐藏";
        if(value.length()<=52)return value;
        int start=value.length()-49;
        return "…"+value.substring(Character.isLowSurrogate(value.charAt(start))?start+1:start);
    }
    private static String part(String value){return value.isEmpty()?"":" · "+value;}
    static String label(JSONObject command){
        String op=command.optString("action");
        if(!StudioActionSchema.available(op,false)&&!StudioActionSchema.available(op,true)&&!StudioActionSchema.browsing(op))
            return "工具";
        String label=StudioActionSchema.label(op);
        String path=object(command,"path");
        if(op.equals("samples")&&command.has("sample"))label=path.isEmpty()?"列出示例文件":"读取示例源码";
        if(op.equals("sample")||op.equals("samples"))label+=part(object(command,"sample"));
        if(op.equals("find")&&path.isEmpty())path="当前工程";
        if(op.equals("sdk_search")&&path.isEmpty())path="SDK";
        if(op.equals("terminal_grep")&&path.isEmpty())path="当前目录";
        if(op.equals("skill_read")||op.equals("new")||op.equals("open")||op.equals("save")||
                op.equals("rename_project")||op.equals("delete_saved")||op.equals("git_switch")||
                op.equals("git_create_branch")||op.equals("library_import")||op.equals("library_remove"))
            label+=part(object(command,"name"));
        label+=part(path);
        if(op.equals("move")||op.equals("rename_project")||op.equals("terminal_diff"))
            label+=" → "+object(command,"to");
        if(command.opt("line") instanceof Number line)label+=" · 第 "+line.intValue()+" 行";
        else if(command.opt("offset") instanceof Number offset&&offset.intValue()>0)label+=" · 偏移 "+offset.intValue();
        if(op.equals("edit")||op.equals("write")){
            String before=op.equals("edit")?command.optString("old").length()+" → ":"";
            label+=" · "+before+command.optString("text").length()+" 字符";
            if(command.has("then"))label+=" · 试跑";
        }
        return label;
    }

    static String outcome(String op,JSONObject result){
        if(result.has("error"))return "调用失败";
        if(op.equals("log")&&result.has("eof")&&result.opt("log") instanceof String log)
            return log.length()+" 字符"+(result.optBoolean("eof")?" · 已读至末尾":" · 可续读");
        if(op.equals("run")||op.equals("play")||op.equals("build")||op.equals("execution_status")||
                op.equals("log")&&result.has("report"))return execution(op,result);
        if("error".equals(result.opt("status")))return "调用失败";
        if(result.optBoolean("pending"))return "等待生效";
        if(result.optBoolean("dispatched"))return "已派发";
        if(result.opt("sent") instanceof Boolean sent)return sent?"已发送":"未发送";
        if("superseded".equals(result.opt("status")))return "操作已过期";
        if("browser_closed".equals(result.opt("status")))return "网页已关闭";
        if(result.optBoolean("draftRestored"))return "已恢复草稿";
        if(op.equals("find")||op.equals("sdk_search")){
            var hits=result.optJSONArray("matches");
            if(hits!=null){
                String found=(result.has("next")?"本页 ":"")+hits.length()+" 处匹配";
                var first=hits.optJSONObject(0);
                if(first!=null&&first.opt("line") instanceof Number line)
                    found+=part(object(first,"path"))+" 第 "+line.intValue()+" 行";
                return found;
            }
        }
        if(op.startsWith("terminal_")&&result.opt("rows") instanceof Number rows){
            String count=rows.intValue()+" 行";
            return result.opt("exitCode") instanceof Number code?count+" · 退出码 "+code.intValue():count;
        }
        if((op.equals("read")||op.equals("sdk_read")||op.equals("samples")||op.equals("skill_read"))
                &&result.opt("text") instanceof String text)
            return text.length()+" 字符"+(Boolean.FALSE.equals(result.opt("eof"))?" · 可续读":"");
        if(result.opt("bytes") instanceof Number size)return size.longValue()+" B";
        for(String key:new String[]{"paths","entries","skills","projects","results","matches"}){
            var items=result.optJSONArray(key);
            if(items!=null)return (result.has("next")?"本页 ":"")+items.length()+" 项";
        }
        if(result.opt("httpStatus") instanceof Number status)return "HTTP "+status.intValue();
        return "";
    }

    private static String execution(String op,JSONObject result){
        if(result.optBoolean("startedBuild"))return "已开始编译";
        if(result.optBoolean("started"))return "已启动 · 待核对";
        if(result.has("stoppedAfterSample"))return (result.optBoolean("stoppedAfterSample")?"采样后已请求停止程序":"已采样")+
            (result.optBoolean("imageAttached")?" · 已取得运行画面":" · 无画面");
        var nested=result.optJSONObject("result");
        var report=(nested==null?result:nested).optJSONObject("report");
        if(report==null)report=result;
        String phase=switch(report.optString("phase")){
            case "idle" -> "尚未执行";
            case "building" -> "编译中";
            case "starting" -> "启动中";
            case "running" -> "运行中";
            case "paused" -> "已暂停";
            default -> "";
        };
        if(!phase.isEmpty())return phase;
        if("stopped".equals(report.opt("status")))return "已停止";
        if(report.opt("exitCode") instanceof Number code&&report.optBoolean("executed",true))
            return "退出码 "+code.intValue();
        boolean build=op.equals("build")||"build".equals(report.opt("operation"));
        if("error".equals(report.opt("status")))return build?"编译失败":
            report.optBoolean("executed")?"运行失败":"未运行 · 请查看诊断";
        if(build&&"ok".equals(report.opt("status")))return "编译成功"+
            (report.opt("compileMs") instanceof Number ms?" · "+ms.longValue()+" ms":"");
        return "结果待核对";
    }
}
