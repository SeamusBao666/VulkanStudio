package dev.vklab.lab;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Personal, local public client. Only the native app and the external browser handle OAuth.
 * https://developers.openai.com/siwc/token-sharing-open-source/sign-in
 * https://developers.openai.com/siwc/token-sharing-open-source/profiles-and-sessions
 */
final class ChatGptAuth {
    private static final String ISSUER = "https://auth.openai.com";
    private static final String AUTHORIZE = ISSUER + "/api/accounts/authorize";
    private static final String TOKEN = ISSUER + "/api/accounts/oauth/token";
    private static final String JWKS = ISSUER + "/.well-known/jwks.json";
    private static final String REVOKE = ISSUER + "/api/accounts/oauth/revoke";
    private static final String RESOURCE = "https://api.openai.com/v1";
    private static final String DYNAMIC = "dynamic_agent_client";
    private static final String DIRECT = "chatgpt.tokens.use.direct";
    private static final String SCOPES = "openid profile email offline_access resource.invoke " + DIRECT;
    private static final String CALLBACK = "/auth/callback";
    private static final String ALIAS = "dev.vklab.lab.siwc.v1";
    private static final String LOGIN = "请重新登录 ChatGPT";
    private static final String NO_PLAN = "已验证身份，尚未获得 ChatGPT 用量授权。请重新授权。";
    private static final String CANCELLED = "已取消登录";
    private static final String INVALID = "无法验证 OpenAI 返回的身份，请检查时间后重新登录";
    private static final String STORAGE = "无法使用本机加密凭据，请清除本机账号后重试";
    private static final Object STORE = new Object(), REFRESH = new Object();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Attempt current;
    private static long generation;
    private static volatile int flags = -1;
    private static String masked;
    // The ordinary Keystore record is removed before compiling any project. An opt-in
    // version 2 record requires a separate per-use system authentication after process death.
    private static SessionLock sessionLock;
    private static android.os.CancellationSignal unlocking;
    private static String memoryRecord;
    private static native boolean limitInspection();
    private final AtomicFile file;
    private final Context app;

    ChatGptAuth(Context context) {
        app = context.getApplicationContext();
        file = new AtomicFile(new File(app.getNoBackupFilesDir(), "chatgpt.session"));
    }

    // The authenticated header is only a UI hint. Authorization always reads the sealed record.
    private int status() {
        if (flags >= 0) return flags;
        synchronized (STORE) {
            if (flags >= 0) return flags;
            try (InputStream stream = file.openRead()) {
                int version = stream.read(), bits = stream.read();
                flags = version == 2 ? 5 : version == 1 && bits >= 0 ? bits & 3 : 0;
            } catch (IOException e) { flags = 0; }
            return flags;
        }
    }

    boolean signedIn() { return (status() & 1) != 0; }
    boolean temporary() { synchronized (STORE) { return memoryRecord != null && sessionLock==null; } }
    boolean locked(){return (status()&4)!=0;}
    boolean kept(){synchronized(STORE){return sessionLock!=null||locked();}}

    static void protectProcess()throws IOException{
        System.loadLibrary("studio");
        if(!limitInspection())throw new IOException();
    }

