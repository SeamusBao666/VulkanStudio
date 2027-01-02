package dev.vklab.lab;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.SystemClock;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONObject;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;

/**
 * One invitation per connection. No application-level lease or idle timer. The controller gates data and actions on the foreground.
 * Neither the token nor the port is persisted. No browser, filesystem or shell route.
 */
public final class LocalBridge implements AutoCloseable {
    public interface Controller {
        void handle(String op, JSONObject body, Reply reply);
    }

    public interface Reply {
        boolean active();
        default void observe(java.util.function.Consumer<Boolean> done){}
        // Only the editor supplies these sanitized UI labels, on the main thread.
        default void onSummary(java.util.function.Consumer<ToolSummary> observer){}
        default void summary(ToolSummary summary){}
        /** Independent of the traffic observer. A timed-out request must release its own work only. */
        default void onCancel(Runnable cancel){}
        void json(JSONObject result);
        // Project and output previews are already downsampled and encoded off the UI thread.
        default void previewPng(JSONObject result,byte[] png){error("无法传送图片");}
        // A task preview remains owned by Studio (including its last-run frame).
        default void preview(JSONObject result,Bitmap borrowed){error("无法传送图片");}
        /** Transfers ownership. Don't reuse the bitmap after calling this. */
        void png(Bitmap bitmap);
        void error(String message);
    }

    private static final int MAX_REQUEST = 2 << 20;
    private static final int MAX_HEADER = 8192;
    private static final Set<String> OPS = Set.of("lifecycle","catalog","status","request","project","diagnostics","screenshot","import","stop","operate","skills");
    private static final Set<String> RUN_FIELDS = Set.of("name","mode","files");
    private final Handler main;
    private final Controller controller;
    private Session current;

    public LocalBridge(Handler main, Controller controller) {
        this.main = Objects.requireNonNull(main);
        this.controller = Objects.requireNonNull(controller);
    }

    private static String randomKey() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    static final long INVITE_MS=600_000L;
    synchronized long expires(){return current==null?0:current.expires;}
    synchronized boolean expired(){return current!=null&&current.expired;}
    synchronized String pairId(){
        return current!=null&&current.live()&&current.nativeMcp?current.pairId:null;
    }

    synchronized String start(Runnable paired) {
        close();
        String token=randomKey();
        try {
            current = new Session(token,null,null,paired);
            new Thread(current::accept, "StudioLab.loopback").start();
            return token;
        } catch (IOException | RuntimeException e) {
            close();
            throw new IllegalStateException("无法打开本机控制端口", e);
        }
    }

    // Only accept an already bound, Wi-Fi-specific TLS listener. No LAN cleartext fallback.
    synchronized String startWifi(javax.net.ssl.SSLServerSocket socket,java.util.function.Predicate<InetAddress> peer,Runnable paired){
        close();
        if(!socket.isBound()||!socket.getInetAddress().isSiteLocalAddress())throw new IllegalArgumentException();
        String ticket=randomKey();
        try{
            current=new Session(ticket,socket,peer,paired);
            new Thread(current::accept,"Studio.Wifi").start();
            return ticket;
        }catch(IOException|RuntimeException e){
            quietClose(socket);close();throw new IllegalStateException("无法开启 Wi-Fi 连接",e);
        }
    }
    // A native MCP invitation is isolated from the legacy REST and WebSocket bearer.
    synchronized String startMcp(javax.net.ssl.SSLServerSocket tls,java.util.function.Predicate<InetAddress> peer,Runnable changed){
        close();
        if(tls!=null&&(!tls.isBound()||!tls.getInetAddress().isSiteLocalAddress()))throw new IllegalArgumentException();
        String invitation=randomKey();
        try{
            current=new Session(invitation,tls,peer,changed,true);
            new Thread(current::accept,"Studio.MCP").start();
            return invitation;
        }catch(IOException|RuntimeException e){
            if(tls!=null)quietClose(tls);
            close();throw new IllegalStateException("无法开启 MCP",e);
        }
    }
    synchronized String peer(){return current==null?null:current.peerLabel;}

    public synchronized int port() {
        if(current==null)return 0;
        current.expireIfDue();
        return current.live()?current.listener.getLocalPort():0;
    }

    @Override public synchronized void close() {
        if (current != null) current.shutdown();
        current = null;
    }

    private static final class Limit {
        private final int count;
        private int used;
        private long since;
        Limit(int count) { this.count = count; }

        synchronized boolean take() {
            long now = SystemClock.elapsedRealtime();
            if (now - since >= 10_000) {
                used = 0;
                since = now;
            }
            return ++used <= count;
        }
    }

