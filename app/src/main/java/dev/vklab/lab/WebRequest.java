package dev.vklab.lab;

import android.os.Handler;
import android.os.Looper;
import dev.vklab.lab.web.PublicWeb;
import dev.vklab.lab.web.WebFailure;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/** A public read owns its transport. Stop interrupts the wait and cancels active sockets. */
final class WebRequest<T> implements AutoCloseable {
    interface Read<T> { T run(PublicWeb web) throws WebFailure; }
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Thread worker;
    private volatile PublicWeb client;
    private volatile boolean closed;

    WebRequest(Supplier<PublicWeb> factory,long timeout,Read<T> read,BiConsumer<T,WebFailure> done){
        worker=new Thread(()->{
            if(closed)return;
            try(PublicWeb connection=factory.get()){
                client=connection;
                if(closed)return;
                T value=read.run(connection);
                main.post(()->{if(!closed)done.accept(value,null);});
            }catch(WebFailure failure){
                main.post(()->{if(!closed)done.accept(null,failure);});
            }catch(RuntimeException|LinkageError unavailable){
                main.post(()->{if(!closed)done.accept(null,new WebFailure("unavailable",0));});
            }finally{client=null;}
        },"Studio-public-read");
        // Keep the UI deadline independent of the platform resolver. Even if DNS
        // finishes late, no data can get through after cancellation.
        main.postDelayed(()->{
            if(!closed){close();done.accept(null,new WebFailure("timeout",0));}
        },timeout);
        worker.start();
    }
    @Override public void close(){
        closed=true;
        worker.interrupt();
        PublicWeb active=client;
        if(active!=null)active.close();
        main.removeCallbacksAndMessages(null);
    }
}
