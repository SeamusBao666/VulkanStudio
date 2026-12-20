package dev.vklab.lab;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.*;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import java.util.regex.*;

@SuppressLint("AppCompatCustomView")
final class CodeEditor extends EditText {
    private final float dp;
    private final Paint gutter = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Pattern TOKEN=Pattern.compile(
            "(//[^\\n]*|/\\*[\\s\\S]*?\\*/)|(\"(?:[^\"\\\\]|\\\\.)*\")|"+
            "(#(?:include|define|if|else|endif|version)|\\b(?:extern|void|static|float|const|auto|int|bool|for|if|else|return|while|break|unsigned|struct|constexpr|true|false|uniform|layout|in|out|vec[234]|mat[234])\\b)|"+
            "(\\b(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)[fFuU]?\\b)|"+
            "(\\b(?:Vk\\w+|VK_[A-Z_]+|Vec2|Color|input|screen|time|pc|gl_\\w+)\\b)|(\\b\\w+(?=\\())");
    private static final int[] HUES={0xff8494a9,0xff9adcac,0xffc8a4ff,0xffffb780,0xff75d5d6,0xff88b9ff};
    private int[] lineStarts={0};
    private final Runnable paintLater=this::syntax;
    Runnable edited;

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
        setPadding((int)(38*dp),(int)(11*dp),(int)(8*dp),(int)(18*dp));
        setHorizontallyScrolling(false);
        setTextDirection(TEXT_DIRECTION_LTR);
        setContentDescription("C++ 源码编辑器");
        setHighlightColor(0x665f78f0);
        setSaveEnabled(false);
        gutter.setTypeface(Typeface.MONOSPACE);
        gutter.setTextSize(getTextSize()*.85f);
        gutter.setTextAlign(Paint.Align.RIGHT);
        setFilters(new InputFilter[]{new InputFilter.LengthFilter(262144)});
        addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence t,int s,int c,int a) {}
            public void onTextChanged(CharSequence t,int s,int b,int c) {}
            public void afterTextChanged(Editable t) {
                String text=t.toString();
                int count=1;
                for(int i=0;i<text.length();i++) if(text.charAt(i)=='\n') count++;
                int[] starts=new int[count];
                for(int i=0,j=1;i<text.length();i++) if(text.charAt(i)=='\n') starts[j++]=i+1;
                lineStarts=starts;
                removeCallbacks(paintLater);
                postDelayed(paintLater,80);
                if (edited!=null) edited.run();
            }
        });
    }

    private void syntax() {
        Editable t=getText();
        for (ForegroundColorSpan s:t.getSpans(0,t.length(),ForegroundColorSpan.class)) t.removeSpan(s);
        if (t.length()>97000) return;
        Matcher m=TOKEN.matcher(t.toString());
        while (m.find()) {
            int n=1;
            while(m.start(n)<0) n++;
            t.setSpan(new ForegroundColorSpan(HUES[n-1]),m.start(),m.end(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }
    void reveal(int index){
        setSelection(Math.min(length(),index));
        Runnable move=()->{
            if(getLayout()==null||getSelectionStart()!=index)return;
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
    }
}