    private final class Session {
        final ServerSocket listener;
        final boolean wifi,nativeMcp;
        private volatile McpServer mcp;
        // Public invitation route. Never share the separately issued MCP session id.
        final String pairId;
        private volatile String sessionId;
        private final Limit messages=new Limit(100);
        final java.util.function.Predicate<InetAddress> peer;
        final Runnable paired;
        // A single authenticated GET holds the client transport open across short HTTP calls.
        private boolean watching;
        private volatile boolean revoked;
        private InetAddress clientAddress;
        volatile String peerLabel;
        private byte[] credential;
        private byte[] ticket;
        final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
        final ThreadPoolExecutor workers = new ThreadPoolExecutor(
                4, 4, 0, SECONDS, new ArrayBlockingQueue<>(4));
        final ScheduledThreadPoolExecutor watchdog = new ScheduledThreadPoolExecutor(1);
        final Semaphore streams = new Semaphore(2);
        final AtomicBoolean running = new AtomicBoolean(), capturing = new AtomicBoolean();
        final Limit attempts = new Limit(120), calls = new Limit(60), runs = new Limit(10);
        volatile boolean closed,expired;
        // Wall clock is for recipients. Only elapsed time (including sleep) gates the phone.
        final long deadline=SystemClock.elapsedRealtime()+INVITE_MS;
        final long expires=(System.currentTimeMillis()+INVITE_MS)/1000;
        private final ScheduledFuture<?> expiry;

        Session(String token,ServerSocket tls,java.util.function.Predicate<InetAddress> peer,Runnable paired) throws IOException {
            this(token,tls,peer,paired,false);
        }
        Session(String token,ServerSocket tls,java.util.function.Predicate<InetAddress> peer,Runnable paired,boolean nativeMcp) throws IOException {
            this.nativeMcp=nativeMcp;
            pairId=nativeMcp?randomKey():null;
            this.peer=peer;this.paired=paired;
            wifi=tls!=null;
            if(!nativeMcp)ticket=("Pair "+token).getBytes(US_ASCII);
            else credential=("Bearer "+token).getBytes(US_ASCII);
            watchdog.setRemoveOnCancelPolicy(true);
            listener = wifi?tls:new ServerSocket(0, 8, InetAddress.getByAddress(new byte[]{127,0,0,1}));
            expiry=watchdog.schedule(this::expireIfDue,INVITE_MS,TimeUnit.MILLISECONDS);
        }
        // Uses the same lock as both first handshakes. No timer can revoke a bound peer.
        synchronized void expireIfDue(){
            if(peerLabel!=null||!live()||SystemClock.elapsedRealtime()<deadline)return;
            expired=true;
            revoke();
            quietClose(listener);
            main.postAtTime(paired,this,SystemClock.uptimeMillis());
        }

        boolean live(){return !closed&&!revoked;}

        private void bindClient(InetAddress address,String check)throws Problem{
            expireIfDue();
            if(!live())throw new Problem(401,"邀请过期，请重新开启 MCP");
            expiry.cancel(false);
            clientAddress=address;
            peerLabel=address.getHostAddress()+"  ·  "+check;
            main.postAtTime(paired,this,SystemClock.uptimeMillis());
        }
        private synchronized boolean authorized(Request r,InetAddress address){
            if(!r.pairId.isEmpty()){
                return nativeMcp&&live()&&(clientAddress==null||clientAddress.equals(address))&&
                    !r.headers.containsKey("authorization")&&pairId.equals(r.pairId);
            }
            return live()&&(clientAddress==null||clientAddress.equals(address))&&credential!=null&&
                MessageDigest.isEqual(credential,r.field("authorization").getBytes(US_ASCII));
        }
        private synchronized boolean revoke(){
            if(!live())return false;
            revoked=true;
            if(mcp!=null)mcp.close();
            sessionId=null;
            if(credential!=null)Arrays.fill(credential,(byte)0);
            credential=null;
            return true;
        }
        private void disconnect(DataOutputStream out)throws IOException{
            if(!revoke())throw new Problem(404,"会话不存在");
            try{sendHttp(out,json(200,Protocol.obj("status","closed")));}
            finally{main.postAtTime(paired,this,SystemClock.uptimeMillis());}
        }
        // An ordinary POST ending does not end a logical connection. Only the client that
        // owns this event stream can end it by closing the stream. No tool activity is needed.
        private void watch(Socket socket,Request r,DataInputStream in,DataOutputStream out,
                           ScheduledFuture<?> header,ScheduledFuture<?> limit)throws IOException{
            if(r.length!=0||!r.accepts("text/event-stream"))
                throw new Problem(406,"需要 text/event-stream");
            synchronized(this){
                if(!live()||peerLabel==null||nativeMcp&&!sameClient(r))throw new Problem(404,"会话不存在");
                if(watching)throw new Problem(409,"已有连接");
                watching=true;
            }
            try{
                header.cancel(false);
                limit.cancel(false);
                socket.setKeepAlive(true);
                socket.setSoTimeout(10_000);
                out.writeBytes("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\n"+
                    "Connection: close\r\nX-Content-Type-Options: nosniff\r\n\r\n");
                while(live()){
                    out.writeBytes(": connected\n\n");
                    out.flush();
                    try{
                        // EOF, reset, or unexpected data on this one-way channel ends the connection.
                        in.read();
                        break;
                    }catch(SocketTimeoutException idle){
                        // A quiet socket is healthy. SSE comments also keep proxies from timing out.
                    }
                }
            }finally{
                if(revoke())main.postAtTime(paired,this,SystemClock.uptimeMillis());
            }
        }

