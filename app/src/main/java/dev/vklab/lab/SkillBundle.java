package dev.vklab.lab;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Portable single-skill ZIP. Resolve names in memory, never against a host directory. */
record SkillBundle(String id,Map<String,String> files,Set<String> folders){
    static final int LIMIT=16*1024*1024, MAX_ARCHIVE_ENTRIES=8192;
    String root(){return Project.SKILLS+id+"/";}
    static SkillBundle from(Project p,String id)throws IOException{
        String root=Project.SKILLS+id+"/";
        var files=new LinkedHashMap<String,String>();
        var dirs=new LinkedHashSet<String>();
        p.files.forEach((path,value)->{if(path.startsWith(root))files.put(path.substring(root.length()),value);});
        for(String dir:p.folders)if(dir.startsWith(root))dirs.add(dir.substring(root.length()));
        return new SkillBundle(id,files,dirs);
    }
    SkillBundle rename(String name)throws IOException{
        var renamed=new LinkedHashMap<>(files);
        renamed.put("SKILL.md",ProjectSkills.parse(id,files.get("SKILL.md"),name));
        ProjectSkills.description(name,renamed.get("SKILL.md"));
        return new SkillBundle(name,renamed,folders);
    }
    Project merge(Project base,boolean replace)throws IOException{
        if(!Project.skillName(id))throw new IOException("Invalid Skill ID");
        ProjectSkills.description(id,files.get("SKILL.md"));
        Project next=base.copy();
        if(next.folders.contains(root().substring(0,root().length()-1))&&!replace)
            throw new IOException("Skill already exists · "+id);
        if(replace)remove(next,id);
        for(String dir:folders)next.folders.add(root()+dir);
        for(var e:files.entrySet())next.files.put(root()+e.getKey(),e.getValue());
        return next.check();
    }
    static void remove(Project p,String id){
        String prefix=Project.SKILLS+id;
        p.files.keySet().removeIf(path->path.startsWith(prefix+"/"));
        p.folders.removeIf(path->path.equals(prefix)||path.startsWith(prefix+"/"));
    }
    long size()throws IOException{
        long bytes=0;
        for(var f:files.entrySet())bytes+=Project.binaryFile(f.getKey())?ProjectStorage.size(f.getValue()):ProjectStorage.sourceBytes(f.getValue());
        return bytes;
    }
    void write(OutputStream out)throws IOException{
        if(size()>LIMIT)throw new IOException("Skill ZIP · 16 MiB");
        try(ZipOutputStream zip=new ZipOutputStream(out)){
            zip.setLevel(Deflater.BEST_SPEED);
            for(String dir:folders)Project.write(zip,id+"/"+dir+"/",new byte[0]);
            for(var f:files.entrySet()){
                String path=f.getKey();
                zip.putNextEntry(new ZipEntry(id+"/"+path));
                if(Project.binaryFile(path)){
                    try(var in=ProjectStorage.open(f.getValue())){in.transferTo(zip);}
                }else zip.write(f.getValue().getBytes(UTF_8));
                zip.closeEntry();
            }
        }
    }
    static SkillBundle read(InputStream source)throws IOException{
        var in=new BufferedInputStream(source);
        in.mark(2);
        boolean zip=in.read()=='P'&&in.read()=='K';
        in.reset();
        if(!zip){
            byte[] bytes=in.readNBytes(LIMIT+1);
            if(bytes.length>LIMIT)throw new IOException("SKILL.md · 16 MiB");
            String text=UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            return new SkillBundle(ProjectSkills.declaredName(text),Map.of("SKILL.md",text),Set.of());
        }
        int max=LIMIT+4*1024*1024;
        byte[] data=in.readNBytes(max+1);
        if(data.length>max)throw new IOException("Skill ZIP · 20 MiB");
        int count=Project.zipEntryCount(data);
        if(count>MAX_ARCHIVE_ENTRIES)throw new IOException("Too many entries");
        var files=new LinkedHashMap<String,String>();
        var dirs=new LinkedHashSet<String>();
        var seen=new HashSet<String>();
        int left=LIMIT;
        try(ZipInputStream z=new ZipInputStream(new ByteArrayInputStream(data))){
            for(ZipEntry e;(e=z.getNextEntry())!=null;){
                String name=e.getName();
                if(!seen.add(name)||seen.size()>count||name.length()>200)throw new IOException("Expected <name>/SKILL.md");
                if(e.isDirectory()){
                    if(z.read()!=-1)throw new IOException("Invalid folder");
                    dirs.add(name.substring(0,name.length()-1));
                    continue;
                }
                byte[] bytes=z.readNBytes(left+1);
                if((left-=bytes.length)<0)throw new IOException("Skill ZIP · 16 MiB");
                files.put(name,Project.binaryFile(name)?Base64.getEncoder().encodeToString(bytes):
                    UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString());
            }
        }
        if(seen.size()!=count||files.isEmpty())throw new IOException("Incomplete ZIP");
        String prefix="",id;
        if(files.containsKey("SKILL.md"))id=ProjectSkills.declaredName(files.get("SKILL.md"));
        else{
            String first=files.keySet().iterator().next();
            int slash=first.indexOf('/');
            if(slash<1)throw new IOException("Expected <name>/SKILL.md");
            id=first.substring(0,slash);
            prefix=id+"/";
            ProjectSkills.description(id,files.get(prefix+"SKILL.md"));
        }
        var bundle=new SkillBundle(id,new LinkedHashMap<>(),new LinkedHashSet<>());
        for(String name:files.keySet()){
            if(!name.startsWith(prefix))throw new IOException("Multiple skill folders");
            String path=name.substring(prefix.length());
            if(!Project.deviceFileName(bundle.root()+path))throw new IOException("Unsupported file · "+name);
            bundle.files.put(path,files.get(name));
        }
        for(String dir:dirs){
            if((dir+"/").equals(prefix))continue;
            if(!dir.startsWith(prefix))throw new IOException("Unexpected folder");
            String relative=dir.substring(prefix.length());
            if(!Project.folderName(bundle.root()+relative))throw new IOException("Invalid folder");
            bundle.folders.add(relative);
        }
        return bundle;
    }
}