    void authenticate(Activity activity,Consumer<Boolean> callback){
        if(!BuildConfig.CHATGPT_PLAN){callback.accept(false);return;}
        synchronized(STORE){
            if(current!=null||unlocking!=null||!signedIn()||sessionLock!=null){callback.accept(false);return;}
            byte[] record;
            try{
                protectProcess();
                record=locked()?file.readFully():null;
            }catch(Exception|LinkageError e){callback.accept(false);return;}
            var signal=unlocking=new android.os.CancellationSignal();
            SessionLock.authenticate(activity,record,signal,lock->{
                boolean ok=false;
                synchronized(STORE){
                    if(unlocking!=signal)return;
                    unlocking=null;
                    if(lock!=null&&!activity.isDestroyed()&&!activity.isFinishing()){
                        try{activate(lock,record);ok=true;}
                        catch(Exception ignored){ /* Preserve the previous login on failure. */ }
                    }
                }
                callback.accept(ok);
            });
        }
    }
    private void activate(SessionLock lock,byte[] record)throws Exception{
        if(record!=null){
            byte[] clear=lock.open(record);
            try{
                var data=new JSONObject(new String(clear,UTF_8));
                if(!data.has("access"))throw new IOException();
                memoryRecord=data.toString();
                masked=mask(data);
                flags=granted(data)?3:1;
                sessionLock=lock;
            }finally{Arrays.fill(clear,(byte)0);}
        }else{
            JSONObject account=read();
            if(!account.has("access"))throw new IOException();
            sessionLock=lock;
            try{write(account);}
            catch(Exception e){sessionLock=null;throw e;}
        }
    }

    void cancelUnlock(){
        synchronized(STORE){
            var signal=unlocking;
            unlocking=null;
            if(signal!=null)signal.cancel();
        }
    }

    boolean prepareForExecution() {
        synchronized (STORE) {
            if (current != null || unlocking!=null) return false;
            try {
                File base = file.getBaseFile();
                File backup = new File(base.getPath() + ".bak"), staging = new File(base.getPath() + ".new");
                if(kept()){
                    protectProcess();
                    if(staging.exists()||backup.exists())return false;
                    try(InputStream in=file.openRead()){return in.read()==2;}
                }
                if (memoryRecord == null && !signedIn() && !base.exists() && !backup.exists() && !staging.exists())
                    return true;
                JSONObject account = read();
                if (!account.has("access") && !signedIn() && !backup.exists() && !staging.exists()) return true;
                if (!account.has("access")) return false;
                protectProcess();
                memoryRecord = account.toString();
                file.delete();
                return !base.exists() && !backup.exists() && !staging.exists();
            } catch (Exception | LinkageError failure) { return false; }
        }
    }

    // For local conversation ownership only. Never export an account identifier to the UI or a request.
    String historyOwner()throws IOException{
        synchronized(STORE){
            String subject=read().optString("subject");
            if(subject.isEmpty())throw new Problem(LOGIN);
            return Protocol.hash(subject);
        }
    }

    boolean planGranted() { return BuildConfig.CHATGPT_PLAN&&(status() & 3) == 3; }

    // A login, logout or revoked refresh invalidates a running task, even for the same user.
    // This is only a continuity check. accessToken() still verifies the actual grant.
    long planSession(){
        synchronized(STORE){return planGranted()&&!locked()&&!authorizing()?generation:-1;}
    }

    String label() {
        if (!signedIn()) return "";
        synchronized (STORE) {
            try {
                if (masked == null) masked = mask(read());
                return masked;
            } catch (Exception e) { return "ChatGPT 账号"; }
        }
    }

    private static String mask(JSONObject state) {
        String mail = state.optString("email");
        int at = mail.indexOf('@');
        if (at < 2 || mail.length() < at + 3) return "ChatGPT 账号";
        return mail.substring(0, 1).replaceAll("[^a-zA-Z0-9]", "*") + "***@"
            + mail.substring(at + 1, at + 2).replaceAll("[^a-zA-Z0-9]", "*") + "***";
    }

    private static final class Problem extends IOException {
        private static final long serialVersionUID = 1L;
        Problem(String safeMessage) { super(safeMessage); }
    }

    // Never expose provider responses, exception URLs, credentials or query strings to the UI.
    private static String safe(Exception e) {
        if (e instanceof Problem) return e.getMessage();
        if (e instanceof IOException) return "无法连接 OpenAI，请检查网络后重试";
        return INVALID;
    }

    enum Phase {
        PREPARE("正在准备本机登录", 30),
        BROWSER("等待浏览器返回授权结果", 300),
        EXCHANGE("已收到回调，正在换取授权", 45),
        VERIFY("正在验证身份", 45);