        private synchronized Result exchange(Request r,InetAddress address)throws Problem{
            if(!live()||ticket==null||!r.method.equals("POST")||r.length!=0||
                    !MessageDigest.isEqual(ticket,r.field("authorization").getBytes(US_ASCII)))
                throw new Problem(401,"配对信息错误、已使用或已撤销");
            Arrays.fill(ticket,(byte)0);ticket=null;
            String token=randomKey();
            credential=("Bearer "+token).getBytes(US_ASCII);
            String check=String.format(Locale.ROOT,"%06d",new SecureRandom().nextInt(1000000));
            bindClient(address,check);
            return json(200,Protocol.obj("token",token,"check",check,"events",true));
        }

        void accept() {
            try {
                while (!closed) {
                    Socket socket = listener.accept();
                    if (!live() || !(wifi?peer.test(socket.getInetAddress()):socket.getInetAddress().isLoopbackAddress()) || !attempts.take()) {
                        quietClose(socket);
                        continue;
                    }
                    sockets.add(socket);
                    try {
                        if (closed) throw new RejectedExecutionException();
                        // Includes time in queue, idle WebSocket time and blocked writes.
                        ScheduledFuture<?> limit = watchdog.schedule(() -> quietClose(socket), 180, SECONDS);
                        try { workers.execute(() -> serve(socket, limit)); }
                        catch (RejectedExecutionException e) { limit.cancel(false); throw e; }
                    } catch (RejectedExecutionException e) {
                        sockets.remove(socket);
                        quietClose(socket);
                    }
                }
            } catch (IOException ignored) {
                // Either the user disabled the session or the listener failed.
            } finally {
                // An unexpected listener failure needs the same UI and permission cleanup.
                if(revoke())main.postAtTime(paired,this,SystemClock.uptimeMillis());
            }
        }

        synchronized void shutdown() {
            if (closed) return;
            closed = true;
            expiry.cancel(false);
            if(mcp!=null)mcp.close();
            main.removeCallbacksAndMessages(this);
            quietClose(listener);
            // TLS close can write a close_notify record and block. Revoke access and stop
            // accepting immediately, then drain the existing sockets off the Android UI thread.
            var pending=new ArrayList<>(sockets);
            sockets.clear();
            if(!pending.isEmpty()){
                Runnable drain=()->pending.forEach(LocalBridge::quietClose);
                if(wifi)new Thread(drain,"Studio.TLS.close").start();
                else drain.run();
            }
            workers.shutdownNow();
            watchdog.shutdownNow();
            if(credential!=null)Arrays.fill(credential,(byte)0);
            if(ticket!=null)Arrays.fill(ticket,(byte)0);
            credential=ticket=null;sessionId=null;
        }

