package dev.vklab.lab;

import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Local terminal for a human in the foreground. Never constructed by an action handler.
 * One worker owns the PTY throughout its lifetime, including shutdown. */
final class AndroidShell implements AutoCloseable {
    private static native long start(String cwd,int columns,int rows);
    private static native int send(long handle,byte[] line,int offset);
    private static native int receive(long handle,byte[] data);
    private static native void end(long handle);
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ArrayBlockingQueue<byte[]> queue=new ArrayBlockingQueue<>(12);
    private final Consumer<String> output;
    private final Consumer<Boolean> finished;
    private volatile boolean closed;

    AndroidShell(Consumer<String> output,Consumer<Boolean> finished){
        this.output=output;this.finished=finished;
    }
    void open(StudioActivity a,int columns,int rows){
        if(!a.foreground()||a.controls.clicking()||a.operator.active())
            throw new IllegalStateException();
        var snapshot=a.current().copy();
        var cache=a.getCacheDir().toPath();
        String libs=a.getApplicationInfo().nativeLibraryDir;
        new Thread(()->run(cache,snapshot,libs,columns,rows),"Studio-pty").start();
    }
    boolean line(String command){
        if(closed||command.chars().anyMatch(Character::isISOControl))return false;
        byte[] line=(command+"\n").getBytes(UTF_8);
        return line.length<=4095&&queue.offer(line);
    }
    void interrupt(){
        if(!closed){queue.clear();queue.offer(new byte[]{3});}
    }
    @Override public void close(){
        closed=true;
        queue.clear();
    }
    // A process kill bypasses the worker's finally block. Never sweep a live PTY
    // when the activity is recreated or another editor window opens.
    private static boolean checkedCache;
    static synchronized void recoverCache(StudioActivity a){
        if(checkedCache)return;
        checkedCache=true;
        var stale=a.getCacheDir().listFiles(f->f.getName().matches("terminal-[0-9]+"));
        if(stale!=null&&stale.length>0)new Thread(()->{
            for(var dir:stale)try{remove(dir.toPath());}catch(IOException ignored){}
        },"Terminal-recovery").start();
    }
    private static void remove(Path root)throws IOException{
        // Do not follow symlinks created by commands.
        Files.walkFileTree(root,new SimpleFileVisitor<>(){
            @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs)throws IOException{
                Files.deleteIfExists(file);return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir,IOException error)throws IOException{
                if(error!=null)throw error;
                Files.deleteIfExists(dir);return FileVisitResult.CONTINUE;
            }
        });
    }
    private void run(Path cache,Project project,String libs,int columns,int rows){
        long handle=0;
        boolean ok=false;
        Path work=null;
        try{
            System.loadLibrary("studio_terminal");
            work=Files.createTempDirectory(cache,"terminal-");
            for(var entry:project.files.entrySet()){
                if(closed)return;
                String path=entry.getKey();
                if(Project.document(path)||Project.binaryFile(path))continue;
                Path file=work.resolve(path).normalize();
                if(!file.startsWith(work))throw new IOException();
                Files.createDirectories(file.getParent());
                Files.write(file,entry.getValue().getBytes(UTF_8),StandardOpenOption.CREATE_NEW);
            }
            if(closed)return;
            handle=start(work.toString(),columns,rows);
            if(handle==0)throw new IOException();
            String bin="'"+libs.replace("'","'\\''")+"/";
            byte[] pending=("PS1=; PS2='> '; set +o emacs 2>/dev/null; set +m; clang() { "+bin+"libclang-tool.so' \"$@\"; }; "+
                "clangxx() { "+bin+"libclang-tool.so' --driver-mode=g++ \"$@\"; }; "+
                "lld() { "+bin+"liblld-tool.so' \"$@\"; }; stty -echo; printf '%s%s' '__STUDIO_' 'READY__'\n").getBytes(UTF_8);
            int offset=0;
            // mksh can echo its startup line while configuring the tty. Do not publish it
            // or accept input until the end marker has actually been printed.
            var startup=new StringBuilder();
            long deadline=android.os.SystemClock.elapsedRealtime()+6000;
            boolean ready=false;
            var chunk=new byte[8192];
            var decoder=UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE);
            var buffer=ByteBuffer.allocate(chunk.length+8);
            var chars=CharBuffer.allocate(buffer.capacity());
            while(!closed){
                if(!ready&&android.os.SystemClock.elapsedRealtime()>deadline)throw new IOException();
                if(ready&&pending==null)pending=queue.poll();
                if(pending!=null){
                    int wrote=send(handle,pending,offset);
                    if(wrote<0)throw new IOException();
                    if((offset+=wrote)==pending.length){pending=null;offset=0;}
                }
                int count=receive(handle,chunk);
                if(count<0){ok=ready;break;}
                if(count==0)continue;
                buffer.put(chunk,0,count);buffer.flip();chars.clear();
                decoder.decode(buffer,chars,false);buffer.compact();chars.flip();
                if(!ready){
                    startup.append(chars);
                    if(startup.length()>32768)throw new IOException();
                    if(startup.indexOf("__STUDIO_READY__")>=0)ready=true;
                    continue;
                }
                String content=chars.toString();
                // Limit queued output even when a command streams indefinitely.
                var drawn=new CountDownLatch(1);
                main.post(()->{try{if(!closed)output.accept(content);}finally{drawn.countDown();}});
                while(!closed&&!drawn.await(150,TimeUnit.MILLISECONDS)){}
                if(count==chunk.length)Thread.sleep(28);
            }
        }catch(Exception|LinkageError error){ok=false;}
        finally{
            if(handle!=0)end(handle);
            if(work!=null)try{remove(work);}catch(IOException ignored){ok=false;}
            boolean success=ok;
            main.post(()->{if(!closed)finished.accept(success);});
        }
    }
}
