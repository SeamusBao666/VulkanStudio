package dev.vklab.lab;

import android.graphics.Bitmap;
import java.io.*;
import java.nio.file.*;
import org.json.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static dev.vklab.lab.Protocol.obj;

/** A single, closed runtime output capability. No project lookup or caller-supplied root. */
final class RunOutput {
    private static Path resolve(RunFiles files,String relative)throws IOException{
        Path path=files.outputRoot();
        RunFiles.safe(path);
        if(!relative.isEmpty()){
            String[] names=relative.split("/",-1);
            if(names.length>RunFiles.MAX_DEPTH)throw new IOException("目录层级超限");
            for(String name:names){
                path=path.resolve(RunFiles.name(name));
                RunFiles.safe(path);
            }
        }
        return path;
    }
    static JSONObject page(RunFiles files,String id,String relative,int offset)throws IOException{
        Path dir=resolve(files,relative);
        if(!Files.isDirectory(dir,NOFOLLOW_LINKS)||offset<0)throw new IOException("请指定输出目录和有效分页起点");
        var entries=new JSONArray();
        int index=0,chars=0;
        try(var stream=Files.newDirectoryStream(dir)){
            for(Path child:stream){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                if(index++<offset)continue;
                if(chars>=StudioActions.CHUNK/2)
                    return obj("run",id,"entries",entries,"next",index-1);
                String name=RunFiles.name(child.getFileName().toString());
                RunFiles.safe(child);
                boolean folder=Files.isDirectory(child,NOFOLLOW_LINKS);
                if(!folder&&!Files.isRegularFile(child,NOFOLLOW_LINKS))continue;
                String path=relative.isEmpty()?name:relative+"/"+name;
                var item=obj("path",path,"folder",folder,"image",!folder&&Project.imageFile(name));
                chars+=item.toString().length();
                entries.put(item);
            }
        }
        return obj("run",id,"entries",entries);
    }
    private static Path regular(RunFiles files,String relative)throws IOException{
        Path path=resolve(files,relative);
        if(!Files.isRegularFile(path,NOFOLLOW_LINKS))throw new IOException("请选择普通输出文件");
        long links;
        try{links=((Number)Files.getAttribute(path,"unix:nlink",NOFOLLOW_LINKS)).longValue();}
        catch(UnsupportedOperationException|IllegalArgumentException unavailable){
            try{links=android.system.Os.lstat(path.toString()).st_nlink;}
            catch(android.system.ErrnoException e){throw new IOException("无法核对输出文件");}
        }
        if(links!=1)throw new IOException("不支持链接");
        return path;
    }
    static JSONObject stat(RunFiles files,String id,String relative)throws IOException{
        Path path=regular(files,relative);
        try(var channel=Files.newByteChannel(path,StandardOpenOption.READ,NOFOLLOW_LINKS)){
            long size=channel.size(),read=0;
            var hash=java.security.MessageDigest.getInstance("SHA-256");
            var buffer=java.nio.ByteBuffer.allocate(65536);
            while(channel.read(buffer)!=-1){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                read+=buffer.position();
                if(read>size)throw new IOException("文件已变化");
                buffer.flip();hash.update(buffer);buffer.clear();
            }
            if(size!=read||size!=channel.size())throw new IOException("读取不完整");
            return obj("run",id,"path",relative,"bytes",read,"sha256",java.util.HexFormat.of().formatHex(hash.digest()));
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IOException(impossible);}
    }
    static Bitmap image(RunFiles files,String relative)throws IOException{
        if(!Project.imageFile(relative))throw new IOException("请选择输出中的 PNG 或 JPEG 文件");
        Path path=regular(files,relative);
        // Use the same descriptor for bounds and scaled decoding, never a second path lookup.
        try(var channel=Files.newByteChannel(path,StandardOpenOption.READ,NOFOLLOW_LINKS);
            var in=java.nio.channels.Channels.newInputStream(channel)){
            var bounds=ProjectStorage.bounds(relative,in);
            channel.position(0);
            return ProjectStorage.thumbnail(in,bounds,AiImage.EDGE);
        }
    }
}