        void serve(Socket socket, ScheduledFuture<?> limit) {
            try (socket) {
                if (closed) return;
                socket.setSoTimeout(5000);
                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                // A read timeout alone does not bound a peer sending one byte every few seconds.
                ScheduledFuture<?> headerDeadline = watchdog.schedule(() -> quietClose(socket), 10, SECONDS);
                try {
                    Request r = new Request(in);
                    if (!r.trusted(wifi?listener.getInetAddress().getHostAddress()+":"+listener.getLocalPort():null))
                        throw new Problem(403,"来源或地址不符");
                    if(nativeMcp){
                        if(!r.op.equals("/mcp"))throw new Problem(404,"仅支持 /mcp");
                        if(!authorized(r,socket.getInetAddress()))throw new Problem(401,"请重新分享有效的连接邀请");
                        mcpRequest(socket,r,in,out,headerDeadline,limit);
                        return;
                    }
                    if (r.op.equals("pair")){
                        sendHttp(out,exchange(r,socket.getInetAddress()));
                        return;
                    }
                    if (!authorized(r,socket.getInetAddress()))
                        throw new Problem(401, "会话密钥无效");
                    if(r.op.equals("session")&&r.method.equals("DELETE")&&r.length==0){
                        disconnect(out);return;
                    }
                    if(r.op.equals("session")&&r.method.equals("GET")){
                        watch(socket,r,in,out,headerDeadline,limit);return;
                    }
                    if (r.op.equals("ws")) {
                        r.verifyUpgrade();
                        if (!streams.tryAcquire()) throw new Problem(429, "长连接已满");
                        try {
                            headerDeadline.cancel(false);
                            socket.setSoTimeout(60_000);
                            websocket(in, out, r.field("sec-websocket-key"));
                        } finally { streams.release(); }
                        return;
                    }
                    if (!OPS.contains(r.op)) throw new Problem(404, "未知操作");
                    boolean post = r.op.equals("import") || r.op.equals("stop") || r.op.equals("operate") || r.op.equals("skills");
                    if (!r.method.equals(post ? "POST" : "GET")) throw new Problem(405, "请求方法不符");
                    if (!post && r.length != 0) throw invalid();
                    JSONObject body = new JSONObject();
                    if (r.length > 0) {
                        if (!Request.JSON_TYPE.matcher(r.field("content-type")).matches())
                            throw new Problem(415, "需要 application/json");
                        byte[] bytes = new byte[r.length];
                        in.readFully(bytes);
                        body = parse(bytes, false);
                    }
                    headerDeadline.cancel(false);
                    Result value=invoke(r.op, body);
                    if(live())sendHttp(out,value);
                } catch (Problem e) {
                    sendHttp(out, problem(e.code, e.getMessage()));
                }
            } catch (IOException | RuntimeException ignored) {
                // Disconnects, short reads and revocation cannot escape to the Activity.
            } finally {
                limit.cancel(false);
                sockets.remove(socket);
            }
        }

        private boolean sameClient(Request r){
            String id=sessionId;
            return id!=null&&MessageDigest.isEqual(id.getBytes(US_ASCII),r.field("mcp-session-id").getBytes(US_ASCII));
        }
        private synchronized McpServer initialize(Request r,JSONObject params,InetAddress address)throws Problem{
            if(!live()||mcp!=null||r.headers.containsKey("mcp-session-id"))throw new Problem(409,"配对已使用或已撤销");
            String check=String.format(Locale.ROOT,"%06d",new SecureRandom().nextInt(1000000));
            sessionId=randomKey();
            mcp=new McpServer(params.optString("protocolVersion"),check,params.optJSONObject("clientInfo"));
            bindClient(address,check);
            return mcp;
        }
        private void mcpRequest(Socket socket,Request r,DataInputStream in,DataOutputStream out,ScheduledFuture<?> timeout,ScheduledFuture<?> limit)throws IOException{
            if(!messages.take())throw new Problem(429,"请求过于频繁");
            if(r.method.equals("GET")||r.method.equals("DELETE")){
                if(!sameClient(r))throw new Problem(404,"会话不存在");
                if(r.headers.containsKey("mcp-protocol-version")&&!mcp.version.equals(r.field("mcp-protocol-version")))
                    throw new Problem(400,"协议版本不匹配");
                if(r.length!=0)throw invalid();
                if(r.method.equals("GET"))watch(socket,r,in,out,timeout,limit);
                else disconnect(out);
                return;
            }
            if(!r.method.equals("POST"))throw new Problem(405,"请使用 POST");
            if(!Request.JSON_TYPE.matcher(r.field("content-type")).matches())
                throw new Problem(415,"需要 application/json");
            if(!r.accepts("application/json")||!r.accepts("text/event-stream"))
                throw new Problem(406,"请同时接受 JSON 和 SSE");
            byte[] raw=new byte[r.length];
            in.readFully(raw);
            timeout.cancel(false);
            JSONObject msg;
            try{msg=McpServer.parse(raw);}
            catch(Exception invalid){sendHttp(out,json(400,McpServer.error(null,-32700,"无效 JSON")));return;}
            JSONObject invalid=McpServer.requestError(msg);
            if(invalid!=null){sendHttp(out,json(400,invalid));return;}
            Object id=msg.opt("id");
            if("initialize".equals(msg.opt("method"))){
                var params=msg.optJSONObject("params");
                if(!McpServer.canInitialize(params)){
                    sendHttp(out,json(400,McpServer.error(id,-32602,"需要 protocolVersion、capabilities 和 clientInfo.name/version")));return;
                }
                McpServer server=initialize(r,params,socket.getInetAddress());
                try{sendHttp(out,json(200,server.initialize(id)),"Mcp-Session-Id: "+sessionId+"\r\nStudio-Events: 1\r\n");}
                catch(IOException e){
                    if(revoke())main.postAtTime(paired,this,SystemClock.uptimeMillis());
                    throw e;
                }
                return;
            }
            McpServer server=mcp;
            if(server==null||r.field("mcp-session-id").isEmpty())throw new Problem(400,"需要初始化和会话标识");
            if(!sameClient(r))throw new Problem(404,"会话不存在");
            if(r.headers.containsKey("mcp-protocol-version")&&!server.version.equals(r.field("mcp-protocol-version")))
                throw new Problem(400,"协议版本不匹配");
            JSONObject response=server.dispatch(msg,new Pending(main,this,this::live),this::invoke);
            if(live())sendHttp(out,response==null?new Result(202,false,new byte[0]):json(200,response));
        }

