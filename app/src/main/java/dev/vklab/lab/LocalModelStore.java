package dev.vklab.lab;

import java.io.*;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** The only writer of the private GGUF. No source paths are retained or deleted. */
final class LocalModelStore {
    // Only these messages may reach the UI. Provider/network errors can contain private URIs.
    static final class Problem extends IOException {
        Problem(String message){super(message);}
    }
    interface Source { InputStream open() throws IOException; }
    interface Transfer {
        void check() throws IOException;
        void progress(long bytes);
        void seal() throws IOException;
    }

    final File target,partial;
    private final long size;
    private final String sha;
    LocalModelStore(File target,long size,String sha){
        this.target=target;
        this.partial=new File(target.getParentFile(),target.getName()+".partial");
        this.size=size;
        this.sha=sha;
    }

    void delete()throws IOException{
        Files.deleteIfExists(partial.toPath());
        Files.deleteIfExists(target.toPath());
    }

    void requireSpace(long usable)throws Problem{
        if(usable<size+(128L<<20))
            throw new Problem("设备可用空间不足，请腾出至少 2.88 GB 后重试");
    }

    void requireLength(long length)throws Problem{
        // SAF pipes and chunked responses may not know the length up front.
        if(length>=0&&length!=size)throw new Problem("文件大小不符合指定的 4B 模型");
    }

    void install(Source source,Transfer job)throws IOException{
        File dir=target.getParentFile();
        Files.createDirectories(dir.toPath());
        Files.deleteIfExists(partial.toPath());
        if(Files.exists(target.toPath(),LinkOption.NOFOLLOW_LINKS))
            throw new Problem("已有私有模型，请先校验或删除后重试");
        requireSpace(dir.getUsableSpace());
        job.check();
        // No second copy of a completed download. Hash as we write to the same directory.
        try{
            try(InputStream in=source.open();
                FileChannel out=FileChannel.open(partial.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){
                hash(in,Channels.newOutputStream(out),job);
                out.force(true);
            }
            job.seal();
            Files.move(partial.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
        }finally{
            Files.deleteIfExists(partial.toPath());
        }
    }

    void verify(Transfer job)throws IOException{
        if(!Files.isRegularFile(target.toPath(),LinkOption.NOFOLLOW_LINKS))
            throw new Problem("未找到完整的私有文件，请重新导入或下载");
        requireLength(target.length());
        try(InputStream in=new FileInputStream(target)){hash(in,null,job);}
        job.seal();
    }

    private void hash(InputStream in,OutputStream out,Transfer job)throws IOException{
        MessageDigest digest;
        try{digest=MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        byte[] buf=new byte[256*1024];
        long total=0;
        while(true){
            job.check();
            int n=in.read(buf);
            if(n<0)break;
            job.check();
            if(n==0)throw new Problem("无法读取模型内容，请重试");
            if(n>size-total)throw new Problem("文件超过指定模型大小");
            digest.update(buf,0,n);
            if(out!=null)out.write(buf,0,n);
            total+=n;
            job.progress(total);
        }
        requireLength(total);
        if(!sha.equals(HexFormat.of().formatHex(digest.digest())))
            throw new Problem("SHA-256 不匹配，文件未启用");
    }
}
