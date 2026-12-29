package dev.vklab.lab;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.os.SystemClock;
import java.io.*;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Embed small assets in the ELF. Stream larger data to a separate read-only mapping. */
final class NativeAssets {
    private static native byte[] glsl(String filename, int stage, byte[] source, byte[][] diagnostics);

    // shaderc has no cancellation API. A cancelled invocation may finish in this one worker,
    // which never writes the project, calls UI code, or touches the next build's inputs.
    private static final ThreadPoolExecutor shaders = new ThreadPoolExecutor(0, 1, 30,
            TimeUnit.SECONDS, new ArrayBlockingQueue<>(1),
            task -> new Thread(null, task, "Studio-shaderc", 4 * 1024 * 1024));

    private static int stage(String file) {
        if (file.endsWith(".vert")) return 0;
        if (file.endsWith(".frag")) return 1;
        if (file.endsWith(".comp")) return 2;
        return -1;
    }

    private final Runnable check;
    private final Consumer<String> log;
    private final StringBuilder header = new StringBuilder(
            "#pragma once\n#include <stdint.h>\nnamespace studio {\n");
    private final StringBuilder assembly = new StringBuilder(".section .rodata\n");
    static final String PACK="studio-assets.pack";
    private long offset;

    private NativeAssets(Consumer<String> log, Runnable check) {
        this.log = log;
        this.check = check;
    }

    static boolean generate(Path work, Path headers, Map<String, String> files,
                            Consumer<String> log, Runnable check,BuildCache cache)
            throws Exception {
        return new NativeAssets(log, check).write(work, headers, files,cache);
    }

    private boolean write(Path work, Path headers, Map<String, String> files,BuildCache cache) throws Exception {
        Map<String, String> symbols = new HashMap<>();
        try(OutputStream pack=new BufferedOutputStream(Files.newOutputStream(work.resolve(PACK)),131072)){
            for (var entry : files.entrySet()) {
                check.run();
                String file = entry.getKey();
                if(Project.document(file)||Project.sharedLibrary(file))continue;
                boolean binaryAsset = Project.binaryFile(file);
                if (!binaryAsset && stage(file) < 0) continue;
                String id = Project.assetSymbol(file);
                if (!id.matches("[A-Za-z_][A-Za-z_0-9]*"))
                    throw new IOException("资源标识符无效 · " + file);
                String duplicate = symbols.putIfAbsent(id, file);
                if (duplicate != null)
                    throw new IOException("资源标识符冲突 · " + duplicate + " 和 " + file + " → studio::" + id);
                byte[] data;
                String shaderKey=null;
                String value=entry.getValue();
                if (binaryAsset) {
                    var bounds=Project.imageFile(file)?ProjectStorage.bounds(file,value):null;
                    long size=bounds==null?ProjectStorage.size(value):4L*bounds.outWidth*bounds.outHeight;
                    if (size<=0 || size>ProjectStorage.available())
                        throw new IOException(file+" · 解码后资源超出可用存储空间");
                    if(size>64*1024 || offset>0 || symbols.size()>16){
                        while(offset%16!=0){pack.write(0);offset++;}
                        if(bounds==null){
                            try(InputStream in=ProjectStorage.open(value)){
                                byte[] buffer=new byte[131072];
                                for(int n;(n=in.read(buffer))!=-1;){check.run();pack.write(buffer,0,n);}
                            }
                        }else rgba(file,id,value,bounds,pack);
                        header.append("inline const auto& ").append(id).append(" = studio_storage::asset<")
                                .append(offset).append(", ").append(size).append(">();\n");
                        offset+=size;
                        log.accept(file+" → studio::"+id+" · mmap "+size+" B\n");
                        continue;
                    }
                    if(bounds!=null){
                        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                        rgba(file,id,value,bounds,bytes);
                        data=bytes.toByteArray();
                    }else try(InputStream in=ProjectStorage.open(value)){data=in.readAllBytes();}
                }else{
                    shaderKey=Protocol.hash(value);
                    data=cache.shader(file,shaderKey);
                    if(data==null)data=shader(file,value);
                    else shaderKey=null;
                }
                check.run();
                String symbol = "vs_asset_" + symbols.size();
                String binary = symbol + ".bin";
                Files.write(work.resolve(binary), data);
                if(shaderKey!=null)cache.shader(file,shaderKey,work.resolve(binary));
                // Internal symbol names and binary paths are generated, never interpolated from input.
                assembly.append(".balign 4\n.globl ").append(symbol).append("\n.hidden ").append(symbol)
                        .append("\n.type ").append(symbol).append(",%object\n").append(symbol)
                        .append(":\n.incbin \"").append(binary).append("\"\n.size ").append(symbol)
                        .append(", .-").append(symbol).append('\n');
                header.append("extern const ").append(binaryAsset ? "unsigned char " : "uint32_t ")
                        .append(id).append('[').append(binaryAsset ? data.length : data.length / 4)
                        .append("] __asm__(\"").append(symbol).append("\");\n");
                log.accept(file + " → studio::" + id + " · " + data.length + " B\n");
            }
        }
        if(offset!=0){
            header.insert(0,"#define STUDIO_PACK_SIZE "+offset+"ULL\n#include \"studio_mapped.hpp\"\n#undef STUDIO_PACK_SIZE\n");
            android.system.Os.chmod(work.resolve(PACK).toString(),0444);
        }else Files.delete(work.resolve(PACK));
        header.append("}\n#include \"studio_input.hpp\"\n");
        Files.write(headers.resolve("studio_assets.hpp"), header.toString().getBytes(UTF_8));
        if (assembly.indexOf(".incbin")<0) return false;
        assembly.append(".section .note.GNU-stack,\"\",%progbits\n");
        Files.write(work.resolve("studio-assets.s"), assembly.toString().getBytes(UTF_8));
        return true;
    }

