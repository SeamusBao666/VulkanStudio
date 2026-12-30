package dev.vklab.lab;

import android.content.*;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.provider.MediaStore;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.ZipFile;

/** Run on the builder AVD. Install the results on a separate device without Studio. */
final class ApkChecks {
    static void run(Context context,boolean xr)throws Exception{
        manifestRoundTrip();
        if(!xr)delayedService(context);
        String alias="test-"+UUID.randomUUID();
        ApkExport.createKey(alias);
        try{
            if(xr){
                export(context,Project.sample(context,"ondevice/glb","Dawn"),"dawn.manifest",1,alias,null,
                        ApkExport.ABIS);
                export(context,Project.sample(context,"ondevice/openxr","Orbit"),"orbit.dual",1,alias,"exit.png",
                        ApkExport.ABIS);
                var source="""
                    #include <studio_vr.hpp>
                    #include <studio_permissions.hpp>
                    #include <studio_spatial.hpp>
                    #include <android/native_window.h>
                    #include <unistd.h>
                    extern "C" void studio_vr_enter(const StudioVrContext*) {}
                    extern "C" int studio_main(ANativeWindow*) {
                        using namespace studio;
                        (void)spatial_context();
                        if(check_permission(permission::pico_hand_tracking)!=ENOTSUP ||
                           check_permission(permission::android_hand_tracking)!=ENOTSUP ||
                           check_permission(permission::camera)!=EACCES ||
                           check_permission(permission::microphone)!=EACCES) return 3;
                        while(true) usleep(50000);
                    }
                    """;
                export(context,new Project("Manifest","cpp",Map.of("main.cpp",source,ApkManifest.FILE,EXTRA)),
                        "manifest.probe",1,alias,null,List.of(LocalClang.targetAbi()));
            }else{
                for(int version=1;version<=2;version++){
                    String source="""
                        #include <cstdio>
                        #include <studio_assets.hpp>
                        int main(){
                            auto file=fopen("output/test.bin","wb");
                            if(!file || fputc(studio::data_bin[70000],file)!=93 || fclose(file)) return 3;
                            file=fopen("output/test.bin","rb");
                            if(!file || fgetc(file)!=93 || fclose(file)) return 4;
                            printf("Offline APK v%d asset=93 file=93\\n",VERSION);
                            return 0;
                        }
                        """.replace("VERSION",String.valueOf(version));
                    byte[] data=new byte[70001];
                    data[70000]=93;
                    export(context,new Project("Blank","cpp",Map.of("main.cpp",source,
                            "data.bin",Base64.getEncoder().encodeToString(data))),"blank",version,alias,null,
                            List.of(LocalClang.targetAbi()));
                }
                export(context,new Project("Guard","cpp",Map.of("main.cpp","int main(){return 0;}",ApkManifest.FILE,
                        "{\"application\":{\"permission\":\"dev.example.CALLER\"},\"activity\":{\"permission\":\"dev.example.START\"},\"vrActivity\":{\"permission\":\"unused.scope\"},\"spatialActivity\":{\"metaData\":{\"unused.scope\":true}}}")),
                        "manifest.guard",1,alias,null,List.of(LocalClang.targetAbi()));
                exportCache(context,alias);
                var cube=Project.sample(context,"ondevice/cube","Cube");
                export(context,cube,"cube",1,alias,null,List.of("arm64-v8a"));
                export(context,cube,"cube",2,alias,null,ApkExport.ABIS);
            }
        }finally{ApkExport.keys().deleteEntry(ApkExport.PREFIX+alias);}
    }

    // Runs on a phone without opening a studio project, installing an export or writing shared storage.
    static String permissions(Context ctx)throws Exception{
        String alias="test-"+UUID.randomUUID();
        ApkExport.createKey(alias);
        var report=new StringBuilder();
        try{
            var p=new Project("Permissions","cpp",Map.of("main.cpp","int main(){return 0;}"));
            for(int i=0;i<3;i++){
                if(i==1)p.files.put(ApkManifest.FILE,"{\"permissions\":[\"android.permission.CAMERA\",\"dev.example.permission.PROBE\"]}");
                if(i==2)p.files.put("main.cpp","#include <studio_vr.hpp>\nextern \"C\" void studio_vr_enter(const StudioVrContext*){}\nint main(){return 0;}");
                var dir=ApkExport.createWork(ctx.getCacheDir());
                try{
                    var options=new ApkExport.Options("dev.example.permissions","离线权限","1",i+1,null,alias,List.of(LocalClang.targetAbi()));
                    var apk=new ApkExport(ctx,dir).build(p,options,line->{});
                    var info=ctx.getPackageManager().getPackageArchiveInfo(apk.getPath(),PackageManager.GET_PERMISSIONS);
                    report.append(i).append(" PM=").append(Arrays.toString(info.requestedPermissions)).append('\n');
                    checkManifest(ctx,apk.getPath(),p);
                    if(i<2){
                        var mismatch=new ApkManifest();
                        String camera="android.permission.CAMERA";
                        if(i==0)mismatch.permissions.add(camera);
                        try{
                            mismatch.verify(ctx,apk,info,new ApkManifest.Runtime());
                            throw new AssertionError("accepted permission mismatch");
                        }catch(IOException e){
                            int error=i==0?R.string.manifest_permission_missing:R.string.manifest_permission_extra;
                            if(!e.getMessage().contains(ctx.getString(error,camera)))throw e;
                        }
                    }
                }finally{RunFiles.erase(dir);}
            }
            return report.toString();
        }finally{ApkExport.keys().deleteEntry(ApkExport.PREFIX+alias);}
    }

