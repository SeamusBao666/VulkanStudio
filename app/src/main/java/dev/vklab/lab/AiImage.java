package dev.vklab.lab;

import android.app.AlertDialog;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.JSONArray;
import static dev.vklab.lab.StudioUi.*;

/**
 * A bounded, local reference image. PNG is the exchange format, not a project asset.
 * There is no URI, account name, EXIF or remote fetch in a frozen attachment.
 */
final class AiImage {
    static final int MAX_PNG=8<<20;
    // Keep room for Base64, UTF-16 JSON, model serialization and transport copies.
    static final long BUDGET=Runtime.getRuntime().maxMemory()/32;
    static final int EDGE=1280, THUMB=192;
    final String source;
    final byte[] png;
    final int width,height;
    final String time;

    AiImage(String source,byte[] data)throws IOException{
        if(data.length==0||data.length>MAX_PNG)throw new IOException("PNG 超过 8 MiB");
        var bounds=new BitmapFactory.Options();
        bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,bounds);
        width=bounds.outWidth;height=bounds.outHeight;
        if(width<=0||height<=0||Math.max(width,height)>EDGE||!"image/png".equals(bounds.outMimeType))
            throw new IOException("无效预览图片");
        this.source=source;
        png=data;
        time=android.text.format.DateFormat.format("HH:mm:ss",System.currentTimeMillis()).toString();
    }
    static AiImage freeze(String source,Bitmap bitmap)throws IOException{
        return new AiImage(source,AiScreenshot.png(bitmap));
    }
    long cost(){return png.length+(long)THUMB*THUMB*4;}
    static long cost(List<AiImage> images){return images.stream().mapToLong(AiImage::cost).sum();}
    String dataUrl(){return "data:image/png;base64,"+Base64.getEncoder().encodeToString(png);}
    static List<String> urls(List<AiImage> images){
        return images.stream().map(AiImage::dataUrl).toList();
    }
    static JSONArray metadata(List<AiImage> images){
        var list=new JSONArray();
        for(AiImage ref:images)list.put(Protocol.obj("source",ref.source,"width",ref.width,"height",ref.height));
        return list;
    }
    String caption(){return source+" · "+width+" × "+height+" · "+time;}
    Bitmap bitmap(int edge){
        var options=new BitmapFactory.Options();
        options.inSampleSize=1;
        while(Math.max(width,height)>edge*options.inSampleSize)options.inSampleSize*=2;
        return BitmapFactory.decodeByteArray(png,0,png.length,options);
    }
    ImageView thumb(StudioActivity a){
        var view=new ImageView(a);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setContentDescription(caption());
        view.setImageBitmap(bitmap(THUMB));
        view.setOnClickListener(v->inspect(a));
        return view;
    }

    // The enlarged image is also local only. Android never receives a launch intent.
    void inspect(StudioActivity a){
        if(!a.foreground()||a.controls.clicking())return;
        var view=new ImageView(a);
        view.setAdjustViewBounds(true);
        view.setMaxHeight(a.getResources().getDisplayMetrics().heightPixels*3/4);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImageBitmap(bitmap(EDGE));
        var dialog=new AlertDialog.Builder(a).setTitle(caption()).setView(view)
            .setPositiveButton(a.getString(R.string.ui_back),null).create();
        dialog.setOnDismissListener(d->view.setImageDrawable(null));
        dialog.show();
    }

    static HorizontalScrollView strip(StudioActivity a,StudioUi ui,List<AiImage> images,java.util.function.IntConsumer remove){
        var list=new HorizontalScrollView(a);
        list.setHorizontalScrollBarEnabled(false);
        var row=ui.box(false,BG);
        row.setGravity(Gravity.CENTER_VERTICAL);
        list.addView(row);
        for(int i=0;i<images.size();i++){
            int index=i;
            AiImage image=images.get(i);
            row.addView(image.thumb(a),ui.params(66,54));
            var label=ui.label((i+1)+" · "+image.source+"\n"+image.time,12,MUTED,false);
            label.setSingleLine(false);label.setMaxLines(2);
            label.setOnClickListener(v->image.inspect(a));
            row.addView(label,ui.params(84,48));
            if(remove!=null){
                var button=ui.action("×",LILAC,"",v->remove.accept(index));
                button.setContentDescription(a.getString(R.string.ui_remove_image)+" "+(i+1));
                row.addView(button,ui.params(44,48));
            }
        }
        return list;
    }
}
