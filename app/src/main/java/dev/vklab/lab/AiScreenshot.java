package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.view.View;
import android.widget.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import static dev.vklab.lab.StudioUi.*;

/** User-selected frozen frame, scoped to this project. Never capture system UI or account screens. */
final class AiScreenshot {
    static final int PICK=8;
    private final StudioActivity a;
    private final StudioUi ui;
    private final CheckBox toggle;
    private final ImageView thumb;
    private final TextView source,change,retake;
    private final LinearLayout preview;
    private final Runnable changed;
    private Bitmap frame;
    private int revision;
    private boolean picking,updating,capturing;

    AiScreenshot(StudioActivity activity,StudioUi views,CheckBox toggle,LinearLayout parent,Runnable changed){
        this.a=activity;this.ui=views;this.toggle=toggle;this.changed=changed;
        preview=ui.box(false,BG);preview.setBackground(ui.round(BG,9));
        ui.pad(preview,6,4,4,4);
        thumb=new ImageView(a);thumb.setContentDescription("预览已选截图");
        thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
        thumb.setOnClickListener(v->inspect());
        preview.addView(thumb,ui.params(61,52));
        source=ui.label("",12,MUTED,false);ui.pad(source,10,0,2,0);
        source.setSingleLine(false);source.setMaxLines(2);
        preview.addView(source,ui.weight(true,1));
        retake=ui.action("重截",MINT,"",v->capture());
        retake.setContentDescription("重新截取当前运行画面");
        preview.addView(retake,ui.params(49,44));
        change=ui.action("选图",LILAC,"",v->pick());
        change.setContentDescription("选择本机图片");
        preview.addView(change,ui.params(49,44));
        parent.addView(preview,ui.params(ui.match,60));
        preview.setVisibility(View.GONE);
        toggle.setOnCheckedChangeListener((button,on)->{
            if(updating)return;
            if(!on){clear();return;}
            capture();
        });
    }
    void placePreview(LinearLayout parent,int index){
        if(preview.getParent()==parent)return;
        if(preview.getParent() instanceof LinearLayout old)old.removeView(preview);
        parent.addView(preview,index);
    }
    void capture(){
        int request=++revision;
        capturing=true;
        a.currentFrame(image->{
            if(request==revision)capturing=false;
            if(request!=revision||a.isDestroyed()||!toggle.isEnabled()){
                if(image!=null)image.recycle();
                if(request==revision&&frame==null)clear();
                return;
            }
            captured(image);
        });
    }
    private void captured(Bitmap current){
        if(current==null){
            if(frame!=null){a.hint("没有可截取的画面，保留原图");return;}
            clear();
            new AlertDialog.Builder(a).setTitle("当前没有可截取的运行画面")
                .setMessage("运行图形工程并展开视窗后可截取当前帧。也可以从本机选择一张截图。")
                .setPositiveButton("选择图片",(d,i)->pick()).setNegativeButton("取消",null).show();
        }else select(current,"已截取 "+android.text.format.DateFormat.format("HH:mm:ss",System.currentTimeMillis()));
    }
    Bitmap selected(){return toggle.isChecked()&&!capturing?frame:null;}
    void enabled(boolean enable){
        toggle.setEnabled(enable);change.setEnabled(enable);retake.setEnabled(enable);
    }
    void clear(){
        revision++;picking=false;capturing=false;frame=null;thumb.setImageDrawable(null);
        updating=true;toggle.setChecked(false);updating=false;
        preview.setVisibility(View.GONE);changed.run();
    }
    private void select(Bitmap image,String label){
        revision++;frame=image;
        thumb.setImageBitmap(image);
        source.setText(label+"\n"+image.getWidth()+" × "+image.getHeight());
        updating=true;toggle.setChecked(true);updating=false;
        a.hideKeyboard();
        preview.setVisibility(View.VISIBLE);changed.run();
        preview.post(()->{
            if(preview.isShown())preview.requestRectangleOnScreen(
                new Rect(0,0,preview.getWidth(),preview.getHeight()),true);
        });
    }
    void inspect(){
        if(frame==null)return;
        ImageView view=new ImageView(a);view.setImageBitmap(frame);
        view.setAdjustViewBounds(true);view.setMaxHeight(ui.root.getHeight()*2/3);
        new AlertDialog.Builder(a).setTitle("将发送这张截图").setView(view)
            .setPositiveButton("返回",null).show();
    }
    void pick(){
        revision++;capturing=false;
        picking=true;
        try{a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType("image/*").addCategory(Intent.CATEGORY_OPENABLE),PICK);}
        catch(ActivityNotFoundException e){picking=false;a.hint("无法打开图片选择器");}
    }
    void picked(Uri uri){
        if(!picking)return;
        picking=false;
        if(uri==null||!"content".equals(uri.getScheme()))return;
        int request=++revision;
        new Thread(()->{
            try{
                Bitmap image=ImageDecoder.decodeBitmap(ImageDecoder.createSource(a.getContentResolver(),uri),
                    (decoder,info,unused)->{
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        int w=info.getSize().getWidth(),h=info.getSize().getHeight();
                        float scale=Math.min(1f,1280f/Math.max(w,h));
                        decoder.setTargetSize(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)));
                    });
                a.runOnUiThread(()->{
                    if(request==revision&&!a.isDestroyed()&&toggle.isEnabled())select(image,"本机图片");
                });
            }catch(IOException|RuntimeException e){
                a.runOnUiThread(()->{if(request==revision)a.hint("无法读取这张图片");});
            }
        },"Choose-Screenshot").start();
    }
    static byte[] png(Bitmap image)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        if(!image.compress(Bitmap.CompressFormat.PNG,100,out)||out.size()>8*1024*1024)
            throw new IOException("无法编码截图，请换一张更小的图片");
        return out.toByteArray();
    }
    static String dataUrl(Bitmap image)throws IOException{
        return image==null?null:"data:image/png;base64,"+Base64.getEncoder().encodeToString(png(image));
    }
}
