package dev.vklab.lab;

import android.graphics.Bitmap;
import java.io.IOException;

/** User-bound targets on a private display. No address, shell, file, or default display API. */
interface DeviceControlBackend extends AutoCloseable {
    int WIDTH=720, HEIGHT=480;
    enum PrivateViewport {
        STANDARD(WIDTH,HEIGHT,160), MOBILE(480,864,200), DESKTOP(1280,800,160);
        final int width,height,dpi;
        PrivateViewport(int width,int height,int dpi){this.width=width;this.height=height;this.dpi=dpi;}
    }
    default PrivateViewport viewport(){return PrivateViewport.STANDARD;}
    sealed interface Input permits Tap,Swipe,Text,Key {}
    record Tap(int x,int y,boolean secondary,int ref) implements Input {
        Tap(int x,int y){this(x,y,false,0);}
        Tap(int x,int y,boolean secondary){this(x,y,secondary,0);}
    }
    record Swipe(int x,int y,int endX,int endY,int durationMs) implements Input {}
    record Text(String value,int ref) implements Input {Text(String value){this(value,0);}}
    record Key(String value) implements Input {}
    /** A local proposal. No control or model upload until the user accepts this exact scope. */
    record Proposal(String summary, java.util.List<String> slots, Runnable bind){}
    default Proposal propose(String prompt)throws Exception{throw new IOException();}
    default String publicStart(){return "";}
    default boolean releaseTask(){return false;}
    final class Refusal extends IOException {
        final int reason;
        Refusal(int reason){this.reason=reason;}
    }
    default void select(int index)throws Exception{if(index!=0)throw new IOException();}
    default String target(){return "primary";}
    /** An immutable, current image, after checking the identity of the visible target. */
    Bitmap view() throws Exception;
    default void describeFrame(org.json.JSONObject details)throws org.json.JSONException{}
    /** Revalidate the exact scene and focused window immediately before a single dispatch. */
    void send(Input action,Bitmap expected) throws Exception;
    default void describeInput(Input action,org.json.JSONObject details)throws org.json.JSONException{}
    final class NoEditor extends IOException {}
    default void granted(){}
    boolean alive();
    /** Revoke synchronously. Socket cleanup may finish on a worker. */
    @Override void close();
    final class Changed extends IOException {}
}