    private static void exportCache(Context ctx,String alias)throws Exception{
        var project=new Project("Cache "+UUID.randomUUID().toString().substring(0,8),"cpp",Map.of(
                "main.cpp","int answer(); int main(){return answer();}","other.cpp","int answer(){return 0;}"));
        for(int i=0;i<4;i++){
            if(i==1)project.files.put(ApkManifest.FILE,"{\"application\":{\"metaData\":{\"probe.repacked\":true}}}");
            if(i==2)project.files.put("other.cpp","int answer(){return 2;}");
            var dir=ApkExport.createWork(ctx.getCacheDir());
            try{
                var exporter=new ApkExport(ctx,dir);
                exporter.forceRebuild(i==3);
                var log=new StringBuilder();
                var options=new ApkExport.Options("dev.example.incremental","Repack","1",i+1,null,alias,ApkExport.ABIS);
                var apk=exporter.build(project,options,log::append);
                String output=log.toString(),manifest=ApkManifest.preview(ctx,apk);
                int expected=i==1?0:i==2?2:4;
                int invocations=output.split("Clang (?:main|other)[.]cpp exit=0",-1).length-1;
                if(invocations!=expected||manifest.contains("probe.repacked")!=(i>0))
                    throw new AssertionError("export "+i+" · expected "+expected+" compiles\n"+output);
            }finally{RunFiles.erase(dir);}
        }
    }

