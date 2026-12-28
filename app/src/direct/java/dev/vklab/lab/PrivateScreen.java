package dev.vklab.lab;

import android.content.Context;
import android.graphics.*;
import android.hardware.display.*;
import android.media.Image;
import android.media.ImageReader;
import android.os.*;
import android.view.Display;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.UUID;
import static dev.vklab.lab.DeviceControlBackend.*;

/** Non-secure and own-content-only. No MediaProjection, system screenshot or screen recording. */
final class PrivateScreen implements AutoCloseable {
    private final String name="Studio-"+UUID.randomUUID();
    private VirtualDisplay display;
    private ImageReader reader;
    private final HandlerThread thread=new HandlerThread("Studio-private-screen");
    private Bitmap pending;
    private boolean closed;
    private Image latest;
    private int id=-1;

    synchronized void open(Context context,Runnable lost) throws IOException {
        if(closed||display!=null)throw new IOException();
        thread.start();
        var handler=new Handler(thread.getLooper());
        reader=ImageReader.newInstance(WIDTH,HEIGHT,PixelFormat.RGBA_8888,3);
        reader.setOnImageAvailableListener(this::image,handler);
        display=context.getSystemService(DisplayManager.class).createVirtualDisplay(
            name,WIDTH,HEIGHT,160,reader.getSurface(),DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY|
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,new VirtualDisplay.Callback(){
                @Override public void onStopped(){lost.run();}
                @Override public void onPaused(){lost.run();}
            },handler);
        if(display==null)throw new IOException();
        id=display.getDisplay().getDisplayId();
        if(id()<=0)throw new IOException();
    }
    synchronized int id(){
        if(closed||display==null||id<=0||reader==null||!reader.getSurface().isValid())return -1;
        Display d=display.getDisplay();
        return d!=null&&d.isValid()&&d.getDisplayId()==id&&name.equals(d.getName())&&
            (d.getFlags()&(Display.FLAG_PRIVATE|Display.FLAG_SECURE))==Display.FLAG_PRIVATE&&
            d.getMode().getPhysicalWidth()==WIDTH&&d.getMode().getPhysicalHeight()==HEIGHT?id:-1;
    }
    private synchronized void image(ImageReader source){
        if(closed||reader!=source)return;
        // Static Android views do not continually submit identical frames. Hold one opaque buffer,
        // and only read its pixels when view/send has verified the target on this display.
        Image image=source.acquireLatestImage();
        if(image==null)return;
        if(latest!=null)latest.close();
        latest=image;
        notifyAll();
    }
    private synchronized Bitmap next(long end)throws Exception{
        while(latest==null&&pending==null&&!closed){
            long remaining=end-SystemClock.elapsedRealtime();
            if(remaining<=0)throw new Changed();
            wait(remaining);
        }
        if(id()<=0)throw new IOException();
        if(latest==null)return pending;
        try(Image image=latest){
            latest=null;
            var plane=image.getPlanes()[0];
            int stride=plane.getRowStride();
            if(plane.getPixelStride()!=4||stride<WIDTH*4||image.getWidth()!=WIDTH||image.getHeight()!=HEIGHT)
                throw new IllegalStateException();
            ByteBuffer data=plane.getBuffer();
            if(stride!=WIDTH*4){
                var packed=ByteBuffer.allocate(WIDTH*HEIGHT*4);
                int start=data.position();
                for(int y=0;y<HEIGHT;y++){
                    int offset=start+y*stride;
                    ByteBuffer row=data.duplicate();
                    row.position(offset);
                    row.limit(offset+WIDTH*4);
                    packed.put(row);
                }
                packed.flip();
                data=packed;
            }
            var frame=Bitmap.createBitmap(WIDTH,HEIGHT,Bitmap.Config.ARGB_8888);
            frame.copyPixelsFromBuffer(data);
            pending=frame;
        }catch(RuntimeException invalid){pending=null;}
        if(pending==null)throw new IOException();
        return pending;
    }
    Bitmap stable()throws Exception{
        long end=SystemClock.elapsedRealtime()+2500;
        Bitmap last=next(end);
        do{
            Thread.sleep(100);
            Bitmap frame=next(end);
            if(last==frame||last.sameAs(frame))return frame;
            last=frame;
        }while(SystemClock.elapsedRealtime()<end);
        throw new Changed();
    }
    @Override public synchronized void close(){
        if(closed)return;
        closed=true;
        notifyAll();
        if(latest!=null){latest.close();latest=null;}
        if(display!=null)display.release();
        if(reader!=null)reader.close();
        pending=null;
        thread.quitSafely();
    }
}
