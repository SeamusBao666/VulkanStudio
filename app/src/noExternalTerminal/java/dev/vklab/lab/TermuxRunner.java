package dev.vklab.lab;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.function.Consumer;

/** No terminal permission, service dispatch, or receiver in non-CLI builds. */
final class TermuxRunner {
    private TermuxRunner(){}
    enum Mode { INSTALL, LOGIN, CONNECT, CHECK }
    enum State { EXIT, ERROR, TIMEOUT, LOGIN_SENT, PERMISSION_REQUIRED, UNAVAILABLE }
    record Result(State state,int exitCode){}
    static boolean available(Activity activity){return false;}
    static boolean granted(Context context){return false;}
    static boolean requested(Context context){return false;}
    static void request(Activity activity){}
    static Ticket start(Activity activity,Mode mode,AcpLink link,Consumer<Result> done){
        var ticket=new Ticket();
        new Handler(Looper.getMainLooper()).post(()->{
            if(!ticket.cancelled)done.accept(new Result(State.UNAVAILABLE,-1));
        });
        return ticket;
    }
    static final class Ticket implements AutoCloseable {
        String label(){return "";}
        private volatile boolean cancelled;
        @Override public void close(){cancelled=true;}
    }
}
