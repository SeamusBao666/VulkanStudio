package dev.vklab.lab;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

/** One packet per Android event. Pointer positions in the event array may change on every dispatch. */
final class TouchPacket {
    private final long[] start=new long[32];
    private final float[] x=new float[32], y=new float[32];
    private final int slop;
    private int tracked,active;

    TouchPacket(Context context){ slop=ViewConfiguration.get(context).getScaledTouchSlop(); }
    void reset(){ tracked=active=0; }
    boolean active(){return active!=0;}

    // One IPC per dispatch including batched MOVE samples. Keep the Android
    // pointer array and action index intact. Coordinates can leave the view.
    static int[] events(MotionEvent e,int generation){
        int count=e.getPointerCount();
        int history=e.getHistorySize();
        // More samples than the native FIFO can retain: signal overflow without
        // constructing an unbounded Binder transaction.
        if(history>=256)return new int[0];
        int stride=14+12*count;
        int[] packet=new int[stride*(history+1)];
        for(int h=0,k=0;h<=history;h++){
            boolean last=h==history;
            long time=last?e.getEventTime():e.getHistoricalEventTime(h);
            packet[k++]=last||e.getActionMasked()==MotionEvent.ACTION_HOVER_MOVE?e.getActionMasked():MotionEvent.ACTION_MOVE;
            packet[k++]=last?e.getActionIndex():0;
            packet[k++]=count;
            packet[k++]=(int)time;
            packet[k++]=(int)(time>>>32);
            packet[k++]=e.getSource();
            packet[k++]=e.getButtonState();
            packet[k++]=e.getMetaState();
            packet[k++]=e.getFlags();
            packet[k++]=e.getActionButton();
            packet[k++]=generation;
            packet[k++]=e.getDeviceId();
            packet[k++]=(int)e.getDownTime();
            packet[k++]=(int)(e.getDownTime()>>>32);
            for(int i=0;i<count;i++){
                packet[k++]=e.getPointerId(i);
                packet[k++]=e.getToolType(i);
                for(int axis:AXES){
                    float value=last?e.getAxisValue(axis,i):e.getHistoricalAxisValue(axis,i,h);
                    packet[k++]=Float.floatToRawIntBits(value);
                }
            }
        }
        return packet;
    }
    private static final int[] AXES={MotionEvent.AXIS_X,MotionEvent.AXIS_Y,MotionEvent.AXIS_PRESSURE,
        MotionEvent.AXIS_SIZE,MotionEvent.AXIS_TOUCH_MAJOR,MotionEvent.AXIS_TOUCH_MINOR,
        MotionEvent.AXIS_ORIENTATION,MotionEvent.AXIS_TILT,MotionEvent.AXIS_HSCROLL,MotionEvent.AXIS_VSCROLL};

    long[] encode(MotionEvent event,int width,int height){
        int action=event.getActionMasked(),changed=event.getActionIndex();
        if(action==MotionEvent.ACTION_DOWN)reset();
        if(action==MotionEvent.ACTION_CANCEL||width<=0||height<=0){reset();return new long[0];}
        long[] points=new long[event.getPointerCount()];
        int count=0;
        for(int i=0;i<points.length;i++){
            int id=event.getPointerId(i);
            if(id<0||id>=32){reset();return new long[0];}
            float px=event.getX(i),py=event.getY(i);
            boolean press=i==changed&&(action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_POINTER_DOWN);
            boolean release=i==changed&&(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_POINTER_UP);
            if(press){
                start[id]=event.getEventTime();
                x[id]=px;y[id]=py;
                tracked|=1<<id;
                active|=1<<id;
            }
            // A resize or pause clears the gesture. Android can still send MOVE
            // and POINTER_UP for a finger whose DOWN belonged to the old surface.
            if((active&(1<<id))==0)continue;
            for(int h=0;h<event.getHistorySize();h++)
                moved(id,event.getHistoricalX(i,h),event.getHistoricalY(i,h));
            moved(id,px,py);
            boolean tap=release&&(tracked&(1<<id))!=0&&(event.getFlags()&MotionEvent.FLAG_CANCELED)==0
                &&event.getEventTime()-start[id]<=300;
            if(release){tracked&=~(1<<id);active&=~(1<<id);}
            // See studio_input.hpp. A lifted point keeps its last position and an edge, never 'down'.
            int flags=(release?4:1)|(press?2:0)|(tap?8:0);
            points[count++]=unit(px,width)|(unit(py,height)<<16)|((long)id<<32)|((long)flags<<37);
        }
        return count==points.length?points:java.util.Arrays.copyOf(points,count);
    }

    private void moved(int id,float px,float py){
        float dx=x[id]-px,dy=y[id]-py;
        if(dx*dx+dy*dy>slop*slop)tracked&=~(1<<id);
    }
    private static long unit(float value,int size){
        return Math.max(0,Math.min(65535,Math.round(65535f*value/size)));
    }
}
