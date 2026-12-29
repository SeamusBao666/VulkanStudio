package dev.vklab.lab;

import android.content.Context;
import android.os.SystemClock;
import android.system.Os;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.InvalidPathException;
import java.nio.file.StandardOpenOption;
import java.nio.file.LinkOption;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One instance per build. Only APK-installed tools are started as processes. */
final class LocalClang {
    private final Context context;
    private final Path work, sources, headers;
    private int commandIndex;
    private final Map<String,List<SharedLibraries.Input>> dependencies=new LinkedHashMap<>();
    List<File> linked(File program,String abi)throws IOException{
        return SharedLibraries.used(program,dependencies.getOrDefault(abi,List.of()));
    }
    private boolean librariesMatch(String abi)throws Exception{
        for(var lib:dependencies.get(abi)){
            Path staged=sourcePath(lib.path());
            if(!Files.isRegularFile(staged,LinkOption.NOFOLLOW_LINKS)||!lib.sha().equals(sha256(staged)))return false;
        }
        return true;
    }
    private volatile boolean cancelled;
    private volatile Process active;
    private boolean force;
    private volatile boolean reused;
    private int compiledUnits,reusedUnits;
    void forceRebuild(boolean enabled){force=enabled;}
    boolean reused(){return reused;}
    int compiledUnits(){return compiledUnits;}
    int reusedUnits(){return reusedUnits;}

    LocalClang(Context context) {
        this(context,context.getFilesDir().toPath().resolve("native-build"));
    }

    LocalClang(Context context,Path work) {
        this.context = context.getApplicationContext();
        this.work = work;
        sources = work.resolve("project");
        headers = work.resolve("headers");
    }

    void cancel() {
        cancelled = true;
        Process child = active;
        if (child != null) child.destroyForcibly();
    }

    private void check() {
        if (cancelled || Thread.currentThread().isInterrupted())
            throw new CancellationException("已停止编译");
    }

    static String targetAbi()throws IOException{
        return switch(System.getProperty("os.arch","")){
            case "aarch64","arm64" -> "arm64-v8a";
            case "x86_64","amd64" -> "x86_64";
            default -> throw new IOException("不支持的架构 "+System.getProperty("os.arch"));
        };
    }
    File build(Project project, Consumer<String> log) throws Exception {
        String abi=targetAbi();
        return build(project,log,Map.of(abi,new File(context.getApplicationInfo().nativeLibraryDir)),abi).get(abi);
    }

    // All targets share one source snapshot, generated asset header and mapped resource pack.
    Map<String,File> build(Project project,Consumer<String> log,Map<String,File> runtimes)throws Exception{
        // Export data is staged separately. Only verified compiler outputs can be reused.
        return build(project,log,runtimes,null);
    }

