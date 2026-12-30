package dev.vklab.lab;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.*;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import java.util.regex.*;
import static java.nio.charset.StandardCharsets.UTF_8;

@SuppressLint("AppCompatCustomView")
final class CodeEditor extends EditText {
    private final float dp;
    private final Paint thumb=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect dragArea=new Rect();
    private int dragId=-1;
    private float grab;
    private final Paint gutter = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Pattern TOKEN=Pattern.compile(
            "(//[^\\n]*|/\\*[\\s\\S]*?\\*/)|(\"(?:[^\"\\\\]|\\\\.)*\")|"+
            "(#(?:include|define|if|else|endif|version)|\\b(?:extern|void|static|float|const|auto|int|bool|for|if|else|return|while|break|unsigned|struct|constexpr|true|false|uniform|layout|in|out|vec[234]|mat[234])\\b)|"+
            "(\\b(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)[fFuU]?\\b)|"+
            "(\\b(?:Vk\\w+|VK_[A-Z_]+|Vec2|Color|input|screen|time|pc|gl_\\w+)\\b)|(\\b\\w+(?=\\())");
    private static final int[] HUES={0xff8494a9,0xff9adcac,0xffc8a4ff,0xffffb780,0xff75d5d6,0xff88b9ff};
    private int[] lineStarts={0};
    private int byteBudget=Project.SOURCE_LIMIT;
    void sourceBudget(int bytes){byteBudget=bytes;}

    // Never silently truncate a paste, including when it replaces a selection.
    boolean accepts(CharSequence src,int start,int end,CharSequence dest,int from,int to){
        int length=dest.length()-(to-from)+(end-start);
        if(length>byteBudget)return false;
        for(int i=start;i<end;i++)if(src.charAt(i)==0)return false;
        // One UTF-16 unit needs at most three UTF-8 bytes. Avoid copying ordinary edits.
        if(length<=byteBudget/3)return true;
        String next=new StringBuilder(length).append(dest,0,from).append(src,start,end)
            .append(dest,to,dest.length()).toString();
        return next.getBytes(UTF_8).length<=byteBudget;
    }
    private final Runnable paintLater=this::syntax;
    interface EditListener {
        void changed(String text,int start,int removed,int added,int selectionStart,int selectionEnd);
    }
    EditListener edited;
    java.util.function.Predicate<Boolean> history;

    @Override public boolean onTextContextMenuItem(int id){
        if(history!=null&&(id==android.R.id.undo||id==android.R.id.redo))
            return history.test(id==android.R.id.redo);
        return super.onTextContextMenuItem(id);
    }
    @Override public boolean onKeyShortcut(int keyCode,KeyEvent event){
        if(history!=null&&(keyCode==KeyEvent.KEYCODE_Z||keyCode==KeyEvent.KEYCODE_Y)&&
            (event.hasModifiers(KeyEvent.META_CTRL_ON)||
             keyCode==KeyEvent.KEYCODE_Z&&event.hasModifiers(KeyEvent.META_CTRL_ON|KeyEvent.META_SHIFT_ON))){
            history.test(keyCode==KeyEvent.KEYCODE_Y||event.isShiftPressed());
            return true;
        }
        return super.onKeyShortcut(keyCode,event);
    }

