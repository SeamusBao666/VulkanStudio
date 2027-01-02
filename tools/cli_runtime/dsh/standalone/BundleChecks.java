package dev.vklab.dsh;

import java.io.*;
import java.nio.file.*;
import java.util.zip.*;

public final class BundleChecks {
    private static void reject(SdkBundle profile,Path stage,String key)throws IOException{
        var raw=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(raw)){
            zip.putNextEntry(new ZipEntry(key));
            zip.write(0);
        }
        try{
            profile.extract(stage,new ByteArrayInputStream(raw.toByteArray()),()->{});
            throw new AssertionError("accepted malformed path");
        }catch(IOException expected){
            try(var list=Files.newDirectoryStream(stage)){
                if(list.iterator().hasNext())throw new AssertionError("wrote invalid entry");
            }
        }
    }
    public static void main(String[] args)throws Exception{
        Path work=Path.of(args[0]).toRealPath();
        var stage=Files.createDirectory(work.resolve("invalid"));
        for(var key:new String[]{"node_modules/../outside","node_modules/../../out","node_modules/x\\..\\out",
            "node_modules//x","node_modules/x/./y","/absolute","C:/path","node_modules/x:stream","etc"})
            reject(SdkBundle.MULTI,stage,key);
        try{SdkBundle.forVersion(3);throw new AssertionError();}catch(IOException expected){}
        for(int i=1;i<=2;i++){
            var bundle=SdkBundle.forVersion(i);
            Path archive=Path.of(args[i]);
            try(var stream=Files.newInputStream(archive)){
                bundle.extract(stage,stream,()->{throw new InterruptedIOException();});
                throw new AssertionError("cancel ignored");
            }catch(InterruptedIOException expected){}
            var root=Files.createDirectory(work.resolve(bundle.cacheName()));
            try(var stream=Files.newInputStream(archive)){
                bundle.extract(root,stream,()->{});
            }
            if(!Files.isRegularFile(root.resolve("node_modules/@deepseek-ai/dsh-app-boot/package.json"))||
                Files.exists(root.resolve("node_modules/@deepseek-ai/dsh-llm-pi-ai/package.json"))!=(i==2))
                throw new AssertionError("profile contents");
            System.out.println(bundle+" SHA, paths, lengths, plugins and cancellation verified");
        }
    }
}