    private Map<String,File> build(Project project,Consumer<String> log,Map<String,File> runtimes,String localAbi)throws Exception{
        // One clean directory for each build. Unlink previous objects instead of mutating a
        // previously mapped library. The runner only receives a read-only descriptor.
        synchronized (LocalClang.class) {
            check();
            if (!project.onDevice())
                throw new IOException("请先迁移旧版源码");
            project.check();
            project=project.buildInputs();
            project.files.remove(ApkManifest.FILE);
            project.window=WindowSettings.DEFAULT; // Runtime state is sent again for every launch.
            reused=false;
            compiledUnits=reusedUnits=0;
            String environment=BuildCache.environment(context);
            var caches=new LinkedHashMap<String,BuildCache>();
            dependencies.clear();
            for(String abi:runtimes.keySet()){
                dependencies.put(abi,SharedLibraries.resolve(project,abi));
                for(var item:dependencies.get(abi))log.accept(abi+" · "+item.elf().name()+" · SHA-256 "+item.sha()+"\n");
                if(!abi.equals("arm64-v8a")&&!abi.equals("x86_64"))throw new IOException("ABI: "+abi);
                caches.put(abi,new BuildCache(context,environment,project.name,abi,force,this::check));
            }
            if(force)log.accept(context.getString(R.string.build_forced)+"\n");
            // Include file order: asset indices and link order are significant.
            String revision=Protocol.hash(project.id()+new org.json.JSONArray(project.files.keySet()));
            Path pack=work.resolve(NativeAssets.PACK);
            if(localAbi!=null){
                var cache=caches.get(localAbi);
                if(cache.localHit(work,revision)&&librariesMatch(localAbi)){
                    check();
                    Path elf=work.resolve("libstudio_user.so");
                    reused=true;
                    log.accept(context.getString(R.string.build_reused)+" · "+localAbi+"\nELF "+Files.size(elf)
                            +" B · SHA-256 "+cache.elf()+"\n");
                    return Map.of(localAbi,elf.toFile());
                }
            }
            resetDirectory();
            Files.createDirectory(sources);
            Files.createDirectory(headers);
            // check() adds every implicit parent. Sorted prefixes create parents first, even
            // for empty folders. CREATE_NEW below never overwrites an existing file or link.
            for (String folder : new TreeSet<>(project.folders)) {
                check();
                Files.createDirectory(sourcePath(folder));
            }
            ArrayList<String> units = new ArrayList<>();
            var hashes=new java.util.TreeMap<String,String>();
            for (var entry : project.files.entrySet()) {
                check();
                String file = entry.getKey();
                // Keep compiler arguments and generated names separate from project filenames.
                if (!Project.deviceFileName(file)) throw new IOException("文件名无效 · " + file);
                if (Project.binaryFile(file)) continue;
                hashes.put(file,ProjectStorage.textHash(entry.getValue()));
                Files.write(sourcePath(file), entry.getValue().getBytes(UTF_8), StandardOpenOption.CREATE_NEW);
                if (Project.translationUnit(file)) units.add(file);
            }
            for(String abi:runtimes.keySet())for(var input:dependencies.get(abi)){
                check();
                try(var stream=ProjectStorage.open(project.files.get(input.path()))){
                    Files.copy(stream,sourcePath(input.path()));
                }
                if(!input.sha().equals(sha256(sourcePath(input.path()))))throw new IOException("hash_mismatch · "+input.path());
            }
            if (units.isEmpty()) throw new IOException("工程需要 C++ 源文件");
            for(String header:List.of("studio_input.hpp","studio_window.hpp","studio_mapped.hpp")){
                try(InputStream input=context.getAssets().open("toolchain/"+header)){
                    Files.copy(input,headers.resolve(header));
                }
            }
            boolean assets = NativeAssets.generate(work,headers,project.files,log,this::check,caches.values().iterator().next());
            // Generated declarations can change even when the source file list is unchanged.
            for(String name:List.of("studio_assets.hpp","studio_input.hpp","studio_window.hpp","studio_mapped.hpp"))
                hashes.put("@"+name,sha256(headers.resolve(name)));
            // Invalidate include-resolution decisions on new, renamed or removed files (including __has_include).
            String layout=Protocol.hash(new org.json.JSONArray(hashes.keySet()).toString()+
                    new org.json.JSONArray(new TreeSet<>(project.folders)));
            String packDigest=BuildCache.digestOrEmpty(pack,this::check);
            Path sdk = prepareSdk(log);
            try(InputStream in=context.getAssets().open("toolchain/studio_pause.c")){
                Files.copy(in,work.resolve("studio_pause.c"));
            }
            var outputs=new LinkedHashMap<String,File>();
            for(var runtime:runtimes.entrySet()){
                check();
                String abi=runtime.getKey();
                Path elf=work.resolve(runtimes.size()==1?"libstudio_user.so":"libstudio_user-"+abi+".so");
                BuildCache cache=caches.get(abi);
                if(localAbi==null&&cache.exportHit(elf,revision,packDigest)){
                    log.accept(context.getString(R.string.build_reused)+" · "+abi+"\n");
                }else{
                    String digest=compile(abi,runtime.getValue(),elf,sdk,units,assets,log,cache,layout,hashes);
                    check();
                    cache.commit(revision,layout,elf,digest,packDigest);
                }
                outputs.put(abi,elf.toFile());
            }
            return outputs;
        }
    }