    CodeEditor(Context context) {
        super(context);
        dp=getResources().getDisplayMetrics().density;
        setBackgroundColor(0xff161923);
        setGravity(Gravity.TOP|Gravity.START);
        setTextColor(0xffe1e5f2);
        setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        setTransformationMethod(null);
        setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        setTypeface(Typeface.MONOSPACE);
        setTextSize(12.5f);
        setLineSpacing(3*dp,1f);
        setPadding((int)(38*dp),(int)(11*dp),(int)(14*dp),(int)(18*dp));
        setHorizontallyScrolling(false);
        setVerticalScrollBarEnabled(false);
        setTextDirection(TEXT_DIRECTION_LTR);
        setContentDescription("C++ 源码编辑器");
        setHighlightColor(0x665f78f0);
        setSaveEnabled(false);
        gutter.setTypeface(Typeface.MONOSPACE);
        gutter.setTextSize(getTextSize()*.85f);
        gutter.setTextAlign(Paint.Align.RIGHT);
        setFilters(new InputFilter[]{(src,start,end,dest,from,to)->{
            if(accepts(src,start,end,dest,from,to))return null;
            android.widget.Toast.makeText(context,"未更改 · 源码超出工程容量或含空字符",
                android.widget.Toast.LENGTH_SHORT).show();
            return dest.subSequence(from,to);
        }});
        addTextChangedListener(new TextWatcher(){
            private int from,to,start,removed,added;
            public void beforeTextChanged(CharSequence t,int s,int c,int a){
                from=getSelectionStart();to=getSelectionEnd();
            }
            public void onTextChanged(CharSequence t,int s,int b,int c){start=s;removed=b;added=c;}
            public void afterTextChanged(Editable t) {
                String text=t.toString();
                int count=1;
                for(int i=0;i<text.length();i++) if(text.charAt(i)=='\n') count++;
                int[] starts=new int[count];
                for(int i=0,j=1;i<text.length();i++) if(text.charAt(i)=='\n') starts[j++]=i+1;
                lineStarts=starts;
                removeCallbacks(paintLater);
                postDelayed(paintLater,80);
                if(edited!=null)edited.changed(text,start,removed,added,from,to);
            }
        });
    }

