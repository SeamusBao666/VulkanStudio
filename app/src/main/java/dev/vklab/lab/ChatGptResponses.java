package dev.vklab.lab;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One explicit SIWC turn. The caller checks chatgpt.tokens.use.direct and manages OAuth.
 * https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference */
final class ChatGptResponses {
    private static final String MODELS = "https://api.openai.com/v1/models";
    private static final String RESPONSES = "https://api.openai.com/v1/responses";
    private static final int MAX_TEXT = 1024 * 1024;
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task,"ChatGPT deadline");
        thread.setDaemon(true);
        return thread;
    });
    static { TIMER.setRemoveOnCancelPolicy(true); }
    private final AtomicReference<Turn> current = new AtomicReference<>();
    private volatile String modelName="";
    String modelName(){return modelName;}

    /** Safe metadata for the caller. Never propagate response bodies or exception causes. */
    static final class Failure extends IOException {
        private static final long serialVersionUID = 1L;
        final int httpStatus;
        final String code, param, requestId, bodyShape;
        Failure(String message, int status, String code, String param, String requestId, String shape) {
            super(message);
            this.httpStatus = status;
            this.code = code;
            this.param = param;
            this.requestId = requestId;
            this.bodyShape = shape;
        }
        Failure(String message) { this(message,0,"","","",""); }
    }

    private static final class Turn {
        volatile HttpsURLConnection active;
        String modelName="";
        volatile String stopped;
        void check() throws Failure {
            if (stopped != null) throw new Failure(stopped);
            if (Thread.currentThread().isInterrupted()) throw new Failure("请求已取消");
        }
        void stop(String reason) {
            stopped = reason;
            HttpsURLConnection h = active;
            if (h != null) {
                // Disconnect can touch the network. Keep it off the UI thread.
                Thread closer = new Thread(h::disconnect,"ChatGPT cancel");
                closer.setDaemon(true);
                closer.start();
            }
        }
    }

    void cancel() {
        Turn turn = current.getAndSet(null);
        if (turn != null) turn.stop("请求已取消");
    }

    /** Blocking, for use on an I/O executor only. No retry or billing fallback. */
    String generate(String accessToken, String instructions, String userText) throws Exception {
        if (accessToken == null || accessToken.isEmpty() || accessToken.length() > 65536 ||
                !accessToken.chars().allMatch(ch -> ch >= 33 && ch < 127))
            throw new Failure("请重新确认 ChatGPT 登录授权");
        if (userText == null || userText.isBlank()) throw new Failure("请先输入需求");
        Turn turn = new Turn();
        if (!current.compareAndSet(null,turn)) throw new Failure("上一条请求尚未结束");
        modelName="";
        ScheduledFuture<?> timer = TIMER.schedule(() -> turn.stop("请求超时，请稍后重试"),180,TimeUnit.SECONDS);
        try {
            String model = request(turn,accessToken,null);
            turn.check();
            JSONObject input = new JSONObject().put("role","user").put("content",userText);
            JSONObject body = new JSONObject().put("model",model)
                .put("input",new JSONArray().put(input)).put("stream",true).put("store",false);
            if (instructions != null && !instructions.isBlank()) body.put("instructions",instructions);
            String result = request(turn,accessToken,body.toString().getBytes(UTF_8));
            turn.check();
            modelName=turn.modelName.isEmpty()?model:turn.modelName;
            return result;
        } catch (Failure e) {
            turn.check();
            throw e;
        } catch (Exception e) {
            turn.check();
            if (e instanceof SocketTimeoutException) throw new Failure("ChatGPT 连接超时，请稍后重试");
            if (e instanceof JSONException) throw new Failure("无法解析 ChatGPT 返回的数据");
            throw new Failure("连接 ChatGPT 失败，请检查网络后重试");
        } finally {
            timer.cancel(false);
            current.compareAndSet(turn,null);
        }
    }

    private static String request(Turn turn, String token, byte[] body) throws IOException, JSONException {
        boolean inference = body != null;
        HttpsURLConnection h = (HttpsURLConnection)new URL(inference ? RESPONSES : MODELS).openConnection();
        turn.active = h;
        try {
            turn.check();
            h.setInstanceFollowRedirects(false);
            h.setUseCaches(false);
            h.setConnectTimeout(15000);
            h.setReadTimeout(inference ? 90000 : 30000);
            h.setRequestMethod(inference ? "POST" : "GET");
            h.setRequestProperty("Authorization","Bearer " + token);
            h.setRequestProperty("Cache-Control","no-store");
            h.setRequestProperty("Accept",inference ? "text/event-stream" : "application/json");
            if (inference) {
                h.setDoOutput(true);
                h.setRequestProperty("Content-Type","application/json; charset=utf-8");
                h.setFixedLengthStreamingMode(body.length);
                turn.check();
                try (OutputStream out = h.getOutputStream()) {
                    turn.check();
                    out.write(body);
                }
            }
            turn.check();
            int status = h.getResponseCode();
            String id = identifier(h.getHeaderField("x-request-id"));
            if (status != 200) {
                JSONObject error = null;
                try (InputStream in = h.getErrorStream()) {
                    if (in != null) error = new JSONObject(read(in,65536));
                } catch (IOException | JSONException ignored) { /* Keep HTTP status even for non-JSON bodies. */ }
                throw apiError(status,id,error);
            }
            try (InputStream in = h.getInputStream()) {
                if (!inference) return select(turn,new JSONObject(read(in,8*MAX_TEXT)));
                String type = h.getContentType();
                if (type == null || !"text/event-stream".equalsIgnoreCase(type.split(";",2)[0].trim()))
                    throw new Failure("ChatGPT 未返回流式响应",status,"","",id,"unexpected");
                return stream(turn,in,id);
            }
        } finally {
            turn.active = null;
            h.disconnect();
        }
    }

    private static String read(InputStream in,int limit) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] block = new byte[8192];
        int n;
        while ((n=in.read(block)) != -1) {
            if (result.size() + n > limit) throw new Failure("ChatGPT 返回的数据过大");
            result.write(block,0,n);
        }
        return result.toString("UTF-8");
    }

    // Prefer a listed coding model if offered. Otherwise use the first eligible
    // text model in service order, and show its actual name on the result.
    private static String select(Turn turn, JSONObject catalog) throws Failure {
        JSONArray models = catalog.optJSONArray("models");
        JSONObject chosen = null;
        for (int i=0; models != null && i<models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m == null || !"list".equals(m.opt("visibility"))) continue;
            String slug = identifier(m.opt("slug"));
            if (slug.isEmpty() || !acceptsText(m.optJSONArray("input_modalities")) ||
                    !acceptsText(m.optJSONArray("output_modalities"))) continue;
            String name = slug.toLowerCase(Locale.ROOT);
            if (name.matches(".*(audio|realtime|image|embedding|moderation|transcri|whisper|tts|sora).*")) continue;
            if (chosen == null) chosen = m;
            if (name.contains("codex")) { chosen=m; break; }
        }
        if (chosen != null) {
            String slug = identifier(chosen.opt("slug"));
            String title=chosen.optString("display_name","").strip();
            turn.modelName=title.isBlank()||title.length()>80||title.chars().anyMatch(Character::isISOControl)?slug:title;
            return slug;
        }
        throw new Failure("当前 ChatGPT 账户没有可用的文本模型，请检查账户和授权");
    }

    private static boolean acceptsText(JSONArray modes) {
        if (modes == null) return true;
        for (int i=0;i<modes.length();i++) if ("text".equals(modes.opt(i))) return true;
        return false;
    }

    private static String stream(Turn turn, InputStream in, String id) throws IOException, JSONException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in,UTF_8.newDecoder()));
        StringBuilder data = new StringBuilder(), text = new StringBuilder();
        String event = "";
        long total = 0;
        boolean first = true;
        // Bound each line before materializing it. SSE joins multiple data
        // fields with LF and commits one event only at a blank line.
        StringBuilder line = new StringBuilder();
        while (true) {
            turn.check();
            int ch = reader.read();
            if (ch < 0) break;
            if (++total > 24L*MAX_TEXT) throw new Failure("ChatGPT 响应流过长");
            if (first && ch == 0xfeff) { first=false; continue; }
            first=false;
            if (ch != '\r' && ch != '\n') {
                if (line.length() >= 4*MAX_TEXT) throw new Failure("ChatGPT 单条事件过大");
                line.append((char)ch);
                continue;
            }
            if (ch == '\r') {
                reader.mark(1);
                if (reader.read() != '\n') reader.reset();
            }
            if (line.length() != 0) {
                String field = line.toString();
                line.setLength(0);
                int colon = field.indexOf(':');
                String name = colon < 0 ? field : field.substring(0,colon);
                String value = colon < 0 ? "" : field.substring(colon+1);
                if (value.startsWith(" ")) value=value.substring(1);
                if ("event".equals(name)) event=value;
                if ("data".equals(name)) {
                    if (data.length()+value.length() >= 4*MAX_TEXT) throw new Failure("ChatGPT 单条事件过大");
                    data.append(value).append('\n');
                }
                continue;
            }
            if (data.length() == 0) { event=""; continue; }
            String payload = data.toString().trim();
            data.setLength(0);
            if ("[DONE]".equals(payload)) break;
            JSONObject msg = new JSONObject(payload);
            String type = msg.optString("type",event);
            event = "";
            JSONObject response = msg.optJSONObject("response");
            switch (type) {
                case "response.output_text.delta":
                    text.append(msg.getString("delta"));
                    if (text.length()>MAX_TEXT) throw new Failure("ChatGPT 回复过长，请缩小任务范围");
                    break;
                case "response.failed":
                case "error":
                    throw apiError(200,id,response == null ? msg : response);
                case "response.incomplete":
                    throw new Failure("ChatGPT 未完成回复，请缩小任务范围再试",200,type,"",id,"event");
                case "response.completed":
                    if (response != null && (response.optJSONObject("error") != null ||
                            !"completed".equals(response.optString("status","completed"))))
                        throw apiError(200,id,response);
                    String answer = finalText(response,text);
                    if(response!=null){
                        String served=identifier(response.opt("model"));
                        if(!served.isEmpty()&&!served.equalsIgnoreCase(turn.modelName))turn.modelName=served;
                    }
                    if (answer.isBlank()) throw new Failure("ChatGPT 本次没有返回可用文本");
                    if (answer.length()>MAX_TEXT) throw new Failure("ChatGPT 回复过长，请缩小任务范围");
                    return answer;
            }
        }
        throw new Failure("ChatGPT 连接中断，未收到完整回复",200,"interrupted","",id,"event");
    }

    private static String finalText(JSONObject response, StringBuilder deltas) throws Failure {
        JSONArray items = response == null ? null : response.optJSONArray("output");
        if (items == null || items.length() == 0) return deltas.toString();
        StringBuilder answer = new StringBuilder();
        for (int i=0;i<items.length();i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || !"message".equals(item.opt("type")) ||
                    !"assistant".equals(item.optString("role","assistant")) ||
                    "commentary".equals(item.opt("phase"))) continue;
            JSONArray parts = item.optJSONArray("content");
            for (int j=0;parts != null && j<parts.length();j++) {
                JSONObject part = parts.optJSONObject(j);
                if (part == null) continue;
                if ("refusal".equals(part.opt("type"))) throw new Failure("ChatGPT 未能完成这次请求");
                if ("output_text".equals(part.opt("type"))) answer.append(part.optString("text",""));
            }
        }
        return answer.toString();
    }

    private static String identifier(Object value) {
        return value instanceof String s && s.matches("[A-Za-z0-9_.:\\[\\]-]{1,160}") ? s : "";
    }

    private static Failure apiError(int status, String id, JSONObject raw) {
        JSONObject err = raw == null ? null : raw.optJSONObject("error");
        String shape = err != null ? "error" : raw == null ? "other" : raw.has("detail") ? "detail" : "object";
        if (err == null) err=raw;
        String code = err == null ? "" : identifier(err.opt("code"));
        String param = err == null ? "" : identifier(err.opt("param"));
        String reason = switch (code) {
            case "subscription_sharing_usage_limit_exceeded" -> "本次 ChatGPT 用量已达限制，请查看 ChatGPT 设置中的用量";
            case "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable" ->
                "暂时无法确认 ChatGPT 账户或用量，请稍后再试";
            case "subscription_sharing_user_not_eligible" -> "当前账户或工作区不支持通过此应用使用 ChatGPT 方案";
            case "subscription_sharing_unsupported_capability" -> "当前 ChatGPT 方案不支持这项请求能力";
            case "subscription_sharing_route_not_supported" -> "当前 ChatGPT 方案不支持此请求路径";
            case "subscription_sharing_invalid_user" -> "无法确认 ChatGPT 账户，请检查登录状态";
            case "chatpass_v2_scope_not_authorized", "chatpass_v2_invalid_authorization_context" ->
                "ChatGPT 授权范围或登录上下文不符合要求，请检查应用授权";
            default -> switch (status) {
                case 401 -> "ChatGPT 未接受当前登录授权，请核对账户与方案权限";
                case 403 -> "当前账户、地区或工作区策略限制了访问";
                case 429 -> "当前请求过多或用量受限，请稍后再试";
                case 503 -> "ChatGPT 服务暂不可用，请稍后再试";
                case 200 -> "ChatGPT 未能生成完整回复";
                default -> "ChatGPT 请求失败，请检查网络和访问权限";
            };
        };
        return new Failure(reason,status,code,param,id,shape);
    }
}
