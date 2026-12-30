package dev.vklab.lab;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.Certificate;
import java.util.*;
import java.util.zip.ZipFile;
import static org.junit.Assert.*;

/** Disposable signing identity for the test JVM only. Nothing from this source set
 * enters the app. Use the real ApkExport, a local Studio package and one fixed project. */
public final class HostExport extends KeyStoreSpi {
    private static final String STORE="StudioOfflineTest";
    private static KeyStore.PrivateKeyEntry signing;
    static void verify(StudioActivity a,Project project,Path apk)throws Exception{
        HostBuild.verifyLibrary(a,project);
        HostBuild.configure(a);
        var info=a.getApplicationContext().getApplicationInfo();
        var local=Path.of(info.nativeLibraryDir);
        try(var source=new ZipFile(apk.toFile())){
            try(var in=source.getInputStream(source.getEntry("lib/x86_64/libnative_runner.so"))){
                Files.copy(in,local.resolve("libnative_runner.so"));
            }
        }
        info.sourceDir=apk.toString();
        Path workspace=ApkExport.createWork(a.getCacheDir());
        var options=new ApkExport.Options("dev.vklab.example.libraryprobe","Library Probe","1.0",1,null,"trial",ApkExport.ABIS);
        var export=new ApkExport(a,workspace);
        var log=new StringBuilder();
        var provider=new Provider(STORE,1.0,"Host test fixture"){
            {put("KeyStore.AndroidKeyStore",HostExport.class.getName());}
        };
        assertNull(Security.getProvider(STORE));
        signing=identity(workspace);
        try{
            assertTrue(Security.addProvider(provider)>0);
            File result=export.build(project,options,log::append);
            assertTrue(result.isFile());
            assertTrue(ApkManifest.preview(a,result).contains(options.id()));
            try(var zip=new ZipFile(result)){
                for(String abi:ApkExport.ABIS){
                    assertTrue(zip.getEntry("lib/"+abi+"/libstudio_user.so").getSize()>4096);
                    assertTrue(zip.getEntry("lib/"+abi+"/libnative_runner.so").getSize()>4096);
                }
                try(var in=zip.getInputStream(zip.getEntry("assets/licenses/NOTICE"))){
                    String text=Project.text(in.readAllBytes());
                    assertTrue(text.contains("Copyright (c) 2026 Seamus Bao"));
                    assertTrue(text.contains("libnative_runner.so"));
                    assertTrue(text.contains("Apache License, Version 2.0"));
                    assertFalse(text.contains("Codex"));
                }
                try(var in=zip.getInputStream(zip.getEntry("assets/licenses/TinyGLTF.txt"))){
                    String text=Project.text(in.readAllBytes());
                    assertTrue(text.contains("Copyright (c) 2017 Syoyo Fujita"));
                    assertTrue(text.contains("Copyright (c) 2026 - Present: Syoyo Fujita"));
                }
                for(String name:List.of("earcut","tinyxml2")){
                    String license="third_party/"+name+"/LICENSE.txt";
                    try(var in=zip.getInputStream(zip.getEntry("assets/licenses/"+license))){
                        assertEquals(project.files.get(license),Project.text(in.readAllBytes()));
                    }
                }
            }
            log.append("Verified metadata, Android manifest, both runtimes, notices and both imported licenses\n");
        }catch(Exception failure){throw new AssertionError(log.toString(),failure);}
        finally{
            Security.removeProvider(STORE);signing=null;
            var output=Path.of(System.getProperty("studio.evidence"));
            var signed=workspace.resolve(options.id()+"-1-universal.apk");
            // Retain a signed candidate for aapt and apksigner even if the host
            // environment cannot read Android PackageManager metadata.
            if(Files.exists(signed))Files.copy(signed,output.resolve("sample-export.apk"),StandardCopyOption.REPLACE_EXISTING);
            Files.write(output.resolve("sample-export.txt"),log.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }
    private static KeyStore.PrivateKeyEntry identity(Path directory)throws Exception{
        var file=directory.resolve("test.p12");
        String password=UUID.randomUUID().toString();
        var tool=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","keytool").toString(),
            "-genkeypair","-keystore",file.toString(),"-storetype","PKCS12","-alias","trial",
            "-keyalg","RSA","-keysize","2048","-dname","CN=Disposable host export test",
            "-validity","7","-storepass:env","STUDIO_TEMP_PASS").redirectErrorStream(true);
        tool.environment().put("STUDIO_TEMP_PASS",password);
        var process=tool.start();
        var status=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(status,0,process.waitFor());
        var store=KeyStore.getInstance("PKCS12");
        try(var in=Files.newInputStream(file)){store.load(in,password.toCharArray());}
        Files.delete(file);
        return (KeyStore.PrivateKeyEntry)store.getEntry("trial",new KeyStore.PasswordProtection(password.toCharArray()));
    }

    @Override public KeyStore.Entry engineGetEntry(String name,KeyStore.ProtectionParameter params){
        assertEquals(ApkExport.PREFIX+"trial",name);assertNull(params);return signing;
    }
    @Override public void engineLoad(InputStream in,char[] password){assertNull(in);assertNull(password);}
    @Override public Key engineGetKey(String name,char[] password){return null;}
    @Override public Certificate[] engineGetCertificateChain(String alias){throw new AssertionError();}
    @Override public Certificate engineGetCertificate(String alias){throw new AssertionError();}
    @Override public Date engineGetCreationDate(String alias){throw new AssertionError();}
    @Override public void engineSetKeyEntry(String alias,Key key,char[] password,Certificate[] chain){throw new AssertionError();}
    @Override public void engineSetKeyEntry(String alias,byte[] key,Certificate[] chain){throw new AssertionError();}
    @Override public void engineSetCertificateEntry(String alias,Certificate cert){throw new AssertionError();}
    @Override public void engineDeleteEntry(String alias){throw new AssertionError();}
    @Override public Enumeration<String> engineAliases(){throw new AssertionError();}
    @Override public boolean engineContainsAlias(String alias){throw new AssertionError();}
    @Override public int engineSize(){throw new AssertionError();}
    @Override public boolean engineIsKeyEntry(String alias){throw new AssertionError();}
    @Override public boolean engineIsCertificateEntry(String alias){throw new AssertionError();}
    @Override public String engineGetCertificateAlias(Certificate cert){throw new AssertionError();}
    @Override public void engineStore(OutputStream out,char[] password){throw new AssertionError();}
}
