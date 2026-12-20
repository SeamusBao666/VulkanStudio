package dev.vklab.sharetest;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class Send extends Activity {
    private String pendingCopy;
    private boolean toClipboard;
    private TextView status;

    @Override protected void onCreate(Bundle restored) {
        super.onCreate(restored);
        if (restored != null || isLaunchedFromHistory()) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        setContentView(status);
        String file = getIntent().getStringExtra("file");
        String copy = getIntent().getStringExtra("copy");
        if(getIntent().hasExtra("paste")){
            copy=getIntent().getStringExtra("paste"); toClipboard=true;
        }
        if (file != null && copy == null && Share.allowed(file) && getFileStreamPath(file).isFile()) {
            Uri uri = new Uri.Builder().scheme("content").authority(Share.AUTHORITY).appendPath(file).build();
            Intent send = new Intent(Intent.ACTION_SEND).setClassName("dev.vklab.lab", "dev.vklab.lab.StudioActivity")
                .setType(Share.TYPE).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newRawUri(file, uri));
            try {
                startActivity(send);
                finish();
            } catch (RuntimeException e) {
                status.setText("无法打开 Studio Lab");
            }
        } else if (file == null && copy != null && copy.matches("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,110}\\.txt")) {
            status.setText("分享验收 · 保存本次复制的文本");
            pendingCopy = copy;
        } else {
            status.setText("参数或文件无效");
        }
    }

    private boolean isLaunchedFromHistory() {
        return (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus || pendingCopy == null) return;
        String output = pendingCopy;
        pendingCopy = null;
        // One foreground read only. Never resolve a clipboard URI or deserialize an intent.
        try {
            if(toClipboard){
                String data = new String(java.nio.file.Files.readAllBytes(getFileStreamPath(output).toPath()),StandardCharsets.UTF_8);
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("demo",data));
                finish(); return;
            }
            ClipData clip = getSystemService(ClipboardManager.class).getPrimaryClip();
            CharSequence text = (clip == null || clip.getItemCount() == 0) ? null : clip.getItemAt(0).getText();
            if (text == null) { status.setText("没有可保存的文本"); return; }
            try (FileOutputStream stream = openFileOutput(output, MODE_PRIVATE)) {
                stream.write(text.toString().getBytes(StandardCharsets.UTF_8));
            }
            finish();
        } catch (IOException | RuntimeException e) {
            status.setText("保存失败");
        }
    }
}
