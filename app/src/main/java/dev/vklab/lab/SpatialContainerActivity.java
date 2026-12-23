package dev.vklab.lab;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.WindowManager;
import java.util.ArrayDeque;
import java.util.HashSet;

/** One transparent Android host per dynamically created PICO AppForm. */
public class SpatialContainerActivity extends Activity {
    // An AppForm must live in the same process as its owning SDK session.
    public static final class Graphics extends SpatialContainerActivity {}

    static boolean available(Context context) {
        try {
            return new java.io.File(context.getApplicationInfo().nativeLibraryDir, "libspatial_pack_loader.so").isFile()
                && context.getPackageManager().getApplicationInfo("com.pico.spatial.runtime", 0).enabled;
        } catch (PackageManager.NameNotFoundException | SecurityException absent) {
            return false;
        }
    }
    private static final HashSet<SpatialContainerActivity> live = new HashSet<>();
    private static final ArrayDeque<SpatialContainerActivity> pending = new ArrayDeque<>();
    private static boolean running;

    // Main thread, except for pollActivity on the project's Spatial thread.
    static void startRun() { running = true; }
    static void endRun() {
        running = false;
        for (var activity : live) if (!activity.isFinishing()) activity.finish();
        synchronized (pending) { pending.clear(); }
    }

    private static SpatialContainerActivity pollActivity() {
        synchronized (pending) { return pending.poll(); }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!running) { finish(); return; }
        WindowManager.LayoutParams params = getWindow().getAttributes();
        params.alpha = 0;
        getWindow().setAttributes(params);
        live.add(this);
        synchronized (pending) { pending.add(this); }
    }

    @Override protected void onDestroy() {
        synchronized (pending) { pending.remove(this); }
        live.remove(this);
        super.onDestroy();
    }
}