    private byte[] shader(String file, String text) throws Exception {
        log.accept("shaderc · " + file + "\n");
        // JNI's filename field holds 64 ASCII bytes. A shaderc invocation has just one input.
        String label = file.matches("[A-Za-z0-9_.-]{1,64}") ? file : "shader" + file.substring(file.lastIndexOf('.'));
        byte[][] diagnostics = new byte[1][];
        Future<byte[]> task;
        try {
            task = shaders.submit(() -> {
                System.loadLibrary("studio");
                return glsl(label, stage(file), text.getBytes(UTF_8), diagnostics);
            });
        } catch (RejectedExecutionException e) {
            throw new IOException("上一轮 shaderc 尚未退出，请稍后再试", e);
        }
        try {
            long end = SystemClock.elapsedRealtime() + 30000;
            while (true) {
                check.run();
                try {
                    byte[] data = task.get(100, TimeUnit.MILLISECONDS);
                    if (diagnostics[0] != null) {
                        String message = new String(diagnostics[0], UTF_8);
                        log.accept(message.replace(label + ":", file + ":") + "\n");
                    }
                    if (data == null || data.length == 0 || data.length % 4 != 0)
                        throw new IOException(file + " GLSL 编译失败");
                    return data;
                } catch (TimeoutException e) {
                    if (SystemClock.elapsedRealtime() >= end) throw new IOException(file + " 编译超时");
                }
            }
        } catch (ExecutionException e) {
            throw new IOException(file + " · shaderc " + e.getCause(), e);
        } finally {
            task.cancel(false);
            shaders.purge();
        }
    }

    // Decode in horizontal strips so a 4K texture doesn't require two full-size RGBA arrays.
    private void rgba(String file,String id,String value,BitmapFactory.Options info,OutputStream out)throws IOException{
        int width=info.outWidth,height=info.outHeight;
        if(width>Integer.MAX_VALUE/4 || width>(Runtime.getRuntime().maxMemory()/32))
            throw new IOException(file+" · 图片单行过宽，无法解码");
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
        opts.inPreferredColorSpace=ColorSpace.get(ColorSpace.Named.SRGB);
        opts.inPremultiplied=false;
        opts.inScaled=false;
        int[] pixels=new int[width];
        byte[] row=new byte[width*4];
        int strip=Math.max(1,(2*1024*1024)/width);
        try(InputStream in=ProjectStorage.open(value);
            var fd=in instanceof FileInputStream f?android.os.ParcelFileDescriptor.dup(f.getFD()):null){
            BitmapRegionDecoder decoder=fd!=null?BitmapRegionDecoder.newInstance(fd):BitmapRegionDecoder.newInstance(in);
            if(decoder==null)throw new IOException(file+" · 无法解码图片");
            try{
                for(int top=0;top<height;){
                    check.run();
                    int bottom=top+Math.min(strip,height-top);
                    Bitmap bitmap=decoder.decodeRegion(new Rect(0,top,width,bottom),opts);
                    if(bitmap==null)throw new IOException(file+" · 图片解码失败");
                    try{
                        for(int y=0;y<bottom-top;y++){
                            bitmap.getPixels(pixels,0,width,0,y,width,1);
                            int i=0;
                            for(int argb:pixels){
                                row[i++]=(byte)(argb>>>16);row[i++]=(byte)(argb>>>8);
                                row[i++]=(byte)argb;row[i++]=(byte)(argb>>>24);
                            }
                            out.write(row);
                        }
                    }finally{bitmap.recycle();}
                    top=bottom;
                }
            }finally{decoder.recycle();}
        }
        header.append("inline constexpr uint32_t ").append(id).append("_width = ")
                .append(width).append(", ").append(id).append("_height = ").append(height).append(";\n");
        log.accept(file+" · RGBA8 "+width+"×"+height+"\n");
    }
}
