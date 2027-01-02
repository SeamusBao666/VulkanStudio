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
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Local public client. Only the native app and the external browser handle OAuth.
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
    private static final String DYNAMIC = ChatGptOAuth.DYNAMIC;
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
    private static final Map<Long,Revocation> revoking=new HashMap<>();
    private static volatile int flags = -1;
    private static String masked;
    // The ordinary Keystore record is removed before compiling any project. An opt-in
    // version 2 record requires a separate per-use system authentication after process death.
    private static SessionLock sessionLock;
    private static android.os.CancellationSignal unlocking;
    private static String memoryRecord;
    // Stored only with the current sealed authorization, never in the registration index.
    private static final String BACKGROUND="allowBackgroundRequests";
    private static Boolean background;
    private static boolean choiceLoaded;
    private static native boolean limitInspection();
    private final AtomicFile file;
    private final AtomicFile registrations;
    private final AtomicFile historyBinding;
    private final File pendingClear;
    private static boolean clearFailed;
    private byte[] damagedIndex;
    private final Context app;

    ChatGptAuth(Context context) {
        app = context.getApplicationContext();
        file = new AtomicFile(new File(app.getNoBackupFilesDir(), "chatgpt.session"));
        registrations = new AtomicFile(new File(app.getNoBackupFilesDir(), "chatgpt.registrations"));
        historyBinding = new AtomicFile(new File(app.getNoBackupFilesDir(), "chatgpt.history-owner"));
        pendingClear = new File(app.getNoBackupFilesDir(),"chatgpt.session.clearing");
    }

    private android.content.SharedPreferences cleanupStore(){return app.getSharedPreferences("chatgpt.cleanup",0);}
    private boolean clearing(){return clearFailed||pendingClear.exists()||cleanupStore().getBoolean("pending",false);}
    boolean cleanupPending(){synchronized(STORE){return clearing();}}

    // The authenticated header is only a UI hint. Authorization always reads the sealed record.
    private int status() {
        if (flags >= 0) return flags;
        synchronized (STORE) {
            if (flags >= 0) return flags;
            if(clearing())return flags=5; // Only a local removal retry is permitted.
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
            if(clearing()||current!=null||unlocking!=null||!signedIn()||sessionLock!=null){callback.accept(false);return;}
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
                if(data.has("host"))saveIndex(index(data));
                memoryRecord=data.toString();
                loadChoice(data);
                masked=mask(data);
                flags=granted(data)?3:1;
                sessionLock=lock;
                rememberOwner(data);
                ++generation; // Only an actual unlock starts another directory session.
            }finally{Arrays.fill(clear,(byte)0);}
        }else{
            JSONObject account=read();
            if(!account.has("access"))throw new IOException();
            if(account.has("host"))saveIndex(index(account));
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
            if (clearing()||current != null || unlocking!=null) return false;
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
                if(account.has("host"))saveIndex(index(account));
                memoryRecord = account.toString();
                return removeAll(file);
            } catch (Exception | LinkageError failure) { return false; }
        }
    }

    // For local conversation ownership only. Never export an account identifier to the UI or a request.
    String historyOwner()throws IOException{
        synchronized(STORE){
            try{return ChatGptOAuth.owner(read());}
            catch(Exception unavailable){throw new Problem(LOGIN);}
        }
    }

    // Bind the opaque history owner to this exact sealed session. A locked
    // sign-out can remove just its conversations without opening any tokens.
    private String sealedId()throws Exception{
        return encode(MessageDigest.getInstance("SHA-256").digest(file.readFully()));
    }
    private void rememberOwner(JSONObject data){
        try{
            var binding=new JSONObject().put("owner",ChatGptOAuth.owner(data)).put("sealed",sealedId());
            seal(historyBinding,binding,new byte[]{4,0},key(true));
        }catch(Exception unavailable){ /* Never invalidate a rotated session for a missing cleanup hint. */ }
    }
    String ownerForRemoval(){
        synchronized(STORE){
            try{
                if(BuildConfig.CHATGPT_PLAN&&!locked()&&signedIn())return historyOwner();
                var binding=readProtected(historyBinding,4);
                if(binding.has("sealed")&&same(binding.getString("sealed"),sealedId()))
                    return binding.getString("owner");
            }catch(Exception unavailable){ /* No deletion by guessed account or label. */ }
            return "";
        }
    }

    boolean planGranted() { return BuildConfig.CHATGPT_PLAN&&(status() & 3) == 3; }

    // A login, logout or revoked refresh invalidates a running task, even for the same user.
    // This is only a continuity check. accessToken() still verifies the actual grant.
    long sessionRevision(){synchronized(STORE){return generation;}}
    long planSession(){
        synchronized(STORE){return planGranted()&&!locked()&&!authorizing()?generation:-1;}
    }

    private static void loadChoice(JSONObject data){
        background=data.opt(BACKGROUND) instanceof Boolean b?b:null;
        choiceLoaded=true;
    }
    Boolean backgroundChoice(){
        synchronized(STORE){
            if(planSession()<0)return null;
            if(cleanupStore().getBoolean("backgroundRevoked",false))return false;
            if(!choiceLoaded)try{loadChoice(read());}catch(Problem e){return null;}
            return background;
        }
    }
    boolean setBackground(long session,boolean allowed){
        synchronized(STORE){
            if(session<0||session!=planSession())return false;
            if(!allowed){
                background=false;choiceLoaded=true;
                // Fail closed if the encrypted session cannot be updated before a restart.
                cleanupStore().edit().putBoolean("backgroundRevoked",true).commit();
            }
            try{
                var data=read();
                if(!data.has("access")||!granted(data))return false;
                write(data.put(BACKGROUND,allowed));
                if(cleanupStore().getBoolean("backgroundRevoked",false))
                    return cleanupStore().edit().remove("backgroundRevoked").commit();
                return true;
            }catch(Exception e){return false;}
        }
    }

    String label() {
        synchronized (STORE) {
            if(!signedIn()||locked())return "";
            try {
                if (masked == null) masked = mask(read());
                return masked;
            } catch (Exception e) { return ""; }
        }
    }

    // Only claims from verify() may populate this presentation field. Keep
    // the registration's opaque label for owner compatibility, never for UI.
    private static final String DOMAIN="[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+";
    private static String maskedEmail(JSONObject identity){
        if(!(identity.opt("email") instanceof String email)||email.length()>254
                ||identity.has("email_verified")&&!Boolean.TRUE.equals(identity.opt("email_verified"))
                ||!email.matches("[A-Za-z0-9_+.-]{1,64}@"+DOMAIN))return "";
        int at=email.indexOf('@');
        if(email.startsWith(".")||email.contains("..")||email.charAt(at-1)=='.')return "";
        return email.substring(0,Math.min(2,at-1))+"***"+email.substring(at);
    }
    private static String mask(JSONObject state){
        return state.opt("displayEmail") instanceof String value&&value.length()<=258
            &&value.matches("[A-Za-z0-9_+.-]{0,2}\\*\\*\\*@"+DOMAIN)?value:"";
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

    void signIn(Activity activity,Consumer<String> done,String registration){
        signIn(activity,phase->{},done,registration);
    }

    void signIn(Activity activity, Consumer<Phase> progress, Consumer<String> done) {
        begin(activity,progress,done,null,false);
    }

    void signIn(Activity activity,Consumer<Phase> progress,Consumer<String> done,String registration){
        begin(activity,progress,done,registration,true);
    }

    private void begin(Activity activity,Consumer<Phase> progress,Consumer<String> done,String registration,boolean selecting){
        if(!BuildConfig.CHATGPT_PLAN){done.accept(app.getString(R.string.plan_not_available));return;}
        Attempt attempt = new Attempt(progress, done);
        synchronized (STORE) {
            cancel();
            current = attempt;
        }
        new Thread(() -> {
            try {
                attempt.enter(Phase.PREPARE);
                authorize(activity,attempt,registration,selecting);
            } catch (Exception e) {
                String error = safe(e);
                if (attempt.phase != null && e instanceof IOException && !(e instanceof Problem))
                    error = attempt.phase.label + "失败，请检查网络后重试";
                attempt.finish(error);
            } finally { attempt.close(); }
        }, "ChatGPT-sign-in").start();
    }

    private void authorize(Activity activity,Attempt attempt,String registration,boolean selecting)throws Exception{
        JSONObject previous;
        ChatGptOAuth index;
        synchronized (STORE) {
            attempt.check();
            if(signingOut||locked()||unlocking!=null||selecting&&signedIn())throw new Problem(LOGIN);
            var active=read();
            index=index(active);
            saveIndex(index);
            previous=active.has("access")?active:selecting?index.select(registration):index.preferred();
        }
        String existing = previous.optString("client");
        if(previous.has("client")&&!ChatGptOAuth.issued(existing))throw new Problem(INVALID);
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
                .appendQueryParameter("ext_agent_host_id", index.host)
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
        if (!ChatGptOAuth.issued(client) ||
            (!existing.isEmpty() && !existing.equals(client)) || code == null || code.isBlank())
            throw new Problem("授权回调缺少有效的客户端 ID 或授权码");
        attempt.enter(Phase.EXCHANGE);
        Response response = request(TOKEN, form("grant_type", "authorization_code", "client_id", client,
            "code", code, "code_verifier", verifier, "redirect_uri", redirect, "resource", RESOURCE), attempt);
        if (response.status != 200) {
            if ("invalid_grant".equals(response.error())) {
                synchronized (STORE) {
                    attempt.check();
                    if(existing.isEmpty()){
                        index.remember(client,"");
                        saveIndex(index);
                    }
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
            throw new Problem("账号与上次登录不符，请在浏览器使用原账号重新登录");
        var registrationInfo=index.remember(client,subject);
        JSONObject session = new JSONObject().put("host", index.host)
            .put("client", client).put("subject", subject).put("id", id)
            .put("label",registrationInfo.getString("label"))
            .put("displayEmail",maskedEmail(identity))
            .put("legacyHistory",registrationInfo.optBoolean("legacyHistory"));
        update(session, response.body, false);
        synchronized (STORE) {
            attempt.check();
            saveIndex(index);
            write(session);
            ++generation;
            attempt.finish(granted(session) ? null : NO_PLAN);
        }
    }

    private static long now() { return System.currentTimeMillis() / 1000L; }
    private static boolean granted(JSONObject data) {
        return data.opt("scope") instanceof String scope&&Arrays.asList(scope.split(" +")).contains(DIRECT);
    }

    private static void update(JSONObject state, JSONObject response, boolean refresh) throws Exception {
        if (!"Bearer".equalsIgnoreCase(required(response, "token_type"))) throw new Problem(INVALID);
        long seconds = response.optLong("expires_in", 0);
        if (seconds <= 0 || seconds > 86400) throw new Problem(INVALID);
        String scope = refresh && !response.has("scope") ? state.getString("scope") : required(response, "scope");
        String access = required(response, "access_token");
        if(!access.matches("[!-~]+")||!scope.matches("[ -~]+"))throw new Problem(INVALID);
        if(response.has("client_id")&&!required(state,"client").equals(required(response,"client_id")))
            throw new Problem(INVALID);
        boolean renewable=refresh||Arrays.asList(scope.split(" +")).contains("offline_access");
        String replacement=renewable?required(response,"refresh_token"):null;
        state.put("access", access).put("scope", scope).put("expires", now() + seconds)
            .put("earliest", response.optLong("earliest_refresh_at", 0));
        if(renewable)state.put("refresh",replacement);
    }

    // Serialized rotation across Activity recreations. No network work under STORE.
    String accessToken() throws Exception {
        if(!BuildConfig.CHATGPT_PLAN)throw new Problem(app.getString(R.string.plan_not_available));
        synchronized (REFRESH) {
            try {
                JSONObject account;
                long epoch;
                synchronized (STORE) {
                    if(authorizing()||locked())throw new Problem(LOGIN);
                    account = read();
                    epoch = generation;
                    if (!account.has("access")) throw new Problem(LOGIN);
                    if (!granted(account)) throw new Problem(NO_PLAN);
                    long remaining = account.getLong("expires") - now();
                    if (remaining > 90 || (remaining > 0 &&
                        (!account.has("refresh") || account.optLong("earliest") > now())))
                        return account.getString("access");
                    if(!account.has("refresh")||!ChatGptOAuth.issued(account.optString("client"))){
                        // An expired non-renewable grant cannot be repaired by retrying inference.
                        try{if(account.has("host"))saveIndex(index(account));}
                        finally{clearSession();}
                        throw new Problem(LOGIN);
                    }
                    if(account.optLong("earliest")>now())throw new Problem("尚未到续期时间，请核对系统时间后重试");
                }
                Response r = request(TOKEN, form("grant_type", "refresh_token",
                    "client_id", account.getString("client"), "refresh_token", account.getString("refresh"),
                    "resource", RESOURCE));
                synchronized (STORE) {
                    if (generation != epoch) {
                        // A sign-out may race a rotating refresh. Only the revocation job for
                        // that exact session may receive its successor. Never restore the session.
                        var pending=revoking.get(epoch);
                        if(pending!=null&&r.status==200)pending.rotate(r.body);
                        throw new Problem(LOGIN);
                    }
                    if (r.status != 200) {
                        switch (r.error()) {
                            case "invalid_grant": case "invalid_refresh_token": case "token_expired":
                            case "refresh_token_expired": case "refresh_token_invalidated":
                            case "refresh_token_reused":
                                try{saveIndex(index(account));}
                                finally{clearSession();}
                                throw new Problem(LOGIN);
                            default: throw new Problem("ChatGPT 续期失败，请稍后重试");
                        }
                    }
                    // Keep the original verified identity. Never adopt unverified refresh claims.
                    // The user can revoke background access during an in-flight refresh.
                    if(choiceLoaded)account.put(BACKGROUND,background);
                    update(account, r.body, true);
                    write(account);
                    if (!granted(account)) throw new Problem(NO_PLAN);
                    return account.getString("access");
                }
            } catch (Exception e) { throw new Problem(safe(e)); }
        }
    }

    // Caller holds STORE. A different authenticated header separates the index from session records.
    private ChatGptOAuth index(JSONObject previous)throws Exception{
        return new ChatGptOAuth(readProtected(registrations,3),previous);
    }
    private void saveIndex(ChatGptOAuth index)throws Exception{
        if(index.changed){
            seal(registrations,index.index(),new byte[]{3,0},key(true));
            index.changed=false;
        }
    }
    private ChatGptOAuth signedOutIndex()throws Exception{
        if(!BuildConfig.CHATGPT_PLAN||signedIn()||authorizing())throw new Problem(LOGIN);
        JSONObject previous=read();
        if(previous.has("access"))throw new Problem(STORAGE);
        var index=index(previous);
        // Migrate a pre-index tokenless record exactly once, including an interrupted registration.
        if(previous.has("host")){
            saveIndex(index);
            if(!removeAll(file))throw new Problem(STORAGE);
        }
        return index;
    }
    List<String> registrations(){
        synchronized(STORE){
            try{return signedOutIndex().labels();}
            catch(Exception unavailable){return List.of();}
        }
    }
    boolean forgetRegistration(String label){
        synchronized(STORE){
            try{
                var index=signedOutIndex();
                if(!index.forget(label))return false;
                saveIndex(index);
                return true;
            }catch(Exception unavailable){return false;}
        }
    }
    private static File[] members(AtomicFile store){
        File base=store.getBaseFile();
        return new File[]{base,new File(base.getPath()+".bak"),new File(base.getPath()+".new")};
    }
    private static boolean removeAll(AtomicFile store){
        try{
            store.delete();
            for(var path:members(store))
                if(!java.nio.file.Files.notExists(path.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS))return false;
            return true;
        }catch(SecurityException denied){return false;}
    }
    // Do not let AtomicFile restore a backup over another copy during diagnosis. Each
    // surviving file must independently be unreadable, including a staged replacement.
    private byte[] damagedIndexSnapshot(){
        if(!BuildConfig.CHATGPT_PLAN||signedIn()||authorizing()||sessionLock!=null||memoryRecord!=null)return null;
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            boolean found=false;
            for(var entry:members(registrations)){
                if(!entry.exists())continue;
                if(!entry.isFile())return null;
                byte[] bytes=java.nio.file.Files.readAllBytes(entry.toPath());
                try{
                    var decoded=openRecord(bytes,3);
                    new ChatGptOAuth(decoded,new JSONObject()).labels();
                    return null;
                }catch(Problem|javax.crypto.BadPaddingException|org.json.JSONException|
                        java.security.UnrecoverableKeyException|android.security.keystore.KeyPermanentlyInvalidatedException damaged){
                    found=true;
                    digest.update(entry.getName().getBytes(UTF_8));
                    digest.update(MessageDigest.getInstance("SHA-256").digest(bytes));
                }
            }
            return found?digest.digest():null;
        }catch(Exception unavailable){return null;}
    }
    boolean registrationIndexUnreadable(){
        synchronized(STORE){
            damagedIndex=damagedIndexSnapshot();
            return damagedIndex!=null;
        }
    }
    boolean clearUnreadableRegistrations(){
        synchronized(STORE){
            byte[] reviewed=damagedIndex;
            damagedIndex=null;
            if(reviewed==null)return false;
            byte[] current=damagedIndexSnapshot();
            return current!=null&&MessageDigest.isEqual(reviewed,current)&&removeAll(registrations);
        }
    }
    private void blockSession(){
        ++generation;
        background=null;choiceLoaded=false;
        // A process restart must not cause AtomicFile.openRead() to revive a stale .bak.
        clearFailed=true;
        flags=5;
        try{pendingClear.createNewFile();}
        catch(IOException|SecurityException failed){
            // If the no-backup directory is temporarily unwritable, retain the block elsewhere.
            cleanupStore().edit().putBoolean("pending",true).commit();
        }
    }
    private boolean clearSession(){
        blockSession();
        return eraseSession();
    }
    private boolean eraseSession(){
        SessionLock.forget();
        sessionLock=null;
        memoryRecord=null;
        masked=null;
        if(!removeAll(file)||!removeAll(historyBinding))return false;
        try{if(pendingClear.exists()&&!pendingClear.delete())return false;}
        catch(SecurityException denied){return false;}
        if((cleanupStore().getBoolean("pending",false)||cleanupStore().getBoolean("backgroundRevoked",false))
            &&!cleanupStore().edit().remove("pending").remove("backgroundRevoked").commit())return false;
        clearFailed=false;
        flags=0;
        return true;
    }

    private static final class Revocation {
        final String client;
        String token;
        Revocation(JSONObject account)throws Problem{
            client=required(account,"client");
            if(!ChatGptOAuth.issued(client))throw new Problem(INVALID);
            token=required(account,"refresh");
        }
        void rotate(JSONObject response)throws Problem{
            if(response.has("client_id")&&!client.equals(required(response,"client_id")))return;
            token=required(response,"refresh_token");
        }
    }

    boolean deleteAccount(){return signOut();}

    // Run on the history executor. Block access first, wait for any rotating
    // refresh, revoke with its latest token, then discard local material.
    private static boolean signingOut;
    boolean signOut() {
        Revocation pending=null;
        long epoch;
        synchronized (STORE) {
            if(signingOut)return false;
            cancel();
            cancelUnlock();
            // A direct build may replace a personal one. Local removal must not
            // open the saved session or send its refresh token for revocation.
            if(!BuildConfig.CHATGPT_PLAN||locked())return clearSession();
            epoch=generation;
            try{
                var old=read();
                if(old.has("refresh")){
                    pending=new Revocation(old);
                    revoking.put(epoch,pending);
                }
                try{if(old.has("host"))saveIndex(index(old));}
                catch(Exception unavailable){MAIN.post(()->Toast.makeText(app,STORAGE,Toast.LENGTH_LONG).show());}
            }catch(Exception unavailable){warn();}
            signingOut=true;
            blockSession();
        }
        boolean removed;
        try{
            if(pending!=null)revoke(epoch);
        }finally{
            synchronized(STORE){
                signingOut=false;
                removed=eraseSession();
            }
        }
        return removed;
    }

    private void revoke(long epoch){
        Revocation job;
        // A concurrent refresh may rotate this grant. Wait outside STORE
        // for its response before submitting the final revocation token.
        synchronized(REFRESH){
            synchronized(STORE){job=revoking.remove(epoch);}
        }
        if(job!=null&&!revokeSession(job))warn();
    }
    private static boolean revokeSession(Revocation job){
        for(int i=0;i<2;i++){
            if(i!=0)SystemClock.sleep(1250);
            try{
                Response r=request(REVOKE,form("client_id",job.client,
                    "token",job.token,"token_type_hint","refresh_token"));
                if(r.status==200)return true;
                if(r.status<500)break;
            }catch(Exception ignored){}
        }
        return false;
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
        if (line.length != 3 || !line[0].equals("GET") || !line[1].startsWith(CALLBACK+"?") ||
            !(line[2].equals("HTTP/1.1") || line[2].equals("HTTP/1.0"))) return null;
        boolean matched = false;
        for (int i = 1; i < headers.length; i++) {
            int colon = headers[i].indexOf(':');
            if (colon < 1) return null;
            String key=headers[i].substring(0,colon);
            if(!key.equals(key.trim())||key.equalsIgnoreCase("Transfer-Encoding")||
                    key.equalsIgnoreCase("Content-Length")&&!"0".equals(headers[i].substring(colon+1).trim()))return null;
            if ("host".equalsIgnoreCase(key)) {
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
        if(values.containsKey("code")==values.containsKey("error")||
                values.getOrDefault("code",values.get("error")).isBlank())return null;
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
        JSONObject header = new JSONObject(UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(decode(parts[0]))).toString());
        if (!"RS256".equals(header.optString("alg")) || header.has("crit") || header.has("b64") ||
            header.has("jku") || header.has("x5u") || header.has("jwk") || !ChatGptOAuth.issued(client))
            throw new Problem(INVALID);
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
            if(candidate.has("key_ops")){
                JSONArray operations=candidate.getJSONArray("key_ops");
                boolean verifies=false;
                for(int j=0;j<operations.length();j++)verifies|="verify".equals(operations.opt(j));
                if(!verifies)continue;
            }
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
        JSONObject claims = new JSONObject(UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(decode(parts[1]))).toString());
        JSONArray audiences = claims.optJSONArray("aud");
        boolean intended = client.equals(claims.opt("aud"));
        if (audiences != null) {
            for (int i = 0; i < audiences.length(); i++) {
                if(!(audiences.opt(i) instanceof String))throw new Problem(INVALID);
                intended |= client.equals(audiences.opt(i));
            }
            if (audiences.length() > 1 && !claims.has("azp")) throw new Problem(INVALID);
        }
        long time = now();
        if (!(claims.opt("exp") instanceof Number)||!(claims.opt("iat") instanceof Number)
            || claims.has("nbf")&&!(claims.opt("nbf") instanceof Number)
            || !intended || (claims.has("azp") && !client.equals(claims.opt("azp")))
            || !ISSUER.equals(claims.opt("iss")) || claims.getLong("exp") <= time
            || claims.getLong("iat")>=claims.getLong("exp")
            || claims.getLong("iat") > time + 120 || claims.optLong("nbf", 0) > time + 120
            || !same(nonce, required(claims, "nonce"))) throw new Problem(INVALID);
        required(claims,"sub");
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

    // The active session alone carries tokens. Its optional per-use lock never protects another account.
    private JSONObject read() throws Problem {
        if(clearing())throw new Problem(STORAGE);
        if(memoryRecord!=null){
            try{return new JSONObject(memoryRecord);}
            catch(Exception ignored){throw new Problem(STORAGE);}
        }
        return readProtected(file,1);
    }
    private static JSONObject readProtected(AtomicFile file,int version)throws Problem{
        try {
            if(version==3){
                // Inspect the index without letting a broken .bak replace a valid primary.
                boolean found=false;
                for(var entry:members(file)){
                    if(!entry.exists())continue;
                    found=true;
                    try{return openRecord(java.nio.file.Files.readAllBytes(entry.toPath()),version);}
                    catch(Exception unreadable){ /* Preserve everything for an explicit recovery. */ }
                }
                if(found)throw new Problem(STORAGE);
                return new JSONObject();
            }
            if (!file.getBaseFile().exists() && !new File(file.getBaseFile().getPath()+".bak").exists())
                return new JSONObject();
            return openRecord(file.readFully(),version);
        } catch (Exception ignored) { throw new Problem(STORAGE); }
    }
    private static JSONObject openRecord(byte[] record,int version)throws Exception{
        if(record.length<30||record[0]!=version)throw new Problem(STORAGE);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,record,2,12));
        cipher.updateAAD(record,0,2);
        byte[] clear=cipher.doFinal(record,14,record.length-14);
        try{return new JSONObject(new String(clear,UTF_8));}
        finally{Arrays.fill(clear,(byte)0);}
    }

    private void write(JSONObject data) throws Problem {
        if(clearing())throw new Problem(STORAGE);
        try {
            int bits = data.has("access") ? (granted(data) ? 3 : 1) : 0;
            if(sessionLock!=null&&bits==0){
                SessionLock.forget();
                sessionLock=null;
                memoryRecord=null;
                if(!removeAll(file))throw new Problem(STORAGE);
                flags=0;
                masked=null;
            }
            if (memoryRecord != null && sessionLock==null) {
                memoryRecord = bits == 0 ? null : data.toString();
                loadChoice(data);
                masked = bits == 0 ? null : mask(data);
                flags = bits;
                return;
            }
            byte[] header = sessionLock==null?new byte[]{1,(byte)bits}:sessionLock.header(bits);
            seal(file,data,header,sessionLock==null?key(true):sessionLock.key());
            loadChoice(data);
            if(bits!=0)rememberOwner(data);
            if(sessionLock!=null)memoryRecord=data.toString();
            masked = bits == 0 ? null : mask(data);
            flags = bits;
        }catch(Exception ignored){throw new Problem(STORAGE);}
    }

    private static void seal(AtomicFile file,JSONObject data,byte[] header,SecretKey key)throws Problem{
        FileOutputStream out = null;
        try{
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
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
        } catch (Exception ignored) {
            if (out != null) file.failWrite(out);
            throw new Problem(STORAGE);
        }
    }
}
