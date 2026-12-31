package dev.vklab.lab;

import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;

/** JDK 17, no Android, model, network, or test libraries. Pass a scratch directory. */
public final class LocalModelStoreTest {
    private static final class Progress implements LocalModelStore.Transfer {
        long bytes;
        boolean stopAfterBlock,stopAtCommit;
        public void check()throws IOException{
            if(stopAfterBlock&&bytes>0)throw new InterruptedIOException();
        }
        public void progress(long value){
            require(value>bytes,"non-monotonic progress");
            bytes=value;
        }
        public void seal()throws IOException{
            if(stopAtCommit)throw new InterruptedIOException();
        }
    }
    private static void require(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    private interface Attempt {void run()throws IOException;}
    private static void reject(Attempt action,Class<? extends IOException> expected)throws IOException{
        try{action.run();}
        catch(IOException e){
            if(expected.isInstance(e))return;
            throw e;
        }
        throw new AssertionError("expected "+expected.getSimpleName());
    }
    private static void empty(LocalModelStore store){
        require(!store.target.exists()&&!store.partial.exists(),"unverified data left on disk");
    }
    public static void main(String[] args)throws Exception{
        var dir=Files.createTempDirectory(new File(args[0]).toPath(),"fixture-");
        File model=dir.resolve("private.gguf").toFile();
        var staged=dir.resolve("source.gguf");
        byte[] good=new byte[600001];
        Arrays.fill(good,(byte)42);
        Files.write(staged,good);
        String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(good));
        var store=new LocalModelStore(model,good.length,sha);
        var bad=LocalModelStore.Problem.class;
        long size=2740937888L;
        var large=new LocalModelStore(model,size,sha);
        large.requireLength(-1);
        large.requireLength(size);
        large.requireSpace(size+(128L<<20));
        reject(()->large.requireLength(size-1),bad);
        reject(()->large.requireSpace(size+(128L<<20)-1),bad);
        LocalModelStore.Source src=()->Files.newInputStream(staged);
        for(int count:new int[]{good.length-1,good.length,good.length+1}){
            byte[] invalid=new byte[count];
            reject(()->store.install(()->new ByteArrayInputStream(invalid),new Progress()),bad);
            empty(store);
        }
        reject(()->store.install(()->new InputStream(){
            public int read()throws IOException{throw new EOFException();}
        },new Progress()),EOFException.class);
        empty(store);
        for(boolean early:new boolean[]{true,false}){
            var stop=new Progress();
            stop.stopAfterBlock=early;
            stop.stopAtCommit=!early;
            reject(()->store.install(src,stop),InterruptedIOException.class);
            require(stop.bytes>0&&(early?stop.bytes<good.length:stop.bytes==good.length),"wrong cancellation point");
            empty(store);
        }
        Files.write(store.partial.toPath(),new byte[]{0});
        var progress=new Progress();
        store.install(src,progress);
        require(progress.bytes==good.length&&!store.partial.exists(),"retry failed");
        require(Arrays.equals(good,Files.readAllBytes(model.toPath())),"contents changed");
        reject(()->store.install(()->{throw new AssertionError("duplicate source opened");},new Progress()),bad);
        store.verify(new Progress());
        Files.write(model.toPath(),new byte[good.length]);
        reject(()->store.verify(new Progress()),bad);
        store.delete();
        store.delete();
        empty(store);
        require(Arrays.equals(good,Files.readAllBytes(staged)),"external source modified");
        Files.delete(staged);
        Files.delete(dir);
        System.out.println("LocalModelStoreTest OK: 64-bit preflight, size/SHA, I/O, cancel, retry, duplicate, verify, delete, source");
    }
}
