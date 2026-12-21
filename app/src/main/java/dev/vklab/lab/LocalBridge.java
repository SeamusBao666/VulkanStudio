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

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;

/**
 * Explicit foreground session. The Activity must call close() on pause or revocation.
 * Neither the token nor the port is persisted. No browser, filesystem or shell route.
 */
public final class LocalBridge implements AutoCloseable {
    public interface Controller {
        void handle(String op, JSONObject body, Reply reply);
    }

    public interface Reply {
        boolean active();
        void json(JSONObject result);
        /** Transfers ownership. Don't reuse the bitmap after calling this. */
        void png(Bitmap bitmap);
        void error(String message);
    }

    private static final int MAX_REQUEST = 2 << 20;
    private static final int MAX_HEADER = 8192;
    private static final Set<String> OPS = Set.of("status","request","project","diagnostics","screenshot","import","stop");
    private static final Set<String> RUN_FIELDS = Set.of("name","mode","files");
    private final Handler main;
    private final Controller controller;
    private Session current;

    public LocalBridge(Handler main, Controller controller) {
        this.main = Objects.requireNonNull(main);
        this.controller = Objects.requireNonNull(controller);
    }

    public synchronized String start() {
        close();
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        try {
            current = new Session(token);
            new Thread(current::accept, "StudioLab.loopback").start();
            return token;
        } catch (IOException | RuntimeException e) {
            close();
            throw new IllegalStateException("无法打开本机控制端口", e);
        }
    }

    public synchronized int port() {
        return current == null || current.closed ? 0 : current.listener.getLocalPort();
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
        final byte[] credential;
        final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
        final ThreadPoolExecutor workers = new ThreadPoolExecutor(
                4, 4, 0, SECONDS, new ArrayBlockingQueue<>(4));
        final ScheduledThreadPoolExecutor watchdog = new ScheduledThreadPoolExecutor(1);
        final Semaphore streams = new Semaphore(2);
        final AtomicBoolean running = new AtomicBoolean(), capturing = new AtomicBoolean();
        final Limit attempts = new Limit(120), calls = new Limit(60), runs = new Limit(10);
        volatile boolean closed;

        Session(String token) throws IOException {
            credential = ("Bearer " + token).getBytes(US_ASCII);
            watchdog.setRemoveOnCancelPolicy(true);
            listener = new ServerSocket(0, 8, InetAddress.getByAddress(new byte[]{127,0,0,1}));
        }

        void accept() {
            try {
                while (!closed) {
                    Socket socket = listener.accept();
                    if (!socket.getInetAddress().isLoopbackAddress() || !attempts.take()) {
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
            } finally { shutdown(); }
        }

        synchronized void shutdown() {
            if (closed) return;
            closed = true;
            main.removeCallbacksAndMessages(this);
            quietClose(listener);
            for (Socket s : sockets) quietClose(s);
            sockets.clear();
            workers.shutdownNow();
            watchdog.shutdownNow();
            Arrays.fill(credential, (byte) 0);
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
                    if (!r.local()) throw new Problem(403, "只接受本机客户端");
                    if (!MessageDigest.isEqual(credential, r.field("authorization").getBytes(US_ASCII)))
                        throw new Problem(401, "会话密钥无效");
                    if (closed) return;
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
                    boolean post = r.op.equals("import") || r.op.equals("stop");
                    if (!r.method.equals(post ? "POST" : "GET")) throw new Problem(405, "请求方法不符");
                    if (!post && r.length != 0) throw invalid();
                    JSONObject body = new JSONObject();
                    if (r.length > 0) {
                        if (!r.field("content-type").matches("(?i)application/json( *; *charset=utf-8)?"))
                            throw new Problem(415, "需要 application/json");
                        byte[] bytes = new byte[r.length];
                        in.readFully(bytes);
                        body = parse(bytes, false);
                    }
                    headerDeadline.cancel(false);
                    sendHttp(out, invoke(r.op, body));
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

        private Result invoke(String op, JSONObject body) throws Problem {
            if (!calls.take()) throw new Problem(429, "请求过于频繁");
            if (!OPS.contains(op)) throw new Problem(404, "未知操作");
            boolean run = op.equals("import"), capture = op.equals("screenshot");
            if (run) {
                JSONObject files=body.optJSONObject("files");
                if(!"cpp".equals(body.optString("mode","cpp"))||files==null||!files.has("main.cpp"))throw invalid();
                if (!runs.take()) throw new Problem(429, "导入过于频繁");
                if (!running.compareAndSet(false,true)) throw new Problem(409, "已有导入请求");
            } else if (body.length() != 0) throw invalid();
            if (capture && !capturing.compareAndSet(false,true)) throw new Problem(409, "正在读取预览");

            // Only the bounded worker waits. All UI callbacks are tied to this session.
            Pending pending = new Pending();
            try {
                synchronized (this) {
                    if (closed || !main.postAtTime(() -> {
                        if (!pending.active()) return;
                        try { controller.handle(op, body, pending); }
                        catch (RuntimeException e) { pending.error("操作失败"); }
                    }, this, SystemClock.uptimeMillis())) throw new Problem(503, "会话已关闭");
                }
                Object value = pending.value.get(run ? 120 : 15, SECONDS);
                if (value instanceof Bitmap) {
                    Bitmap bitmap = (Bitmap) value;
                    try {
                        if (closed || !op.equals("screenshot") || bitmap.isRecycled() ||
                                (long)bitmap.getWidth() * bitmap.getHeight() > 12_000_000)
                            throw new Problem(422, "无法获取预览");
                        ByteArrayOutputStream data = new ByteArrayOutputStream();
                        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, data) || data.size() > (16<<20))
                            throw new Problem(422, "预览编码失败");
                        return new Result(200, true, data.toByteArray());
                    } finally { bitmap.recycle(); }
                }
                if (value instanceof Result) return (Result) value;
                return json(200, (JSONObject)value);
            } catch (TimeoutException e) {
                throw new Problem(504, "操作超时");
            } catch (InterruptedException | ExecutionException e) {
                throw new Problem(503, "会话已关闭");
            } finally {
                pending.finish();
                if (run) running.set(false);
                if (capture) capturing.set(false);
            }
        }

        final class Pending implements Reply {
            final CompletableFuture<Object> value = new CompletableFuture<>();
            @Override public boolean active() { return !closed && !value.isDone(); }
            @Override public void json(JSONObject result) { value.complete(Objects.requireNonNull(result)); }
            @Override public void error(String message) { value.complete(problem(422, message)); }
            @Override public void png(Bitmap bitmap) {
                if (!value.complete(Objects.requireNonNull(bitmap))) bitmap.recycle();
            }
            void finish() {
                // Also release an image which arrived between a timeout and cancellation.
                if (!value.cancel(false)) {
                    Object v = value.getNow(null);
                    if (v instanceof Bitmap && !((Bitmap)v).isRecycled()) ((Bitmap)v).recycle();
                }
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
                    frame(out, result.png ? 2 : 1, result.bytes);
                }
            } catch (WsClose e) {
                frame(out, 8, new byte[]{(byte)(e.code >> 8), (byte)e.code});
            }
        }
    }

