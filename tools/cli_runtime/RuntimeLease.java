package dev.vklab.lab;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;

/**
 * A bound-only dependency while a foreground-initiated editor task is active.
 * No commands or credentials are accepted here. OpenRuntime owns the handoff.
 */
public final class RuntimeLease extends Service {
    @Override public IBinder onBind(Intent intent){return new Binder();}
}
