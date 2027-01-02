package dev.vklab.lab;

import com.android.apksig.apk.ApkUtils;
import com.android.apksig.internal.apk.AndroidBinXmlParser;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;

/** Optional, same-signer ARM64 component. Never use the host version for its APK. */
final class RuntimeUpdate {
    record Checked(String packageName,long code,String version,String sha) {}

    // installedCode is zero only after PackageManager confirms absence. When present the
    // caller first verifies the installed component's package, signer and independent UID.
    static Checked verify(File apk,GithubRelease.RuntimeOffer offer,String hostPackage,long hostCode,
            String hostVersion,String signer,long installedCode,int protocol,String[] abis,int sdk)throws IOException {
        try {
            var host=offer.host;
            require(host.packageName().equals(hostPackage)&&offer.localCode==hostCode
                &&offer.localVersion.equals(hostVersion)&&host.signerSha256().equals(signer));
            boolean dsh=offer.kind==GithubRelease.Component.DSH;
            String abi=offer.abi;
            require(installedCode>=0&&protocol>0&&Arrays.asList(abis).contains(abi)
                &&("arm64-v8a".equals(abi)||dsh&&offer.local()&&"x86_64".equals(abi)));
            UpdateApk.verifyFile(apk,offer.size,offer.sha);
            String pkg=offer.packageName;
            boolean tools=offer.kind==GithubRelease.Component.TOOLS;
            int wire=tools?GithubRelease.TOOLS_PROTOCOL:dsh?GithubRelease.DSH_PROTOCOL:protocol;
            require(offer.code==0?!tools&&!dsh:offer.protocol==wire);
            if(dsh)require(offer.code==2);
            try(var zip=new ZipFile(apk)){
                byte[] xml=UpdateApk.verifiedXml(apk,zip,signer,sdk);
                var buf=ByteBuffer.wrap(xml);
                require(pkg.equals(ApkUtils.getPackageNameFromBinaryAndroidManifest(buf.duplicate())));
                long code=ApkUtils.getLongVersionCodeFromBinaryAndroidManifest(buf.duplicate());
                if(code<(tools?1:dsh?2:11)||code<=installedCode||code>2_100_000_000L||
                    offer.code!=0&&code!=offer.code)throw new IOException("Runtime version");
                require(ApkUtils.getMinSdkVersionFromBinaryAndroidManifest(buf.duplicate())<=sdk
                    &&ApkUtils.getTargetSdkVersionFromBinaryAndroidManifest(buf.duplicate())>=36
                    &&!ApkUtils.getDebuggableFromBinaryAndroidManifest(buf.duplicate()));
                String version=manifest(buf,pkg,wire);
                require(offer.version==null||offer.version.equals(version));
                UpdateApk.verifyLibraries(zip, Set.of(abi), tools?"libvfrg.so":dsh?"libvfnode.so":"libcodex.so");
                if(tools)requireTools(zip);
                else if(dsh)requireDsh(zip,abi);
                else requirePayload(zip);
                return new Checked(pkg,code,version,offer.sha);
            }
        }catch(IOException bad){throw bad;}
        catch(Exception malformed){throw new IOException("Invalid runtime APK",malformed);}
    }

    // v4 also used IPC v3. The protocol integer alone cannot attest Code Mode support.
    static void requirePayload(ZipFile zip)throws IOException{
        for(String file:List.of("libcodex.so","libvfrun.so","libcodexmodehost0.so","libssl.so.4","libcrypto.so.4")){
            var entry=zip.getEntry("lib/arm64-v8a/"+file);
            require(entry!=null&&!entry.isDirectory()&&entry.getSize()>=20);
        }
    }

    private static void requireDsh(ZipFile zip,String abi)throws IOException{
        var files=new java.util.HashSet<>(Set.of("classes.dex","assets/sdk.zip","assets/sdk.mjs",
                "assets/dsh-notices.zip","lib/"+abi+"/libvfnode.so","lib/"+abi+"/libvfrun.so"));
        var seen=new java.util.HashSet<String>();
        for(var entries=zip.entries();entries.hasMoreElements();){
            var e=entries.nextElement();
            require(seen.add(e.getName()));
            if(files.remove(e.getName()))require(!e.isDirectory()&&e.getSize()>0);
        }
        require(files.isEmpty());
    }

    private static void requireTools(ZipFile zip)throws IOException{
        var files=new java.util.HashSet<>(Set.of("AndroidManifest.xml","resources.arsc",
                "lib/arm64-v8a/libvfrg.so","lib/arm64-v8a/libpcre2-8.so",
                "assets/tools/NOTICE.txt","assets/tools/MANIFEST.json"));
        for(var entries=zip.entries();entries.hasMoreElements();){
            var e=entries.nextElement();
            if(e.getName().matches("META-INF/(MANIFEST[.]MF|[A-Za-z0-9_-]+[.](SF|RSA|DSA|EC))"))continue;
            require(files.remove(e.getName())&&e.getSize()>0);
        }
        require(files.isEmpty());
    }

