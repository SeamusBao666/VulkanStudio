package dev.vklab.lab;

import java.io.IOException;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;

/** Task-local framing only. Each driver authenticates calls against its own active turn. */
final class CliMcp {
    interface Call { String invoke(Object seq,JSONObject params)throws Exception; }
    private McpServer server;
    private String stage="";
    String dispatch(byte[] request,List<AgentDriver.Definition> menu,Call call)throws Exception{
        var rpc=McpServer.parse(request);
        var bad=McpServer.requestError(rpc);
        if(bad!=null)return bad.toString();
        Object seq=rpc.opt("id");String method=rpc.getString("method");
        stage=method;
        if("initialize".equals(method)){
            var params=rpc.getJSONObject("params");
            if(!McpServer.canInitialize(params))return McpServer.error(seq,-32602,"Initialization").toString();
            server=new McpServer(params.getString("protocolVersion"),"runtime",params.getJSONObject("clientInfo"));
            var response=server.initialize(seq);
            response.getJSONObject("result").put("instructions","Use the authorized editor task only. Verify results before continuing.");
            return response.toString();
        }
        if(server==null)return McpServer.error(seq,-32002,"Not initialized").toString();
        if("notifications/initialized".equals(method))return null;
        if("ping".equals(method))return obj("jsonrpc","2.0","id",seq,"result",obj()).toString();
        if("tools/list".equals(method)){
            var definitions=CliMcpBindings.tools(menu);
            return obj("jsonrpc","2.0","id",seq,"result",obj("tools",definitions)).toString();
        }
        if(!"tools/call".equals(method))return McpServer.error(seq,-32601,"Unknown method").toString();
        return call.invoke(seq,rpc.getJSONObject("params"));
    }
}