    // Keep Android's real service connection, but reproduce the initial false result
    // seen on a Samsung cold start. Deliver the callback only after request() returns.
    private static void delayedService(Context context)throws Exception{
        var callbacks=new LinkedBlockingQueue<Runnable>();
        var host=new ContextWrapper(context){
            int releases;
            @Override public boolean bindService(Intent intent,int flags,Executor executor,ServiceConnection connection){
                if(!super.bindService(intent,flags,callbacks::add,connection))throw new AssertionError("bind");
                return false;
            }
            @Override public void unbindService(ServiceConnection connection){
                super.unbindService(connection);
                releases++;
            }
        };
        var binding=new NativeRunService.Binding();
        var connection=new ServiceConnection(){
            boolean connected;
            public void onServiceConnected(ComponentName name,IBinder service){
                connected=binding.requested()&&service.isBinderAlive()&&name.getClassName().equals(NativeRunService.Graphics.class.getName());
            }
            public void onServiceDisconnected(ComponentName name){}
        };
        try{
            binding.request(host,connection,UUID.randomUUID().toString(),false,true);
            if(!binding.requested())throw new AssertionError("dropped deferred bind");
            Runnable callback=callbacks.poll(15,TimeUnit.SECONDS);
            if(callback==null)throw new AssertionError("missing service callback");
            callback.run();
            if(!connection.connected)throw new AssertionError("not connected");
        }finally{binding.release(host);}
        binding.release(host);
        if(binding.requested()||host.releases!=1)throw new AssertionError("unbind");
    }
    static void export(Context ctx,Project project,String name,int code,String alias,String icon,
                               List<String> abis)throws Exception{
        Path root=ctx.getCacheDir().getCanonicalFile().toPath();
        Path temp=Files.createTempDirectory(root,"check-apk-");
        try{
            // Emulate devices where Android exposes the app cache through a directory alias.
            Path cache=Files.createDirectory(temp.resolve("cache"));
            Path alternate=Files.createSymbolicLink(temp.resolve("alias"),cache);
            Path work=ApkExport.createWork(alternate.toFile());
            var options=new ApkExport.Options("dev.example."+name,"离线 "+name,"1."+code,code,icon,alias,abis);
            var apk=new ApkExport(ctx,work).build(project,options,line->android.util.Log.i("ApkChecks",line));
            checkManifest(ctx,apk.getPath(),project);
            try(var zip=new ZipFile(apk)){
                for(String notice:List.of("LICENSE","NOTICE","TinyGLTF.txt")){
                    var entry=zip.getEntry("assets/licenses/"+notice);
                    if(entry==null)throw new AssertionError("Missing "+notice);
                    String source=notice.equals("NOTICE")?"VicoFun-standalone.txt":notice;
                    try(var actual=zip.getInputStream(entry);var expected=ctx.getAssets().open("licenses/"+source)){
                        if(!Arrays.equals(actual.readAllBytes(),expected.readAllBytes()))
                            throw new AssertionError("Incorrect exported "+notice);
                    }
                }
                if((zip.getEntry("assets/licenses/OpenXR.txt")!=null)!=project.xr())
                    throw new AssertionError("OpenXR notice must accompany the loader");
                try(var in=zip.getInputStream(zip.getEntry("assets/"+WindowSettings.ASSET))){
                    var settings=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    if(!WindowSettings.decode(settings).equals(project.window))throw new AssertionError("APK window settings");
                }
                for(String abi:ApkExport.ABIS){
                    String lib="lib/"+abi+"/";
                    boolean selected=abis.contains(abi);
                    for(String file:List.of("libstudio_user.so","libnative_runner.so","libopenxr_loader.so")){
                        var entry=zip.getEntry(lib+file);
                        boolean expected=selected&&(!file.contains("openxr")||project.xr());
                        if((entry!=null)!=expected)throw new AssertionError(lib+file);
                        if(expected)try(var in=zip.getInputStream(entry)){
                            byte[] elf=in.readNBytes(20);
                            if(elf[4]!=2||(elf[18]&255)!=(abi.equals("arm64-v8a")?183:62)||elf[19]!=0)
                                throw new AssertionError("Wrong ELF machine "+lib+file);
                        }
                    }
                }
                if(zip.stream().anyMatch(e->e.getName().matches(".*(clang|sdk.zip|main.cpp|libstudio.so|libspatial_pack_loader.so).*")))
                    throw new AssertionError("Unexpected APK contents");
            }
            var viaAlias=alternate.resolve(work.getFileName()).resolve(apk.getName());
            if(!Files.isSameFile(viaAlias,apk.toPath()))throw new AssertionError("alias");
            try{RunFiles.safe(viaAlias);throw new AssertionError("alias not rejected");}
            catch(IOException expected){}
            saveAndRead(ctx,apk.toPath());
            Files.move(apk.toPath(),root.resolve(apk.getName()),StandardCopyOption.REPLACE_EXISTING);
        }finally{RunFiles.erase(temp);}
    }
    private static final String EXTRA="""
        {
          "permissions":["android.permission.INTERNET","android.permission.CAMERA",
            "android.permission.RECORD_AUDIO","dev.example.permission.PROBE"],
          "application":{"metaData":{"demo.scope":"应用 & <tag> 🚀","demo.float":1.25,"demo.bool":true,"demo.number":-23}},
          "activity":{"metaData":{"demo.scope":"2d","demo.bool":"true","demo.number":"001"}},
          "vrActivity":{"metaData":{"demo.scope":"vr"}},
          "spatialActivity":{"metaData":{"demo.scope":"spatial"}}
        }
        """;
    private static void manifestRoundTrip()throws Exception{
        var config=ApkManifest.parse(EXTRA);
        var unused=new ApkManifest.Runtime();
        if(!config.omitted(unused).equals(List.of("vrActivity","spatialActivity")))throw new AssertionError("unused scopes");
        var launch=ElfEntry.launch(Set.of(ElfEntry.Entry.SPATIAL,ElfEntry.Entry.VR),true);
        if(!launch.spatial()||!launch.events()||launch.eventsOnly()||launch.window())throw new AssertionError("windowless Spatial + VR");
        if(!ApkManifest.parse(config.encode()).metadata.equals(config.metadata))throw new AssertionError("manifest types");
        var project=new Project("Portable","cpp",Map.of("main.cpp","int main(){}",ApkManifest.FILE,EXTRA));
        if(!Project.read(project.archive()).sameContents(project))throw new AssertionError("manifest project ZIP");
        for(String bad:List.of("{\"permissions\":[\"a\",\"a\"]}","{\"permissions\":[\"<xml>\"]}",
                "{\"application\":{\"metaData\":{\"bad\":null}}}","{\"activity\":{\"exported\":true}}",
                "{\"activity\":{\"metaData\":{\"same\":1,\"same\":2}}}","{\"activity\":{\"metaData\":{\"x\":2147483648}}}",
                "{\"application\":{\"permission\":\"\"}}","{\"spatialActivity\":{\"metaData\":{\"pvr.app.type\":\"x\"}}}")){
            try{ApkManifest.parse(bad);throw new AssertionError(bad);}
            catch(IOException expected){}
        }
    }
    private static void checkManifest(Context ctx,String file,Project project)throws Exception{
        var info=ctx.getPackageManager().getPackageArchiveInfo(file,
            PackageManager.GET_PERMISSIONS|PackageManager.GET_META_DATA|PackageManager.GET_ACTIVITIES|PackageManager.GET_CONFIGURATIONS);
        if(info==null)throw new AssertionError("APK parse");
        String xml=ApkManifest.preview(ctx,new java.io.File(file));
        if(!xml.contains(info.packageName)||!xml.contains("离线")||!xml.contains("ProgramActivity")||xml.contains(":spatial")||
                xml.contains("SpatialContainerActivity$Graphics")||xml.contains("NativeRunService$Spatial"))
            throw new AssertionError("preview and process layout");
        if(info.packageName.endsWith(".guard")&&(info.activities.length!=1||xml.contains("unused.scope")||
                xml.contains("XrRunActivity")||xml.contains("SpatialContainerActivity")||!xml.contains("dev.example.START")))
            throw new AssertionError("unused scope in preview");
        if(info.packageName.endsWith(".probe")&&(!xml.contains("demo.scope")||!xml.contains("SpatialContainerActivity")||
                !xml.contains("&amp;")||!xml.contains("android.permission.CAMERA")))throw new AssertionError("custom preview");
        var config=ApkManifest.from(project);
        var expected=new HashSet<>(config.permissions);
        if(project.xr()||project.vr())expected.addAll(ApkManifest.OPENXR);
        var parser=android.util.Xml.newPullParser();
        parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
        parser.setInput(new java.io.StringReader(xml));
        var actual=new HashSet<String>();
        for(int e=parser.next();e!=parser.END_DOCUMENT;e=parser.next())
            if(e==parser.START_TAG&&parser.getDepth()==2&&parser.getName().equals("uses-permission"))
                actual.add(parser.getAttributeValue("http://schemas.android.com/apk/res/android","name"));
        if(!expected.equals(actual))throw new AssertionError("APK permissions "+actual+" expected "+expected);
        var optional=new HashSet<String>();
        if(info.reqFeatures!=null)for(var f:info.reqFeatures)if(f.name!=null&&(f.flags&1)==0)optional.add(f.name);
        if(optional.contains("android.hardware.camera")!=expected.contains("android.permission.CAMERA")||
           optional.contains("android.hardware.microphone")!=expected.contains("android.permission.RECORD_AUDIO"))
            throw new AssertionError("optional hardware "+optional);
        for(var a:info.activities)if(a.metaData!=null&&a.metaData.containsKey("dev.vklab.showVrButton"))
            throw new AssertionError("obsolete overlay");
        if(EXTRA.equals(project.files.get(ApkManifest.FILE))){
            if(info.activities.length!=3||!info.applicationInfo.metaData.getBoolean("demo.bool")||
                    !"应用 & <tag> 🚀".equals(info.applicationInfo.metaData.getString("demo.scope"))||
                    info.applicationInfo.metaData.getFloat("demo.float")!=1.25f||
                    info.applicationInfo.metaData.getInt("demo.number")!=-23)throw new AssertionError("application metadata");
            for(var activity:info.activities){
                var data=activity.metaData;
                String scope=activity.name.endsWith("ProgramActivity")?"2d":activity.name.endsWith("XrRunActivity")?"vr":"spatial";
                if(!scope.equals(data.getString("demo.scope")))throw new AssertionError(activity.name);
                if(scope.equals("2d")&&(!"true".equals(data.getString("demo.bool"))||!"001".equals(data.getString("demo.number"))))
                    throw new AssertionError("numeric string");
                if(scope.equals("spatial")&&!"2d".equals(data.getString("pvr.app.type")))throw new AssertionError("Spatial metadata");
            }
        }
    }
    private static void saveAndRead(Context ctx,Path apk)throws Exception{
        var resolver=ctx.getContentResolver();
        var values=new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,"test-"+UUID.randomUUID()+".apk");
        values.put(MediaStore.MediaColumns.MIME_TYPE,ApkExport.MIME);
        values.put(MediaStore.MediaColumns.IS_PENDING,1);
        var doc=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
        if(doc==null)throw new IOException("Cannot create test document");
        try{
            var io=new RunDocuments(resolver);
            io.save(apk,doc);
            try(var in=resolver.openInputStream(doc)){
                if(!Arrays.equals(in.readAllBytes(),Files.readAllBytes(apk)))throw new AssertionError("APK round trip");
            }
            try{io.save(apk,doc);throw new AssertionError("overwrite");}catch(IOException expected){}
            android.util.Log.i("ApkChecks","Saved and verified "+apk.getFileName());
        }finally{resolver.delete(doc,null,null);}
    }
}
