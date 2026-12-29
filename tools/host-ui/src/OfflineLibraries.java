package dev.vklab.lab;

import android.app.*;
import android.content.Intent;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.util.function.BooleanSupplier;
import org.robolectric.android.controller.ActivityController;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import javax.crypto.KeyGenerator;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Separate fresh sandbox, no provider, login or web reads. Never load a project DSO into the host. */
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@RunWith(org.robolectric.RobolectricTestRunner.class) @Config(sdk=36,qualifiers="zh-rCN-w411dp-h915dp")
public class OfflineLibraries {
    private StudioActivity a;
    private ActivityController<StudioActivity> controller;

    @Before public void setup(){
        System.setProperty("robolectric.createActivityContexts","true");
        ProjectStorage.init(org.robolectric.RuntimeEnvironment.getApplication());
        controller=Robolectric.buildActivity(StudioActivity.class).setup();
        a=controller.get();
        a.webClient=()->{throw new AssertionError("Local library import or build tried a public read");};
    }
    @After public void close(){
        ReflectionHelpers.setStaticField(BuildCache.class,"indexKey",null);
        if(controller!=null)controller.pause().stop().destroy();
    }

    private Project reimport(String input,boolean aperture)throws Exception{
        Assume.assumeNotNull(input,System.getProperty("studio.ndk.bin"));
        a.loadDraft(new Project("Empty","cpp",Map.of("main.cpp","int main(){}")));
        HostBuild.configure(a);
        byte[] zip=Files.readAllBytes(Path.of(input));
        var original=Project.read(zip);
        if(aperture)HostBuild.verifyAperture(a,original);else HostBuild.verifyLibrary(a,original);
        var uri=ShareProvider.create(a,aperture?"Aperture-offline.zip":"LibraryProbe-offline.zip",zip);
        a.projects();
        a.pick();
        var picker=shadowOf(a).getNextStartedActivityForResult();
        assertEquals(Intent.ACTION_OPEN_DOCUMENT,picker.intent.getAction());
        a.onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(uri));
        AlertDialog review=null;
        for(int i=0;i<1000&&review==null;i++){
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30));
            review=ReflectionHelpers.getField(a,"importDialog");
            if(review==null)Thread.sleep(8);
        }
        assertNotNull(review);
        assertEquals(a.getString(R.string.ui_load_only),review.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        assertTrue(review.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30));
        var restored=a.current().copy();
        assertFalse(a.operator.active());
        assertTrue(original.sameContents(restored));
        // A fresh test-only key exercises actual signed index reads without AndroidKeyStore or user keys.
        var key=KeyGenerator.getInstance("HmacSHA256").generateKey();
        ReflectionHelpers.setStaticField(BuildCache.class,"indexKey",key);
        return restored;
    }
    @Test public void reimportAndCompileCold()throws Exception{
        verifyCold(a,reimport(System.getProperty("studio.offlineProject"),false));
    }
    @Test public void apertureReimportAndCompileCold()throws Exception{
        var saved=reimport(System.getProperty("studio.researchProject"),true);
        for(String abi:List.of("arm64-v8a","x86_64"))
            assertFalse(Files.exists(a.getCacheDir().toPath().resolve("build-"+Protocol.hash(saved.name)+"-"+abi)));
        HostBuild.apertureTargets(a,saved);
        assertTrue(saved.sameContents(a.current()));
        var without=saved.copy();
        assertNotNull(without.files.remove("include/earcut/earcut.hpp"));
        var compiler=new LocalClang(a,a.getFilesDir().toPath().resolve("no-earcut"));
        var log=new StringBuilder();
        assertThrows(IOException.class,()->compiler.build(without,log::append));
        assertTrue(log.toString(),log.toString().contains("earcut/earcut.hpp")&&log.toString().contains("not found"));
        System.out.println("PASS Aperture · ACTION_OPEN_DOCUMENT · cold dual ELF · no AI or web · missing Earcut header failed");
    }
    @Test public void localArchiveValidation()throws Exception{LibraryChecks.archives();}

    private static void idle(){shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24));}
    private static void await(BooleanSupplier ready)throws Exception{
        for(int i=0;i<1500&&!ready.getAsBoolean();i++){idle();Thread.sleep(6);}
        assertTrue("No library prompt · "+org.robolectric.shadows.ShadowToast.getTextOfLatestToast(),ready.getAsBoolean());
    }
    private static TextView named(View v,String name){
        if(v instanceof TextView text&&name.contentEquals(text.getText()))return text;
        if(v instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++){
            var label=named(g.getChildAt(i),name);if(label!=null)return label;
        }
        return null;
    }
    private AlertDialog prompt(){return ReflectionHelpers.getField(a.libraries,"dialog");}
    private void choose(int item){
        a.projects();idle();
        var view=named(a.getWindow().getDecorView(),a.getString(R.string.lib_button));
        assertNotNull(view);assertTrue(view.performClick());idle();
        LibraryChecks.choose(prompt(),a.getString(item));idle();
    }
    private boolean button(int res){
        return prompt()!=null&&prompt().getButton(AlertDialog.BUTTON_POSITIVE)!=null&&
            a.getString(res).contentEquals(prompt().getButton(AlertDialog.BUTTON_POSITIVE).getText());
    }
    private void accept(){
        assertTrue(prompt().getButton(AlertDialog.BUTTON_POSITIVE).performClick());idle();
    }
    private void select(byte[] bytes)throws Exception{
        choose(R.string.lib_local);
        assertTrue(button(R.string.lib_pick));accept();
        var picker=shadowOf(a).getNextStartedActivityForResult();
        assertEquals(Intent.ACTION_OPEN_DOCUMENT,picker.intent.getAction());
        assertTrue(picker.intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY,false));
        assertEquals(0,picker.intent.getFlags()&Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        assertTrue(picker.intent.hasCategory(Intent.CATEGORY_OPENABLE));
        var uri=ShareProvider.create(a,"source.zip",bytes);
        controller.pause();
        a.onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(uri));
        assertNull(prompt());
        controller.resume();idle();
    }
    private static void fields(View v,List<EditText> inputs){
        if(v instanceof EditText input)inputs.add(input);
        if(v instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++)fields(g.getChildAt(i),inputs);
    }

    @Test public void bareZipNoUrlAndRemove()throws Exception{
        a.loadDraft(new Project("Test","cpp",Map.of("main.cpp","int main(){}")).check());
        var before=a.current().copy();
        select(LibraryChecks.bare());
        await(()->button(R.string.lib_review));
        var inputs=new ArrayList<EditText>();fields(prompt().getWindow().getDecorView(),inputs);
        assertEquals(3,inputs.size());
        inputs.get(0).setText("mathsum");inputs.get(1).setText("1.0");inputs.get(2).setText("Test");
        accept();
        await(()->button(R.string.lib_add));
        assertTrue(a.unchanged(before));accept();
        var imported=a.current().copy();
        assertTrue(imported.files.containsKey("third_party/mathsum/src/sum.c"));
        assertFalse(imported.files.get("third_party/mathsum/library.json").contains("https://"));
        assertTrue(before.sameContents(Project.load(a,"before.json")));
        choose(R.string.lib_remove);LibraryChecks.choose(prompt(),"mathsum");idle();
        assertTrue(a.unchanged(imported));
        prompt().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();idle();
        assertTrue(a.unchanged(imported));
        choose(R.string.lib_remove);LibraryChecks.choose(prompt(),"mathsum");idle();
        assertTrue(button(R.string.lib_remove));accept();
        assertTrue(a.unchanged(before));
        assertTrue(imported.sameContents(Project.load(a,"before.json")));
        select(new byte[]{1,2,3});await(()->prompt()==null);
        assertTrue(a.unchanged(before));
    }

    @Test public void localOfficialLibrariesFromProjectScreen()throws Exception{
        String local=System.getProperty("studio.localLibraries");
        Assume.assumeNotNull(local,System.getProperty("studio.ndk.bin"));
        var dir=Path.of(local);
        a.loadDraft(Project.read(Files.readAllBytes(dir.resolve("LibraryProbe-starter.zip"))));
        var report=new StringBuilder("Fresh editor · no provider · public reads forbidden\n");
        for(String file:List.of("earcut-2.2.4.zip","tinyxml2-11.0.0.zip")){
            var base=a.current().copy();
            byte[] raw=Files.readAllBytes(dir.resolve(file));
            select(raw);
            await(()->button(R.string.lib_add));
            assertTrue(a.unchanged(base));
            assertFalse(a.operator.active());
            accept();
            assertTrue(base.sameContents(Project.load(a,"before.json")));
            report.append("ACTION_OPEN_DOCUMENT · LOCAL_ONLY · ").append(file).append(" SHA-256 ")
                .append(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))).append('\n');
        }
        var result=a.current().copy();
        HostBuild.verifyLibrary(a,result);
        assertTrue(result.sameContents(Project.read(Files.readAllBytes(dir.resolve("LibraryProbe-offline.zip")))));
        LibraryChecks.roundTrip(a,result);
        var restored=Project.read(result.archive());
        report.append("Local ZIP pair matches network import · 9 files including two receipts and licenses · saved and reimported\n");
        HostBuild.configure(a);
        var root=a.getFilesDir().toPath().resolve("local-check");
        Path cache=a.getCacheDir().toPath().resolve("build-"+Protocol.hash(restored.name)+"-"+LocalClang.targetAbi());
        assertFalse(Files.exists(cache));
        var compiler=new LocalClang(a,root);
        var elf=compiler.build(restored,report::append);
        assertEquals(3,compiler.compiledUnits());assertEquals(0,compiler.reusedUnits());
        assertTrue(ElfEntry.read(elf).contains(ElfEntry.Entry.CONSOLE));
        var evidence=Path.of(System.getProperty("studio.evidence"));
        objects(root,evidence.resolve("local-objects"));
        var arm=Files.createTempDirectory(a.getCacheDir().toPath(),"arm64-runtime");
        HostBuild.linkRuntime(arm,"arm64-v8a");
        var armFile=compiler.build(restored,report::append,Map.of("arm64-v8a",arm.toFile())).get("arm64-v8a");
        assertEquals(3,compiler.compiledUnits());assertEquals(0,compiler.reusedUnits());
        assertTrue(ElfEntry.read(armFile).contains(ElfEntry.Entry.CONSOLE));
        assertEquals(183,Files.readAllBytes(armFile.toPath())[18]&255);
        objects(root,evidence.resolve("local-arm64-objects"));
        Files.write(evidence.resolve("local-compile.txt"),report.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        System.out.print(report);
    }

    @Test public void offlineApkExport()throws Exception{
        String apk=System.getProperty("studio.exportApk"),input=System.getProperty("studio.offlineProject");
        Assume.assumeNotNull(apk,input,System.getProperty("studio.ndk.bin"));
        HostExport.verify(a,Project.read(Files.readAllBytes(Path.of(input))),Path.of(apk));
    }

    // Save fixed fixture bitcode only. Never run an arbitrary project on the build host.
    private static void objects(Path root,Path out)throws IOException{
        Files.createDirectories(out);
        for(String file:List.of("lifecycle.o","unit-1.o","unit-2.o","unit-3.o"))
            Files.copy(root.resolve(file),out.resolve(file),StandardCopyOption.REPLACE_EXISTING);
    }
    private static void verifyCold(StudioActivity a,Project project)throws Exception{
        var copy=project.copy();
        assertNotNull(copy.files.remove("third_party/tinyxml2/src/tinyxml2.cpp"));
        Path root=a.getFilesDir().toPath().resolve("offline-compile");
        var compiler=new LocalClang(a,root);
        var log=new StringBuilder();
        var error=assertThrows(IOException.class,()->compiler.build(copy,log::append));
        assertTrue(log.toString(),error.getMessage().contains("LLD")&&log.toString().contains("undefined symbol: tinyxml2::"));
        var summary=new StringBuilder("Fresh offline VicoFun sandbox · no model provider or account\n");
        summary.append("Negative control without tinyxml2.cpp · ").append(log.toString().lines()
            .filter(line->line.contains("undefined symbol: tinyxml2::")).findFirst().orElseThrow()).append('\n');
        // Move every cache entry aside for this disposable project, including any units from the failed link.
        Path cache=a.getCacheDir().toPath().resolve("build-"+Protocol.hash(project.name)+"-"+LocalClang.targetAbi());
        if(Files.exists(cache))Files.move(cache,cache.resolveSibling("previous-failed-test"));
        assertFalse(Files.exists(cache));
        log.setLength(0);
        try{
            var elf=compiler.build(project,log::append);
            assertTrue(ElfEntry.read(elf).contains(ElfEntry.Entry.CONSOLE));
            assertFalse(compiler.reused());assertEquals(3,compiler.compiledUnits());assertEquals(0,compiler.reusedUnits());
            summary.append("Reimport via ACTION_OPEN_DOCUMENT · cache empty · x86_64 cold 3 compiled 0 reused\n");
            summary.append(log);
            var out=Path.of(System.getProperty("studio.evidence"),"library-objects");
            objects(root,out);
            compiler.build(project,log::append);
            assertTrue(compiler.reused());
            var edited=project.copy();
            edited.files.compute("include/earcut/earcut.hpp",(name,value)->value+"\n// local revision\n");
            compiler.build(edited,log::append);
            assertFalse(compiler.reused());assertEquals(1,compiler.compiledUnits());assertEquals(2,compiler.reusedUnits());
            summary.append("Warm hit · earcut header edit rebuilt 1 unit, reused 2 · no network\n");
            Files.write(out.getParent().resolve("offline-compile.txt"),summary.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            System.out.print(summary);
        }catch(Exception|AssertionError failure){throw new AssertionError(log.toString(),failure);}
    }
}
