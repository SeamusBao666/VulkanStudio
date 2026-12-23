package dev.vklab.lab;

import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.List;
import static dev.vklab.lab.StudioUi.*;

/** One axis per scroller. Let Android handle ordinary clicks and scrolls until a real long press. */
@android.annotation.SuppressLint("ViewConstructor") // Owner and data source are supplied programmatically.
final class DragSort extends FrameLayout {
    private final StudioUi ui;
    private final ViewGroup scroll,rows;
    private final boolean horizontal;
    private final LibraryOrder order;
    Runnable reload;
    private List<String> all=List.of(),visible=List.of();
    private final Rect bounds=new Rect(),origin=new Rect(),target=new Rect();
    private final Paint paint=new Paint();
    private float down,point;
    private boolean touching,multi,moved;
    private String from,to;
    private Runnable menu;
    private Bitmap preview;

    DragSort(StudioUi ui,ViewGroup scroll,ViewGroup rows,LibraryOrder order){
        super(ui.a);
        this.ui=ui;this.scroll=scroll;this.rows=rows;this.order=order;
        horizontal=scroll instanceof HorizontalScrollView;
        addView(scroll,new LayoutParams(ui.match,ui.match));
    }
    void items(List<String> keys,List<String> filtered){
        cancel();
        all=List.copyOf(keys);
        visible=List.copyOf(filtered);
    }
    void bind(View row,View handle,String key,String title,Runnable manage){
        row.setTag(key);
        Runnable options=manage!=null?manage:()->options(key,title);
        handle.setOnLongClickListener(v->{
            if(!touching){options.run();return true;} // keyboard, accessibility or ui_long
            if(multi||!row.isAttachedToWindow()||!visible.contains(key))return true;
            from=to=key;
            menu=options;
            requestDisallowInterceptTouchEvent(true);
            locate(row,origin);
            target.set(origin);
            preview=Bitmap.createBitmap(row.getWidth(),row.getHeight(),Bitmap.Config.ARGB_8888);
            row.setPressed(false);
            // View.draw expects its parent to account for the child's own scroll. A centered
            // single-line TextView can have a large scrollX even when all of its text fits.
            Canvas canvas=new Canvas(preview);
            canvas.translate(-row.getScrollX(),-row.getScrollY());
            row.draw(canvas);
            invalidate();
            return true;
        });
    }
    void options(String key,String title){
        int at=visible.indexOf(key),last=visible.size()-1;
        if(at<0)return;
        var names=new java.util.ArrayList<String>();
        var moves=new java.util.ArrayList<Integer>();
        if(at>0){names.add(horizontal?ui.a.getString(R.string.ui_move_left):ui.a.getString(R.string.ui_move_up));moves.add(at-1);}
        if(at<last){names.add(horizontal?ui.a.getString(R.string.ui_move_right):ui.a.getString(R.string.ui_move_down));moves.add(at+1);}
        if(at>1){names.add(ui.a.getString(R.string.ui_move_to_start));moves.add(0);}
        if(at<last-1){names.add(ui.a.getString(R.string.ui_move_to_end));moves.add(last);}
        names.add(ui.a.getString(R.string.ui_reset_order));
        var snapshot=visible;
        ui.a.controlMenu(title,names,StudioControls.LIBRARY,i->{
            if(!isAttachedToWindow()||visible!=snapshot)return;
            if(i==moves.size())order.reset();
            else order.move(all,visible,key,visible.get(moves.get(i)));
            reload.run();
        });
    }
    private void locate(View row,Rect out){
        // Include the child's internal scroll (notably centered single-line TextViews).
        row.getDrawingRect(out);
        offsetDescendantRectToMyCoords(row,out);
    }
    private int size(){return horizontal?getWidth():getHeight();}
    private void update(){
        removeCallbacks(tick);
        float best=Float.MAX_VALUE;
        for(int i=0;i<rows.getChildCount();i++){
            View row=rows.getChildAt(i);
            if(!(row.getTag() instanceof String key)||!visible.contains(key))continue;
            locate(row,bounds);
            float delta=Math.abs(point-(horizontal?bounds.centerX():bounds.centerY()));
            if(delta<best){best=delta;to=key;target.set(bounds);}
        }
        invalidate();
        int edge=Math.min(ui.dp(36),size()/4);
        if(point<edge||point>size()-edge)postOnAnimation(tick);
    }
    private final Runnable tick=this::autoScroll;
    private void autoScroll(){
        int dir=point<size()/2?-1:1;
        if(from==null||!(horizontal?scroll.canScrollHorizontally(dir):scroll.canScrollVertically(dir)))return;
        int step=ui.dp(6)*dir;
        if(scroll instanceof ListView list)list.scrollListBy(step);
        else scroll.scrollBy(horizontal?step:0,horizontal?0:step);
        update();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        point=horizontal?event.getX():event.getY();
        if(action==MotionEvent.ACTION_DOWN){cancel();touching=true;multi=false;down=point;}
        if(action==MotionEvent.ACTION_POINTER_DOWN)multi=true;
        boolean end=action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL;
        if(from==null){
            if(end)touching=false;
            return super.dispatchTouchEvent(event);
        }
        if(!multi&&action!=MotionEvent.ACTION_CANCEL){
            if(Math.abs(point-down)>ViewConfiguration.get(getContext()).getScaledTouchSlop())moved=true;
            if(moved)update();
        }
        if(end||multi){
            MotionEvent stop=MotionEvent.obtain(event);
            stop.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(stop);
            stop.recycle();
            String source=from,dest=to;
            Runnable options=menu;
            boolean drag=moved;
            cancel();
            if(!multi&&action==MotionEvent.ACTION_UP){
                if(!drag)options.run();
                else if(!source.equals(dest)){order.move(all,visible,source,dest);reload.run();}
            }
        }
        return true;
    }
    private void cancel(){
        touching=false;
        if(from==null)return;
        requestDisallowInterceptTouchEvent(false);
        removeCallbacks(tick);
        from=to=null;menu=null;preview=null;moved=false;
        invalidate();
    }
    @Override protected void onDetachedFromWindow(){cancel();super.onDetachedFromWindow();}
    @Override protected void onSizeChanged(int w,int h,int ow,int oh){cancel();super.onSizeChanged(w,h,ow,oh);}
    @Override protected void dispatchDraw(Canvas canvas){
        super.dispatchDraw(canvas);
        if(preview==null)return;
        int start=horizontal?origin.left:origin.top;
        int offset=Math.max(-start,Math.min(Math.round(point-down),size()-start-(horizontal?origin.width():origin.height())));
        bounds.set(origin);
        bounds.offset(horizontal?offset:0,horizontal?0:offset);
        paint.setColor(0xec26384a);
        canvas.drawRoundRect(new RectF(bounds),ui.dp(8),ui.dp(8),paint);
        paint.setAlpha(206);
        canvas.drawBitmap(preview,bounds.left,bounds.top,paint);
        paint.setColor(0x303ee3bd);
        canvas.drawRect(bounds,paint);
        paint.setColor(MINT);
        boolean after=visible.indexOf(from)<visible.indexOf(to);
        int line=ui.dp(2);
        if(horizontal){
            int x=after?target.right:target.left;
            canvas.drawRect(x-line,target.top,x+line,target.bottom,paint);
        }else{
            int y=after?target.bottom:target.top;
            canvas.drawRect(target.left,y-line,target.right,y+line,paint);
        }
    }
}
