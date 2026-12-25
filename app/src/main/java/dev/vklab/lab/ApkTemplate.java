package dev.vklab.lab;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_16LE;

/** Only edits the bundled AAPT2 template. Fail closed on a change of its binary format. */
final class ApkTemplate {
    static final String ID="dev.vklab.standalone";
    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("Unsupported APK template");
    }
    // The only input XML is our AAPT2 template. Append strings without renumbering
    // resource IDs. Project strings are always data, never names of tags or attributes.
    private final java.util.ArrayList<String> strings=new java.util.ArrayList<>();
    private final Map<String,Integer> symbols=new HashMap<>();
    private final ByteBuffer input,body;
    private final int firstNode;
    private ApkTemplate(byte[] xml,ApkExport.Options options)throws IOException{
        input=ByteBuffer.wrap(xml).order(LITTLE_ENDIAN);
        require(input.getInt(0)==0x00080003&&input.getInt(8)==0x001c0001&&input.getInt(20)==0&&input.getInt(24)==0);
        int count=input.getInt(16),start=8+input.getInt(28);
        firstNode=8+input.getInt(12);
        body=ByteBuffer.allocate(xml.length+128*1024).order(LITTLE_ENDIAN);
        var changes=new HashMap<>(Map.of(ID,options.id(),"StudioLabelPlaceholder",options.label(),
                "StudioVersionPlaceholder",options.version(),"StudioPermissionPlaceholder",""));
        for(int i=0;i<count;i++){
            int pos=start+input.getInt(36+4*i),len=Short.toUnsignedInt(input.getShort(pos));
            require(len<32768);
            String text=new String(xml,pos+2,len*2,UTF_16LE);
            symbols.putIfAbsent(text,i);
            String value=changes.remove(text);
            strings.add(value==null?text:value);
        }
        require(changes.isEmpty());
    }
    private int symbol(String name)throws IOException{
        Integer index=symbols.get(name);
        require(index!=null);
        return index;
    }
    private int append(String value){
        strings.add(value);
        return strings.size()-1;
    }
    private byte[] finish()throws IOException{
        int start=36+4*strings.size(),bytes=start;
        for(String s:strings)bytes+=4+2*s.length();
        bytes=(bytes+3)&~3;
        var out=ByteBuffer.allocate(bytes+body.position()).order(LITTLE_ENDIAN);
        out.put(input.array(),0,36);
        out.putInt(4,out.capacity()).putInt(12,bytes-8).putInt(16,strings.size()).putInt(28,start-8);
        out.position(start);
        for(int i=0;i<strings.size();i++){
            String s=strings.get(i);
            require(s.length()<32768);
            out.putInt(36+4*i,out.position()-start);
            out.putShort((short)s.length()).put(s.getBytes(UTF_16LE)).putShort((short)0);
        }
        out.position(bytes);
        out.put(body.array(),0,body.position());
        return out.array();
    }
    private void attribute(String key,Object value)throws IOException{
        int type,data;
        if(value instanceof String s){type=3;data=append(s);}
        else if(value instanceof Boolean b){type=0x12;data=b?-1:0;}
        else if(value instanceof Integer i){type=0x10;data=i;}
        else if(value instanceof Float f){type=4;data=Float.floatToRawIntBits(f);}
        else throw new IOException("Invalid metadata type");
        body.putInt(symbol("http://schemas.android.com/apk/res/android")).putInt(symbol(key))
            .putInt(type==3?data:-1).putInt(8|(type<<24)).putInt(data);
    }
    // Standard ResXMLTree start/end records. Attributes are in framework resource ID order.
    private void leaf(String tag,String name,Object value)throws IOException{
        int count=value==null?1:2,id=symbol(tag);
        body.putInt(0x00100102).putInt(36+20*count).putInt(0).putInt(-1).putInt(-1).putInt(id)
            .putInt(0x00140014).putInt(count).putInt(0);
        attribute("name",name);
        if(value!=null)attribute("value",value);
        body.putInt(0x00100103).putInt(24).putInt(0).putInt(-1).putInt(-1).putInt(id);
    }
    private int attr(int pos,String key)throws IOException{
        int id=symbol(key);
        for(int i=0;i<input.getShort(pos+28);i++){
            int at=pos+36+20*i;
            if(input.getInt(at+4)==id)return at;
        }
        return -1;
    }
    private String name(int pos)throws IOException{
        int at=attr(pos,"name");
        require(at>=0&&input.get(at+15)==3);
        return strings.get(input.getInt(at+16));
    }
    private void component(int pos,ApkManifest.Scope scope,ApkManifest config)throws IOException{
        int start=body.position(),permission=symbol("permission");
        String guard=config.guards.get(scope);
        require(input.getInt(pos+30)==0&&input.getShort(pos+34)==0);
        body.put(input.array(),pos,36);
        for(int i=0;i<input.getShort(pos+28);i++){
            int at=pos+36+20*i,key=input.getInt(at+4);
            if(key==permission){require(scope==ApkManifest.Scope.APPLICATION);continue;}
            if(guard!=null&&key>permission){attribute("permission",guard);guard=null;}
            body.put(input.array(),at,20);
        }
        if(guard!=null)attribute("permission",guard);
        int size=body.position()-start;
        body.putInt(start+4,size).putShort(start+28,(short)((size-36)/20));
        for(var pair:config.metadata.get(scope).entrySet())leaf("meta-data",pair.getKey(),pair.getValue());
    }
    private boolean feature(String name,ApkManifest config,ApkManifest.Runtime runtime){
        return switch(name){
            case "android.hardware.camera","android.hardware.camera.autofocus" ->
                    config.permissions.contains(android.Manifest.permission.CAMERA);
            case "android.hardware.microphone" -> config.permissions.contains(android.Manifest.permission.RECORD_AUDIO);
            case "android.hardware.vulkan.version" -> runtime.vulkan;
            default -> true;
        };
    }
    static byte[] manifest(byte[] xml,ApkExport.Options options,ApkManifest config,ApkManifest.Runtime runtime)throws IOException{
        var tree=new ApkTemplate(xml,options);
        tree.rewrite(options.code(),config,runtime);
        return tree.finish();
    }
    private void rewrite(int version,ApkManifest config,ApkManifest.Runtime runtime)throws IOException{
        boolean patched=false,permissions=false;
        int skip=0;
        for(int pos=firstNode;pos<input.limit();){
            int size=input.getInt(pos+4),kind=input.getShort(pos);
            require(size>=8&&size<=input.limit()-pos);
            boolean copy=skip==0;
            if(kind==0x102){
                if(skip>0)skip++;
                else{
                    require(input.getInt(pos+24)==0x00140014&&size==36+20*input.getShort(pos+28));
                    String tag=strings.get(input.getInt(pos+20));
                    switch(tag){
                        case "manifest" -> {
                            int at=attr(pos,"versionCode");
                            require(at>=0&&input.get(at+15)==0x10);
                            input.putInt(at+16,version);
                            patched=true;
                        }
                        case "uses-permission" -> {
                            require(ApkManifest.OPENXR.contains(name(pos)));
                            if(!permissions)for(String item:config.requested(runtime))leaf("uses-permission",item,null);
                            permissions=true;
                            skip=1;
                        }
                        case "uses-feature" -> {if(!feature(name(pos),config,runtime))skip=1;}
                        case "queries" -> {if(!runtime.spatial&&!runtime.xr)skip=1;}
                        case "package" -> {if(!runtime.spatial)skip=1;}
                        case "intent","provider","uses-native-library" -> {if(!runtime.xr)skip=1;}
                        case "application","activity" -> {
                            var scope=tag.equals("application")?ApkManifest.Scope.APPLICATION:ApkManifest.Scope.forActivity(name(pos));
                            if(config.includes(scope,runtime))component(pos,scope,config);
                            else skip=1;
                            copy=false;
                        }
                    }
                    if(skip>0)copy=false;
                }
            }else if(kind==0x103&&skip>0)skip--;
            if(copy)body.put(input.array(),pos,size);
            pos+=size;
        }
        require(patched&&permissions&&skip==0);
    }

    static byte[] resources(byte[] table,String id)throws IOException{
        var in=ByteBuffer.wrap(table).order(LITTLE_ENDIAN);
        require(in.getShort(0)==2&&in.getInt(8)==1);
        for(int pos=in.getShort(2);pos<table.length;){
            int size=in.getInt(pos+4);
            require(size>=8&&size<=table.length-pos);
            if(in.getShort(pos)==0x200){ // ResTable_package.name[128]
                int name=pos+12;
                require(new String(table,name,ID.length()*2,UTF_16LE).equals(ID)&&id.length()<128);
                Arrays.fill(table,name,name+256,(byte)0);
                in.position(name);
                in.put(id.getBytes(UTF_16LE));
                return table;
            }
            pos+=size;
        }
        throw new IOException("Missing resource package");
    }
}
