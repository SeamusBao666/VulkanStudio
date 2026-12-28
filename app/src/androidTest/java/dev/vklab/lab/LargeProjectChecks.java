package dev.vklab.lab;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.StudioAiChecks.*;

/** Stream an incompressible extra GLB chunk through the document import path. */
final class LargeProjectChecks {
    private static void checkRollback(Context ctx,Project tree)throws Exception{
        File objects=new File(ctx.getFilesDir(),"project-objects");
        Set<String> before=new HashSet<>(Arrays.asList(objects.list()));
        byte[] bytes=new byte[65536];
        new Random().nextBytes(bytes);
        var zip=new ByteArrayOutputStream();
        try(ZipOutputStream out=new ZipOutputStream(zip)){
            tree.writeArchive(out,"");
            Project.write(out,"assets/rejected.bin",bytes);
        }
        invalid("damaged ZIP",()->Project.read(Arrays.copyOf(zip.toByteArray(),zip.size()-22)));
        var bad=tree.shareData();
        bad.getJSONObject("files").put("assets/rejected.png",Base64.getEncoder().encodeToString(bytes));
        invalid("invalid image",()->Project.from(bad));
        check(before.equals(new HashSet<>(Arrays.asList(objects.list()))),"rejected assets left on disk");
    }
    static Project run(Context ctx,Project tree,int megabytes)throws Exception{
        checkRollback(ctx,tree);
        File zip=new File(ctx.getCacheDir(),"large-project.zip");
        String index="large-project-test.json";
        try{
            Project source=tree.copy();
            for(int i=0;i<120;i++)source.files.put("lib/part"+i+".hpp","// "+i+"\n"+"// generated\n".repeat(750));
            byte[] model;
            try(InputStream in=ctx.getAssets().open("ondevice/glb/assets/dawn.glb")){model=in.readAllBytes();}
            final int extra=megabytes*1024*1024;
            ByteBuffer.wrap(model).order(ByteOrder.LITTLE_ENDIAN).putInt(8,model.length+8+extra);
            try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zip)))){
                source.writeArchive(out,"");
                if(megabytes>24)out.setLevel(0); // exercise a genuinely large ZIP without prolonged compression
                out.putNextEntry(new ZipEntry("assets/large.glb"));
                out.write(model);
                out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(extra).putInt(0x54534554).array());
                byte[] data=new byte[65536];
                var random=new Random(7);
                for(int i=0;i<extra/data.length;i++){
                    if(i<384)random.nextBytes(data);
                    else if(i==384)Arrays.fill(data,(byte)0);
                    data[data.length-1]=95;out.write(data);
                }
                out.closeEntry();
                out.putNextEntry(new ZipEntry("assets/large.png"));
                Bitmap image=Bitmap.createBitmap(2048,2048,Bitmap.Config.ARGB_8888);
                image.eraseColor(0xff3567ab);
                check(image.compress(Bitmap.CompressFormat.PNG,100,out),"encode 2K");
                image.recycle();out.closeEntry();
            }
            check(zip.length()>extra,"large ZIP");
            Project p;
            try(var in=new FileInputStream(zip)){p=Project.incoming(in,null).project();}
            String large=p.files.get("assets/large.glb");
            check(p.needsZip()&&ProjectStorage.reference(large)&&ProjectStorage.size(large)==model.length+extra+8,"local large file");
            check(p.files.size()==126&&p.sourceBudget("main.cpp")<Project.SOURCE_LIMIT-1024*1024,"large sources");
            String context=SharePrompt.chat(new AiPackage("",p,"",java.util.List.of()));
            // Android's JSON writer can escape slashes in paths. Compare serialized strings.
            check(!context.contains(large)&&context.contains(JSONObject.quote("assets/large.glb"))&&
                context.contains(JSONObject.quote("lib/part119.hpp"))&&context.contains(JSONObject.quote("lib/part0.hpp"))
                &&context.length()>450000,"complete source snapshot");
            var change=Protocol.obj("path","lib/part119.hpp","old","// 119","new","// changed");
            var response=Project.chatReply(Protocol.obj("action","edit","edits",new JSONArray().put(change)).toString(),p);
            var patched=response.project();
            check(patched.files.get("lib/part119.hpp").contains("// changed"),"active file missing in AI request");
            patched.files.put("lib/part119.hpp",p.files.get("lib/part119.hpp"));
            sameTree(p,patched,"AI edit preserves omitted files");
            invalid("local token in external JSON",()->Project.from(p.json()));
            p.store(ctx,index);
            check(ctx.getFileStreamPath(index).length()<20000,"lightweight local index");
            sameTree(p,Project.load(ctx,index),"large saved project");
            var changes=new JSONArray().put(Protocol.obj("path","main.cpp","old","int main(){","new","int main(){\n"+
                "static_assert(sizeof(studio::assets_large_glb)=="+(model.length+extra+8)+");\n"+
                "static_assert(studio::assets_large_png_width==2048);\n"+
                "if(studio::assets_large_glb[sizeof(studio::assets_large_glb)-1]!=95 || "+
                "studio::assets_large_png[2048*2048*4-4]!=53) return 9;\n"));
            byte[] patch=Protocol.obj("action","edit","base",AiPackage.revision(p),"edits",changes).toString().getBytes(UTF_8);
            Project edited=Project.incoming(patch,p).project();
            check(large.equals(edited.files.get("assets/large.glb")),"edit preserves binary");
            edited.store(ctx,index);
            sameTree(edited,Project.load(ctx,index),"edited large project");
            try(var out=new FileOutputStream(zip)){edited.writeZip(out);}
            try(var in=new FileInputStream(zip)){sameTree(edited,Project.incoming(in,null).project(),"streamed ZIP");}
            try(var file=new RandomAccessFile(zip,"rw")){file.setLength(file.length()-22);}
            invalid("truncated streamed archive",()->{try(var in=new FileInputStream(zip)){Project.incoming(in,null);}});
            return edited;
        }finally{zip.delete();ctx.deleteFile(index);}
    }
}
