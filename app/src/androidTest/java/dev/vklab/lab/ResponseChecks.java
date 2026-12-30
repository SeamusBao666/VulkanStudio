package dev.vklab.lab;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.ChatGptResponses.*;
import dev.vklab.lab.ModelProvider.Stage;
import dev.vklab.lab.ModelProvider.Selection;
import dev.vklab.lab.ModelProvider.Observer;

/** In-memory transport fixtures. No account, screenshot capture, socket or model invocation. */
final class ResponseChecks {
    private static final String PNG = "data:image/png;base64," +
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/aZkAAAAASUVORK5CYII=";
    private static final String MIME = "text/event-stream; charset=utf-8";
    private static final String ID = "req_1234567890abcdef";
    private static final String PRIVATE = "fixture-private-text";
    private static final String DELTA = "data: {\"type\":\"response.output_text.delta\",\"delta\":\""+
        PRIVATE+"\"}\n\n";
    private static final String DONE = "data: {\"type\":\"response.completed\"}";
    private static final String JSON = """
        {"object":"response","status":"completed","error":null,"model":"served-example",
         "output":[
            {"type":"message","phase":"commentary","content":[{"type":"output_text","text":"skip"}]},
            {"type":"message","role":"assistant","status":"completed","content":[
                {"type":"output_text","text":"结果"},{"type":"output_text","text":"✓"}]}]}
        """.strip();

    private static void check(boolean ok,String label) {
        if (!ok) throw new AssertionError("Responses check: "+label);
    }

    @FunctionalInterface private interface Trial { void run() throws Exception; }

    private static Failure reject(String label,Trial trial) throws Exception {
        try { trial.run(); }
        catch (Failure e) {
            String fields=e.getMessage()+e.requestId+e.code+e.param+e.bodyShape;
            check(!fields.contains(PRIVATE) && !fields.contains(PNG) && !fields.contains(ID) &&
                  e.getCause()==null,label+" safe diagnostics");
            return e;
        }
        throw new AssertionError("Unexpected success: "+label);
    }

