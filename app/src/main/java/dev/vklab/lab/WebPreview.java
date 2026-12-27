package dev.vklab.lab;

import android.content.Context;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.graphics.pdf.PdfRendererPreV;
import android.os.ext.SdkExtensions;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import dev.vklab.lab.web.Media;
import dev.vklab.lab.web.WebFailure;
import java.io.*;
import java.nio.ByteBuffer;

/** A single local preview. No URL is given to any media parser. The PDF renderer owns its FD. */
record WebPreview(byte[] png,String text,boolean truncated,int pages,boolean plainPdf,
                  long durationMs,byte[] clip,long clipMs) {
    static final int MAX_PAGES=200,TEXT_LIMIT=24_000;
    interface Decoder {
        WebPreview decode(Context context,Media media,int page,boolean clip)throws WebFailure;
    }
    static WebPreview decode(ParcelFileDescriptor input,String mime,int page,boolean clip)throws IOException{
        if(input.getStatSize()<=0||input.getStatSize()>(4<<20))throw invalid();
        if(!mime.equals("application/pdf")&&page!=1)throw new WebFailure("invalid_page",200);
        return switch(mime){
            case "application/pdf"->pdf(input,page);
            case "video/mp4"->WebVideo.preview(input.getFileDescriptor(),clip);
            case "image/png","image/jpeg","image/webp"->{
                try(var stream=new ParcelFileDescriptor.AutoCloseInputStream(input.dup())){
                    yield image(stream.readNBytes((4<<20)+1),mime);
                }
            }
            default->throw invalid();
        };
    }
    static WebFailure invalid(){return new WebFailure("invalid_media",200);}
    static WebPreview image(byte[] bytes,String mime)throws IOException{
        Bitmap bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes)),(decoder,info,source)->{
            var size=info.getSize();
            int w=size.getWidth(),h=size.getHeight();
            if(!mime.equals(info.getMimeType())||info.isAnimated()||w<=0||h<=0||
                    Math.max(w,h)>8192||(long)w*h>12_000_000L)throw new IllegalArgumentException();
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            double scale=Math.min(1,(double)AiImage.EDGE/Math.max(w,h));
            decoder.setTargetSize(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)));
        });
        try{
            if(Math.max(bitmap.getWidth(),bitmap.getHeight())>AiImage.EDGE)throw invalid();
            return new WebPreview(AiScreenshot.png(bitmap),"",false,0,false,0,null,0);
        }finally{bitmap.recycle();}
    }

    private static boolean append(StringBuilder text,String block){
        if(!block.isBlank())text.append(block,0,Math.min(block.length(),TEXT_LIMIT+1-text.length())).append('\n');
        return text.length()<=TEXT_LIMIT;
    }
    private static WebPreview pdf(ParcelFileDescriptor input,int number)throws IOException{
        try(var renderer=new PdfRenderer(input.dup())){
            int count=renderer.getPageCount();
            if(count<1||count>MAX_PAGES)throw new WebFailure("pdf_page_limit",200);
            if(number<1||number>count)throw new WebFailure("invalid_page",200);
            try(var page=renderer.openPage(number-1)){
                int w=page.getWidth(),h=page.getHeight();
                if(w<1||h<1||Math.max(w,h)>14400||Math.max(w,h)>20*Math.min(w,h))throw invalid();
                double scale=(double)AiImage.EDGE/Math.max(w,h);
                var bitmap=Bitmap.createBitmap((int)Math.round(w*scale),(int)Math.round(h*scale),Bitmap.Config.ARGB_8888);
                try{
                    bitmap.eraseColor(Color.WHITE);
                    page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    StringBuilder text=new StringBuilder();
                    boolean plain=false;
                    try{
                        if(Build.VERSION.SDK_INT>=35){
                            for(var item:page.getTextContents())if(!append(text,item.getText()))break;
                            plain=count==1&&renderer.getPdfFormType()==PdfRenderer.PDF_FORM_TYPE_NONE;
                        }else if(SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S)>=13){
                            // Android 14 can receive this renderer independently through the PDF module.
                            try(var extension=new PdfRendererPreV(input.dup());var selected=extension.openPage(number-1)){
                                for(var item:selected.getTextContents())if(!append(text,item.getText()))break;
                                plain=count==1&&extension.getPageCount()==1&&
                                    extension.getPdfFormType()==PdfRendererPreV.PDF_FORM_TYPE_NONE;
                            }
                        }
                    }catch(SecurityException protectedFile){throw protectedFile;}
                    catch(IOException|RuntimeException|LinkageError unavailable){text.setLength(0);plain=false;}
                    boolean more=text.length()>TEXT_LIMIT;
                    if(more)text.setLength(Character.isHighSurrogate(text.charAt(TEXT_LIMIT-1))?TEXT_LIMIT-1:TEXT_LIMIT);
                    String safe=text.toString().replaceAll("[\\p{Cf}\\p{Cc}&&[^\\r\\n\\t]]","").strip();
                    return new WebPreview(AiScreenshot.png(bitmap),safe,more,count,plain,0,null,0);
                }finally{bitmap.recycle();}
            }
        }catch(SecurityException protectedFile){throw new WebFailure("protected_media",200);}
    }
}
