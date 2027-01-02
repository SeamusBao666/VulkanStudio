package dev.vklab.lab;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import java.io.IOException;
import java.nio.file.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Resolve only the signed optional add-on installed in a separate UID. Never trust caller paths. */
final class NativeTools {
    private NativeTools(){}

    private static boolean installedFile(Path file)throws IOException{
        return Files.isRegularFile(file,NOFOLLOW_LINKS)&&Files.isReadable(file)&&!Files.isWritable(file)
            &&file.equals(file.toRealPath());
    }

    static Path installed(Context context,String host){
        String name=host+".tools";
        var pm=context.getPackageManager();
        try{
            var info=pm.getPackageInfo(name,PackageManager.GET_META_DATA);
            var app=info.applicationInfo;
            if(info.getLongVersionCode()<1||app==null||app.nativeLibraryDir==null||!app.enabled
                ||app.metaData==null||app.metaData.getInt("toolsProtocol")!=1
                ||app.uid==Process.myUid()||!name.equals(app.packageName)
                ||(app.flags&(ApplicationInfo.FLAG_HAS_CODE|ApplicationInfo.FLAG_DEBUGGABLE))!=0
                ||pm.checkSignatures(context.getPackageName(),name)!=PackageManager.SIGNATURE_MATCH)return null;
            Path lib=Path.of(app.nativeLibraryDir).toRealPath();
            Path rg=lib.resolve("libvfrg.so");
            // These two paths also become PATH and TOML values. Reject separators and metacharacters.
            if(!lib.toString().matches("/[a-zA-Z0-9_./~=+-]+")
                ||Files.isWritable(lib)||!installedFile(rg)||!Files.isExecutable(rg)
                ||!installedFile(lib.resolve("libpcre2-8.so")))return null;
            return lib;
        }catch(PackageManager.NameNotFoundException|IOException|RuntimeException unavailable){
            return null;
        }
    }
}