        private Result invoke(String op, JSONObject body) throws Problem {
            return invoke(op,body,new Pending(main,this,this::live));
        }
        private Result invoke(String op, JSONObject body,Pending pending) throws Problem {
            if(!live())throw new Problem(401,"连接已关闭");
            if (!calls.take()) throw new Problem(429, "请求过于频繁");
            if (!OPS.contains(op)) throw new Problem(404, "未知操作");
            boolean run = op.equals("import"), capture = op.equals("screenshot");
            if(op.equals("operate")||op.equals("skills")){
                if(body.length()!=1||!(body.opt("command") instanceof String))throw invalid();
            }else if (run) {
                if(body.has("command"))throw invalid();
                JSONObject files=body.optJSONObject("files");
                if(!"cpp".equals(body.optString("mode","cpp"))||files==null||!files.has("main.cpp"))throw invalid();
                if (!runs.take()) throw new Problem(429, "导入过于频繁");
                if (!running.compareAndSet(false,true)) throw new Problem(409, "已有导入请求");
            } else if (body.length() != 0) throw invalid();
            if (capture && !capturing.compareAndSet(false,true)) throw new Problem(409, "正在读取预览");

            // Only the bounded worker waits. All UI callbacks are tied to this session.
            boolean success=false;
            try {
                synchronized (this) {
                    if(closed||!pending.post(controller,op,body))throw new Problem(503,"会话已关闭");
                }
                Object value=pending.value.get(run||op.equals("operate")?120:15,SECONDS);
                Result response=pending.resolve(value,capture||op.equals("operate")&&value instanceof Result);
                success=response.code==200&&(!(value instanceof JSONObject json)||!"error".equals(json.optString("status")));
                return response;
            } catch (TimeoutException e) {
                throw new Problem(504, "操作超时");
            } catch (InterruptedException | ExecutionException e) {
                throw new Problem(503, "会话已关闭");
            } finally {
                pending.finish();
                var observer=pending.observer;
                boolean ok=success;
                if(observer!=null)main.postAtTime(()->observer.accept(ok),this,SystemClock.uptimeMillis());
                if (run) running.set(false);
                if (capture) capturing.set(false);
            }
        }

        private void websocket(DataInputStream in, DataOutputStream out, String key) throws IOException {
            byte[] digest;
            try {
                digest = MessageDigest.getInstance("SHA-1").digest(
                        (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(US_ASCII));
            } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
            out.writeBytes("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: " + Base64.getEncoder().encodeToString(digest) + "\r\n\r\n");
            ByteArrayOutputStream message = null;
            try {
                int frames = 0;
                while (!closed) {
                    int first = in.readUnsignedByte(), second = in.readUnsignedByte();
                    boolean fin = (first & 128) != 0;
                    int op = first & 15;
                    if (++frames > 256) throw new WsClose(1008);
                    if ((first & 112) != 0 || (second & 128) == 0) throw new WsClose(1002);
                    long size = second & 127;
                    if (op >= 8 && (!fin || size > 125)) throw new WsClose(1002);
                    if (size == 126) {
                        size = in.readUnsignedShort();
                        if (size < 126) throw new WsClose(1002);
                    } else if (size == 127) {
                        size = in.readLong();
                        if (size < 65536) throw new WsClose(1002);
                    }
                    if (size > MAX_REQUEST || (op < 8 && message != null && size + message.size() > MAX_REQUEST))
                        throw new WsClose(1009);
                    byte[] mask = new byte[4], bytes = new byte[(int)size];
                    in.readFully(mask);
                    in.readFully(bytes);
                    for (int i=0;i<bytes.length;i++) bytes[i] ^= mask[i&3];
                    if (op == 8) {
                        checkClose(bytes);
                        frame(out, 8, bytes);
                        return;
                    }
                    if (op == 9) { frame(out, 10, bytes); continue; }
                    if (op == 10) continue;
                    if (op == 2) throw new WsClose(1003);
                    if (op == 1 && message == null) message = new ByteArrayOutputStream();
                    else if (op != 0 || message == null) throw new WsClose(1002);
                    message.write(bytes);
                    if (!fin) continue;
                    Result result;
                    try {
                        JSONObject body = parse(message.toByteArray(), true);
                        String operation = body.optString("op");
                        body.remove("op");
                        result = invoke(operation, body);
                    } catch (Problem e) {
                        if (e.code == 400 && e.getCause() instanceof CharacterCodingException) throw new WsClose(1007);
                        result = problem(e.code, e.getMessage());
                    }
                    message = null;
                    if(!live())return;
                    frame(out, result.png ? 2 : 1, result.bytes);
                }
            } catch (WsClose e) {
                frame(out, 8, new byte[]{(byte)(e.code >> 8), (byte)e.code});
            }
        }
    }