    boolean plainText;
    private void syntax() {
        Editable t=getText();
        for (ForegroundColorSpan s:t.getSpans(0,t.length(),ForegroundColorSpan.class)) t.removeSpan(s);
        if (plainText||t.length()>97000) return;
        Matcher m=TOKEN.matcher(t.toString());
        while (m.find()) {
            int n=1;
            while(m.start(n)<0) n++;
            t.setSpan(new ForegroundColorSpan(HUES[n-1]),m.start(),m.end(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }
    void reveal(int index){reveal(index,index);}
    void reveal(int index,int end){
        setSelection(Math.min(length(),index),Math.min(length(),end));
        Runnable move=()->{
            if(getLayout()==null||dragId!=-1||getSelectionStart()!=index||getSelectionEnd()!=end)return;
            int line=getLayout().getLineForOffset(index);
            scrollTo(0,Math.min(Math.max(0,getLayout().getHeight()+getTotalPaddingTop()+getTotalPaddingBottom()-getHeight()),
                Math.max(0,getLayout().getLineTop(Math.max(0,line-2)))));
        };
        post(move);postDelayed(move,170);
    }
    void jump(int line,int column) {
        int i=Math.max(0,Math.min(line-1,lineStarts.length-1));
        int end=i+1<lineStarts.length?lineStarts[i+1]-1:length();
        requestFocus();
        int pos=Math.min(lineStarts[i]+Math.max(0,column-1),end);
        setSelection(pos);
        bringPointIntoView(pos);
    }
    @Override protected void onDraw(Canvas c) {
        Layout layout=getLayout();
        if(layout!=null && lineStarts!=null) {
            int top=getScrollY()-getTotalPaddingTop(), bottom=top+getHeight();
            int first=layout.getLineForVertical(Math.max(0,top));
            int index=java.util.Arrays.binarySearch(lineStarts,layout.getLineStart(first));
            if(index<0) index=-index-1;
            gutter.setColor(0xff2b303f);
            c.drawRect(29*dp,getScrollY(),29*dp+1,getScrollY()+getHeight(),gutter);
            for(int i=index;i<lineStarts.length;i++) {
                int ln=layout.getLineForOffset(lineStarts[i]);
                if(layout.getLineTop(ln)>bottom) break;
                boolean active=hasFocus() && getSelectionStart()>=lineStarts[i] &&
                        (i+1==lineStarts.length||getSelectionStart()<lineStarts[i+1]);
                if(active) {
                    gutter.setColor(0x11998cf9);
                    c.drawRect(0,layout.getLineTop(ln)+getTotalPaddingTop(),getWidth(),
                        layout.getLineBottom(ln)+getTotalPaddingTop(),gutter);
                }
                gutter.setColor(active?0xffc6b3ff:0xff77839b);
                c.drawText(Integer.toString(i+1),22*dp,getTotalPaddingTop()+layout.getLineBaseline(ln),gutter);
            }
        }
        super.onDraw(c);
        drawScroller(c);
    }

    // Pixel layout (including soft wraps), independent of the cursor and Android selection handles.
    private int range(){
        Layout layout=getLayout();
        return layout==null?0:Math.max(0,layout.getHeight()+getTotalPaddingTop()+getTotalPaddingBottom()-getHeight());
    }
    private float thumbHeight(int range){
        float h=getHeight()-8*dp;
        return Math.min(h*.8f,Math.max(38*dp,h*getHeight()/(getHeight()+range)));
    }
    private float thumbTop(int range,float height){
        return 4*dp+(getHeight()-8*dp-height)*Math.max(0,Math.min(range,getScrollY()))/range;
    }
    private void drawScroller(Canvas c){
        int range=range();
        if(range==0||getHeight()<48*dp){
            if(!dragArea.isEmpty()){
                dragArea.setEmpty();setSystemGestureExclusionRects(java.util.List.of());
            }
            return;
        }
        float height=thumbHeight(range),top=thumbTop(range,height),x=getWidth()-7*dp;
        boolean held=dragId!=-1;
        int first=Math.max(0,(int)(top-6*dp)),last=Math.min(getHeight(),(int)(top+height+6*dp));
        if(dragArea.top!=first||dragArea.bottom!=last||dragArea.right!=getWidth()){
            dragArea.set((int)(getWidth()-24*dp),first,getWidth(),last);
            setSystemGestureExclusionRects(java.util.List.of(new Rect(dragArea)));
        }
        c.save();
        c.translate(getScrollX(),getScrollY());
        thumb.setColor(0xff30394c);
        c.drawRoundRect(x-dp,4*dp,x+dp,getHeight()-4*dp,dp,dp,thumb);
        float radius=dp*(held?5:3);
        thumb.setColor(held?StudioUi.MINT:0xff93a3be);
        c.drawRoundRect(x-radius,top,x+radius,top+height,radius,radius,thumb);
        if(held){
            int row=getLayout().getLineForVertical(getScrollY());
            int line=java.util.Arrays.binarySearch(lineStarts,getLayout().getLineStart(row));
            String value="行 "+(line<0?-line-1:line+1);
            thumb.setTextSize(13*dp);
            float y=top+height/2,right=x-14*dp,left=right-thumb.measureText(value)-20*dp;
            c.drawRoundRect(left,y-15*dp,right,y+15*dp,7*dp,7*dp,thumb);
            thumb.setColor(StudioUi.BG);
            c.drawText(value,left+10*dp,y+5*dp,thumb);
        }
        c.restore();
    }

    @Override public boolean onTouchEvent(MotionEvent event){
        int action=event.getActionMasked(),range=range();
        if(action==MotionEvent.ACTION_DOWN&&range>0&&getHeight()>=48*dp){
            float height=thumbHeight(range),top=thumbTop(range,height),y=event.getY();
            if(event.getX()>=getWidth()-24*dp&&y>=top-6*dp&&y<=top+height+6*dp){
                dragId=event.getPointerId(0);
                grab=y-top;
                getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return true;
            }
        }
        if(dragId==-1)return super.onTouchEvent(event);
        int index=event.findPointerIndex(dragId);
        if(index>=0&&range>0&&(action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP)){
            float travel=getHeight()-8*dp-thumbHeight(range);
            float fraction=(event.getY(index)-grab-4*dp)/Math.max(1,travel);
            scrollTo(0,Math.round(range*Math.max(0,Math.min(1,fraction))));
        }
        if(index<0||action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||
                (action==MotionEvent.ACTION_POINTER_UP&&index==event.getActionIndex())){
            dragId=-1;
            getParent().requestDisallowInterceptTouchEvent(false);
            invalidate();
        }
        return true;
    }
}
