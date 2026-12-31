package dev.vklab.lab;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.res.Resources;
import android.util.TypedValue;
import org.xmlpull.v1.XmlSerializer;
import android.os.Bundle;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Editable project data. Only the exporter consumes it, never the installed editor or the compiler. */
final class ApkManifest {
    static final String FILE="apk-manifest.json";
    static final List<String> OPENXR=List.of("org.khronos.openxr.permission.OPENXR",
            "org.khronos.openxr.permission.OPENXR_SYSTEM");
    // Union of the actual linked entry points and dependencies across the selected ABIs.
    static final class Runtime {
        boolean xr,spatial,vulkan;
        void include(Set<ElfEntry.Entry> entries,Set<String> needed){
            xr|=needed.contains("libopenxr_loader.so")||entries.contains(ElfEntry.Entry.VR)
                    ||entries.contains(ElfEntry.Entry.VR_CONTEXT)||entries.contains(ElfEntry.Entry.LEGACY_XR);
            spatial|=needed.contains("libspatial_pack_loader.so")||entries.contains(ElfEntry.Entry.SPATIAL)
                    ||entries.contains(ElfEntry.Entry.SPATIAL_CONTEXT);
            vulkan|=needed.contains("libvulkan.so");
        }
    }
    enum Scope {
        APPLICATION("application",R.string.manifest_application),
        MAIN("activity",R.string.manifest_main),
        VR("vrActivity",R.string.manifest_vr),
        SPATIAL("spatialActivity",R.string.manifest_spatial);
        final String field;
        final int title;
        Scope(String field,int title){this.field=field;this.title=title;}
        static Scope forActivity(String name)throws IOException{
            return switch(name){
                case "dev.vklab.lab.ProgramActivity" -> MAIN;
                case "dev.vklab.lab.XrRunActivity" -> VR;
                case "dev.vklab.lab.SpatialContainerActivity" -> SPATIAL;
                default -> throw problem("activity "+name);
            };
        }
    }
    final Set<String> permissions=new LinkedHashSet<>();
    final Map<Scope,String> guards=new EnumMap<>(Scope.class);
    final Map<Scope,Map<String,Object>> metadata=new EnumMap<>(Scope.class);