    private static final class Request {
        private static final String CHARSET="(?: *; *charset *= *(?:utf-8|\"utf-8\"))?";
        private static final Pattern JSON_TYPE=Pattern.compile("(?i)application/json"+CHARSET);
        private static final Pattern ACCEPT_TYPE=Pattern.compile("(?i)(application/json|text/event-stream)"+CHARSET+
            "(?: *; *q *= *(0(?:\\.[0-9]{0,3})?|1(?:\\.0{0,3})?))?");
        final String method, op, pairId;
        final int length;
        final Map<String,String> headers = new HashMap<>();

        Request(DataInputStream in) throws IOException {
            StringBuilder buffer = new StringBuilder();
            int end = 0;
            while (end != 0x0d0a0d0a) {
                int b = in.readUnsignedByte();
                if (buffer.length() >= MAX_HEADER) throw new Problem(431, "请求头过长");
                if (b > 126 || (b < 32 && b != 10 && b != 13)) throw invalid();
                buffer.append((char)b);
                end = end << 8 | b;
            }
            String[] lines = buffer.toString().split("\r\n");
            if (lines.length == 0 || !lines[0].matches("[A-Z]+ (/v1/[a-z]+|/mcp(?:/[A-Za-z0-9_-]{43})?) HTTP/1\\.1")) throw invalid();
            String[] line = lines[0].split(" ");
            method = line[0];
            op = line[1].startsWith("/mcp")?"/mcp":line[1].substring(4);
            pairId=line[1].startsWith("/mcp/")?line[1].substring(5):"";
            for (int i=1;i<lines.length;i++) {
                int colon = lines[i].indexOf(':');
                if (colon <= 0 || lines[i].contains("\r") || lines[i].contains("\n")) throw invalid();
                String name = lines[i].substring(0,colon).toLowerCase(Locale.ROOT);
                if(!name.matches("[a-z0-9-]+"))throw invalid();
                String value=lines[i].substring(colon+1).trim();
                // Some MCP SDKs add the SSE media type as a second Accept field. Only
                // this list-valued header can repeat. Credentials and framing stay unique.
                if(name.equals("accept"))headers.merge(name,value,(a,b)->a+", "+b);
                else if(headers.put(name,value)!=null)throw invalid();
            }
            if (headers.containsKey("transfer-encoding") || headers.containsKey("content-encoding")
                    || headers.containsKey("expect")) throw invalid();
            String len = headers.getOrDefault("content-length", "0");
            if (!len.matches("[0-9]{1,9}")) throw invalid();
            length = Integer.parseInt(len);
            if (length > MAX_REQUEST) throw new Problem(413, "请求体过大");
        }

        String field(String key) { return headers.getOrDefault(key, ""); }

        // MCP asks clients to name the supported formats. A suffix or q=0 is not an offer.
        boolean accepts(String type){
            for(String range:field("accept").split(",")){
                var match=ACCEPT_TYPE.matcher(range.trim());
                if(match.matches()&&type.equalsIgnoreCase(match.group(1))&&
                        (match.group(2)==null||Double.parseDouble(match.group(2))>0))return true;
            }
            return false;
        }

