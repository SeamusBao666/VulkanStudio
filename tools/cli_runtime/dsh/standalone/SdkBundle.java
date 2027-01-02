package dev.vklab.dsh;

import java.io.*;
import java.nio.file.*;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.*;

/** Locked SDK payload only. The caller owns a fresh private stage and atomic publication. */
public enum SdkBundle {
    DIRECT(6107,48507386,"0b7a19539e6cff8d91fd136bd4fbb816b0a77decaebdc984fa3bfad9a6d5f7de"),
    MULTI(17807,127432934,"94d03e8689625954b75d936bbcf547f8a0ac8d0819aa1417ce94cd7b81c0df6e");

    private final int files,bytes;
    private final String sha256;
    SdkBundle(int files,int bytes,String sha256){
        this.files=files;this.bytes=bytes;this.sha256=sha256;
    }
    public static SdkBundle forVersion(long version)throws IOException{
        if(version==1)return DIRECT;
        if(version==2)return MULTI;
        throw new IOException("Unknown SDK profile");
    }
    public String cacheName(){return "sdk-0.4.0-rc2-"+sha256.substring(0,12);}

    @FunctionalInterface public interface Check { void active()throws InterruptedIOException; }

    public void extract(Path stage, InputStream input, Check check)throws IOException{
        MessageDigest hash;
        try{hash=MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException unsupported){throw new IOException(unsupported);}
        if(!Files.isDirectory(stage,LinkOption.NOFOLLOW_LINKS))throw new IOException();
        try(var list=Files.newDirectoryStream(stage)){
            if(list.iterator().hasNext())throw new IOException();
        }
        int count=0;long total=0;
        var source=new DigestInputStream(input,hash);
        try(var zip=new ZipInputStream(new BufferedInputStream(source))){
            byte[] buf=new byte[65536];
            ZipEntry item;
            while((item=zip.getNextEntry())!=null){
                check.active();
                var name=item.getName();
                if(item.isDirectory()||name.length()>138||++count>files||
                   name.indexOf('\\')!=-1||name.indexOf(':')!=-1||name.contains("//")||
                   !(name.equals("package.json")||name.startsWith("node_modules/")))throw new IOException();
                Path rel=stage.getFileSystem().getPath(name);
                Path file=stage.resolve(rel);
                if(rel.isAbsolute()||rel.getNameCount()>11||!rel.equals(rel.normalize())||
                   !file.startsWith(stage))throw new IOException();
                Files.createDirectories(file.getParent());
                int size=0;
                try(var dest=Files.newOutputStream(file,StandardOpenOption.CREATE_NEW)){
                    int n;
                    while((n=zip.read(buf))!=-1){
                        if((total+=n)>bytes||(size+=n)>1298153)throw new IOException();
                        dest.write(buf,0,n);
                    }
                }
                if(!file.toFile().setReadOnly())throw new IOException();
            }
            // The ZIP reader may stop at the central directory. Include remaining raw bytes.
            while(source.read(buf)!=-1)check.active();
        }
        if(count!=files||total!=bytes)throw new IOException();
        byte[] actual=hash.digest();
        for(int i=0;i<actual.length;i++)
            if((actual[i]&255)!=Integer.parseInt(sha256.substring(2*i,2*i+2),16))throw new IOException();
        check.active();
    }
}