    ApkManifest(){for(var scope:Scope.values())metadata.put(scope,new LinkedHashMap<>());}
    private static IOException problem(String message){return new IOException(FILE+" · "+message);}
    static ApkManifest from(Project p)throws IOException{return parse(p.files.getOrDefault(FILE,"{}"));}
    static ApkManifest parse(String text)throws IOException{
        if(text.length()>65536||text.getBytes(UTF_8).length>65536)throw problem("> 64 KiB");
        var result=new ApkManifest();
        try(var r=new JsonReader(new StringReader(text))){
            var seen=new HashSet<String>();
            r.beginObject();
            while(r.hasNext()){
                String key=r.nextName();
                if(!seen.add(key))throw problem("duplicate "+key);
                if(key.equals("permissions")){
                    r.beginArray();
                    while(r.hasNext()){
                        String name=permission(r);
                        if(!result.permissions.add(name))throw problem("duplicate "+name);
                    }
                    r.endArray();
                    continue;
                }
                Scope scope=null;
                for(var item:Scope.values())if(item.field.equals(key))scope=item;
                if(scope==null)throw problem("unknown "+key);
                var fields=new HashSet<String>();
                r.beginObject();
                while(r.hasNext()){
                    String attr=r.nextName();
                    if(!fields.add(attr))throw problem("duplicate "+key+"."+attr);
                    if(attr.equals("permission")){
                        result.guards.put(scope,permission(r));
                    }else if(attr.equals("metaData")){
                        var entries=result.metadata.get(scope);
                        r.beginObject();
                        while(r.hasNext()){
                            String name=r.nextName();
                            if(!name.matches("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,254}"))throw problem("meta-data "+name);
                            if(scope==Scope.SPATIAL&&name.equals("pvr.app.type"))throw problem("reserved spatialActivity."+name);
                            if(entries.containsKey(name))throw problem("duplicate "+key+"."+name);
                            entries.put(name,value(r,name));
                        }
                        r.endObject();
                    }else throw problem("unknown "+key+"."+attr);
                }
                r.endObject();
            }
            r.endObject();
            if(r.peek()!=JsonToken.END_DOCUMENT)throw problem("trailing content");
        }catch(IllegalStateException|IllegalArgumentException e){throw problem("JSON · "+e.getMessage());}
        catch(IOException e){
            if(e.getMessage()!=null&&e.getMessage().startsWith(FILE))throw e;
            throw problem("JSON · "+e.getMessage());
        }
        if(result.permissions.size()+result.metadata.values().stream().mapToInt(Map::size).sum()>256)
            throw problem("> 256 entries");
        return result;
    }
    private static String permission(JsonReader r)throws IOException{
        if(r.peek()!=JsonToken.STRING)throw problem("permission name");
        String name=r.nextString();
        if(name.length()>255||!name.matches("[a-zA-Z_][a-zA-Z0-9_]*(\\.[a-zA-Z_][a-zA-Z0-9_]*)*"))
            throw problem("permission "+name);
        return name;
    }
    private static Object value(JsonReader r,String name)throws IOException{
        switch(r.peek()){
            case STRING -> {
                String s=r.nextString();
                if(s.length()>8192||!UTF_8.newEncoder().canEncode(s)||s.matches("(?s).*[\\p{Cntrl}\\p{Cf}].*"))
                    throw problem("string "+name);
                return s;
            }
            case BOOLEAN -> {return r.nextBoolean();}
            case NUMBER -> {
                String s=r.nextString();
                try{
                    if(s.matches("-?[0-9]+"))return Integer.valueOf(s);
                    float number=Float.parseFloat(s);
                    if(Float.isFinite(number))return number;
                }catch(NumberFormatException ignored){}
            }
            default -> {}
        }
        throw problem(name+" · string / boolean / int32 / float");
    }
    String encode()throws IOException{
        var text=new StringWriter();
        try(var w=new JsonWriter(text)){
            w.setIndent("  ");
            w.beginObject();
            if(!permissions.isEmpty()){
                w.name("permissions").beginArray();
                for(String name:permissions)w.value(name);
                w.endArray();
            }
            for(var scope:Scope.values()){
                var values=metadata.get(scope);
                String guard=guards.get(scope);
                if(guard==null&&values.isEmpty())continue;
                w.name(scope.field).beginObject();
                if(guard!=null)w.name("permission").value(guard);
                if(!values.isEmpty()){
                    w.name("metaData").beginObject();
                    for(var entry:values.entrySet()){
                        w.name(entry.getKey());
                        Object v=entry.getValue();
                        if(v instanceof Boolean b)w.value(b.booleanValue());
                        else if(v instanceof Number n)w.value(n);
                        else w.value((String)v);
                    }
                    w.endObject();
                }
                w.endObject();
            }
            w.endObject();
        }
        return text+"\n";
    }
    // Unused scope settings stay in the project. They never enable a component.
    boolean includes(Scope scope,Runtime runtime){
        return switch(scope){case VR -> runtime.xr;case SPATIAL -> runtime.spatial;default -> true;};
    }
    Set<String> requested(Runtime runtime){
        Set<String> result=new LinkedHashSet<>();
        if(runtime.xr)result.addAll(OPENXR);
        result.addAll(permissions);
        return result;
    }
    List<String> omitted(Runtime runtime){
        var skipped=new ArrayList<String>();
        for(var scope:Scope.values())
            if(!includes(scope,runtime)&&(guards.containsKey(scope)||!metadata.get(scope).isEmpty()))
                skipped.add(scope.field);
        return skipped;
    }
    // Read the signed archive with Android's own binary XML parser. No app code is loaded.
    private static final String ANDROID="http://schemas.android.com/apk/res/android";
    static String preview(Context context,File apk)throws Exception{
        var info=context.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(),0);
        if(info==null)throw problem("AndroidManifest.xml");
        var text=new StringWriter();
        var out=android.util.Xml.newSerializer();
        out.setOutput(text);
        out.setFeature("http://xmlpull.org/v1/doc/features.html#indent-output",true);
        out.startDocument("UTF-8",null);
        out.setPrefix("android",ANDROID);
        readArchive(context,apk,info,out);
        out.endDocument();
        return text.toString();
    }
    // PackageInfo.requestedPermissions can contain implicit platform or OEM additions.
    // Check exactly the declarations in the signed XML that the developer can preview.
    private static Set<String> readArchive(Context context,File apk,PackageInfo info,XmlSerializer out)throws Exception{
        var app=info.applicationInfo;
        app.publicSourceDir=app.sourceDir=apk.getAbsolutePath();
        return readManifest(context,context.getPackageManager().getResourcesForApplication(app),info,out);
    }
    static Set<String> readManifest(Context context,Resources resources,PackageInfo info,XmlSerializer out)throws Exception{
        // A name-only lookup searches all APKs, including system overlays. The standalone
        // template always supplies its own drawable/icon. Use its asset cookie for the XML.
        int icon=info.applicationInfo.icon;
        var value=new TypedValue();
        try{
            resources.getValue(icon,value,false);
            if(value.assetCookie<=0||!info.packageName.equals(resources.getResourcePackageName(icon)))
                throw new IOException(context.getString(R.string.apk_manifest_identity));
        }catch(Resources.NotFoundException e){
            throw new IOException(context.getString(R.string.apk_manifest_identity),e);
        }
        var declared=new LinkedHashSet<String>();
        try(var xml=resources.getAssets().openXmlResourceParser(value.assetCookie,"AndroidManifest.xml")){
            for(int e=xml.next();e!=xml.END_DOCUMENT;e=xml.next()){
                if(e==xml.START_TAG){
                    if(xml.getDepth()==1&&(!"manifest".equals(xml.getName())||
                            !info.packageName.equals(xml.getAttributeValue(null,"package"))))
                        throw new IOException(context.getString(R.string.apk_manifest_identity));
                    if(xml.getDepth()==2&&xml.getName().startsWith("uses-permission")){
                        String name=xml.getAttributeValue(ANDROID,"name");
                        if(!xml.getName().equals("uses-permission")||name==null||!declared.add(name))
                            throw problem(xml.getName()+" · "+name);
                    }
                    if(out==null)continue;
                    out.startTag(null,xml.getName());
                    for(int i=0;i<xml.getAttributeCount();i++)
                        out.attribute(xml.getAttributeNamespace(i),xml.getAttributeName(i),xml.getAttributeValue(i));
                }else if(out!=null&&e==xml.END_TAG)out.endTag(null,xml.getName());
            }
        }
        return declared;
    }
    void verify(Context context,File apk,PackageInfo info,Runtime runtime)throws Exception{
        var actual=readArchive(context,apk,info,null);
        var expected=requested(runtime);
        for(String name:expected)if(!actual.contains(name))
            throw problem(context.getString(R.string.manifest_permission_missing,name));
        for(String name:actual)if(!expected.contains(name))
            throw problem(context.getString(R.string.manifest_permission_extra,name));
        // Keep Android's interpretation for component metadata and inherited access restrictions.
        verify(Scope.APPLICATION,info.applicationInfo.permission,info.applicationInfo.metaData);
        var counts=new EnumMap<Scope,Integer>(Scope.class);
        for(var a:info.activities){
            Scope scope=Scope.forActivity(a.name);
            verify(scope,a.permission,a.metaData);
            counts.merge(scope,1,Integer::sum);
        }
        for(var scope:List.of(Scope.MAIN,Scope.VR,Scope.SPATIAL)){
            int expectedCount=includes(scope,runtime)?1:0;
            if(counts.getOrDefault(scope,0)!=expectedCount)throw problem("activities · "+scope.field);
        }
    }
    private void verify(Scope scope,String permission,Bundle data)throws IOException{
        if(!Objects.equals(guards.getOrDefault(scope,guards.get(Scope.APPLICATION)),permission))
            throw problem(scope.field+".permission");
        var expected=new LinkedHashMap<>(metadata.get(scope));
        if(scope==Scope.SPATIAL)expected.put("pvr.app.type","2d");
        for(var e:expected.entrySet())
            if(data==null||!e.getValue().equals(data.get(e.getKey())))throw problem(scope.field+"."+e.getKey());
    }
}
