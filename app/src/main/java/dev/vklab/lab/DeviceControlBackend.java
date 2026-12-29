package dev.vklab.lab;

import android.graphics.Bitmap;
import java.io.IOException;

/** User-bound targets on a private display. No address, shell, file, or default display API. */
interface DeviceControlBackend extends AutoCloseable {
    int WIDTH=720, HEIGHT=480;
    sealed interface Input permits Tap,Swipe,Text,Key {}
    record Tap(int x,int y) implements Input {}
    record Swipe(int x,int y,int endX,int endY,int durationMs) implements Input {}
    record Text(String value) implements Input {}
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
    /** Revalidate the exact scene and focused window immediately before a single dispatch. */
    void send(Input action,Bitmap expected) throws Exception;
    default void granted(){}
    boolean alive();
    /** Revoke synchronously. Socket cleanup may finish on a worker. */
    @Override void close();
    final class Changed extends IOException {}
}
