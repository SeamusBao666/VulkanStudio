package dev.vklab.lab;

import android.content.ContentResolver;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Explicit APK-only replacement. Other document exports retain their empty-file rule.
 * SAF has no general atomic replace. Keep a private copy until the new bytes read back. */
record ApkReplacement(Uri target,String name,Path previous) {
    private static String name(ContentResolver resolver,Uri target)throws IOException{
        try(var cursor=resolver.query(target,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(cursor!=null&&cursor.moveToFirst()){
                String name=cursor.getString(0);
                if(name!=null&&name.toLowerCase(Locale.ROOT).endsWith(".apk"))return RunFiles.name(name);
            }
        }
        throw new IOException("Select an APK file");
    }
    static ApkReplacement prepare(ContentResolver resolver,Uri target,Path work,BooleanSupplier cancelled)throws IOException{
        String name=name(resolver,target);
        long remaining=RunDocuments.available(work);
        Path backup=Files.createTempFile(work,"previous-",".apk");
        try(var input=resolver.openInputStream(target);var output=Files.newOutputStream(backup)){
            if(input==null)throw new IOException("Cannot read APK");
            byte[] bytes=new byte[131072];
            for(int n;(n=input.read(bytes))>=0;){
                if(cancelled.getAsBoolean())throw new InterruptedIOException();
                if((remaining-=n)<0)throw new IOException("Not enough space for backup");
                output.write(bytes,0,n);
            }
        }
        return new ApkReplacement(target,name,backup);
    }
    static void verify(ContentResolver resolver,Uri target,Path expected)throws IOException{
        try(var actual=resolver.openInputStream(target);var source=Files.newInputStream(expected)){
            if(actual==null)throw new IOException("Cannot verify APK");
            byte[] a=new byte[131072],b=new byte[a.length];
            for(int n;(n=source.read(a))>=0;){
                if(actual.readNBytes(b,0,n)!=n||!Arrays.equals(a,0,n,b,0,n))
                    throw new IOException("APK contents changed");
            }
            if(actual.read()!=-1)throw new IOException("APK size changed");
        }
    }
    private void write(ContentResolver resolver,Path source)throws IOException{
        try(var input=Files.newInputStream(source);var output=resolver.openOutputStream(target,"wt")){
            if(output==null)throw new IOException("Cannot write APK");
            input.transferTo(output);
        }
        verify(resolver,target,source);
    }
    static final class RestoreFailed extends IOException {
        RestoreFailed(Exception failure){super(failure);}
    }
    void replace(ContentResolver resolver,Path apk,Path recovery)throws IOException{
        if(!name.equals(name(resolver,target)))throw new IOException("APK renamed");
        verify(resolver,target,previous);
        // Keep the original outside disposable build storage until readback or rollback succeeds.
        Files.move(previous,recovery);
        try{write(resolver,apk);}
        catch(IOException|RuntimeException failure){
            try{write(resolver,recovery);}
            catch(IOException|RuntimeException rollback){
                failure.addSuppressed(rollback);
                throw new RestoreFailed(failure);
            }
            Files.delete(recovery);
            throw failure;
        }
        Files.delete(recovery);
    }
}
