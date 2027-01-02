package dev.vklab.lab;

/** Test-only opaque window. Exercise actual pause/stop/resume without locking the device. */
public final class CliCurtain extends android.app.Activity {
    protected void onCreate(android.os.Bundle saved){
        super.onCreate(saved);
        new android.os.Handler(getMainLooper()).postDelayed(this::finish,2300);
    }
}
