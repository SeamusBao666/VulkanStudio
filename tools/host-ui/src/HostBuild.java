package dev.vklab.lab;

import java.nio.file.*;
import java.io.IOException;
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
    static void linkRuntime(Path libs,String abi)throws Exception{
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
        targets(a,saved,"targets.txt","disposable saved main.cpp · return 42");
    }
    static void libraryTargets(StudioActivity a,Project project)throws Exception{
        verifyLibrary(a,project);
        targets(a,project,"library-targets.txt","C17 + C++17 · earcut.hpp + TinyXML2");
    }
    static void verifyLibrary(StudioActivity a,Project project)throws Exception{
        // Fixed public inputs only. Verify the phone's own serialized project before compiling both ABIs.
        assertEquals("a9b3383bae13741db481d120fe8352bbc7020dfee5bfb837e89e16b520c387c7",Protocol.hash(project.source()));
        assertEquals("e49d5d1f3e15a02e030416e5cacc0ddffcb61984f8d9a8a4d72284dc367552ef",Protocol.hash(project.files.get("area.c")));
        assertEquals(9,project.files.size());
        for(String name:java.util.List.of("earcut","tinyxml2")){
            try(var input=a.getAssets().open("libraries/"+name+".json")){
                var manifest=SourceLibrary.parse(Project.text(input.readAllBytes()));
                assertEquals(manifest.manifest(),project.files.get(manifest.receipt()));
                for(var file:manifest.files())assertEquals(file.sha256(),Protocol.hash(project.files.get(file.path(name))));
            }
        }
    }
    static String sample(String name)throws IOException{
        return new String(Files.readAllBytes(Path.of(System.getProperty("studio.researchSample"),name)),
            java.nio.charset.StandardCharsets.UTF_8);
    }
    static void verifyAperture(StudioActivity a,Project saved)throws Exception{
        assertEquals("Aperture",saved.name);
        assertEquals(6,saved.files.size());
        for(String file:java.util.List.of("main.cpp","palette.hpp","aperture.comp"))
            assertEquals(sample(file),saved.files.get(file));
        try(var input=a.getAssets().open("libraries/earcut.json")){
            var manifest=SourceLibrary.parse(Project.text(input.readAllBytes()));
            assertEquals(manifest.manifest(),saved.files.get(manifest.receipt()));
            for(var file:manifest.files())assertEquals(file.sha256(),Protocol.hash(saved.files.get(file.path("earcut"))));
        }
    }
    static void apertureTargets(StudioActivity a,Project saved)throws Exception{
        verifyAperture(a,saved);
        targets(a,saved,"aperture-targets.txt","Earcut 2.2.4 + Vulkan compute",ElfEntry.Entry.WINDOW);
    }
    private static void targets(StudioActivity a,Project saved,String filename,String label)throws Exception{
        targets(a,saved,filename,label,ElfEntry.Entry.CONSOLE);
    }
    private static void targets(StudioActivity a,Project saved,String filename,String label,ElfEntry.Entry entry)throws Exception{
        var x86=Path.of(a.getApplicationContext().getApplicationInfo().nativeLibraryDir);
        var arm=Files.createTempDirectory(a.getCacheDir().toPath(),"test-arm");
        linkRuntime(arm,"arm64-v8a");
        var runtimes=java.util.Map.of("x86_64",x86.toFile(),"arm64-v8a",arm.toFile());
        var report=new StringBuilder("LocalClang · Android API 35 · "+label+"\n");
        var compiler=new LocalClang(a,a.getFilesDir().toPath().resolve("dual-test"));
        var logs=new StringBuilder();
        java.util.Map<String,java.io.File> outputs;
        try{outputs=compiler.build(saved,logs::append,runtimes);}
        catch(Exception failure){throw new AssertionError(logs.toString(),failure);}
        for(String abi:new java.util.TreeSet<>(runtimes.keySet())){
            var file=outputs.get(abi);
            assertTrue(ElfEntry.read(file).contains(entry));
            byte[] bytes=Files.readAllBytes(file.toPath());
            int machine=bytes[18]&255;
            assertEquals(abi.equals("x86_64")?62:183,machine);
            assertEquals(2,bytes[4]);assertEquals(3,bytes[16]);
            var hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            report.append(abi+" ELF64 ET_DYN machine="+machine+" entry="+entry+" executed=false bytes="+bytes.length+
                " SHA-256="+java.util.HexFormat.of().formatHex(hash)+"\n");
        }
        if(entry==ElfEntry.Entry.WINDOW){
            assertEquals(2,compiler.compiledUnits());assertEquals(0,compiler.reusedUnits());
            assertTrue(logs.toString(),logs.toString().contains("shaderc · aperture.comp"));
            report.append("Stored project · network disabled · 2 compiled · 0 reused\n").append(logs);
            var media=HostMedia.evidence();
            for(String abi:outputs.keySet())Files.copy(outputs.get(abi).toPath(),media.resolve("aperture-"+abi+".so"),
                StandardCopyOption.REPLACE_EXISTING);
            Files.copy(a.getFilesDir().toPath().resolve("dual-test/vs_asset_1.bin"),media.resolve("aperture.spv"),
                StandardCopyOption.REPLACE_EXISTING);
        }
        var evidence=Files.createDirectories(Path.of(System.getProperty("studio.evidence")));
        Files.write(evidence.resolve(filename),report.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
