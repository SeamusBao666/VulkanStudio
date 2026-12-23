package dev.vklab.lab;

import android.os.SystemClock;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.json.JSONObject;

/** Main-thread UI summaries only. Never retain a request, arguments, response or client string. */
final class McpTraffic {
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HH:mm:ss",Locale.ROOT);
    private static final class Call {
        final long start=SystemClock.elapsedRealtime();
        final String time=LocalTime.now().format(CLOCK),tool;
        String outcome;
        Call(String tool){this.tool=tool;}
    }
    private final Deque<Call> calls=new ArrayDeque<>();
    void clear(){calls.clear();}
    void track(String op,JSONObject body,LocalBridge.Reply reply,Runnable changed){
        String tool=switch(op){
            case "operate" -> {
                // parse() only accepts Studio actions from the fixed schema.
                String action="operate";
                try{action+=" · "+StudioActions.parse(body.optString("command")).getString("action");}
                catch(Exception ignored){}
                yield action;
            }
            case "lifecycle" -> "pairing";
            case "catalog" -> "工具列表";
            case "skills","project","request","screenshot","diagnostics","status","stop","import" -> op;
            default -> "MCP";
        };
        var call=new Call(tool);
        calls.addFirst(call);
        // Keep running calls visible even when a client polls status during a long tool.
        if(calls.size()>24){
            for(var it=calls.descendingIterator();it.hasNext();)
                if(it.next().outcome!=null){it.remove();break;}
            if(calls.size()>24)calls.removeLast();
        }
        reply.observe(ok->{
            if(!calls.contains(call))return;
            long ms=SystemClock.elapsedRealtime()-call.start;
            call.outcome=(ok?"完成":"未完成")+" "+(ms<1000?ms+" ms":String.format(Locale.ROOT,"%.1f s",ms/1000.0));
            changed.run();
        });
        changed.run();
    }
    private Call current(){
        for(Call c:calls)if(c.outcome==null)return c;
        return calls.peekFirst();
    }
    boolean busy(){return current()!=null&&current().outcome==null;}
    String active(){
        Call c=current();
        if(c==null)return "";
        return (c.outcome==null?"MCP › ":"MCP · ")+c.tool.replace("operate · ","");
    }
    String summary(){
        var text=new StringBuilder();
        Call first=current();
        if(first==null)return "等待客户端请求";
        int count=0;
        for(int pass=0;pass<2;pass++)for(Call c:calls){
            if((c==first)!=(pass==0))continue;
            if(count++==4)return text.toString();
            if(text.length()>0)text.append('\n');
            text.append(c.time).append("   ").append(c.tool).append("   ").append(c.outcome==null?"执行中…":c.outcome);
        }
        return text.toString();
    }
}
