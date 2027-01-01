package dev.vklab.lab;

import android.content.Context;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Per-task child shell environment. Never grant access to a host, provider or other app's data. */
final class RuntimeTools {
    private RuntimeTools(){}

    // No process or service in the add-on. Android verifies the signer and owns the executable files.
    // The only private entry is a transient name for rg under a fresh workspace, outside the project.
    static Map<String,String> shell(Context context,Path home){
        var base=Map.of("SHELL","/system/bin/sh","PATH","/system/bin");
        Path lib=NativeTools.installed(context,RuntimePackage.HOST);
        if(lib==null||!home.toString().matches("/[a-zA-Z0-9_./-]+"))return base;
        try{
            Path rg=lib.resolve("libvfrg.so");
            Path bin=Files.createDirectory(home.resolve("bin"));
            Files.createSymbolicLink(bin.resolve("rg"),rg);
            return Map.of("SHELL","/system/bin/sh","PATH","/system/bin:"+bin,"LD_LIBRARY_PATH",lib.toString());
        }catch(IOException|RuntimeException unavailable){
            // A missing/disabled/incompatible optional package must not disable the agent.
            return base;
        }
    }
}