        final String label;
        final int seconds;
        Phase(String label, int seconds) { this.label = label; this.seconds = seconds; }
    }

    static boolean authorizing() { synchronized(STORE){return current!=null||unlocking!=null;} }

    private static final class Attempt {
        final Consumer<String> done;
        final Consumer<Phase> progress;
        volatile ServerSocket listener;
        volatile Socket peer;
        volatile HttpsURLConnection connection;
        volatile Phase phase;
        Runnable deadline;

        Attempt(Consumer<Phase> progress, Consumer<String> done) {
            this.progress = progress;
            this.done = done;
        }

        void enter(Phase next) throws Problem {
            synchronized (STORE) {
                check();
                phase = next;
                if (deadline != null) MAIN.removeCallbacks(deadline);
                deadline = () -> {
                    synchronized (STORE) {
                        if (phase == next) finish(next.label + "超时，请重试");
                    }
                };
                MAIN.postDelayed(deadline, next.seconds * 1000L);
                MAIN.post(() -> {
                    if (current == this && phase == next) progress.accept(next);
                });
            }
        }

        void close() {
            ServerSocket socket = listener;
            if (socket != null) try { socket.close(); } catch (IOException ignored) {}
            Socket client = peer;
            if (client != null) try { client.close(); } catch (IOException ignored) {}
            HttpsURLConnection active = connection;
            if (active != null) {
                connection = null;
                new Thread(active::disconnect, "ChatGPT-cancel-login").start();
            }
        }
        void check() throws Problem {
            synchronized (STORE) { if (current != this) throw new Problem(CANCELLED); }
        }
        void finish(String message) {
            synchronized (STORE) {
                if (current != this) return;
                current = null;
                if (deadline != null) MAIN.removeCallbacks(deadline);
                close();
                MAIN.post(() -> done.accept(message));
            }
        }
    }

    void cancel() {
        synchronized (STORE) { if (current != null) current.finish(CANCELLED); }
    }

    void signIn(Activity activity, Consumer<String> done) {
        signIn(activity, phase -> {}, done);
    }

    void signIn(Activity activity, Consumer<Phase> progress, Consumer<String> done) {
        if(!BuildConfig.CHATGPT_PLAN){done.accept(app.getString(R.string.plan_not_available));return;}
        Attempt attempt = new Attempt(progress, done);
        synchronized (STORE) {
            cancel();
            current = attempt;
        }
        new Thread(() -> {
            try {
                attempt.enter(Phase.PREPARE);
                authorize(activity, attempt);
            } catch (Exception e) {
                String error = safe(e);
                if (attempt.phase != null && e instanceof IOException && !(e instanceof Problem))
                    error = attempt.phase.label + "失败，请检查网络后重试";
                attempt.finish(error);
            } finally { attempt.close(); }
        }, "ChatGPT-sign-in").start();
    }

