package dev.vklab.lab;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Android ELF inputs are project data. Never load these into the editor.
 * Validate the program headers used by Bionic, independent of section names. */
final class SharedLibraries {
    static final int LIMIT=8<<20, TOTAL=16<<20;
    static final String DEST="lib/(arm64-v8a|x86_64)/lib[A-Za-z0-9_.-]+[.]so";
    private static final Set<String> SYSTEM=Set.of("libc.so","libm.so","libdl.so","liblog.so","libandroid.so",
        "libnativewindow.so","libvulkan.so","libaaudio.so","libcamera2ndk.so","libjnigraphics.so",
        "libmediandk.so","libz.so","libEGL.so","libGLESv1_CM.so","libGLESv2.so","libGLESv3.so",
        "libOpenSLES.so","libOpenMAXAL.so","libsync.so","libbinder_ndk.so","libneuralnetworks.so");
    private static final Set<String> RESERVED=Set.of("libnative_runner.so","libstudio.so","libstudio_user.so",
        "libopenxr_loader.so","libtinygltf.so","libspatial_pack_loader.so","libclang-tool.so","liblld-tool.so",
        "libstudio_terminal.so","libc++_shared.so","libart.so","libandroid_runtime.so");
    record Elf(String abi,String name,List<String> needed){
        String destination(){return "lib/"+abi+"/"+name;}
    }
    record Input(Elf elf,String path,String sha){}
    static String hash(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    private static int offset(long pos,long n,int max)throws IOException{
        if(pos<0||n<0||pos>max||n>max-pos)throw new IOException("invalid_elf");
        return (int)pos;
    }
    static Elf inspect(byte[] bytes)throws IOException{
        int size=bytes.length;
        ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if(size<64||size>LIMIT||b.getInt(0)!=0x464c457f||b.get(4)!=2||b.get(5)!=1||
            b.get(6)!=1||b.getShort(16)!=3||b.getInt(20)!=1||b.getShort(52)!=64||b.getShort(54)!=56)
            throw new IOException("invalid_elf");
        String abi=switch(b.getShort(18)){
            case 183->"arm64-v8a";case 62->"x86_64";default->throw new IOException("unsupported_abi");
        };
        int count=Short.toUnsignedInt(b.getShort(56));
        int table=offset(b.getLong(32),count*56L,size);
        if(count==0||count>256)throw new IOException("invalid_elf");
        int dyn=-1,end=-1;
        boolean code=false;
        var loads=new ArrayList<Integer>();
        for(int h=table;h<table+count*56;h+=56){
            int kind=b.getInt(h),flags=b.getInt(h+4);
            if(kind==3)throw new IOException("invalid_elf"); // PT_INTERP
            long len=b.getLong(h+32);
            int start=offset(b.getLong(h+8),len,size);
            if(kind==1){
                if(len>b.getLong(h+40)||(flags&3)==3||b.getLong(h+16)<0)throw new IOException("invalid_elf");
                if((flags&1)!=0)code=true;
                loads.add(h);
            }else if(kind==2){
                if(dyn!=-1||len%16!=0||len>65536)throw new IOException("invalid_elf");
                dyn=start;end=start+(int)len;
            }
        }
        if(!code||dyn<0)throw new IOException("invalid_elf");
        long va=-1,sz=-1,soname=-1;
        boolean terminated=false;
        var names=new ArrayList<Long>();
        for(int i=dyn;i<end;i+=16){
            long tag=b.getLong(i),v=b.getLong(i+8);
            if(tag==0){terminated=true;break;}
            if(tag==1){if(names.size()>=128)throw new IOException("invalid_elf");names.add(v);}
            if(tag==5)va=v;
            if(tag==10)sz=v;
            if(tag==14)soname=v;
            if(tag==15||tag==29||tag==22)throw new IOException("elf_search_path");
        }
        if(soname<0)throw new IOException("missing_soname");
        if(!terminated||va<0||sz<1||sz>size)throw new IOException("invalid_elf");
        int strings=-1;
        for(int h:loads){
            long delta=va-b.getLong(h+16);
            if(delta>=0&&delta<=b.getLong(h+32)-sz)
                strings=offset(b.getLong(h+8)+delta,sz,size);
        }
        if(strings<0)throw new IOException("invalid_elf");
        names.add(soname);
        var ids=new ArrayList<String>();
        for(long at:names){
            int i=offset(at,1,(int)sz),stop=i;
            while(stop<sz&&stop-i<=64&&bytes[strings+stop]!=0)stop++;
            if(stop>=sz||stop-i>64)throw new IOException("invalid_soname");
            String id=new String(bytes,strings+i,stop-i,java.nio.charset.StandardCharsets.US_ASCII);
            if(!id.matches("lib[A-Za-z0-9_.+-]+[.]so")||id.contains(".."))throw new IOException("invalid_soname");
            ids.add(id);
        }
        String name=ids.remove(ids.size()-1);
        if(SYSTEM.contains(name)||RESERVED.contains(name)||name.startsWith("libstudio_")||name.contains("+"))throw new IOException("reserved_soname · "+name);
        if(ids.contains("libc++_shared.so"))throw new IOException("shared_stl");
        return new Elf(abi,name,List.copyOf(ids));
    }
    static void validate(String to,byte[] bytes)throws IOException{
        Elf elf=inspect(bytes);
        if(!to.equals(elf.destination()))throw new IOException("elf_target · "+elf.destination());
    }
    static List<Input> resolve(Project p,String abi)throws IOException{
        var all=new LinkedHashMap<String,Input>();
        var missing=new LinkedHashMap<String,String>();
        long bytes=0;
        for(var entry:p.files.entrySet()){
            String path=entry.getKey();
            if(!Project.sharedLibrary(path))continue;
            String[] parts=path.split("/");
            if(!parts[1].equals(missing.computeIfAbsent(parts[4],k->parts[1])))throw new IOException("duplicate_soname · "+parts[4]);
            if(!parts[3].equals(abi))continue;
            var spec=SourceLibrary.installed(p,parts[1]);
            var file=spec.files().stream().filter(item->path.equals(item.path(spec.name()))).findFirst()
                .orElseThrow(()->new IOException("unlisted_library · "+path));
            byte[] data;
            try(var stream=ProjectStorage.open(entry.getValue())){data=stream.readNBytes(LIMIT+1);}
            if((bytes+=data.length)>TOTAL||all.size()>=32)throw new IOException("library_too_large");
            if(!file.sha256().equals(hash(data)))throw new IOException("hash_mismatch · "+path);
            Elf elf=inspect(data);
            if(!elf.destination().equals(file.to()))throw new IOException("elf_target · "+elf.destination());
            if(all.put(elf.name(),new Input(elf,path,file.sha256()))!=null)throw new IOException("duplicate_soname · "+elf.name());
        }
        missing.entrySet().removeIf(item->all.containsKey(item.getKey())&&all.get(item.getKey()).path().startsWith("third_party/"+item.getValue()+"/"));
        if(!missing.isEmpty())throw new IOException("缺少 "+abi+" · "+String.join(", ",missing.keySet()));
        var ordered=new LinkedHashMap<String,Input>();
        for(String name:all.keySet())visit(name,all,new HashSet<>(),ordered);
        return List.copyOf(ordered.values());
    }
    private static void visit(String name,Map<String,Input> all,Set<String> seen,Map<String,Input> done)throws IOException{
        if(SYSTEM.contains(name)||done.containsKey(name))return;
        if(!seen.add(name))throw new IOException("循环依赖 · "+name);
        Input input=all.get(name);
        if(input==null)throw new IOException("请先导入依赖 · "+name);
        for(String dep:input.elf().needed())visit(dep,all,seen,done);
        done.put(name,input);
    }
    static List<File> used(File program,List<Input> inputs)throws IOException{
        if(inputs.isEmpty())return List.of();
        var needed=new HashSet<String>();
        ElfEntry.read(program,needed);
        var files=new ArrayList<File>();
        for(int i=inputs.size()-1;i>=0;i--){
            var item=inputs.get(i);
            if(!needed.contains(item.elf().name()))continue;
            needed.addAll(item.elf().needed());
            files.add(new File(new File(program.getParentFile(),"project"),item.path()));
        }
        Collections.reverse(files);
        return files;
    }
}
