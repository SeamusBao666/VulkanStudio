package dev.vklab.lab;

import android.content.Context;

/** Device-local binding. No account, server, credential or change of harness. */
final class LocalProfile {
    private LocalProfile(){}
    private static volatile boolean local;
    private static volatile long revision;
    private static boolean initialized;
    static boolean active(){return BuildConfig.LOCAL_4B&&local;}
    static long epoch(){return revision+LocalModel.epoch();}
    static synchronized void restore(Context c){
        if(!BuildConfig.LOCAL_4B||initialized)return;
        initialized=true;
        local=c.getSharedPreferences("local-inference",0).getBoolean("selected",false);
        if(local)ApiVendor.selected=null;
    }
    static synchronized void select(Context c,boolean enabled){
        if(!BuildConfig.LOCAL_4B||local==enabled)return;
        local=enabled;
        revision++;
        c.getSharedPreferences("local-inference",0).edit().putBoolean("selected",enabled).apply();
        AiRequestService.planChanged();
    }
}