    static String manifest(ByteBuffer xml,String pkg,int protocol)throws Exception {
        var p=new AndroidBinXmlParser(xml);
        String version=null, permission=pkg+".BIND";
        boolean tools=pkg.endsWith(".tools"),dsh=pkg.endsWith(".dsh");
        require(tools||dsh||pkg.endsWith(".runtime"));
        boolean declared=false,entry=false,bound=false,app=false,lease=false;
        String parent="",component="";
        for(int e=p.next();e!=AndroidBinXmlParser.EVENT_END_DOCUMENT;e=p.next()){
            if(e!=AndroidBinXmlParser.EVENT_START_ELEMENT)continue;
            String tag=p.getName();
            require(p.getNamespace().isEmpty()&&!tag.equals("uses-split"));
            if(p.getDepth()==2)parent=tag;
            if(p.getDepth()==3)component=tag;
            if(p.getDepth()==1){
                require(tag.equals("manifest")&&version==null);
                var blocked=List.of("sharedUserId","split","configForSplit","requiredSplitTypes",
                        "splitTypes","isFeatureSplit","isSplitRequired");
                for(int i=0;i<p.getAttributeCount();i++)require(!blocked.contains(p.getAttributeName(i)));
                version=text(p,"versionName",0x0101021c);
                require(version.matches("[0-9A-Za-z][0-9A-Za-z._+-]{0,63}"));
            }else if(tools){
                if(p.getDepth()==2&&tag.equals("application")){
                    require(!app&&p.getAttributeCount()==5&&!text(p,"label",0x01010001).isBlank()
                            &&!flag(p,"hasCode",0x0101000c)&&!flag(p,"debuggable",0x0101000f)
                            &&!flag(p,"allowBackup",0x01010280)&&flag(p,"extractNativeLibs",0x010104ea));
                    app=true;
                }else if(p.getDepth()==3&&tag.equals("meta-data")){
                    require(parent.equals("application")&&!bound&&p.getAttributeCount()==2
                            &&"toolsProtocol".equals(text(p,"name",0x01010003))
                            &&integer(p,"value",0x01010024)==protocol);
                    bound=true;
                }else require(p.getDepth()==2&&tag.equals("uses-sdk"));
            }else if(p.getDepth()==2&&tag.equals("permission")){
                require(!declared&&permission.equals(text(p,"name",0x01010003))
                        &&integer(p,"protectionLevel",0x01010009)==2);
                declared=true;
            }else if(p.getDepth()==2&&tag.equals("application")){
                // Pin the common process as well as both protected entry points.
                require(!app&&p.getAttributeCount()==4&&!text(p,"label",0x01010001).isBlank()
                        &&!flag(p,"debuggable",0x0101000f)&&!flag(p,"allowBackup",0x01010280)
                        &&flag(p,"extractNativeLibs",0x010104ea));
                app=true;
            }else if(p.getDepth()==3&&tag.equals("activity")){
                require(parent.equals("application")&&!entry&&p.getAttributeCount()==(dsh?3:4)
                        &&(dsh?".DshService$Open":"dev.vklab.lab.OpenRuntime").equals(text(p,"name",0x01010003))
                        &&(dsh||flag(p,"excludeFromRecents",0x01010017))&&flag(p,"exported",0x01010010)
                        &&permission.equals(text(p,"permission",0x01010006)));
                entry=true;
            }else if(p.getDepth()==3&&tag.equals("service")){
                require(parent.equals("application")&&!lease&&p.getAttributeCount()==3
                        &&(dsh?".DshService":"dev.vklab.lab.RuntimeLease").equals(text(p,"name",0x01010003))
                        &&flag(p,"exported",0x01010010)&&permission.equals(text(p,"permission",0x01010006)));
                lease=true;
            }else if(p.getDepth()==4&&tag.equals("meta-data")){
                require(!dsh&&component.equals("activity")&&!bound&&p.getAttributeCount()==2
                        &&"runtimeProtocol".equals(text(p,"name",0x01010003))
                        &&integer(p,"value",0x01010024)==protocol);
                bound=true;
            }else if(p.getDepth()>=3){
                require(p.getDepth()==3&&parent.equals("queries")&&tag.equals("package")
                        &&p.getAttributeCount()==1);
                String host=pkg.substring(0,pkg.lastIndexOf('.'));
                String name=text(p,"name",0x01010003);
                require(name.equals(host)||!dsh&&name.equals(host+".tools"));
            }else if(p.getDepth()==2){
                require(tag.equals("queries")||tag.equals("uses-sdk")||tag.equals("uses-permission")
                        &&p.getAttributeCount()==1&&"android.permission.INTERNET".equals(text(p,"name",0x01010003)));
            }
        }
        // DSH protocol v1 is part of the reviewed v2 bundle and protected Binder interface.
        require(version!=null&&app&&(dsh?protocol==GithubRelease.DSH_PROTOCOL:bound)&&(tools||declared&&entry&&lease));
        return version;
    }
    private static int attr(AndroidBinXmlParser p,String name,int resource,int type)throws Exception{
        int index=-1;
        for(int i=0;i<p.getAttributeCount();i++){
            if(!name.equals(p.getAttributeName(i))&&resource!=p.getAttributeNameResourceId(i))continue;
            require(index==-1&&name.equals(p.getAttributeName(i))&&p.getAttributeNameResourceId(i)==resource
                    &&"http://schemas.android.com/apk/res/android".equals(p.getAttributeNamespace(i))
                    &&p.getAttributeValueType(i)==type);
            index=i;
        }
        require(index>=0);
        return index;
    }
    private static String text(AndroidBinXmlParser p,String key,int id)throws Exception{
        return p.getAttributeStringValue(attr(p,key,id,AndroidBinXmlParser.VALUE_TYPE_STRING));
    }
    private static int integer(AndroidBinXmlParser p,String key,int id)throws Exception{
        return p.getAttributeIntValue(attr(p,key,id,AndroidBinXmlParser.VALUE_TYPE_INT));
    }
    private static boolean flag(AndroidBinXmlParser p,String key,int id)throws Exception{
        return p.getAttributeBooleanValue(attr(p,key,id,AndroidBinXmlParser.VALUE_TYPE_BOOLEAN));
    }
    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("Incompatible runtime APK");
    }
}
