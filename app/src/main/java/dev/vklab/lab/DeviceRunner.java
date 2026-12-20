package dev.vklab.lab;

import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioUi.*;

/** One immutable editor snapshot per build. All UI and binder events are serialized on main. */
final class DeviceRunner {
    private static final Pattern ERROR = Pattern.compile(
        "([A-Za-z0-9_.-]+):(\\d+):(?:(\\d+):)?\\s*(?:fatal )?error:?\\s*([^\\n]*)");
    private final StudioActivity host;
    private final StudioUi ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Task current;
    private TextureView screen;
    private boolean frame;

    DeviceRunner(StudioActivity host, StudioUi ui) { this.host = host; this.ui = ui;
        ui.canvas.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> fit());
    }
    // A Vulkan swapchain can keep the original buffer extent across layout changes.
    // Keep the window stable and fit the buffer uniformly, including after process exit.
    private void fit() {
        if (screen == null || screen.getWidth() == 0 || screen.getHeight() == 0) return;
        float scale = Math.min((float) ui.canvas.getWidth() / screen.getWidth(),
                               (float) ui.canvas.getHeight() / screen.getHeight());
        if (scale > 0) {
            screen.setScaleX(scale);
            screen.setScaleY(scale);
        }
    }
    boolean active() { return current != null; }
    Bitmap snapshot() { return frame && screen != null && screen.isAvailable() ? screen.getBitmap() : null; }
    void reset() {
        stop();
        if (screen != null) {
            screen.setSurfaceTextureListener(null);
            screen.setOnTouchListener(null);
            ui.canvas.removeView(screen);
            screen = null;
        }
        frame = false;
    }
    void stop() {
        if (current != null) current.finish(130, null);
    }
    void start(Project source, String input, Consumer<JSONObject> done) {
        reset();
        Task task = current = new Task(source, input, done);
        ui.setConsolePage(true);
        ui.busy(true);
        ui.report("正在编译", "", LILAC);
        ui.device.setText("编译中");
        ui.idle.setVisibility(View.VISIBLE);
        ui.idle.setText(task.graphics ? "正在编译 C++ 与图形资源…" : "正在编译 C++…");
        main.postDelayed(task.timeout, 180000);
        new Thread(task::build, "Studio-Clang").start();
    }

    private final class Task implements ServiceConnection, TextureView.SurfaceTextureListener {
        final Project p;
        boolean graphics;
        android.app.AlertDialog permission;
        final byte[] input;
        final Consumer<JSONObject> done;
        final LocalClang compiler = new LocalClang(host);
        final long start = SystemClock.elapsedRealtime();
        final Runnable timeout = () -> finish(124, "任务超时，已停止");
        final IBinder.DeathRecipient death = () -> main.post(this::lost);
        final StringBuilder diagnostics = new StringBuilder();
        final Messenger inbox = new Messenger(new Handler(Looper.getMainLooper(), this::receive));
        Messenger runner;
        boolean bound, sent, started;
        long compiled;
        File program;
        String failure;

        Task(Project p, String input, Consumer<JSONObject> done) {
            this.p = p;
            this.input = input.getBytes(StandardCharsets.UTF_8);
            this.done = done;
            graphics = p.graphics();
        }
        void build() {
            try {
                File elf = compiler.build(p, text -> main.post(() -> {
                    if (current != this) return;
                    if (diagnostics.length() < 65536 || text.contains("error:")) diagnostics.append(text);
                    ui.note(text, text.contains("error:") ? RED : MUTED);
                }));
                boolean window=ElfEntry.hasWindow(elf);
                main.post(() -> {
                    if (current != this) return;
                    program = elf;
                    compiled = SystemClock.elapsedRealtime();
                    if (window && !graphics) {
                        permission = new android.app.AlertDialog.Builder(host).setTitle("发现窗口入口")
                            .setMessage("程序导出了 studio_main。图形进程拥有本应用的文件和网络权限。仅继续运行你信任的代码。")
                            .setNegativeButton("取消",(d,i)->finish(130,null))
                            .setOnCancelListener(d->finish(130,null))
                            .setPositiveButton("信任并运行",(d,i)->prepare(true)).show();
                    } else prepare(window);
                });
            } catch (Exception | LinkageError e) {
                main.post(() -> finish(126, e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }
        void prepare(boolean window) {
            if(current!=this||!host.foreground())return;
            main.removeCallbacks(timeout);
            main.postDelayed(timeout,15000);
            graphics=window;
            if(ui.graphics!=window){
                if(ui.full&&!window)host.full(false);
                ui.graphics=window;
                ui.canvas.setVisibility(window?View.VISIBLE:View.GONE);
                ui.collapsed=!window;
                ui.layout();
            }
            if(!window){bind();return;}
            ui.canvas.removeAllViews();
            screen=new TextureView(host);
            screen.setContentDescription("Vulkan 画面");
            screen.setSurfaceTextureListener(this);
            screen.setOnTouchListener(this::touch);
            ui.canvas.addView(screen);
        }
        void bind() {
            if (current != this || bound || program == null || (graphics && !screen.isAvailable())) return;
            try {
                int flags = Context.BIND_AUTO_CREATE;
                bound = graphics
                    ? host.bindService(new Intent(host, NativeRunService.Graphics.class), flags, host.getMainExecutor(), this)
                    : host.bindIsolatedService(new Intent(host, NativeRunService.class), flags,
                        "run" + UUID.randomUUID().toString().replace("-", ""), host.getMainExecutor(), this);
                if (!bound) finish(126, "无法启动运行进程");
            } catch (RuntimeException e) { finish(126, e.toString()); }
        }
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (current != this || sent) return;
            sent = true;
            Surface surface = null;
            try (ParcelFileDescriptor elf = ParcelFileDescriptor.open(program, ParcelFileDescriptor.MODE_READ_ONLY)) {
                binder.linkToDeath(death, 0);
                runner = new Messenger(binder);
                Message m = Message.obtain(null, NativeRunService.RUN);
                m.replyTo = inbox;
                m.getData().putParcelable("elf", elf);
                m.getData().putByteArray("stdin", input);
                m.getData().putInt("timeoutMs", 120000);
                if (graphics) {
                    surface = new Surface(screen.getSurfaceTexture());
                    m.getData().putParcelable("surface", surface);
                }
                runner.send(m);
            } catch (Exception e) { finish(126, e.toString()); }
            finally { if (surface != null) surface.release(); }
        }
        boolean receive(Message m) {
            if (current != this) return true;
            String text = m.getData().getString("text", "");
            switch (m.what) {
                case NativeRunService.STARTED -> {
                    main.removeCallbacks(timeout);
                    main.postDelayed(timeout, 125000);
                    started = true;
                    ui.note(text, LILAC);
                    ui.playing();
                    ui.report("运行中", "", MINT);
                    ui.device.setText("运行中");
                    ui.idle.setText(graphics ? "等待 Vulkan 首帧…" : "控制台 · 运行中");
                }
                case NativeRunService.OUTPUT -> ui.streamText(text, m.arg1 == 2 ? RED : INK);
                case NativeRunService.ERROR -> failure = text;
                case NativeRunService.EXIT -> finish(m.arg1, failure);
            }
            return true;
        }
        boolean touch(View view, MotionEvent e) {
            if (current != this || !started) return false;
            int x = Math.max(0, Math.min(65535, Math.round(65535f * e.getX() / view.getWidth())));
            int y = Math.max(0, Math.min(65535, Math.round(65535f * e.getY() / view.getHeight())));
            if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL)
                x |= Integer.MIN_VALUE;
            try { runner.send(Message.obtain(null, NativeRunService.TOUCH, x, y)); }
            catch (RemoteException ignored) { lost(); }
            return true;
        }
        void lost() { finish(125, "运行进程异常退出，请检查程序或驱动日志"); }
        @Override public void onServiceDisconnected(ComponentName name) { lost(); }
        @Override public void onBindingDied(ComponentName name) { lost(); }
        @Override public void onNullBinding(ComponentName name) { finish(126, "运行服务拒绝连接"); }
        @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) {
            if (current != this || w < 1 || h < 1) return;
            screen.setLayoutParams(new android.widget.FrameLayout.LayoutParams(w, h, Gravity.CENTER));
            bind();
        }
        @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {}
        @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) {
            if (current == this) finish(130, null);
            return true;
        }
        @Override public void onSurfaceTextureUpdated(SurfaceTexture s) {
            if (frame || screen == null || s != screen.getSurfaceTexture()) return;
            frame = true;
            ui.idle.setVisibility(View.GONE);
            if (current == this) ui.device.setText("已呈现");
        }
        void finish(int code, String issue) {
            if (current != this) return;
            current = null;
            if(permission!=null)permission.dismiss();
            main.removeCallbacks(timeout);
            compiler.cancel();
            if (runner != null) {
                try { runner.getBinder().unlinkToDeath(death, 0); } catch (RuntimeException ignored) {}
            }
            // onUnbind terminates this one-shot process, even if main() is stuck.
            if (bound) host.unbindService(this);
            if (screen != null) screen.setOnTouchListener(null);
            long now = SystemClock.elapsedRealtime();
            long ms = (compiled == 0 ? now : compiled) - start;
            boolean stopped = code == 130 && issue == null;
            boolean ok = code == 0 && issue == null;
            String result = ok ? "运行完成" : stopped ? "已停止" : compiled == 0 ? "编译失败" : "运行失败";
            int color = ok ? MINT : stopped ? MUTED : RED;
            JSONArray errors = new JSONArray();
            if (!ok && !stopped) {
                Matcher m = ERROR.matcher(diagnostics);
                if (m.find() && p.files.containsKey(m.group(1))) {
                    errors.put(obj("file", m.group(1), "line", m.group(2),
                        "column", m.group(3) == null ? "1" : m.group(3), "message", m.group(4)));
                    result = m.group(1) + " 第 " + m.group(2) + " 行 ›";
                }
                if (ui.full) host.full(false);
                ui.setConsolePage(true);
            }
            String summary = "编译 " + ms + " ms" + (compiled == 0 ? "" : "  ·  exit=" + code);
            ui.busy(false);
            ui.note((ui.console.getText().toString().endsWith("\n") ? "" : "\n") + summary, color);
            ui.report(result, issue == null ? "" : issue, color);
            ui.device.setText(ok ? ms + " ms" : stopped ? "已停止" : "查看报错");
            if (!frame) ui.idle.setText(graphics && ok ? "程序结束 · 尚未收到画面" : result);
            done.accept(obj("status", ok ? "ok" : stopped ? "stopped" : "error", "backend", "native",
                "mode", p.mode, "compileMs", ms, "runMs", compiled == 0 ? 0 : now - compiled,
                "exitCode", code, "diagnostics", errors));
        }
    }
}