    private String compile(String abi,File runtime,Path elf,Path sdk,ArrayList<String> units,
                         boolean assets,Consumer<String> log,BuildCache cache,String layout,Map<String,String> hashes)throws Exception{
        boolean arm = abi.equals("arm64-v8a");
        String triple = (arm ? "aarch64" : "x86_64") + "-linux-android";
        log.accept("C++17"+(units.stream().anyMatch(file->file.endsWith(".c"))?" / C17":"")+" · " + abi + " · NDK API 35 · uid=" + android.os.Process.myUid() + " · -O2 LTO"
                + "\nmain.cpp SHA-256 " + sha256(sources.resolve(Project.ENTRY)) + "\n");
        String inc = sdk.resolve("include").toString();
        String libs = sdk.resolve("lib/" + abi).toString();
        String target = "--target=" + triple + "35";
        ArrayList<String> objects = new ArrayList<>();
        run(work,log,"Clang lifecycle","libclang-tool.so",target,"--sysroot="+sdk,
            "-resource-dir",sdk.toString(),"-O2","-emit-llvm","-fPIC","-nostdinc","-isystem",sdk+"/builtin",
            "-isystem",inc+"/"+triple,"-isystem",inc,"-c","studio_pause.c","-o","lifecycle.o");
        objects.add("lifecycle.o");
        int built=0,hits=0;
        Path deps=work.resolve("unit.d");
        for (String file : units) {
            check();
            String object = "unit-" + objects.size() + ".o";
            Path output=work.resolve(object);
            Files.deleteIfExists(output); // Previous target ABI uses the same transient filenames.
            if(cache.reuse(file,layout,hashes,output)){
                objects.add(object);
                hits++;
                reusedUnits++;
                continue;
            }
            Files.deleteIfExists(deps);
            boolean c=file.endsWith(".c");
            var flags=new ArrayList<>(List.of(
                    c?"--driver-mode=gcc":"--driver-mode=g++", target, "--sysroot=" + sdk,
                    // Emit optimized bitcode so Clang vectorizes loops before adding
                    // checkpoints. ThinLTO would defer that work past instrumentation.
                    "-resource-dir", sdk.toString(), c?"-std=c17":"-std=c++17", "-O2", "-emit-llvm", "-fPIC",
                    // Retain even non-returning loops. Basic blocks avoid splitting edges.
                    "-fno-finite-loops", "-fsanitize-coverage=bb,trace-pc,no-prune",
                    "-fno-color-diagnostics", "-ferror-limit=12", "-nostdinc"));
            // A library's own sources can still use their original local include names.
            // Never put those private search directories on unrelated compilation units.
            if(file.matches("third_party/"+Project.LIBRARY_NAME+"/src/.+")){
                String own="include/"+file.split("/",3)[1];
                Collections.addAll(flags,"-iquote",own,"-I",own);
            }
            Collections.addAll(flags,"-iquote",".","-I",headers.toString(),"-I","include");
            if(!c)Collections.addAll(flags,"-isystem",inc+"/c++/v1");
            Collections.addAll(flags,"-isystem", sdk + "/builtin",
                    "-isystem", inc + "/" + triple, "-isystem", inc,
                    "-MD","-MT","unit","-MF",deps.toString(),
                    "-c", file, "-o", output.toString());
            run(sources,log,"Clang "+file,"libclang-tool.so",flags.toArray(String[]::new));
            built++;
            compiledUnits++;
            cache.remember(file,output,deps,sources,headers,sdk,hashes);
            objects.add(object);
        }
        log.accept(context.getString(R.string.build_units,built,hits)+"\n");
        if (assets) {
            run(work, log, "Clang assets", "libclang-tool.so", "--driver-mode=g++", target,
                    "-x", "assembler", "-c", "studio-assets.s", "-o", "studio-assets.o");
            objects.add("studio-assets.o");
        }
        ArrayList<String> link = new ArrayList<>();
        Collections.addAll(link, "-flavor", "gnu", "-m", arm ? "aarch64linux" : "elf_x86_64",
                "-shared", "-z", "now", "-z", "relro", "-z", "max-page-size=16384",
                "--hash-style=gnu", "--eh-frame-hdr", "--no-undefined", "--lto-O2",
                "-o", elf.getFileName().toString(), libs + "/crtbegin_so.o", "-L" + libs);
        // Generated object basenames contain no whitespace. Avoid Android argv limits.
        Files.write(work.resolve("objects.rsp"),objects,UTF_8);
        link.add("@objects.rsp");
        link.add(libs + "/project_files.o");
        for (String name : new String[]{"open","fopen","stat","lstat","mkdir","remove","opendir","readdir","closedir"})
            link.add("--wrap=" + name);
        // Add each optional dependency only when the project uses its API.
        Collections.addAll(link, "-L" + runtime.getAbsolutePath(), "--as-needed");
        for(var input:dependencies.get(abi))link.add(sourcePath(input.path()).toString());
        if (Files.isRegularFile(sdk.resolve("include/SpatialPackLoader.h"))) link.add("-lspatial_pack_loader");
        Collections.addAll(link, "-ltinygltf", "-lopenxr_loader", "-laaudio", "-lcamera2ndk", "-ljnigraphics", "-lmediandk", "--no-as-needed");
        Collections.addAll(link, "-lvulkan", "-landroid", "-llog", "-lnativewindow",
                "--start-group", "-lc++_static", "-lc++abi", libs + "/builtins.a",
                "-lunwind", "-latomic", "-lcompiler_rt-extras", "--end-group",
                "-lm", "-ldl", "-lc", libs + "/crtend_so.o");
        run(work, log, "LLD", "liblld-tool.so", link.toArray(new String[0]));
        Os.chmod(elf.toString(), 0444);
        String digest = sha256(elf);
        log.accept("ELF " + Files.size(elf) + " B · SHA-256 " + digest + "\n");
        check();
        return digest;
    }

