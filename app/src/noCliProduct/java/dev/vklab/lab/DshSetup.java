package dev.vklab.lab;

import android.content.Context;

/** No Termux command surface or SDK assets outside the personal CLI build. */
final class DshSetup {
    private DshSetup(){}
    static boolean ready(StudioActivity a){return false;}
    static void resume(StudioActivity a){}
    static void show(StudioActivity a){}
    static AgentDriver open(Context context){throw new UnsupportedOperationException();}
}
