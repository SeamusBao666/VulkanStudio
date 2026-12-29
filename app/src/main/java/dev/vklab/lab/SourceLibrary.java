package dev.vklab.lab;

import android.util.JsonReader;
import android.util.JsonToken;
import dev.vklab.lab.web.PublicAddress;
import dev.vklab.lab.web.PublicWeb;
import dev.vklab.lab.web.WebFailure;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A pinned list of source and Android library files, not a build description. All paths are relative.
 * After import the ordinary project is self-contained. Builds do not consult the network. */
record SourceLibrary(String name,String version,String license,String baseUrl,Map<String,String> requires,
                     List<SourceLibrary.Item> files,String manifest) {
    static final int MANIFEST_LIMIT=32*1024;
    static final int TOTAL_LIMIT=2*1024*1024, FILE_LIMIT=512*1024, FILES=32;
    private static final String VERSION="[0-9][a-zA-Z0-9_.+-]{0,47}";
    static final String PART="[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}";
    private static final String HEADER=".*[.](h|hpp|hh|hxx|inc|inl|tpp)";
    record Item(String from,String to,String sha256){
        boolean binary(){return to.matches(SharedLibraries.DEST);}
        boolean matches(String value){
            try{return value!=null&&ProjectStorage.objectId(value,binary()).equals("@"+sha256);}
            catch(IOException invalid){return false;}
        }
        String path(String name){
            return to.startsWith("include/")?"include/"+name+"/"+to.substring(8):"third_party/"+name+"/"+to;
        }
    }

    static SourceLibrary parse(String text)throws IOException{
        var spec=receipt(text);
        if(spec.baseUrl.isEmpty())throw new IOException("unsafe_base_url");
        return spec;
    }
    static SourceLibrary receipt(String text)throws IOException{
        if(text.length()>MANIFEST_LIMIT||text.getBytes(UTF_8).length>MANIFEST_LIMIT)throw new IOException("manifest_too_large");
        try(JsonReader in=new JsonReader(new StringReader(text))){
            var fields=new HashMap<String,String>();
            var requires=new LinkedHashMap<String,String>();
            var files=new ArrayList<Item>();
            var keys=new HashSet<String>();
            in.beginObject();
            while(in.hasNext()){
                String key=in.nextName();
                if(!keys.add(key))throw new IOException("duplicate_field");
                switch(key){
                    case "name","version","license","baseUrl" -> fields.put(key,string(in));
                    case "requires" -> {
                        readStrings(in,requires);
                        for(var req:requires.entrySet())
                            if(!validName(req.getKey())||!req.getValue().matches(VERSION))throw new IOException("invalid_requirement");
                    }
                    case "files" -> {
                        in.beginArray();
                        while(in.hasNext()){
                            if(files.size()>=FILES)throw new IOException("too_many_files");
                            var item=new HashMap<String,String>();
                            readStrings(in,item);
                            if(!item.keySet().equals(Set.of("from","to","sha256")))throw new IOException("invalid_file");
                            files.add(new Item(item.get("from"),item.get("to"),item.get("sha256")));
                        }
                        in.endArray();
                    }
                    default -> throw new IOException("unknown_field");
                }
            }
            in.endObject();
            if(in.peek()!=JsonToken.END_DOCUMENT||!keys.containsAll(Set.of("name","version","license","files","requires")))throw new IOException("incomplete_manifest");
            String name=fields.get("name"),version=fields.get("version"),license=fields.get("license"),base=fields.getOrDefault("baseUrl","");
            if(!validName(name)||requires.containsKey(name)||!version.matches(VERSION)||
                    !license.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,63}"))throw new IOException("invalid_identity");
            if(!base.isEmpty()&&(base.length()>1024||!base.matches("https://[a-z0-9.-]+/("+PART+"/){0,32}")||base.contains("..")||
                    !base.equals(PublicAddress.normalize(base))||
                    base.startsWith("https://raw.githubusercontent.com/")&&!base.matches(
                        "https://raw[.]githubusercontent[.]com/"+PART+"/"+PART+"/[a-f0-9]{40}/("+PART+"/)*")))
                throw new IOException("unsafe_base_url");
            var library=new SourceLibrary(name,version,license,base,Map.copyOf(requires),List.copyOf(files),text);
            library.validate();
            return library;
        }catch(IllegalStateException|android.util.MalformedJsonException|EOFException bad){
            throw new IOException("invalid_json");
        }
    }
    private static boolean validName(String name){
        return name.matches(Project.LIBRARY_NAME)&&!name.startsWith("studio_")&&
            !Set.of("android","openxr","vulkan","sys","linux","studio").contains(name);
    }
    private static String string(JsonReader in)throws IOException{
        if(in.peek()!=JsonToken.STRING)throw new IOException("expected_string");
        return in.nextString();
    }
    private static void readStrings(JsonReader in,Map<String,String> fields)throws IOException{
        in.beginObject();
        while(in.hasNext())if(fields.put(in.nextName(),string(in))!=null)throw new IOException("duplicate_field");
        in.endObject();
    }

    private static final String NOTICE="(?i)(.*/)?(license|licence|copying|notice)([.](md|txt))?";
    static boolean notice(String path){return path.matches(NOTICE);}
    private void validate()throws IOException{
        var paths=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        var parents=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        boolean notice=false,code=false;
        for(Item item:files){
            String from=item.from(),to=item.to(),path=item.path(name);
            if(from.length()>360||to.length()>200||!from.matches("("+PART+"/){0,32}"+PART)||from.contains("..")||
                !to.matches("("+PART+"/){0,32}"+PART)||to.contains("..")||
                !baseUrl.isEmpty()&&!(baseUrl+from).equals(PublicAddress.normalize(baseUrl+from))||!Project.deviceFileName(path))
                throw new IOException("unsafe_path");
            if(!item.sha256().matches("[a-f0-9]{64}"))throw new IOException("invalid_sha256");
            if(!paths.add(path)||parents.contains(path))throw new IOException("path_collision");
            for(int i=path.indexOf('/');i>=0;i=path.indexOf('/',i+1)){
                String parent=path.substring(0,i);
                if(paths.contains(parent))throw new IOException("path_collision");
                parents.add(parent);
            }
            if(to.equals("LICENSE.txt")&&notice(from))notice=true;
            else if(item.binary()&&from.endsWith(".so"))code=true;
            else if((to.startsWith("include/")&&to.matches(HEADER)||
                    to.startsWith("src/")&&(to.matches(HEADER)||Project.translationUnit(to)))&&
                    from.endsWith(to.substring(to.lastIndexOf('.'))))code=true;
            else throw new IOException("unsupported_file");
        }
        if(!notice||!code)throw new IOException("need_source_and_license");
    }
    List<String> abis(){
        var result=new TreeSet<String>();
        for(var f:files)if(f.binary())result.add(f.to().split("/")[1]);
        return List.copyOf(result);
    }
    String root(){return "third_party/"+name+"/";}
    String receipt(){return root()+"library.json";}
    void checkTarget(Project project)throws IOException{
        if(!project.onDevice())throw new IOException("native_project_required");
        for(String path:List.of("include/"+name, "third_party/"+name)){
            for(String existing:project.folders)
                if(existing.equalsIgnoreCase(path))throw new IOException("already_exists · "+path);
            for(String existing:project.files.keySet())
                if(existing.equalsIgnoreCase(path)||existing.regionMatches(true,0,path+"/",0,path.length()+1))
                    throw new IOException("already_exists · "+path);
        }
        for(var dep:requires.entrySet()){
            String record=project.files.get("third_party/"+dep.getKey()+"/library.json");
            SourceLibrary other=record==null?null:receipt(record);
            if(other==null||!other.name.equals(dep.getKey())||!other.version.equals(dep.getValue()))
                throw new IOException("requires · "+dep.getKey()+" "+dep.getValue());
            for(var item:other.files){
                String value=project.files.get(item.path(other.name));
                if(!item.matches(value))
                    throw new IOException("dependency_modified · "+dep.getKey());
            }
        }
    }

    boolean intact(Project project){
        if(!manifest.equals(project.files.get(receipt())))return false;
        for(Item item:files){
            String value=project.files.get(item.path(name));
            if(!item.matches(value))return false;
        }
        return true;
    }
    static SourceLibrary installed(Project project,String name)throws IOException{
        if(!installed(project).contains(name))throw new IOException("library_not_found");
        var spec=receipt(project.files.get("third_party/"+name+"/library.json"));
        if(!name.equals(spec.name))throw new IOException("invalid_identity");
        return spec;
    }

    static List<String> installed(Project project){
        var names=new ArrayList<String>();
        for(String path:project.files.keySet())
            if(path.matches("third_party/"+Project.LIBRARY_NAME+"/library[.]json"))names.add(path.split("/")[1]);
        return names;
    }

    // A grouped removal is safe only for the recorded bytes. Keep unrelated files,
    // custom directories and dependencies. Manual edits can still use the file tree.
    Project without(Project base)throws IOException{
        if(!manifest.equals(base.files.get(receipt())))throw new IOException("invalid_identity");
        for(String other:installed(base)){
            if(name.equals(other))continue;
            var dependency=receipt(base.files.get("third_party/"+other+"/library.json"));
            if(dependency.requires.containsKey(name))throw new IOException("required_by · "+other);
        }
        var copy=base.copy();
        for(Item item:files){
            String path=item.path(name),value=copy.files.remove(path);
            if(!item.matches(value))
                throw new IOException("dependency_modified · "+path);
        }
        copy.files.remove(receipt());
        // Only prune now-empty ancestors of this library's own files.
        var folders=new TreeSet<String>(Comparator.reverseOrder());
        for(Item item:files){
            String path=item.path(name);
            for(int end=path.lastIndexOf('/');end>=0;end=path.lastIndexOf('/',end-1))
                folders.add(path.substring(0,end));
        }
        for(String folder:folders){
            String prefix=folder+"/";
            if(copy.files.keySet().stream().noneMatch(path->path.startsWith(prefix))&&
                copy.folders.stream().noneMatch(path->path.startsWith(prefix)))copy.folders.remove(folder);
        }
        return copy.check();
    }

    /** Only after user review. The worker builds a private candidate and never mutates the live project. */
    Project download(Project snapshot,PublicWeb web)throws WebFailure{
        if(baseUrl.isEmpty())throw new WebFailure("unsafe_base_url",0);
        try{return assemble(snapshot,item->item.binary()?web.sharedLibrary(baseUrl+item.from):web.sourceFile(baseUrl+item.from));}
        catch(WebFailure transport){throw transport;}
        catch(IOException invalid){throw new WebFailure(invalid.getMessage(),0);}
    }
    interface Input {byte[] read(Item item)throws IOException;}
    Project assemble(Project snapshot,Input source)throws IOException{
        checkTarget(snapshot);
        var candidate=snapshot.copy();
        int total=0,nativeBytes=0;
        for(Item item:files){
            byte[] data=source.read(item);
            if(item.binary()){
                if(data==null||data.length>SharedLibraries.LIMIT||(nativeBytes+=data.length)>SharedLibraries.TOTAL)
                    throw new IOException("library_too_large");
                if(!SharedLibraries.hash(data).equals(item.sha256))throw new IOException("hash_mismatch · "+item.to);
                SharedLibraries.validate(item.to,data);
                for(String existing:candidate.files.keySet())if(Project.sharedLibrary(existing)&&
                        (existing.endsWith("/"+item.to)||!existing.startsWith(root())&&existing.endsWith(item.to.substring(item.to.lastIndexOf('/')))))
                    throw new IOException("already_exists · "+existing);
                candidate.files.put(item.path(name),ProjectStorage.read(new ByteArrayInputStream(data),data.length,null));
                continue;
            }
            if(data==null||data.length>FILE_LIMIT)throw new IOException("invalid_file · "+item.to);
            if((total+=data.length)>TOTAL_LIMIT)throw new IOException("library_too_large");
            String value;
            try{value=UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();}
            catch(IOException invalid){throw new IOException("invalid_utf8 · "+item.to);}
            if(value.startsWith("\uFEFF")||value.isBlank()||value.startsWith("#!")||value.startsWith("%PDF")||
                    value.startsWith("\u007fELF")||value.startsWith("PK\003\004")||
                    value.startsWith("version https://git-lfs.github.com/spec/")||value.indexOf('\0')!=-1)
                throw new IOException("invalid_source · "+item.to);
            if(!ProjectStorage.textHash(value).equals(item.sha256))throw new IOException("hash_mismatch · "+item.to);
            candidate.files.put(item.path(name),value);
        }
        candidate.files.put(receipt(),manifest);
        try{return candidate.check();}
        catch(IOException invalid){throw new IOException("invalid_project");}
    }
}