    private Path sourcePath(String name) throws IOException {
        Path path = sources.resolve(name);
        if (!path.startsWith(sources) || !path.equals(path.normalize()))
            throw new IOException("无效工程路径 · " + name);
        return path;
    }

    // Clang can report ./src/../include/a.hpp. Never guess by basename: it may occur twice.
    String diagnosticPath(String reported) {
        try {
            Path file = sources.resolve(reported).normalize();
            if (file.startsWith(sources)) return sources.relativize(file).toString();
        } catch (InvalidPathException ignored) {
            // A #line directive can provide arbitrary text instead of a file path.
        }
        return null;
    }

    private void resetDirectory() throws IOException {
        // walkFileTree does not follow symbolic links, including the root itself.
        if (Files.exists(work, LinkOption.NOFOLLOW_LINKS)) {
            Files.walkFileTree(work, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                        throws IOException {
                    check();
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path directory, IOException error)
                        throws IOException {
                    if (error != null) throw error;
                    Files.delete(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        Files.createDirectory(work);
    }

    private Path prepareSdk(Consumer<String> log) throws IOException {
        String version;
        try (InputStream in = context.getAssets().open("sdk.version")) {
            version = new String(in.readAllBytes(), UTF_8).trim();
        }
        if (!version.matches("[0-9a-f]{64}")) throw new IOException("SDK 版本无效");
        Path sdk = context.getFilesDir().toPath().resolve("sdk-" + version);
        Path ready = sdk.resolve(".ready");
        // A shutdown during extraction can leave the marker and empty headers on disk.
        if (Files.isRegularFile(ready, LinkOption.NOFOLLOW_LINKS)
                && sdk.resolve("include/stdio.h").toFile().length() > 0
                && sdk.resolve("include/c++/v1/cstdint").toFile().length() > 0) return sdk;
        Files.deleteIfExists(ready);
        log.accept("正在解压包内 NDK 头文件和链接库…\n");
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(
                context.getAssets().open("sdk.zip")))) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null;) {
                check();
                Path dest = sdk.resolve(e.getName()).normalize();
                if (!dest.startsWith(sdk)) throw new IOException("SDK 路径无效");
                if (e.isDirectory()) continue;
                Files.createDirectories(dest.getParent());
                try (java.io.OutputStream out = Files.newOutputStream(dest, StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    zip.transferTo(out);
                }
            }
        }
        Files.createFile(ready);
        return sdk;
    }

    private void run(Path cwd, Consumer<String> log, String stage, String tool, String... args)
            throws IOException, InterruptedException {
        check();
        long start = SystemClock.elapsedRealtime();
        File bin = new File(context.getApplicationInfo().nativeLibraryDir, tool);
        ArrayList<String> command = new ArrayList<>();
        command.add(bin.getAbsolutePath());
        Collections.addAll(command, args);
        Path diagnostics = work.resolve("command-" + (++commandIndex) + ".log");
        ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile())
                .redirectErrorStream(true).redirectOutput(diagnostics.toFile());
        builder.environment().put("TMPDIR", work.toString());
        log.accept(stage + "…\n");
        Process child = builder.start();
        active = child;
        try {
            check();
            child.getOutputStream().close();
            // Poll so stop remains responsive during a large LTO link.
            while(!child.waitFor(250,TimeUnit.MILLISECONDS)){
                check();
                if(SystemClock.elapsedRealtime()-start>600_000L)throw new IOException(stage+" 超时");
            }
            check();
            try (InputStream in = Files.newInputStream(diagnostics)) {
                byte[] bytes = in.readNBytes(32768);
                if (bytes.length > 0) log.accept(new String(bytes, UTF_8)
                        + (in.read() >= 0 ? "\n[诊断已截断]\n" : "\n"));
            }
            log.accept(stage + " exit=" + child.exitValue() + " · "
                    + (SystemClock.elapsedRealtime() - start) + " ms\n");
            if (child.exitValue() != 0) throw new IOException(stage + " 失败");
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
            active = null;
        }
    }

    private String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(path)) {
            byte[] block = new byte[65536];
            for (int n; (n = in.read(block)) >= 0;){check();digest.update(block,0,n);}
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest.digest()) hex.append(String.format("%02x", b & 255));
        return hex.toString();
    }
}