    private static final class Request {
        final String method, op;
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
            if (lines.length == 0 || !lines[0].matches("[A-Z]+ /v1/[a-z]+ HTTP/1\\.1")) throw invalid();
            String[] line = lines[0].split(" ");
            method = line[0];
            op = line[1].substring(4);
            for (int i=1;i<lines.length;i++) {
                int colon = lines[i].indexOf(':');
                if (colon <= 0 || lines[i].contains("\r") || lines[i].contains("\n")) throw invalid();
                String name = lines[i].substring(0,colon).toLowerCase(Locale.ROOT);
                if (!name.matches("[a-z0-9-]+") || headers.put(name, lines[i].substring(colon+1).trim()) != null)
                    throw invalid();
            }
            if (headers.containsKey("transfer-encoding") || headers.containsKey("content-encoding")
                    || headers.containsKey("expect")) throw invalid();
            String len = headers.getOrDefault("content-length", "0");
            if (!len.matches("[0-9]{1,9}")) throw invalid();
            length = Integer.parseInt(len);
            if (length > MAX_REQUEST) throw new Problem(413, "请求体过大");
        }

        String field(String key) { return headers.getOrDefault(key, ""); }

        boolean local() {
            String host = field("host");
            if (!host.matches("(?i)(127\\.0\\.0\\.1|localhost)(:[1-9][0-9]{0,4})?")) return false;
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
                if ((!RUN_FIELDS.contains(key) && !(ws && key.equals("op"))) || obj.has(key)) throw invalid();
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
                    } else if (value.length() > 16) throw invalid();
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

    private static final class Result {
        final int code;
        final boolean png;
        final byte[] bytes;
        Result(int code, boolean png, byte[] bytes) {
            this.code = code;
            this.png = png;
            this.bytes = bytes;
        }
    }

    private static final class Problem extends IOException {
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
        out.writeBytes("HTTP/1.1 " + result.code + (result.code == 200 ? " OK" : " Error") + "\r\n" +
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
