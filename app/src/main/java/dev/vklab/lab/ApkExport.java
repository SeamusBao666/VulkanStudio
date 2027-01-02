package dev.vklab.lab;

import android.content.Context;
import android.graphics.*;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.zip.*;

final class ApkExport {
    static final List<String> ABIS=List.of("arm64-v8a","x86_64");
    private static final List<String> LOADERS=List.of("libopenxr_loader.so","libspatial_pack_loader.so");
    record Options(String id,String label,String version,int code,String icon,String key,List<String> abis) {
        static boolean validId(String id){
            return id!=null&&id.length()<=127&&id.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")
                    &&!id.equals("dev.vklab.lab.runtime")&&!id.equals(BuildConfig.APPLICATION_ID+".runtime")
                    &&!id.equals("dev.vklab.lab")&&!id.equals("dev.vklab.lab.spatial")&&!id.equals("dev.vklab.lab.koog")
                    &&!id.equals("dev.vklab.lab.koog.protest")&&!id.equals("dev.vklab.lab.agent.preview")
                    &&!id.equals("dev.vklab.lab.web.preview")&&!id.equals("dev.vklab.lab.web.media")
                    &&!id.equals("dev.vklab.lab.atoms.preview")&&!id.equals("dev.vklab.lab.review.dec28")
                    &&!id.equals(BuildConfig.APPLICATION_ID);
        }
        Options {
            abis=List.copyOf(abis);
            if(abis.isEmpty()||!ABIS.containsAll(abis)||new HashSet<>(abis).size()!=abis.size())
                throw new IllegalArgumentException("ABI");
            if(!validId(id))throw new IllegalArgumentException("applicationId");
            if(label.isBlank()||label.length()>80||version.isBlank()||version.length()>64||
                    (label+version).matches("(?s).*[\\p{Cntrl}].*")||code<1||code>2100000000)
                throw new IllegalArgumentException("label / versionName / versionCode");
            if(!key.matches("[A-Za-z0-9._-]{1,64}"))throw new IllegalArgumentException("key alias");
        }
    }
    static final String PREFIX="studio.apk.";
    static final String MIME="application/vnd.android.package-archive";
    private final Context context;
    private final Path dir;
    private final LocalClang clang;
    private volatile boolean cancelled;
    // Resolve only the trusted app cache root, never follow links inside the export tree.
    static Path createWork(File cache)throws IOException{
        return Files.createTempDirectory(cache.getCanonicalFile().toPath(),"studio-apk-");
    }
    ApkExport(Context context,Path dir){
        this.context=context.getApplicationContext();
        this.dir=dir;
        clang=new LocalClang(context,dir.resolve("build"));
    }
    void forceRebuild(boolean force){clang.forceRebuild(force);}
    void cancel(){cancelled=true;clang.cancel();}
    private void check(){if(cancelled)throw new CancellationException();}
    static KeyStore keys()throws Exception{
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }
    // A missing existing alias must never silently create a different upgrade identity.
    static synchronized void createKey(String name)throws Exception{
        if(keys().containsAlias(PREFIX+name))throw new KeyStoreException("Alias already exists");
        var generator=KeyPairGenerator.getInstance("RSA","AndroidKeyStore");
        generator.initialize(new KeyGenParameterSpec.Builder(PREFIX+name,
                KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setCertificateNotAfter(new Date(System.currentTimeMillis()+40L*366*86400000)).build());
        generator.generateKeyPair();
    }

    // Android extracts only the current ABI. Other targets must come from this installed
    // Studio package, never from a project file or a path obtained from its ELF.
    private File runtime(String abi)throws IOException{
        var info=context.getApplicationInfo();
        File local=new File(info.nativeLibraryDir);
        if(abi.equals(LocalClang.targetAbi()))return local;
        Path out=Files.createDirectory(dir.resolve(abi));
        var names=new LinkedHashSet<>(LOADERS);
        names.add("libnative_runner.so");
        if(!new File(local,"libspatial_pack_loader.so").isFile())names.remove("libspatial_pack_loader.so");
        var sources=new ArrayList<String>();
        sources.add(info.sourceDir);
        if(info.splitSourceDirs!=null)Collections.addAll(sources,info.splitSourceDirs);
        for(String source:sources){
            check();
            try(var zip=new ZipFile(source)){
                for(var it=names.iterator();it.hasNext();){
                    String name=it.next();
                    var entry=zip.getEntry("lib/"+abi+"/"+name);
                    if(entry==null)continue;
                    try(var in=zip.getInputStream(entry)){Files.copy(in,out.resolve(name));}
                    it.remove();
                }
            }
            if(names.isEmpty())return out.toFile();
        }
        throw new IOException(context.getString(R.string.apk_missing_abi,abi));
    }

    private List<String> skipped=List.of();
    List<String> skippedScopes(){return skipped;}

    File build(Project project,Options options,Consumer<String> log)throws Exception{
        var manifest=ApkManifest.from(project);
        var runtime=new ApkManifest.Runtime();
        var identity=(KeyStore.PrivateKeyEntry)keys().getEntry(PREFIX+options.key(),null);
        if(identity==null)throw new KeyStoreException("Missing key");
        var cert=(X509Certificate)identity.getCertificate();
        var runtimes=new LinkedHashMap<String,File>();
        for(String abi:options.abis())runtimes.put(abi,runtime(abi));
        var programs=clang.build(project,log,runtimes);
        check();
        File input=dir.resolve("unsigned.apk").toFile();
        String suffix=options.abis().size()==1?options.abis().get(0):"universal";
        File output=dir.resolve(options.id()+"-"+options.code()+"-"+suffix+".apk").toFile();
        log.accept("APK · "+options.id()+" · "+String.join(" + ",options.abis())+"\n");
        try(var raw=context.getAssets().open("runtime.zip");
            var template=new ZipInputStream(new BufferedInputStream(raw));
            var zip=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(input)))){
            // First entry at offset 0. The 30-byte local header and 14-byte name align
            // the uncompressed resource table. All .so files are extracted on install.
            var files=new LinkedHashMap<String,byte[]>();
            for(ZipEntry e;(e=template.getNextEntry())!=null;){
                String name=e.getName();
                if(!name.startsWith("META-INF/"))files.put(name,template.readAllBytes());
            }
            byte[] table=ApkTemplate.resources(files.remove("resources.arsc"),options.id());
            CRC32 crc=new CRC32();
            crc.update(table);
            var arsc=new ZipEntry("resources.arsc");
            arsc.setMethod(ZipEntry.STORED);
            arsc.setSize(table.length);
            arsc.setCrc(crc.getValue());
            zip.putNextEntry(arsc);
            zip.write(table);
            zip.closeEntry();
            byte[] xml=files.remove("AndroidManifest.xml");
            boolean icon=false;
            for(var item:files.entrySet()){
                String name=item.getKey();
                zip.putNextEntry(new ZipEntry(name));
                if(name.startsWith("res/")&&name.endsWith(".png")&&!icon){
                    icon=true;
                    writeIcon(zip,project,options);
                }else if(name.matches("classes[0-9]*\\.dex"))zip.write(item.getValue());
                else throw new IOException("Unexpected runtime entry "+name);
                zip.closeEntry();
            }
            if(!icon||!files.containsKey("classes.dex"))throw new IOException("Invalid runtime");
            boolean openxr=false;
            for(String abi:options.abis()){
                File user=programs.get(abi),installed=runtimes.get(abi);
                Set<String> needed=new HashSet<>();
                var entries=ElfEntry.read(user,needed);
                if(Collections.disjoint(entries,EnumSet.of(ElfEntry.Entry.CONSOLE,ElfEntry.Entry.WINDOW,
                        ElfEntry.Entry.SPATIAL,ElfEntry.Entry.VR,ElfEntry.Entry.LEGACY_XR)))
                    throw new IOException(abi+" · Missing main / studio_main / studio_vr_enter / studio_spatial_main");
                runtime.include(entries,needed);
                String lib="lib/"+abi+"/";
                add(zip,lib+"libstudio_user.so",user);
                for(File dependency:clang.linked(user,abi))add(zip,lib+dependency.getName(),dependency);
                add(zip,lib+"libnative_runner.so",new File(installed,"libnative_runner.so"));
                for(String loader:LOADERS)
                    if(needed.contains(loader))add(zip,lib+loader,new File(installed,loader));
                openxr|=needed.contains("libopenxr_loader.so");
            }
            zip.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            zip.write(ApkTemplate.manifest(xml,options,manifest,runtime));
            zip.closeEntry();
            File pack=dir.resolve("build").resolve(NativeAssets.PACK).toFile();
            if(pack.isFile())add(zip,"assets/"+NativeAssets.PACK,pack);
            zip.putNextEntry(new ZipEntry("assets/"+WindowSettings.ASSET));
            zip.write(project.window.json().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
            writeLibraryLicenses(zip,project);
            for(String notice:List.of("LICENSE","NOTICE","libcxx.txt","libcxxabi.txt","compiler-rt.txt","LLVM.txt",
                    "TinyGLTF.txt","OpenXR.txt")){
                if(notice.equals("OpenXR.txt")&&!openxr)continue;
                // Only the runtime and template ship with the user's application.
                String source=notice.equals("NOTICE")?"VicoFun-standalone.txt":notice;
                try(var in=context.getAssets().open("licenses/"+source)){
                    zip.putNextEntry(new ZipEntry("assets/licenses/"+notice));
                    in.transferTo(zip);
                    zip.closeEntry();
                }
            }
        }
        check();
        var signer=new ApkSigner.SignerConfig.Builder("app",identity.getPrivateKey(),List.of(cert)).build();
        new ApkSigner.Builder(List.of(signer)).setMinSdkVersion(34).setInputApk(input).setOutputApk(output)
                .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(true)
                .setV4SigningEnabled(false).build().sign();
        check();
        var verified=new ApkVerifier.Builder(output).setMinCheckedPlatformVersion(34).build().verify();
        if(!verified.isVerified()||!verified.getSignerCertificates().equals(List.of(cert)))
            throw new GeneralSecurityException("APK verification failed: "+verified.getErrors());
        var info=context.getPackageManager().getPackageArchiveInfo(output.getPath(),
                android.content.pm.PackageManager.GET_META_DATA
                        |android.content.pm.PackageManager.GET_ACTIVITIES);
        if(info==null||!options.id().equals(info.packageName)||!options.version().equals(info.versionName)
                ||info.getLongVersionCode()!=options.code())throw new IOException("Invalid APK metadata");
        manifest.verify(context,output,info,runtime);
        skipped=manifest.omitted(runtime);
        check();
        return output;
    }
    static void writeLibraryLicenses(ZipOutputStream zip,Project project)throws IOException{
        for(var entry:project.files.entrySet())if(Project.libraryNotice(entry.getKey()))
            Project.write(zip,"assets/licenses/"+entry.getKey(),entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private void add(ZipOutputStream zip,String name,File source)throws IOException{
        zip.putNextEntry(new ZipEntry(name));
        try(var in=new FileInputStream(source)){
            byte[] buffer=new byte[131072];
            for(int n;(n=in.read(buffer))!=-1;){check();zip.write(buffer,0,n);}
        }
        zip.closeEntry();
    }
    private static void writeIcon(OutputStream out,Project project,Options options)throws IOException{
        Bitmap icon=Bitmap.createBitmap(192,192,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(icon);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        if(options.icon()==null){
            canvas.drawColor(0xff18364a);
            paint.setColor(0xff86efd5);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(110);
            String label=options.label();
            canvas.drawText(label.substring(0,label.offsetByCodePoints(0,1)),96,132,paint);
        }else{
            String value=project.files.get(options.icon());
            var bounds=ProjectStorage.bounds(options.icon(),value);
            var opt=new BitmapFactory.Options();
            opt.inSampleSize=1;
            while(Math.max(bounds.outWidth,bounds.outHeight)/opt.inSampleSize>512)opt.inSampleSize*=2;
            try(var in=ProjectStorage.open(value)){
                var image=BitmapFactory.decodeStream(in,null,opt);
                if(image==null)throw new IOException(options.icon());
                float scale=192f/Math.max(image.getWidth(),image.getHeight());
                float w=image.getWidth()*scale/2,h=image.getHeight()*scale/2;
                canvas.drawBitmap(image,null,new RectF(96-w,96-h,96+w,96+h),paint);
                image.recycle();
            }
        }
        if(!icon.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException("PNG");
        icon.recycle();
    }
}