        boolean trusted(String expected) {
            String host = field("host");
            if (expected!=null?!host.equals(expected):!host.matches("(?i)(127\\.0\\.0\\.1|localhost)(:[1-9][0-9]{0,4})?")) return false;
            if (host.contains(":") && Integer.parseInt(host.substring(host.indexOf(':')+1)) > 65535)
                return false;
            for (String key : headers.keySet()) {
                if (key.equals("origin") || key.equals("referer") || key.equals("forwarded")
                        || key.startsWith("sec-fetch-") || key.startsWith("x-forwarded-")) return false;
            }
            return true;
        }

        void verifyUpgrade() throws Problem {
            if (!method.equals("GET") || length != 0 || !field("upgrade").equalsIgnoreCase("websocket")
                    || !field("sec-websocket-version").equals("13")
                    || !Arrays.asList(field("connection").toLowerCase(Locale.ROOT).split(" *, *")).contains("upgrade"))
                throw invalid();
            String key = field("sec-websocket-key");
            try {
                byte[] raw = Base64.getDecoder().decode(key);
                if (raw.length != 16 || !Base64.getEncoder().encodeToString(raw).equals(key)) throw invalid();
            } catch (IllegalArgumentException e) { throw invalid(); }
        }
    }

    /** Only the files field may contain a nested object. Reject duplicate keys and type coercions. */
    private static JSONObject parse(byte[] bytes, boolean ws) throws Problem {
        JSONObject obj = new JSONObject();
        try (JsonReader reader = new JsonReader(new StringReader(UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()))) {
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                if ((!RUN_FIELDS.contains(key) && !key.equals("command") && !(ws && key.equals("op"))) || obj.has(key)) throw invalid();
                if (key.equals("files")) {
                    JSONObject files = new JSONObject();
                    int total = 0;
                    reader.beginObject();
                    while (reader.hasNext()) {
                        String file = reader.nextName();
                        if(files.length()>=Project.MAX_FILES||files.has(file)||!Project.deviceFileName(file))
                            throw new Problem(400, "文件名无效、保留或重复");
                        String content=string(reader);
                        total+=content.getBytes(UTF_8).length;
                        if(total>Protocol.LIMIT)throw new Problem(413,"本机会话超过 16 MiB，请通过文件分享");
                        files.put(file, content);
                    }
                    reader.endObject();
                    obj.put(key, files);
                } else {
                    String value = string(reader);
                    if (key.equals("name")) {
                        if (value.isBlank() || value.length() > 40 || value.indexOf('/') >= 0 ||
                                value.indexOf(92) >= 0 || value.chars().anyMatch(Character::isISOControl))
                            throw new Problem(400, "工程名称无效");
                    } else if (value.length() > (key.equals("command")?512000:16)) throw invalid();
                    obj.put(key, value);
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw invalid();
            return obj;
        } catch (Problem e) { throw e; }
        catch (Exception e) {
            Problem p = invalid();
            p.initCause(e);
            throw p;
        }
    }

    private static String string(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.STRING) throw invalid();
        String value = reader.nextString();
        if (!UTF_8.newEncoder().canEncode(value) || value.indexOf(0) >= 0) throw invalid();
        return value;
    }

