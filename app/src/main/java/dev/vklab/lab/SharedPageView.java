package dev.vklab.lab;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.view.MotionEvent;
import android.view.inputmethod.*;
import android.widget.ImageView;

/** Human-only display and touch surface for the current authorized tab. A local
 * refresh never creates a deviceFrame, calls a model or grants the model input. */
final class SharedPageView extends ImageView {
    private final WebDock dock;
    private final Matrix inverse=new Matrix();
    private BrowserWindow gesture,editor,source;
    private Bitmap pixels;
    private int generation,editDocument,editSession;
    private final Runnable redraw=this::sample;
    SharedPageView(StudioActivity activity,WebDock dock){
        super(activity);this.dock=dock;
        setScaleType(ScaleType.FIT_CENTER);
        setFocusableInTouchMode(true);
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        setImportantForContentCapture(IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
    }
    void display(Bitmap picture){
        var current=dock.interactive();
        if(source!=current)cancelGesture();
        if(editor!=null&&(editor!=current||editor.document()!=editDocument))endTyping();
        source=current;
        if(pixels!=picture){pixels=picture;setImageBitmap(picture);}
    }
    void refresh(){
        generation++;
        removeCallbacks(redraw);
        post(redraw);
    }
    void suspend(){
        generation++;
        removeCallbacks(redraw);
        cancelGesture();
        endTyping();
        source=null;pixels=null;setImageDrawable(null);
    }
    private void sample(){
        if(!isShown())return;
        var target=dock.interactive();
        int ticket=generation;
        if(target!=null&&target.preview(picture->post(()->{
            if(ticket!=generation||!isShown())return;
            if(target==dock.interactive()){
                if(picture==null){cancelGesture();endTyping();}
                display(picture);
            }
            postDelayed(redraw,gesture==null?80:32);
        })))return;
        postDelayed(redraw,160);
    }
    private void cancelGesture(){
        if(gesture==null)return;
        long now=android.os.SystemClock.uptimeMillis();
        var cancel=MotionEvent.obtain(now,now,MotionEvent.ACTION_CANCEL,0,0,0);
        try{gesture.local(cancel);}finally{cancel.recycle();gesture=null;}
    }
    @Override @android.annotation.SuppressLint("ClickableViewAccessibility")
    public boolean onTouchEvent(MotionEvent event){
        int kind=event.getActionMasked();
        var target=dock.interactive();
        if(target==null||source!=target||pixels==null||getDrawable()==null){
            cancelGesture();return false;
        }
        if(kind==MotionEvent.ACTION_DOWN){
            cancelGesture();
            var bounds=getDrawable().getBounds();
            if(bounds.isEmpty()||!getImageMatrix().invert(inverse))return false;
            inverse.postScale((float)pixels.getWidth()/bounds.width(),(float)pixels.getHeight()/bounds.height());
            float[] pt={event.getX(),event.getY()};inverse.mapPoints(pt);
            if(pt[0]<0||pt[1]<0||pt[0]>=pixels.getWidth()||pt[1]>=pixels.getHeight())return false;
            endTyping();
            gesture=target;
        }
        if(gesture!=target){cancelGesture();return false;}
        var mapped=MotionEvent.obtain(event);
        boolean sent;
        try{mapped.transform(inverse);sent=target.local(mapped);}finally{mapped.recycle();}
        if(!sent||kind==MotionEvent.ACTION_UP||kind==MotionEvent.ACTION_CANCEL)gesture=null;
        if(sent&&kind==MotionEvent.ACTION_DOWN)dock.edited(target);
        if(sent&&kind==MotionEvent.ACTION_UP){
            postDelayed(()->{
                if(target!=dock.interactive()||gesture!=null)return;
                target.editor(edit->{
                    if(!edit||target!=dock.interactive())return;
                    editor=target;editDocument=target.document();editSession++;
                    dock.typing();
                    post(()->{
                        if(editor!=target||target!=dock.interactive())return;
                        requestFocus();
                        var ime=getContext().getSystemService(InputMethodManager.class);
                        ime.restartInput(this);ime.showSoftInput(this,InputMethodManager.SHOW_IMPLICIT);
                    });
                });
            },180);
        }
        return sent;
    }
    boolean endTyping(){
        if(editor==null)return false;
        editor=null;
        getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(),0);
        clearFocus();
        return true;
    }
    @Override public boolean onCheckIsTextEditor(){return editor!=null;}
    @Override public InputConnection onCreateInputConnection(EditorInfo info){
        var target=editor;
        if(target==null||target!=dock.interactive()||target.document()!=editDocument)return null;
        int session=editSession;
        var connection=target.keyboard(info);
        if(connection==null)return null;
        info.imeOptions|=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_FLAG_NO_EXTRACT_UI;
        return new InputConnectionWrapper(connection,false){
            @Override public android.os.Handler getHandler(){return SharedPageView.this.getHandler();}
            private boolean edit(){
                if(editor!=target||target!=dock.interactive()||session!=editSession||target.document()!=editDocument)return false;
                dock.edited(target);return true;
            }
            @Override public boolean commitText(CharSequence value,int position){
                return edit()&&super.commitText(value,position);
            }
            @Override public boolean setComposingText(CharSequence value,int position){
                return edit()&&super.setComposingText(value,position);
            }
            @Override public boolean sendKeyEvent(android.view.KeyEvent key){
                return edit()&&super.sendKeyEvent(key);
            }
            @Override public boolean performEditorAction(int code){
                return edit()&&super.performEditorAction(code);
            }
            @Override public boolean deleteSurroundingText(int before,int after){
                return edit()&&super.deleteSurroundingText(before,after);
            }
        };
    }
}
