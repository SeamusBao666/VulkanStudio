package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.os.Build;
import android.provider.MediaStore;
import android.view.View;
import android.widget.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static dev.vklab.lab.StudioAiChecks.*;

/** Project page through the signed APK offer. Stop before any system installer or picker. */
final class ApkExportUiChecks {
    // Compare the two actual signed outputs without changing either APK or the editor resources.
    static void pair(StudioAiChecks test,Context ctx)throws Exception{
        check("dev.vklab.lab.drivers.lab30".equals(ctx.getPackageName())&&"x86_64".equals(Build.SUPPORTED_ABIS[0])
            &&Set.of("ranchu","goldfish").contains(Build.HARDWARE),"isolated emulator only");
        var first=ctx.getFileStreamPath("export-glb.apk");
        var second=ctx.getFileStreamPath("export-new.apk");
        var pm=ctx.getPackageManager();
        // The signed driver build is non-debuggable. Expose only the three verified
        // synthetic APKs to the AVD operator, never application state or signing data.
        var resolver=ctx.getContentResolver();
        for(String label:List.of("glb","new","legacy")){
            String name="export-"+label+".apk";
            var source=ctx.getFileStreamPath(name);
            var apk=pm.getPackageArchiveInfo(source.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES);
            check(apk!=null&&apk.packageName.matches("dev[.]example[.](app[0-9a-f]{10}|exportcheck[.](hello|legacy))")
                &&apk.signingInfo!=null,"expected signed UI fixture");
            var values=new ContentValues();
            String target="vf-test-"+UUID.randomUUID()+"-"+name;
            values.put(MediaStore.MediaColumns.DISPLAY_NAME,target);
            values.put(MediaStore.MediaColumns.MIME_TYPE,ApkExport.MIME);
            values.put(MediaStore.MediaColumns.IS_PENDING,1);
            var doc=Objects.requireNonNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values));
            try{
                new RunDocuments(resolver).save(source.getCanonicalFile().toPath(),doc);
                try(var input=resolver.openInputStream(doc)){
                    check(Arrays.equals(Files.readAllBytes(source.toPath()),input.readAllBytes()),"fixture changed");
                }
                values.clear();
                values.put(MediaStore.MediaColumns.IS_PENDING,0);
                check(resolver.update(doc,values,null,null)==1,"publish in AVD Downloads");
                test.checkpoint("AVD Download "+target);
            }catch(Exception|AssertionError e){resolver.delete(doc,null,null);throw e;}
        }
        var info=pm.getPackageArchiveInfo(first.getAbsolutePath(),0);
        var other=pm.getPackageArchiveInfo(second.getAbsolutePath(),0);
        check(info!=null&&other!=null&&!info.packageName.equals(other.packageName),"distinct exports");
        info.applicationInfo.sourceDir=info.applicationInfo.publicSourceDir=first.getAbsolutePath();
        var resources=pm.getResourcesForApplication(info.applicationInfo);
        var extra=Files.createTempDirectory(ctx.getCacheDir().toPath(),"manifest-pair");
        String xml="AndroidManifest.xml";
        try(var zip=new java.util.zip.ZipFile(second);var stream=zip.getInputStream(zip.getEntry(xml))){
            Files.copy(stream,extra.resolve(xml));
            try(var provider=android.content.res.loader.ResourcesProvider.loadFromDirectory(extra.toString(),null)){
                var loader=new android.content.res.loader.ResourcesLoader();
                loader.addProvider(provider);
                try{
                    resources.addLoaders(loader);
                    try(var raw=resources.getAssets().openXmlResourceParser(xml)){
                        int event;
                        do{event=raw.next();}while(event!=raw.START_TAG&&event!=raw.END_DOCUMENT);
                        check(event==raw.START_TAG&&other.packageName.equals(raw.getAttributeValue(null,"package")),
                            "name-only lookup must encounter the other export");
                        test.checkpoint("unscoped manifest "+other.packageName+" differs from "+info.packageName);
                    }
                    var text=new java.io.StringWriter();
                    var writer=android.util.Xml.newSerializer();
                    writer.setOutput(text);
                    writer.setPrefix("android","http://schemas.android.com/apk/res/android");
                    var permissions=ApkManifest.readManifest(ctx,resources,info,writer);
                    writer.endDocument();
                    var sample=Project.sample(ctx,"ondevice/glb","GLB");
                    var expectedPermissions=new HashSet<>(ApkManifest.from(sample).permissions);
                    if(sample.xr()||sample.vr())expectedPermissions.addAll(ApkManifest.OPENXR);
                    check(text.toString().contains(info.packageName)&&!text.toString().contains(other.packageName)
                        &&permissions.equals(expectedPermissions),
                        "archive-specific preview or permissions");
                    test.checkpoint("target manifest and permission set verified against both signed exports");
                    info.packageName=other.packageName;
                    try{
                        ApkManifest.readManifest(ctx,resources,info,null);
                        throw new AssertionError("accepted a different package");
                    }catch(IOException expected){
                        check(ctx.getString(R.string.apk_manifest_identity).equals(expected.getMessage()),"wrong failure");
                    }
                }finally{
                    resources.removeLoaders(loader);
                    loader.clearProviders();
                }
            }
        }finally{
            Files.deleteIfExists(extra.resolve(xml));
            Files.deleteIfExists(extra);
        }
    }

    static void run(StudioAiChecks test,Context ctx)throws Exception{
        check("dev.vklab.lab.drivers.lab30".equals(ctx.getPackageName())&&"x86_64".equals(Build.SUPPORTED_ABIS[0])
            &&Set.of("ranchu","goldfish").contains(Build.HARDWARE)&&!new ChatGptAuth(ctx).signedIn()
            &&!ChatGptAuth.authorizing()&&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(ctx,v)),
            "signed-out, isolated emulator only");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor");
        var original=a.current().copy();
        try{
            check(!a.deviceActive()&&!a.operator.active()&&!((Assistant)field(a,"assistant")).connected(),"busy");
            var glb=((Examples)field(a,"examples")).firstCopy();
            check(glb.files.containsKey("assets/dawn.glb")&&glb.files.containsKey(ApkManifest.FILE),"default GLB copy");
            export(test,a,glb,"glb",null);
            String suffix=UUID.randomUUID().toString().substring(0,8);
            var hello=Project.sample(a,"ondevice/hello","Hello "+suffix);
            export(test,a,hello,"new","dev.example.exportcheck.hello");
            // Legacy project JSON, without editor mode, window settings or an object-store index.
            var legacy=Project.from(Protocol.obj("name","Legacy "+suffix,"files",Protocol.obj(
                Project.ENTRY,"#include <stdio.h>\nint main(){puts(\"legacy export OK\");return 0;}",
                ApkManifest.FILE,"{\"application\":{\"metaData\":{\"demo.legacy\":true}}}")));
            export(test,a,legacy.renamed(legacy.name+" copy"),"legacy","dev.example.exportcheck.legacy");
        }finally{
            test.runOnMainSync(()->{a.apkExport.cancel();a.loadDraft(original);a.finish();});
        }
    }

    private static void export(StudioAiChecks test,StudioActivity a,Project p,String kind,String custom)throws Exception{
        String suffix=Protocol.hash(p.name).substring(0,10);
        var destination=a.getFileStreamPath("export-"+kind+".apk").toPath();
        check(!a.getFileStreamPath(p.key()).exists()&&!Files.exists(destination)
            &&!ApkExport.keys().containsAlias(ApkExport.PREFIX+"app-"+suffix),"requires fresh fixture");
        var ui=a.deviceUi();
        var panel=a.apkExport;
        test.runOnMainSync(()->a.loadDraft(p.copy()));
        test.awaitUi(()->a.foreground()&&a.hasWindowFocus()&&ui.tools.isShown(),"navigation");
        test.waitForUiFrame();
        test.tapView(ui.tools.getChildAt(0));
        var buttons=new ArrayList<View>();
        String label=a.getString(R.string.apk_export);
        test.awaitUi(()->{
            if(!ui.onPage(StudioUi.Page.PROJECTS))return false;
            buttons.clear();
            ui.root.findViewsWithText(buttons,label,View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            buttons.removeIf(v->!v.isClickable()||!label.contentEquals(v.getContentDescription())||
                    !v.isEnabled()||!v.getGlobalVisibleRect(new Rect()));
            return buttons.size()==1;
        },"project APK action");
        test.waitForUiFrame();
        test.tapView(buttons.get(0));
        test.awaitUi(()->panel.stage().equals("signing"),"APK signing form");
        test.waitForUiFrame();
        var dialog=(AlertDialog)field(panel,"signing");
        check(!CaptureChecks.protectedWindow(dialog.getWindow()),"ordinary signing options locked");
        var sign=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        test.awaitUi(()->sign.isEnabled()&&sign.hasWindowFocus()&&sign.isShown(),"signing button");
        String generated="dev.example.app"+suffix;
        var fields=new ArrayList<View>();
        test.runOnMainSync(()->dialog.getWindow().getDecorView().findViewsWithText(fields,generated,View.FIND_VIEWS_WITH_TEXT));
        check(fields.size()==1&&fields.get(0) instanceof EditText,"generated package field");
        var id=(EditText)fields.get(0);
        if(kind.equals("legacy")){
            test.runOnMainSync(()->id.setText("wrong-package"));
            test.tapView(sign);
            test.awaitUi(()->dialog.isShowing()&&sign.hasWindowFocus()&&id.getError()!=null,"invalid package feedback");
            check("wrong-package".contentEquals(id.getText())&&"signing".equals(panel.stage())
                &&!a.getFileStreamPath(p.key()).exists()&&!ApkExport.keys().containsAlias(ApkExport.PREFIX+"app-"+suffix),
                "invalid package changed project or signing state");
            test.checkpoint("rejected invalid package in the same form before save or signing");
        }
        if(custom!=null)test.runOnMainSync(()->{id.setText(custom);a.hideKeyboard();});
        String expected=custom==null?generated:custom;
        test.waitForUiFrame();
        test.checkpoint(kind+" sign "+expected);
        test.tapView(sign);
        test.awaitUi(()->!dialog.isShowing(),"accepted package");
        test.awaitUi(()->!panel.building(),"signed APK");
        test.waitForUiFrame();
        if(!panel.stage().equals("ready")){
            var root=test.getUiAutomation().getRootInActiveWindow();
            if(root!=null)for(var node:root.findAccessibilityNodeInfosByViewId("android:id/message"))
                test.checkpoint(kind+" error "+node.getText());
            throw new AssertionError("APK offer absent for "+kind);
        }
        var pending=(File)field(panel,"pending");
        var pkg=a.getPackageManager().getPackageArchiveInfo(pending.getAbsolutePath(),
            PackageManager.GET_SIGNING_CERTIFICATES|PackageManager.GET_META_DATA);
        check(pkg!=null&&expected.equals(pkg.packageName)&&pkg.signingInfo!=null
            &&pkg.signingInfo.getApkContentsSigners().length==1,"signed output identity");
        if(kind.equals("legacy"))check(pkg.applicationInfo.metaData.getBoolean("demo.legacy"),"old metadata missing");
        var saved=Project.load(a,p.key());
        check(saved!=null&&p.sameContents(saved)&&a.unchanged(p),"source or metadata changed");
        Files.copy(pending.toPath(),destination);
        test.checkpoint(kind+" ready "+pkg.packageName+" "+destination.getFileName()+" "+Files.size(destination));
        var ready=(AlertDialog)field(panel,"progress");
        test.awaitUi(()->ready.isShowing()&&ready.getWindow().getDecorView().hasWindowFocus(),"offer visible");
        test.tapView(ready.getButton(AlertDialog.BUTTON_NEGATIVE));
        test.awaitUi(()->panel.stage().equals("idle")&&a.hasWindowFocus(),"close offer");
    }
}
