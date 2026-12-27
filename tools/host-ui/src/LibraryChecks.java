package dev.vklab.lab;

import android.app.AlertDialog;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import static org.junit.Assert.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

final class LibraryChecks {
    private static final Map<String,String> FIXTURE=Map.of("sum.h","int sum(int,int);\n","sum.c",
        "#include \"sum.h\"\nint sum(int a,int b){return a+b;}\n","LICENSE","Test fixture only\n");
    static String manifest()throws Exception{
        var entries=new JSONArray();
        for(String file:List.of("sum.h","sum.c","LICENSE")){
            String target=file.equals("LICENSE")?"LICENSE.txt":(file.endsWith(".h")?"include/":"src/")+file;
            entries.put(obj("from",file,"to",target,"sha256",Protocol.hash(FIXTURE.get(file))));
        }
        return obj("name","mathsum","version","1.0","license","Test",
            "baseUrl","https://fixture.vulkan.org/v1/","files",entries,"requires",obj()).toString().replace("\\/","/");
    }
    static void intercept(StudioActivity a,List<String> reads,boolean corrupt){
        a.webClient=PublicReads.offline(chain->{
            var url=chain.request().url();
            assertEquals("fixture.vulkan.org",url.host());
            reads.add(url.toString());
            String data=FIXTURE.get(url.pathSegments().get(1));
            if(corrupt&&reads.size()==2)data+="corrupt";
            return PublicReads.response(chain.request(),data,"text/plain");
        });
    }
    static void choose(AlertDialog dialog,String label){
        var list=dialog.getListView();assertNotNull(list);
        for(int i=0;i<list.getCount();i++){
            if(list.getItemAtPosition(i).toString().startsWith(label)){
                assertTrue(list.performItemClick(null,i,i));
                return;
            }
        }
        fail("No preset or paste option: "+label);
    }
    static byte[] zipped(Map<String,String> files)throws IOException{
        var out=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(out)){
            for(var e:files.entrySet())Project.write(zip,e.getKey(),e.getValue().getBytes(UTF_8));
        }
        return out.toByteArray();
    }
    static byte[] bare()throws IOException{return zipped(FIXTURE);}
    static void archives()throws Exception{
        var archive=LibraryArchive.read(new ByteArrayInputStream(bare()));
        assertNull(archive.declared());
        var spec=archive.describe("mathsum","1.0","Test");
        assertEquals("",spec.baseUrl());assertFalse(spec.manifest().contains("https://"));
        assertThrows(IOException.class,()->SourceLibrary.parse(spec.manifest()));
        var base=new Project("a","cpp",Map.of("main.cpp","int main(){}")).check();
        var added=spec.assemble(base,item->archive.entries().get(item.from()));
        assertEquals(FIXTURE.get("sum.h"),added.files.get("include/mathsum/sum.h"));
        assertTrue(spec.without(added).sameContents(base));
        assertThrows(IOException.class,()->spec.assemble(added,item->{throw new AssertionError("read before collision check");}));
        var dirty=added.copy();
        dirty.files.put("third_party/mathsum/src/sum.c","// local edit");
        assertThrows(IOException.class,()->spec.without(dirty));
        var child=SourceLibrary.receipt(new JSONObject(spec.manifest()).put("name","child").put("requires",obj("mathsum","1.0")).toString());
        var dependent=child.assemble(added,item->archive.entries().get(item.from()));
        assertThrows(IOException.class,()->spec.without(dependent));
        assertTrue(child.without(dependent).sameContents(added));

        var poisoned=new LinkedHashMap<>(FIXTURE);
        poisoned.put("library.json",manifest());poisoned.put("sum.c","different");
        var changed=LibraryArchive.read(new ByteArrayInputStream(zipped(poisoned)));
        assertTrue(assertThrows(IOException.class,()->changed.declared().assemble(base,
            item->changed.entries().get(item.from()))).getMessage().contains("hash_mismatch"));
        poisoned.put("install.sh","exit 0");
        var symlink=bare();
        var central=java.nio.ByteBuffer.wrap(symlink).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int directory=central.getInt(Project.zipEnd(central)+ZipInputStream.ENDOFF);
        central.putInt(directory+ZipInputStream.CENATX,0120777<<16);
        assertEquals("zip_link",assertThrows(IOException.class,()->LibraryArchive.read(new ByteArrayInputStream(symlink))).getMessage());
        var mismatch=bare();
        mismatch[directory+ZipInputStream.CENHDR]^=2;
        var excessive=new LinkedHashMap<String,String>();
        for(int i=0;i<33;i++)excessive.put("a"+i+".h","a");
        var directories=new LinkedHashMap<>(FIXTURE);
        for(int i=0;i<64;i++)directories.put("dir"+i+"/","");
        assertEquals(FIXTURE.size(),LibraryArchive.read(new ByteArrayInputStream(zipped(directories))).entries().size());
        directories.put("one_more/","");
        var huge=new LinkedHashMap<String,String>();
        for(int i=0;i<5;i++)huge.put("a"+i+".h","x".repeat(SourceLibrary.FILE_LIMIT));
        for(byte[] bad:List.of(new byte[]{1,2,3},Arrays.copyOf(bare(),bare().length-12),mismatch,zipped(poisoned),
            zipped(directories),zipped(excessive),zipped(huge),zipped(Map.of("b.h",".".repeat(SourceLibrary.FILE_LIMIT+1))),
            zipped(Map.of("a.h","1","A.h","2")),zipped(Map.of("../e.h","x")),zipped(Map.of("a\\b.c","x")),
            zipped(Map.of("/private.h","x")),zipped(Map.of("src/E/../c.h","x")),
            new byte[LibraryArchive.PACKED_LIMIT+1]))
            assertThrows(IOException.class,()->LibraryArchive.read(new ByteArrayInputStream(bad)));
        for(String bad:List.of("a.zip","build.sh","CMakeLists.txt","x.so","x.a","x.obj")){
            var typed=LibraryArchive.read(new ByteArrayInputStream(zipped(Map.of("LICENSE","X",bad,"data"))));
            assertThrows(IOException.class,()->typed.describe("test","1","Test"));
        }
        for(String data:List.of("\0","#!command","\u007fELF","PK\003\004","%PDF","version https://git-lfs.github.com/spec/v1")){
            var typed=LibraryArchive.read(new ByteArrayInputStream(zipped(Map.of("LICENSE","X","x.h",data))));
            assertThrows(IOException.class,()->typed.describe("test","1","Test").assemble(base,item->typed.entries().get(item.from())));
        }
        assertEquals(1,base.files.size());
    }

    static void validation(StudioActivity a)throws Exception{
        var text=manifest();
        var parsed=SourceLibrary.parse(text);
        assertEquals("include/mathsum/sum.h",parsed.files().get(0).path(parsed.name()));
        var base=new Project("base","cpp",Map.of("main.cpp","int main(){}")).check();
        parsed.checkTarget(base);
        var altered=base.copy();
        altered.files.put("include/MathSum/old.h","// mine");
        assertThrows(IOException.class,()->parsed.checkTarget(altered));
        for(var bad:List.of("{}",text+"{}",text.replaceFirst("[{]","{\"name\":\"other\","),
                text.replace("sum.h","../escape.h"),text.replace("include/sum.h","/absolute.h"),
                text.replace("include/sum.h","include/a%2fb.h"),text.replace("include/sum.h","include/studio_input.hpp"),
                text.replace("sum.h","sum.so"),text.replace("sum.c","sum.a"),text.replace("sum.c","CMakeLists.txt"),
                text.replace("sum.c","setup.sh"),text.replace("sum.c","file.zip"),text.replace("sum.c","sum.java"),
                text.replace("src/sum.c","include/sum.h"),text.replace("LICENSE.txt","notice.txt"),
                text.replace("https://","https://user:pass@"),text.replace("https://","http://"),
                text.replace("fixture.vulkan.org","localhost"),text.replace("fixture.vulkan.org","169.254.169.254"),
                text.replace("fixture.vulkan.org/v1","raw.githubusercontent.com/test/repo/main"),
                text.replace("1.0","latest"),text.replace("sha256","checksum"),text.replace("requires","install"),
                text.replace("1.0","^1"),text.replace("1.0","1\nx"),text.replace("sum.h","sum.hpp\0"),
                text.replace("1.0","x".repeat(33000))))
            assertThrows(bad.substring(0,Math.min(64,bad.length())),IOException.class,()->SourceLibrary.parse(bad));
        for(var path:List.of("lib.a","tmp/libtest.so","third_party/mathsum/run.sh","third_party/mathsum/extra.json",
                "../lib/LICENSE.txt","third_party/mathsum/../test.cc","lib.cmake","tool.exe"))assertFalse(path,Project.deviceFileName(path));
        var raw=new JSONObject(text).put("requires",obj("other","2.0"));
        var dep=SourceLibrary.parse(raw.toString());
        assertThrows(IOException.class,()->dep.checkTarget(base));
        var catalog=a.getAssets().list("libraries");
        assertTrue(Arrays.asList(catalog).containsAll(List.of("earcut.json","tinyxml2.json")));
        for(String path:catalog)try(var in=a.getAssets().open("libraries/"+path)){
            var preset=SourceLibrary.parse(Project.text(in.readAllBytes()));
            assertEquals(preset.name()+".json",path);
            assertTrue(preset.baseUrl().matches("https://raw[.]githubusercontent[.]com/[^/]+/[^/]+/[0-9a-f]{40}/"));
        }
    }

    static void roundTrip(StudioActivity a,Project project)throws Exception{
        project.check();
        var before=project.copy();
        assertTrue(project.sameContents(Project.read(project.archive())));
        var document=new ByteArrayOutputStream();
        project.writeDocument(document);
        assertTrue(project.sameContents(Project.read(document.toByteArray())));
        assertTrue(project.sameContents(project.codeOnly()));
        project.save(a);
        assertTrue(before.sameContents(Project.load(a,project.key())));
        var notices=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(notices)){ApkExport.writeLibraryLicenses(zip,project);}
        var found=new HashSet<String>();
        try(var input=new ZipInputStream(new ByteArrayInputStream(notices.toByteArray()))){
            for(ZipEntry entry;(entry=input.getNextEntry())!=null;){
                assertTrue(entry.getName().startsWith("assets/licenses/third_party/"));
                String path=entry.getName().substring("assets/licenses/".length());
                assertTrue(Project.libraryNotice(path));
                assertEquals(project.files.get(path),Project.text(input.readAllBytes()));
                found.add(path);
            }
        }
        assertEquals(new HashSet<>(project.files.keySet().stream().filter(Project::libraryNotice).toList()),found);
        assertFalse(found.isEmpty());
    }
    static Project sample()throws Exception{
        var root=Path.of(System.getProperty("studio.librarySample"));
        return new Project("LibraryProbe","cpp",Map.of(
            "main.cpp",new String(Files.readAllBytes(root.resolve("main.cpp")),UTF_8),"area.c",new String(Files.readAllBytes(root.resolve("area.c")),UTF_8))).check();
    }
    static void verifyExport(StudioActivity a,Project both)throws Exception{
        roundTrip(a,both);
        var evidence=Files.createDirectories(Path.of(System.getProperty("studio.evidence")));
        var initial=sample();
        var starter=initial.archive();
        var full=both.archive();
        assertTrue(initial.sameContents(Project.read(starter)));
        var restored=Project.read(full);
        assertTrue(both.sameContents(restored));
        HostBuild.libraryTargets(a,restored);
        Files.write(evidence.resolve("LibraryProbe-starter.zip"),starter);
        Files.write(evidence.resolve("LibraryProbe-offline.zip"),full);
    }
}
