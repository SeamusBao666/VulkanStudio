package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.net.Uri;
import android.provider.MediaStore;
import android.view.View;
import android.widget.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import static dev.vklab.lab.StudioUi.*;

/** The composer owns the selection. A picker result never sends a request on its own. */
final class AiScreenshot {
    static final int PICK=8, CAMERA=48;
    private final StudioActivity a;
    private final StudioUi ui;
    private final CheckBox toggle;
    private final TextView change,capture;
    private final LinearLayout preview;
    private final Runnable changed;
    private List<AiImage> images=List.of();
    private volatile int revision;
    private int picking;
    private boolean updating,preparing;

    AiScreenshot(StudioActivity activity,StudioUi views,CheckBox toggle,LinearLayout parent,Runnable changed){
        this.a=activity;this.ui=views;this.toggle=toggle;this.changed=changed;
        preview=ui.box(false,BG);preview.setBackground(ui.round(BG,9));
        ui.pad(preview,4,2,4,2);
        capture=ui.action(a.getString(R.string.ai_add_frame),MINT,"",v->capture());
        capture.setContentDescription(a.getString(R.string.ui_capture_viewport));
        preview.addView(capture,ui.params(54,48));
        change=ui.action(a.getString(R.string.ui_image_label),LILAC,"",v->pick());
        change.setContentDescription(a.getString(R.string.ui_choose_image));
        preview.addView(change,ui.params(50,48));
        parent.addView(preview,ui.params(ui.match,60));
        preview.setVisibility(View.GONE);
        toggle.setOnCheckedChangeListener((button,on)->{
            if(updating)return;
            if(!on){clear();return;}
            if(a.controls.clicking()){clear();return;}
            capture();
        });
    }
    void placePreview(LinearLayout parent,int index){
        if(preview.getParent()==parent)return;
        if(preview.getParent() instanceof LinearLayout old)old.removeView(preview);
        parent.addView(preview,index);
    }
    boolean preparing(){return preparing||picking!=0;}
    List<AiImage> selected(){return images;}
    void enabled(boolean enable){
        toggle.setEnabled(enable);change.setEnabled(enable);capture.setEnabled(enable);
    }
    private boolean usable(){
        return !a.controls.clicking()&&!a.isDestroyed()&&toggle.isEnabled();
    }
    void clear(){revision++;picking=0;preparing=false;show(List.of());}
    void restoreSelection(List<AiImage> unsent){show(unsent);}
    private void remove(int index){
        if(!usable()||preparing()||index>=images.size())return;
        var next=new ArrayList<>(images);
        next.remove(index);
        show(next);
    }
    private void show(List<AiImage> next){
        images=List.copyOf(next);
        if(preview.getChildCount()>2)preview.removeViewAt(0);
        if(!images.isEmpty())preview.addView(AiImage.strip(a,ui,images,this::remove),0,ui.weight(true,1));
        updating=true;toggle.setChecked(!images.isEmpty());updating=false;
        preview.setVisibility(images.isEmpty()?View.GONE:View.VISIBLE);
        changed.run();
    }
    private void finish(int id,List<AiImage> added,String error){
        if(id!=revision||a.isDestroyed())return;
        preparing=false;
        if(!usable())return;
        if(error!=null){show(images);a.hint(error);return;}
        var all=new ArrayList<>(images);all.addAll(added);
        a.hideKeyboard();
        show(all);
        preview.post(()->{
            if(preview.isShown()&&preview.getChildAt(0) instanceof HorizontalScrollView strip)
                strip.fullScroll(View.FOCUS_RIGHT);
        });
    }
    void capture(){
        if(!usable()||preparing())return;
        int id=++revision;
        preparing=true;
        a.currentFrame(image->{
            if(id!=revision||!usable()){
                if(image!=null)image.recycle();
                if(id==revision)preparing=false;
                return;
            }
            if(image!=null){freeze(id,image,a.getString(R.string.ui_capture_viewport));return;}
            preparing=false;
            show(images);
            if(!a.foreground())return;
            if(!images.isEmpty()){a.hint(a.getString(R.string.ui_no_frame_available_original_kept));return;}
            new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_no_frame_to_capture))
                .setMessage(a.getString(R.string.ui_run_a_graphics_project_and_expand))
                .setPositiveButton(a.getString(R.string.ui_choose_image_action),(d,i)->pick())
                .setNeutralButton(a.getString(R.string.ai_camera), (d,i)->camera())
                .setNegativeButton(a.getString(R.string.ui_cancel),null).show();
        });
    }
    void pick(){
        if(!usable()||preparing())return;
        open(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true),PICK);
    }
    void camera(){
        if(!usable()||preparing()||!a.foreground())return;
        // Studio declares CAMERA for run targets. Android requires a runtime grant
        // before such an app can launch the system camera intent, too.
        if(a.checkSelfPermission(android.Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            picking=CAMERA;
            a.requestPermissions(new String[]{android.Manifest.permission.CAMERA},CAMERA);
        }else open(new Intent(MediaStore.ACTION_IMAGE_CAPTURE),CAMERA);
    }
    void cameraPermission(boolean granted){
        if(picking!=CAMERA)return;
        picking=0;
        if(granted&&usable())open(new Intent(MediaStore.ACTION_IMAGE_CAPTURE),CAMERA);
    }
    private void open(Intent intent,int code){
        picking=code;
        try{a.startActivityForResult(intent,code);}
        catch(ActivityNotFoundException|SecurityException e){
            picking=0;
            a.hint(a.getString(R.string.ui_cannot_open_image_picker));
        }
    }
    void picked(int code,Intent result){
        if(picking!=code)return;
        picking=0;
        if(result==null||!usable())return;
        int id=++revision;
        preparing=true;
        try{
            if(code==CAMERA){
                var image=result.getParcelableExtra("data",Bitmap.class);
                if(image==null)throw new IllegalArgumentException();
                freeze(id,image,a.getString(R.string.ai_camera));
                return;
            }
            var uris=new ArrayList<Uri>();
            if(result.getClipData()!=null){
                var clip=result.getClipData();
                for(int i=0;i<clip.getItemCount();i++)uris.add(clip.getItemAt(i).getUri());
            }else uris.add(result.getData());
            if(uris.isEmpty())throw new IllegalArgumentException();
            read(id,uris);
        }catch(RuntimeException e){finish(id,List.of(),a.getString(R.string.ui_image_picker_failed));}
    }
    private void freeze(int id,Bitmap bitmap,String label){
        long used=AiImage.cost(images);
        new Thread(()->{
            try{
                var image=AiImage.freeze(label,bitmap);
                String error=used+image.cost()>AiImage.BUDGET?a.getString(R.string.ai_images_too_large):null;
                a.runOnUiThread(()->finish(id,List.of(image),error));
            }catch(IOException|RuntimeException e){
                a.runOnUiThread(()->finish(id,List.of(),a.getString(R.string.ui_image_picker_failed)));
            }finally{bitmap.recycle();}
        },"Freeze-Image").start();
    }
    // Decode one image at a time. Add the entire ordered selection or none.
    private void read(int id,List<Uri> uris){
        long initial=AiImage.cost(images);
        new Thread(()->{
            var loaded=new ArrayList<AiImage>();
            long used=initial;
            try{
                for(Uri uri:uris){
                    if(id!=revision)return;
                    if(uri==null||!"content".equals(uri.getScheme()))throw new IOException();
                    Bitmap image=ImageDecoder.decodeBitmap(ImageDecoder.createSource(a.getContentResolver(),uri),
                        (decoder,info,unused)->{
                            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
                            float scale=Math.min(1f,(float)AiImage.EDGE/Math.max(w,h));
                            decoder.setTargetSize(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)));
                        });
                    try{
                        AiImage item=AiImage.freeze(a.getString(R.string.ui_local_image),image);
                        if((used+=item.cost())>AiImage.BUDGET){
                            a.runOnUiThread(()->finish(id,List.of(),a.getString(R.string.ai_images_too_large)));
                            return;
                        }
                        loaded.add(item);
                    }finally{image.recycle();}
                }
                a.runOnUiThread(()->finish(id,loaded,null));
            }catch(IOException|RuntimeException e){
                a.runOnUiThread(()->finish(id,List.of(),a.getString(R.string.ui_image_picker_failed)));
            }
        },"Choose-Images").start();
    }
    static byte[] png(Bitmap image)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        if(!image.compress(Bitmap.CompressFormat.PNG,100,out)||out.size()>AiImage.MAX_PNG)
            throw new IOException("Screenshot exceeds PNG size limit");
        return out.toByteArray();
    }
    static String dataUrl(Bitmap image)throws IOException{
        return image==null?null:"data:image/png;base64,"+Base64.getEncoder().encodeToString(png(image));
    }
}
