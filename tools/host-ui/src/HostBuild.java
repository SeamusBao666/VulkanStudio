package dev.vklab.lab;

import java.nio.file.*;
import java.util.zip.ZipFile;
import org.junit.Assume;
import static org.junit.Assert.*;

/** Only host executables differ. LocalClang extracts the app SDK and drives both compilers.
 * Never launch arbitrary editor content as a host process or load the Android ELF on the host. */
final class HostBuild {
    static void configure(StudioActivity a)throws Exception{
        Assume.assumeNotNull(System.getProperty("studio.ndk.bin"));
        assertEquals("x86_64",LocalClang.targetAbi());
        var libs=Files.createTempDirectory(a.getCacheDir().toPath(),"test-bin");
        var bin=Path.of(System.getProperty("studio.ndk.bin"));
        Files.createSymbolicLink(libs.resolve("libclang-tool.so"),bin.resolve("clang"));
        Files.createSymbolicLink(libs.resolve("liblld-tool.so"),bin.resolve("lld"));
        linkRuntime(libs,"x86_64");
        a.getApplicationContext().getApplicationInfo().nativeLibraryDir=libs.toString();
    }
    private static void linkRuntime(Path libs,String abi)throws Exception{
        Files.createSymbolicLink(libs.resolve("libspatial_pack_loader.so"),
            Path.of(System.getProperty("studio.spatial"),abi,"libspatial_pack_loader.so"));
        try(var aar=new ZipFile(System.getProperty("studio.xr.aar"))){
            try(var in=aar.getInputStream(aar.getEntry("jni/"+abi+"/libopenxr_loader.so"))){
                Files.copy(in,libs.resolve("libopenxr_loader.so"));
            }
        }
    }
    static void check(StudioActivity a)throws Exception{
        var result=a.executionStatus();
        assertEquals(a.debugText(),"ok",result.optString("status"));
        assertEquals("build",result.getString("operation"));
        assertFalse(result.getBoolean("executed"));assertFalse(result.has("exitCode"));
        assertFalse(result.has("log"));assertFalse(result.has("diagnostics"));
        var elf=a.getFilesDir().toPath().resolve("native-build/libstudio_user.so").toFile();
        assertTrue(elf.length()>4096);
        assertTrue(ElfEntry.read(elf).contains(ElfEntry.Entry.CONSOLE));
    }

    static void bothTargets(StudioActivity a,Project saved)throws Exception{
        // Only the known, disposable fixture can be used for this evidence.
        assertEquals(java.util.Map.of("main.cpp","int main(){return 42;}"),saved.files);
        var x86=Path.of(a.getApplicationContext().getApplicationInfo().nativeLibraryDir);
        var arm=Files.createTempDirectory(a.getCacheDir().toPath(),"test-arm");
        linkRuntime(arm,"arm64-v8a");
        var runtimes=java.util.Map.of("x86_64",x86.toFile(),"arm64-v8a",arm.toFile());
        var report=new StringBuilder("LocalClang · Android API 35 · disposable saved main.cpp · return 42\n");
        var compiler=new LocalClang(a,a.getFilesDir().toPath().resolve("dual-test"));
        var outputs=compiler.build(saved,s->{},runtimes);
        for(String abi:new java.util.TreeSet<>(runtimes.keySet())){
            var file=outputs.get(abi);
            assertTrue(ElfEntry.read(file).contains(ElfEntry.Entry.CONSOLE));
            byte[] bytes=Files.readAllBytes(file.toPath());
            int machine=bytes[18]&255;
            assertEquals(abi.equals("x86_64")?62:183,machine);
            assertEquals(2,bytes[4]);assertEquals(3,bytes[16]);
            var hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            report.append(abi+" ELF64 ET_DYN machine="+machine+" console=true executed=false bytes="+bytes.length+
                " SHA-256="+java.util.HexFormat.of().formatHex(hash)+"\n");
        }
        var evidence=Files.createDirectories(Path.of(System.getProperty("studio.evidence")));
        Files.write(evidence.resolve("targets.txt"),report.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
