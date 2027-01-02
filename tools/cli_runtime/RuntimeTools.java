package dev.vklab.lab;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Per-task child shell environment. Never grant access to a host, provider or other app's data. */
final class RuntimeTools {
    private RuntimeTools(){}

    // Android owns the signed runtime's read-only directory. Expose only a transient
    // command alias in this task's private home, outside the project and saved sessions.
    static Map<String,String> shell(Path lib,Path home)throws IOException{
        // The absolute paths below also become PATH and TOML values.
        if(!lib.toString().matches("/[a-zA-Z0-9_./~=+-]+")||Files.isWritable(lib)
                ||!home.toString().matches("/[a-zA-Z0-9_./-]+"))
            throw new IOException("Invalid runtime path");
        Path bin=Files.createDirectory(home.resolve("bin"));
        Files.createSymbolicLink(bin.resolve("rg"),lib.resolve("libvfrg.so"));
        return Map.of("SHELL","/system/bin/sh","PATH","/system/bin:"+bin,"LD_LIBRARY_PATH",lib.toString());
    }
}