    private void authorize(Activity activity, Attempt attempt) throws Exception {
        JSONObject previous;
        synchronized (STORE) {
            attempt.check();
            previous = read();
            if (!previous.has("host")) {
                previous.put("host", "urn:uuid:" + UUID.randomUUID());
                write(previous);
            }
        }
        String existing = previous.optString("client");
        String state = random(), nonce = random(), verifier = random();
        String challenge = encode(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(US_ASCII)));
        String redirect;
        Map<String,String> result;
        try (ServerSocket listener = new ServerSocket()) {
            listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 4);
            attempt.listener = listener;
            attempt.check();
            redirect = "http://127.0.0.1:" + listener.getLocalPort() + CALLBACK;
            Uri.Builder url = Uri.parse(AUTHORIZE).buildUpon()
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("client_id", existing.isEmpty() ? DYNAMIC : existing)
                .appendQueryParameter("ext_agent_host_id", previous.getString("host"))
                .appendQueryParameter("redirect_uri", redirect)
                .appendQueryParameter("resource", RESOURCE)
                .appendQueryParameter("scope", SCOPES)
                .appendQueryParameter("nonce", nonce).appendQueryParameter("state", state)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("code_challenge", challenge);
            if (existing.isEmpty()) url.appendQueryParameter("agent_name_hint", app.getString(R.string.app_name));
            else {
                if (previous.has("id")) url.appendQueryParameter("id_token_hint", previous.getString("id"));
                if (previous.has("access") && !granted(previous)) url.appendQueryParameter("prompt", "consent");
            }
            Uri target = url.build();
            attempt.enter(Phase.BROWSER);
            MAIN.post(() -> {
                try {
                    attempt.check();
                    if (activity.isFinishing() || activity.isDestroyed()) { attempt.finish(CANCELLED); return; }
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, target)
                        .addCategory(Intent.CATEGORY_BROWSABLE));
                } catch (Exception e) { attempt.finish("无法打开系统浏览器，请先安装或启用浏览器"); }
            });
            result = callback(listener, state, attempt);
        }
        attempt.check();
        if (result.containsKey("error")) throw new Problem("未完成 ChatGPT 授权，可稍后重试");
        String client = result.getOrDefault("client_id", existing);
        String code = result.get("code");
        if (client.isBlank() || client.equals(DYNAMIC) || !client.matches("[A-Za-z0-9._~-]{1,512}") ||
            (!existing.isEmpty() && !existing.equals(client)) || code == null || code.isBlank())
            throw new Problem("授权回调缺少有效的客户端 ID 或授权码");
        attempt.enter(Phase.EXCHANGE);
        Response response = request(TOKEN, form("grant_type", "authorization_code", "client_id", client,
            "code", code, "code_verifier", verifier, "redirect_uri", redirect, "resource", RESOURCE), attempt);
        if (response.status != 200) {
            if ("invalid_grant".equals(response.error())) {
                synchronized (STORE) {
                    attempt.check();
                    if (existing.isEmpty()) write(previous.put("client", client));
                }
                throw new Problem("授权码已失效，请重新登录");
            }
            throw new Problem("ChatGPT 授权未完成，请重试");
        }
        attempt.check();
        String id = required(response.body, "id_token");
        attempt.enter(Phase.VERIFY);
        JSONObject identity = verify(id, client, nonce, attempt);
        String subject = required(identity, "sub");
        if (previous.has("subject") && !subject.equals(previous.getString("subject")))
            throw new Problem("账号与上次登录不符，请选择原账号或清除本机账号");
        JSONObject session = new JSONObject().put("host", previous.getString("host"))
            .put("client", client).put("subject", subject).put("id", id)
            .put("email", identity.optString("email"));
        update(session, response.body, false);
        synchronized (STORE) {
            attempt.check();
            write(session);
            ++generation;
            attempt.finish(granted(session) ? null : NO_PLAN);
        }
    }

    private static long now() { return System.currentTimeMillis() / 1000L; }
    private static boolean granted(JSONObject data) {
        return Arrays.asList(data.optString("scope").trim().split("\\s+")).contains(DIRECT);
    }

    private static void update(JSONObject state, JSONObject response, boolean refresh) throws Exception {
        if (!"Bearer".equalsIgnoreCase(required(response, "token_type"))) throw new Problem(INVALID);
        long seconds = response.optLong("expires_in", 0);
        if (seconds <= 0 || seconds > 86400) throw new Problem(INVALID);
        String scope = refresh && !response.has("scope") ? state.getString("scope") : required(response, "scope");
        String access = required(response, "access_token");
        if (access.contains("\n") || access.contains("\r")) throw new Problem(INVALID);
        state.put("access", access).put("scope", scope).put("expires", now() + seconds)
            .put("earliest", response.optLong("earliest_refresh_at", 0));
        if (refresh || Arrays.asList(scope.split("\\s+")).contains("offline_access"))
            state.put("refresh", required(response, "refresh_token"));
    }

    // Serialized rotation across Activity recreations. No network work under STORE.
    String accessToken() throws Exception {
        if(!BuildConfig.CHATGPT_PLAN)throw new Problem(app.getString(R.string.plan_not_available));
        synchronized (REFRESH) {
            try {
                JSONObject account;
                long epoch;
                synchronized (STORE) {
                    account = read();
                    epoch = generation;
                    if (!account.has("access")) throw new Problem(LOGIN);
                    if (!granted(account)) throw new Problem(NO_PLAN);
                    long remaining = account.getLong("expires") - now();
                    if (remaining > 90 || (remaining > 0 &&
                        (!account.has("refresh") || account.optLong("earliest") > now())))
                        return account.getString("access");
                    if (!account.has("refresh")) throw new Problem(LOGIN);
                }
                Response r = request(TOKEN, form("grant_type", "refresh_token",
                    "client_id", account.getString("client"), "refresh_token", account.getString("refresh"),
                    "resource", RESOURCE));
                synchronized (STORE) {
                    if (generation != epoch) throw new Problem(LOGIN);
                    if (r.status != 200) {
                        switch (r.error()) {
                            case "invalid_grant": case "invalid_refresh_token": case "token_expired":
                            case "refresh_token_expired": case "refresh_token_invalidated":
                            case "refresh_token_reused":
                                write(registration(account, false));
                                ++generation;
                                throw new Problem(LOGIN);
                            default: throw new Problem("ChatGPT 续期失败，请稍后重试");
                        }
                    }
                    // Keep the original verified identity. Never adopt unverified refresh claims.
                    update(account, r.body, true);
                    write(account);
                    if (!granted(account)) throw new Problem(NO_PLAN);
                    return account.getString("access");
                }
            } catch (Exception e) { throw new Problem(safe(e)); }
        }
    }

    private static JSONObject registration(JSONObject account, boolean forget) throws Exception {
        JSONObject next = new JSONObject().put("host", account.opt("host"));
        if (!forget) next.put("client", account.opt("client")).put("subject", account.opt("subject"));
        return next;
    }

    void deleteAccount() {
        JSONObject old;
        synchronized (STORE) {
            cancel();
            ++generation;
            cancelUnlock();
            // A direct build may replace a personal one. Local removal must not
            // open the saved session or send its refresh token for revocation.
            if(!BuildConfig.CHATGPT_PLAN||locked()){
                file.delete();
                SessionLock.forget();
                sessionLock=null;
                memoryRecord=null;
                flags=0;
                masked=null;
                return;
            }
            try {
                old = read();
                if(sessionLock!=null){
                    sessionLock=null;
                    SessionLock.forget();
                }
                memoryRecord = null;
                write(registration(old, true));
            } catch (Exception e) {
                memoryRecord = null;
                file.delete();
                flags = 0;
                masked = null;
                warn();
                return;
            }
        }
        if (old.has("refresh")) new Thread(() -> {
            for (int i = 0; i < 2; i++) {
                if (i != 0) SystemClock.sleep(1250);
                try {
                    Response r = request(REVOKE, form("client_id", old.getString("client"),
                        "token", old.getString("refresh"), "token_type_hint", "refresh_token"));
                    if (r.status == 200) return;
                    if (r.status < 500) break;
                } catch (Exception ignored) {}
            }
            warn();
        }, "ChatGPT-revoke").start();
    }

    private void warn() {
        MAIN.post(() -> Toast.makeText(app, "已在本机退出，远程注销未确认，可在 ChatGPT 设置中断开连接",
            Toast.LENGTH_LONG).show());
    }

    private static String required(JSONObject data, String key) throws Problem {
        Object value = data.opt(key);
        if (!(value instanceof String) || ((String) value).isBlank()) throw new Problem(INVALID);
        return (String) value;
    }

    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return encode(bytes);
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] decode(String text) {
        return Base64.getUrlDecoder().decode(text);
    }

    private static boolean same(String a, String b) {
        return b != null && MessageDigest.isEqual(a.getBytes(UTF_8), b.getBytes(UTF_8));
    }

    // A mismatched state, favicon request or browser preconnect cannot consume the real attempt.
    private Map<String,String> callback(ServerSocket listener, String state, Attempt attempt) throws Exception {
        long end = SystemClock.elapsedRealtime() + Phase.BROWSER.seconds * 1000L;
        String authority = "127.0.0.1:" + listener.getLocalPort();
        listener.setSoTimeout(1200);
        while (SystemClock.elapsedRealtime() < end) {
            Socket peer;
            try { peer = listener.accept(); }
            catch (SocketTimeoutException ignored) { continue; }
            try (Socket socket = peer) {
                attempt.peer = socket;
                attempt.check();
                socket.setSoTimeout(1800);
                if (!socket.getInetAddress().isLoopbackAddress()) continue;
                Map<String,String> result = parse(new BufferedInputStream(socket.getInputStream()), authority, state,
                    Math.min(end, SystemClock.elapsedRealtime() + 3000));
                boolean valid = result != null;
                String name = android.text.TextUtils.htmlEncode(app.getString(R.string.app_name));
                int message = !valid ? R.string.auth_callback_invalid :
                    result.containsKey("error") ? R.string.auth_callback_error : R.string.auth_callback_received;
                String page = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'>"
                    + "<title>" + name + "</title><h2>" + name + "</h2>"
                    + android.text.TextUtils.htmlEncode(app.getString(message));
                byte[] body = page.getBytes(UTF_8);
                String header = "HTTP/1.1 " + (valid ? "200 OK" : "400 Bad Request")
                    + "\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n"
                    + "Content-Security-Policy: default-src 'none'; frame-ancestors 'none'\r\n"
                    + "Referrer-Policy: no-referrer\r\nConnection: close\r\nContent-Length: " + body.length + "\r\n\r\n";
                try {
                    OutputStream out = socket.getOutputStream();
                    out.write(header.getBytes(US_ASCII));
                    out.write(body);
                    out.flush();
                } catch (IOException ignored) {}
                if (valid) return result;
            } catch (IOException | IllegalArgumentException ignored) {
                attempt.check();
            } finally { attempt.peer = null; }
        }
        throw new Problem("等待浏览器返回授权结果超时，请重试");
    }

    private static Map<String,String> parse(InputStream input, String host, String state, long deadline)
        throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        int tail = 0;
        while (tail != 0x0d0a0d0a) {
            if (raw.size() >= 16384 || SystemClock.elapsedRealtime() > deadline) return null;
            int c = input.read();
            if (c <= 0 || c > 127) return null;
            raw.write(c);
            tail = (tail << 8) | c;
        }
        String[] headers = new String(raw.toByteArray(), US_ASCII).split("\r\n");
        if (headers.length < 2) return null;
        String[] line = headers[0].split(" ");
        if (line.length != 3 || !line[0].equals("GET") ||
            !(line[2].equals("HTTP/1.1") || line[2].equals("HTTP/1.0"))) return null;
        boolean matched = false;
        for (int i = 1; i < headers.length; i++) {
            int colon = headers[i].indexOf(':');
            if (colon < 1) return null;
            if ("host".equalsIgnoreCase(headers[i].substring(0, colon).trim())) {
                if (matched || !host.equals(headers[i].substring(colon + 1).trim())) return null;
                matched = true;
            }
        }
        URI path = URI.create(line[1]);
        if (!matched || path.isAbsolute() || path.getRawAuthority() != null || path.getRawFragment() != null
            || !CALLBACK.equals(path.getRawPath()) || path.getRawQuery() == null) return null;
        Map<String,String> values = new HashMap<>();
        for (String item : path.getRawQuery().split("&")) {
            int eq = item.indexOf('=');
            if (eq < 1) return null;
            String key = URLDecoder.decode(item.substring(0, eq), "UTF-8");
            if (values.put(key, URLDecoder.decode(item.substring(eq + 1), "UTF-8")) != null) return null;
        }
        if (!same(state, values.get("state")) || !ISSUER.equals(values.getOrDefault("iss", ISSUER))) return null;
        return values;
    }

    private static String form(String... values) throws IOException {
        StringBuilder data = new StringBuilder();
        for (int i = 0; i < values.length; i += 2) {
            if (i > 0) data.append('&');
            data.append(values[i]).append('=').append(URLEncoder.encode(values[i + 1], "UTF-8"));
        }
        return data.toString();
    }

    private static final class Response {
        final int status;
        final JSONObject body;
        Response(int status, JSONObject body) { this.status = status; this.body = body; }
        String error() {
            JSONObject nested = body.optJSONObject("error");
            return nested == null ? body.optString("error") : nested.optString("code");
        }
    }

    // Endpoints pinned to the OpenAI discovery document. No redirects, WebView or URL-derived keys.
    private static Response request(String endpoint, String data) throws Exception {
        return request(endpoint, data, null);
    }

    private static Response request(String endpoint, String data, Attempt attempt) throws Exception {
        if (!TOKEN.equals(endpoint) && !JWKS.equals(endpoint) && !REVOKE.equals(endpoint))
            throw new Problem(INVALID);
        HttpsURLConnection con = (HttpsURLConnection) new URL(endpoint).openConnection();
        try {
            if (attempt != null) {
                synchronized (STORE) {
                    attempt.check();
                    attempt.connection = con;
                }
            }
            con.setConnectTimeout(12000);
            con.setReadTimeout(18000);
            con.setUseCaches(false);
            con.setInstanceFollowRedirects(false);
            con.setRequestProperty("Accept", "application/json");
            if (data != null) {
                byte[] form = data.getBytes(UTF_8);
                con.setRequestMethod("POST");
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                con.setFixedLengthStreamingMode(form.length);
                try (OutputStream out = con.getOutputStream()) { out.write(form); }
            }
            int status = con.getResponseCode();
            if (REVOKE.equals(endpoint)) return new Response(status, new JSONObject());
            try (InputStream stream = status == 200 ? con.getInputStream() : con.getErrorStream()) {
                if (stream == null) return new Response(status, new JSONObject());
                byte[] bytes = stream.readNBytes(512 * 1024 + 1);
                if (bytes.length > 512 * 1024) throw new Problem(INVALID);
                String text = new String(bytes, UTF_8).trim();
                return new Response(status, text.startsWith("{") ? new JSONObject(text) : new JSONObject());
            }
        } finally {
            if (attempt != null) attempt.connection = null;
            con.disconnect();
        }
    }

    private static JSONObject verify(String jwt, String client, String nonce, Attempt attempt) throws Exception {
        String[] parts = jwt.split("\\.", -1);
        if (parts.length != 3) throw new Problem(INVALID);
        JSONObject header = new JSONObject(new String(decode(parts[0]), UTF_8));
        if (!"RS256".equals(header.optString("alg")) || header.has("crit") || header.has("b64") ||
            header.has("jku") || header.has("x5u")) throw new Problem(INVALID);
        String kid = required(header, "kid");
        Response fetched = request(JWKS, null, attempt);
        if (fetched.status != 200) throw new Problem("无法获取 OpenAI 签名公钥，请稍后重试");
        JSONArray keys = fetched.body.getJSONArray("keys");
        JSONObject key = null;
        for (int i = 0; i < keys.length(); i++) {
            JSONObject candidate = keys.getJSONObject(i);
            if (!kid.equals(candidate.optString("kid")) || !"RSA".equals(candidate.optString("kty"))
                || !"sig".equals(candidate.optString("use", "sig"))
                || !"RS256".equals(candidate.optString("alg", "RS256"))) continue;
            if (key != null) throw new Problem(INVALID);
            key = candidate;
        }
        if (key == null) throw new Problem(INVALID);
        BigInteger n = new BigInteger(1, decode(required(key, "n")));
        BigInteger e = new BigInteger(1, decode(required(key, "e")));
        if (n.bitLength() < 2048 || n.bitLength() > 8192) throw new Problem(INVALID);
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initVerify(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e)));
        signature.update((parts[0] + "." + parts[1]).getBytes(US_ASCII));
        if (!signature.verify(decode(parts[2]))) throw new Problem(INVALID);
        JSONObject claims = new JSONObject(new String(decode(parts[1]), UTF_8));
        JSONArray audiences = claims.optJSONArray("aud");
        boolean intended = client.equals(claims.opt("aud"));
        if (audiences != null) {
            for (int i = 0; i < audiences.length(); i++) intended |= client.equals(audiences.opt(i));
            if (audiences.length() > 1 && !claims.has("azp")) throw new Problem(INVALID);
        }
        long time = now();
        if (!intended || (claims.has("azp") && !client.equals(claims.opt("azp")))
            || !ISSUER.equals(claims.opt("iss")) || claims.getLong("exp") <= time
            || claims.getLong("iat") > time + 120 || claims.optLong("nbf", 0) > time + 120
            || !same(nonce, required(claims, "nonce"))) throw new Problem(INVALID);
        return claims;
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey key = (SecretKey) ks.getKey(ALIAS, null);
        if (key != null) return key;
        if (!create) throw new Problem(STORAGE);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
        return generator.generateKey();
    }

    // One authenticated record per installation. No plaintext token files or recoverable backups.
    private JSONObject read() throws Problem {
        try {
            if (memoryRecord != null) return new JSONObject(memoryRecord);
            if (!file.getBaseFile().exists() && !new File(file.getBaseFile().getPath()+".bak").exists())
                return new JSONObject();
            byte[] record = file.readFully();
            if (record.length < 30 || record[0] != 1) throw new Problem(STORAGE);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, record, 2, 12));
            cipher.updateAAD(record, 0, 2);
            byte[] clear = cipher.doFinal(record, 14, record.length - 14);
            try { return new JSONObject(new String(clear, UTF_8)); }
            finally { Arrays.fill(clear, (byte)0); }
        } catch (Exception ignored) { throw new Problem(STORAGE); }
    }

    private void write(JSONObject data) throws Problem {
        FileOutputStream out = null;
        try {
            int bits = data.has("access") ? (granted(data) ? 3 : 1) : 0;
            if(sessionLock!=null&&bits==0){
                SessionLock.forget();
                sessionLock=null;
                memoryRecord=null;
                file.delete();
                flags=0;
                masked=null;
            }
            if (memoryRecord != null && sessionLock==null) {
                memoryRecord = bits == 0 ? null : data.toString();
                masked = bits == 0 ? null : mask(data);
                flags = bits;
                return;
            }
            byte[] header = sessionLock==null?new byte[]{1,(byte)bits}:sessionLock.header(bits);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, sessionLock==null?key(true):sessionLock.key());
            byte[] iv = cipher.getIV();
            if (iv.length != 12) throw new Problem(STORAGE);
            cipher.updateAAD(header);
            byte[] clear = data.toString().getBytes(UTF_8);
            byte[] encrypted;
            try { encrypted = cipher.doFinal(clear); }
            finally { Arrays.fill(clear, (byte)0); }
            out = file.startWrite();
            out.write(header);
            out.write(iv);
            out.write(encrypted);
            file.finishWrite(out);
            out = null;
            if(sessionLock!=null)memoryRecord=data.toString();
            masked = bits == 0 ? null : mask(data);
            flags = bits;
        } catch (Exception ignored) {
            if (out != null) file.failWrite(out);
            throw new Problem(STORAGE);
        }
    }
}