    /** One operation, shared by transports. Use the owner token for all UI callbacks. */
    static final class Pending implements Reply {
        private final Handler main;
        private final Object owner;
        private final java.util.function.BooleanSupplier live;
        Pending(Handler main,Object owner,java.util.function.BooleanSupplier live){
            this.main=main;this.owner=owner;this.live=live;
        }
        boolean post(Controller controller,String op,JSONObject body){
            return post(reply->controller.handle(op,body,reply));
        }
        boolean post(java.util.function.Consumer<Reply> action){
            return main.postAtTime(()->{
                if(!active())return;
                try{action.accept(this);}
                catch(RuntimeException e){error("操作失败");}
            },owner,SystemClock.uptimeMillis());
        }
        private java.util.function.Consumer<ToolSummary> summaries;
        @Override public void onSummary(java.util.function.Consumer<ToolSummary> observer){summaries=observer;}
        @Override public void summary(ToolSummary summary){
            if(summaries!=null&&active())summaries.accept(summary);
        }
        volatile java.util.function.Consumer<Boolean> observer;
        @Override public void observe(java.util.function.Consumer<Boolean> done){observer=done;}
        final CompletableFuture<Object> value = new CompletableFuture<>();
        @Override public void onCancel(Runnable cancel){
            value.whenComplete((result,error)->{
                if(value.isCancelled())main.postAtTime(cancel,owner,SystemClock.uptimeMillis());
            });
        }
        @Override public boolean active() { return live.getAsBoolean() && !value.isDone(); }
        @Override public void json(JSONObject result) { value.complete(Objects.requireNonNull(result)); }
        @Override public void error(String message) { value.complete(problem(422, message)); }
        @Override public void previewPng(JSONObject result,byte[] png){
            value.complete(new Result(200,true,png,result));
        }
        private record Preview(JSONObject result,Bitmap bitmap){}
        @Override public void preview(JSONObject result,Bitmap borrowed){
            value.complete(new Preview(result,borrowed));
        }
        @Override public void png(Bitmap bitmap) {
            if (!value.complete(Objects.requireNonNull(bitmap))) bitmap.recycle();
        }
        Result resolve(Object raw,boolean imageAllowed)throws Problem{
            Preview preview=raw instanceof Preview frame?frame:null;
            if((preview==null?raw:preview.bitmap()) instanceof Bitmap bitmap){
                try{
                    if(!live.getAsBoolean()||!imageAllowed||bitmap.isRecycled()||
                            (long)bitmap.getWidth()*bitmap.getHeight()>12_000_000)
                        throw new Problem(422,"无法获取预览");
                    ByteArrayOutputStream data=new ByteArrayOutputStream();
                    if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,data)||data.size()>(16<<20))
                        throw new Problem(422,"预览编码失败");
                    return new Result(200,true,data.toByteArray(),preview==null?null:preview.result());
                }finally{if(preview==null)bitmap.recycle();}
            }
            if(raw instanceof Result result){
                if(result.png&&(!imageAllowed||!live.getAsBoolean()||result.bytes.length>(8<<20)))
                    throw new Problem(422,"无法获取预览");
                return result;
            }
            return LocalBridge.json(200,(JSONObject)raw);
        }
        void finish() {
            // Also release an image which arrived between a timeout and cancellation.
            if (!value.cancel(false)&&!value.isCancelled()) {
                Object v = value.getNow(null);
                if (v instanceof Bitmap && !((Bitmap)v).isRecycled()) ((Bitmap)v).recycle();
            }
        }
    }

    static final class Result {
        final int code;
        final boolean png;
        final byte[] bytes;
        final JSONObject details;
        Result(int code,boolean png,byte[] bytes){this(code,png,bytes,null);}
        Result(int code,boolean png,byte[] bytes,JSONObject details){
            this.details=details;
            this.code = code;
            this.png = png;
            this.bytes = bytes;
        }
    }

    static final class Problem extends IOException {
        final int code;
        Problem(int code, String message) { super(message); this.code = code; }
    }

    private static final class WsClose extends IOException {
        final int code;
        WsClose(int code) { this.code = code; }
    }

    private static void checkClose(byte[] bytes) throws WsClose {
        if (bytes.length == 0) return;
        if (bytes.length == 1) throw new WsClose(1002);
        int code = ByteBuffer.wrap(bytes).getShort() & 65535;
        if (code < 1000 || code > 4999 || (code >= 1016 && code < 3000)
                || code == 1004 || code == 1005 || code == 1006 || code == 1015)
            throw new WsClose(1002);
        try { UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes,2,bytes.length-2)); }
        catch (CharacterCodingException e) { throw new WsClose(1007); }
    }

    private static void frame(DataOutputStream out, int op, byte[] bytes) throws IOException {
        out.writeByte(128 | op);
        if (bytes.length < 126) out.writeByte(bytes.length);
        else if (bytes.length <= 65535) { out.writeByte(126); out.writeShort(bytes.length); }
        else { out.writeByte(127); out.writeLong(bytes.length); }
        out.write(bytes);
    }

    private static void sendHttp(DataOutputStream out, Result result) throws IOException {
        sendHttp(out,result,"");
    }
    private static void sendHttp(DataOutputStream out, Result result,String extra) throws IOException {
        out.writeBytes("HTTP/1.1 " + result.code + (result.code == 200 ? " OK" : result.code==202?" Accepted":" Error") + "\r\n" +
                extra +
                "Content-Type: " + (result.png ? "image/png" : "application/json; charset=utf-8") + "\r\n" +
                "Content-Length: " + result.bytes.length + "\r\nConnection: close\r\n" +
                (result.code == 401 ? "WWW-Authenticate: Bearer\r\n" : "") +
                "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n\r\n");
        out.write(result.bytes);
    }

    private static Problem invalid() { return new Problem(400, "无效的请求"); }
    private static Result problem(int code, String message) {
        return json(code, Protocol.obj("status","error","code",code,"message", message));
    }
    private static Result json(int code, JSONObject object) {
        return new Result(code, false, object.toString().getBytes(UTF_8));
    }
    private static void quietClose(Closeable item) {
        try { item.close(); } catch (IOException ignored) {}
    }
}
