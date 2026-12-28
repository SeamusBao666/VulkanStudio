package dev.vklab.lab;

import android.app.Instrumentation;
import android.graphics.*;
import android.media.*;
import android.os.Build;
import android.os.ext.SdkExtensions;
import dev.vklab.lab.web.Media;
import dev.vklab.lab.web.WebFailure;
import java.io.*;
import java.nio.file.Files;
import static dev.vklab.lab.StudioAiChecks.check;

/** Offline device test. Requires the test-only inputs produced by tools/web-fixtures/generate.py. */
final class WebMediaChecks {
    private static WebPreview open(Instrumentation test,String name,String mime,int page,boolean clip)throws Exception{
        try(var in=test.getContext().getAssets().open(name)){
            String url="https://media.example.org/"+name;
            return WebPreviewService.open(test.getTargetContext(),new Media(url,0,url,mime,in.readAllBytes()),page,clip);
        }
    }
    private static Bitmap pixels(WebPreview preview){
        byte[] bytes=preview.png();
        var image=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
        check(image!=null&&Math.max(image.getWidth(),image.getHeight())<=AiImage.EDGE,"bounded valid preview");
        return image;
    }
    static void run(Instrumentation test)throws Exception{
        var png=pixels(open(test,"aperture.png","image/png",1,false));
        try{
            check(png.getWidth()==320&&png.getHeight()==240&&png.getPixel(60,60)==0xff10ccab&&
                png.getPixel(160,120)==0xff0b1727,"image and dark cutout reference");
        }finally{png.recycle();}
        var pdf=open(test,"pages.pdf","application/pdf",2,false);
        pixels(pdf).recycle();
        check(pdf.pages()==2&&!pdf.plainPdf(),"never send a full multipage document");
        if(Build.VERSION.SDK_INT>=35||SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S)>=13){
            check(pdf.text().contains("BARRIER-82"),"selected page text");
            var one=open(test,"aperture.pdf","application/pdf",1,false);
            check(one.plainPdf()&&one.text().contains("16 triangles"),"single-page original eligibility");
        }
        try{
            open(test,"pages.pdf","application/pdf",3,false);
            throw new AssertionError("page out of range");
        }catch(WebFailure bad){check("invalid_page".equals(bad.getReason()),"page failure reason");}
        var video=open(test,"aperture.mp4","video/mp4",1,true);
        var sheet=pixels(video);
        try{
            check(sheet.getWidth()==1248&&sheet.getHeight()==416&&Math.abs(video.durationMs()-6000)<100,"three frames");
            int teal=sheet.getPixel(90,140),amber=sheet.getPixel(416+90,140),violet=sheet.getPixel(832+90,140);
            check(Color.green(teal)>Color.red(teal)+100&&Color.red(amber)>Color.blue(amber)+100&&
                Color.blue(violet)>Color.green(violet)+50,"ordered changing pixels");
        }finally{sheet.recycle();}
        check(video.clip()!=null&&video.clipMs()<=3000&&video.clip().length<=AgentDriver.Attachment.LIMIT,"short clip");
        var file=File.createTempFile("silent",".mp4",test.getTargetContext().getCacheDir());
        var reader=new MediaExtractor();
        try{
            Files.write(file.toPath(),video.clip());
            try(var stream=new FileInputStream(file)){
                reader.setDataSource(stream.getFD());
                check(reader.getTrackCount()==1,"no audio or extra tracks");
                var format=reader.getTrackFormat(0);
                check(MediaFormat.MIMETYPE_VIDEO_AVC.equals(format.getString(MediaFormat.KEY_MIME))&&
                    Math.abs(format.getLong(MediaFormat.KEY_DURATION)-3_000_000)<100_000,"three-second AVC prefix");
            }
        }finally{reader.release();Files.deleteIfExists(file.toPath());}
        check(open(test,"aperture.mp4","video/mp4",1,false).clip()==null,"no file for unsupported model");
    }
}