    private static ByteArrayInputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(UTF_8));
    }

    private static String read(String type,String data) throws Failure {
        return parse(new Turn(),bytes(data),type,ID);
    }

    private static void requests() throws Exception {
        JSONObject plain=requestBody("example","规则","问题",java.util.List.of());
        check(plain.getBoolean("stream") && !plain.getBoolean("store") &&
              "规则".equals(plain.getString("instructions")),"streaming without storage");
        JSONObject message=plain.getJSONArray("input").getJSONObject(0);
        check("user".equals(message.getString("role")) && "问题".equals(message.get("content")),
            "plain text unchanged");
        JSONObject multimodal=requestBody("example","","解释这张图",java.util.List.of(PNG,PNG));
        JSONArray parts=multimodal.getJSONArray("input").getJSONObject(0).getJSONArray("content");
        check(multimodal.getBoolean("stream") && !multimodal.getBoolean("store") &&
              !multimodal.has("instructions") && parts.length()==3&&PNG.equals(parts.getJSONObject(2).getString("image_url")),"image request");
        check("input_text".equals(parts.getJSONObject(0).getString("type")) &&
              "解释这张图".equals(parts.getJSONObject(0).getString("text")),"image prompt");
        check("input_image".equals(parts.getJSONObject(1).getString("type")) &&
              PNG.equals(parts.getJSONObject(1).getString("image_url")),"inline PNG");
        reject("external image",()->requestBody("example",null,"query",java.util.List.of("https://example.invalid/test.png")));
        reject("invalid encoding",()->requestBody("example",null,"query",java.util.List.of("data:image/png;base64,%%%")));
        reject("invalid image",()->requestBody("example",null,"query",java.util.List.of("data:image/png;base64,AAAA")));

        JSONObject catalog=new JSONObject("""
            {"models":[
                {"visibility":"list","slug":"codex-text","input_modalities":["text"]},
                {"visibility":"list","slug":"codex-unknown"},
                {"visibility":"list","slug":"vision","input_modalities":["text","image"]}]}
            """);
        Turn turn=new Turn();
        check("codex-text".equals(select(turn,catalog)),"text selection");
        turn.image=true;
        check("vision".equals(select(turn,catalog)),"prefer declared image support");
        JSONObject vision=catalog.getJSONArray("models").getJSONObject(2);
        vision.put("supported_reasoning_levels",new JSONArray("[{\"effort\":\"low\"},{\"effort\":\"high\"}]"));
        turn.selection=new Selection("vision","high");
        check("vision".equals(select(turn,catalog))&&turn.choices.size()==1&&
              turn.choices.get(0).efforts().equals(java.util.List.of("low","high")),"visible effort choices");
        turn.selection=new Selection("vision","unknown");
        reject("unknown effort",()->select(turn,catalog));
        turn.selection=new Selection("codex-text","");
        reject("manual text-only with image",()->select(turn,catalog));
        turn.selection=new Selection("vision","high");
        catalog.getJSONArray("models").remove(2);
        reject("stale model",()->select(turn,catalog));
        turn.selection=Selection.AUTO;
        reject("missing image capability",()->select(turn,catalog));
        catalog.getJSONArray("models").remove(1);
        reject("no text-only fallback",()->select(turn,catalog));
    }

    static void run() throws Exception {
        requests();
        String multi="\ufeff: keepalive\r\n\r\nevent: response.output_text.delta\r\n"+
            "data: {\"delta\":\r\ndata: \"你好🌍\"}\r\n\r\n"+DONE;
        for (String type:new String[]{MIME,null,"","text/plain","application/json","application/octet-stream"}) {
            check("你好🌍".equals(read(type,multi)),"BOM, multiline, EOF");
            reject("standalone Responses JSON",()->read(type,"\ufeff \n"+JSON));
        }
        check("你好🌍".equals(read(MIME,multi+"\n")),"trailing line break");
        check("你好🌍".equals(read(MIME,multi+"\n\ndata: [DONE]\n\n")),"standard SSE");
        check("你好🌍".equals(read(MIME,multi.replace("\r\n","\r"))),"CR-only SSE");
        var monitored=new Turn();
        var stages=new java.util.ArrayList<Stage>();
        int[] counts={0,0};
        monitored.progress=new Observer(){
            public void stage(Stage step){stages.add(step);}
            public void received(int n){counts[0]+=n;}
            public void output(int n){counts[1]+=n;}
        };
        String stream=": ping\n\ndata: {\"type\":\"response.created\"}\n\ndata: {\"type\":\"response.queued\"}\n\n"+
            "data: {\"type\":\"response.in_progress\"}\n\ndata: {\"type\":\"response.output_item.added\",\"item\":{\"type\":\"reasoning\"}}\n\n"+
            "data: {\"type\":\"response.output_text.delta\",\"delta\":\"你好🌍\"}\n\n"+DONE;
        check("你好🌍".equals(parse(monitored,bytes(stream),MIME,ID))&&counts[0]==stream.getBytes(UTF_8).length&&
            counts[1]==3&&stages.equals(java.util.List.of(Stage.CREATED,Stage.QUEUED,Stage.WORKING,Stage.THINKING)),
            "wire bytes, Unicode and server progress events");
        Turn served=new Turn();
        String completed=new JSONObject().put("type","response.completed").put("response",new JSONObject(JSON)).toString();
        check("结果✓".equals(parse(served,bytes(DELTA+"data: "+completed),MIME,ID)) &&
              "served-example".equals(served.modelName),"final output supersedes deltas");
        reject("completion envelope without SSE",()->read("application/json",completed));
        reject("cancel followed by completion",()->read(MIME,"data: {\"type\":\"response.cancelled\"}\n\n"+multi));
        reject("late error",()->read(MIME,multi+"\n\ndata: {\"type\":\"response.failed\"}\n\n"));
        reject("conflicting event",()->read(MIME,DELTA+"event: response.failed\n"+DONE));

        Failure shortStream=reject("delta without completion",()->read(MIME,DELTA));
        check(shortStream.httpStatus==200 && "interrupted".equals(shortStream.code) &&
              "req_1234…cdef".equals(shortStream.requestId),"safe request metadata");
        reject("done without completion",()->read(MIME,DELTA+"data: [DONE]\n\n"));
        reject("partial completion",()->read(MIME,DELTA+DONE.substring(0,DONE.length()-1)));
        reject("failed event",()->read(MIME,DELTA+"data: {\"type\":\"response.failed\"}"));
        reject("incomplete event",()->read(MIME,DELTA+"data: {\"type\":\"response.incomplete\"}"));
        reject("incomplete status",()->read(MIME,JSON.replace("completed","incomplete")));
        reject("no completion status",()->read(null,JSON.replace("\"status\":\"completed\",","")));
        reject("refusal",()->read(null,JSON.replace("output_text","refusal")));
        reject("partial JSON",()->read(null,JSON.substring(0,JSON.length()-1)));
        reject("trailing garbage",()->read(null,JSON+PRIVATE));
        reject("API error",()->read(null,"{\"error\":{\"message\":\""+PRIVATE+"\"}}"));
        reject("empty body",()->read(null,""));
        Failure html=reject("gateway HTML",()->parse(new Turn(),bytes("<html>"+PRIVATE),PRIVATE,PRIVATE));
        check("html".equals(html.bodyShape) && html.requestId.isEmpty(),"untrusted headers");
        reject("invalid UTF-8",()->parse(new Turn(),new ByteArrayInputStream(new byte[]{(byte)0xff}),MIME,ID));
        reject("read failure",()->parse(new Turn(),new InputStream(){
            @Override public int read() throws IOException { throw new IOException(PRIVATE); }
        },MIME,ID));
        Turn stopped=new Turn();
        stopped.stop("请求已取消");
        reject("cancelled",()->parse(stopped,bytes(JSON),null,ID));

        JSONObject raw=new JSONObject().put("error",new JSONObject().put("message",PRIVATE)
            .put("code","subscription_sharing_usage_limit_exceeded").put("param","model"));
        Failure quota=reject("quota",()->{throw apiError(429,ID,raw);});
        check(quota.httpStatus==429 && "model".equals(quota.param) &&
              quota.getMessage().contains("HTTP 429") && quota.getMessage().contains("用量"),"HTTP failure");
    }
}
