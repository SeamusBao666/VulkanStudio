package dev.vklab.lab;

import android.content.Context;
import android.util.JsonReader;
import android.util.JsonToken;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.*;

final class Project implements RunFiles.Scope {
    static final String ENTRY="main.cpp", VERT="main.vert", FRAG="main.frag";
    // Only legacy JSON is materialized as a single string. ZIP assets are streamed.
    static final int ARCHIVE_LIMIT=28*1024*1024;
    // Capacity tracks this process's managed heap, not the installed physical RAM.
    // Budget for path strings, maps, snapshots, UTF-8 conversion and the editor.
    // Keep the wire limit independent: large projects travel as streaming ZIPs.
    private static final long HEAP=Runtime.getRuntime().maxMemory();
    static final int MAX_FILES=(int)Math.min(Integer.MAX_VALUE/4,Math.max(4096,HEAP/8192));
    static final int MAX_FOLDERS=MAX_FILES, MAX_DEPTH=RunFiles.MAX_DEPTH;
    static final int SOURCE_LIMIT=(int)Math.min(Integer.MAX_VALUE/4,Math.max(LIMIT,HEAP/8));
    static JSONObject capacity(){
        return obj("files",MAX_FILES,"folders",MAX_FOLDERS,"sourceBytes",SOURCE_LIMIT,
                "runtimeEntries",RunFiles.MAX_ENTRIES,"depth",MAX_DEPTH);
    }
    private static String sourceLimit(){
        return "工程文本超过本机预算 · "+(SOURCE_LIMIT>>20)+" MiB";
    }
    static final List<String> NATIVE=List.of("device.hpp",ENTRY,"triangle.vert","triangle.frag","CMakeLists.txt",
        "AndroidManifest.xml","build.gradle","settings.gradle","gradle.properties","README.md");
    private static final List<String> WRAPPER=List.of("gradlew","gradlew.bat","gradle/wrapper/gradle-wrapper.jar",
        "gradle/wrapper/gradle-wrapper.properties");
    private static final Set<String> DEVICE_MODES=Set.of("console","vulkan","cpp");
    final String name,mode;
    WindowSettings window=WindowSettings.DEFAULT;
    final LinkedHashMap<String,String> files;
    final LinkedHashSet<String> folders;
    Project(String name,String mode,Map<String,String> files){
        this(name,mode,files,List.of());
    }
    Project(String name,String mode,Map<String,String> files,Collection<String> folders){
        this.name=name;
        this.mode=DEVICE_MODES.contains(mode)?"cpp":mode;
        this.files=new LinkedHashMap<>(files);
        this.folders=new LinkedHashSet<>(folders);
    }
    private Project withWindow(WindowSettings settings){window=settings;return this;}
    Project renamed(String label){return new Project(label,mode,files,folders).withWindow(window);}
    Project copy(){return renamed(name);}
    boolean onDevice(){return "cpp".equals(mode);}
    // A window is needed only for the Android entry point. Ignore examples in comments and strings.
    private static final java.util.regex.Pattern COMMENTS=java.util.regex.Pattern.compile(
        "(?s)//[^\\n]*|/\\*.*?\\*/|\"(?:\\\\.|[^\"\\\\]++)*+\"");
    private static final java.util.regex.Pattern GRAPHICS=java.util.regex.Pattern.compile(
        "\\bstudio_main\\s*\\([^;{}]*\\)\\s*(?:noexcept\\s*)?\\{");
    private static final java.util.regex.Pattern XR=java.util.regex.Pattern.compile("\\b(?:studio_xr_main|studio_init_openxr)\\s*\\(");
    private static final java.util.regex.Pattern PROGRAM=java.util.regex.Pattern.compile(
        "\\b(?:main|studio_main|studio_spatial_main|studio_xr_main|studio_vr_enter|studio_vr_exit|android_main)\\s*\\([^;{}]*\\)\\s*(?:noexcept\\s*)?(?:->\\s*int\\s*)?\\{");
    private static final java.util.regex.Pattern FENCE=java.util.regex.Pattern.compile("(?m)^[ \\t]*```([^\\r\\n]*)");
    boolean graphics(){return contains(GRAPHICS);}
    private static final java.util.regex.Pattern SPATIAL=java.util.regex.Pattern.compile(
        "\\bstudio_spatial_main\\s*\\([^;{}]*\\)\\s*(?:noexcept\\s*)?\\{");
    private static final java.util.regex.Pattern SPATIAL_CONTEXT=java.util.regex.Pattern.compile(
        "\\bspatial_context\\s*\\(");
    boolean spatial(){return contains(SPATIAL)||contains(SPATIAL_CONTEXT,true);}
    private static final java.util.regex.Pattern VR=java.util.regex.Pattern.compile("\\bstudio_vr_(?:enter|exit)\\s*\\(");
    // UI hints only. Linkage and service selection depend on actual symbols.
    boolean xr(){return contains(XR) || contains(OPENXR_INCLUDE,true);}
    boolean vr(){return contains(VR) || contains(XR);}
    private static final java.util.regex.Pattern OPENXR_INCLUDE=java.util.regex.Pattern.compile(
        "(?m)^[ \\t]*#[ \\t]*include[ \\t]*<openxr/openxr(?:_platform)?\\.h>");
    private boolean contains(java.util.regex.Pattern pattern){return contains(pattern,false);}
    private boolean contains(java.util.regex.Pattern pattern,boolean headers){
        if(!onDevice())return false;
        for(var f:files.entrySet()){
            if(document(f.getKey())||!f.getKey().matches(headers?".*[.](c|cpp|cc|cxx|h|hh|hpp|hxx|inc|inl|tpp)":".*[.](c|cpp|cc|cxx)"))continue;
            if(pattern.matcher(COMMENTS.matcher(f.getValue()).replaceAll(" ")).find())return true;
        }
        return false;
    }
    static boolean imageFile(String path){
        String p=path.toLowerCase(Locale.ROOT);
        return p.endsWith(".png")||p.endsWith(".jpg")||p.endsWith(".jpeg");
    }
    static boolean modelFile(String path){
        String p=path.toLowerCase(Locale.ROOT);
        return p.endsWith(".glb")||p.endsWith(".gltf")||p.endsWith(".bin")||p.endsWith(".ktx")||p.endsWith(".ktx2");
    }
    static boolean audioFile(String path){
        return switch(path.substring(path.lastIndexOf('.')+1).toLowerCase(Locale.ROOT)){
            case "wav","mp3","ogg","flac","m4a","aac","opus" -> path.lastIndexOf('.')>path.lastIndexOf('/');
            default -> false;
        };
    }
    static boolean sharedLibrary(String path){
        return path.endsWith(".so")&&path.matches("third_party/"+LIBRARY_NAME+"/lib/(arm64-v8a|x86_64)/lib[A-Za-z0-9_.-]+[.]so");
    }
    static boolean binaryFile(String path){return imageFile(path)||modelFile(path)||audioFile(path)||sharedLibrary(path);}

    // Slash-delimited relative paths only. Directories and model names allow Chinese characters.
    private static boolean segment(String s){
        if(s.isEmpty()||s.length()>64||s.contains("..")||s.endsWith(".")||s.endsWith(" "))return false;
        String lower=s.toLowerCase(Locale.ROOT);
        if(lower.equals("project.json")||lower.equals("studio.hpp")||lower.matches("studio_.*[.](h|hh|hpp|hxx|inc|inl|tpp)"))
            return false;
        return s.matches("[a-zA-Z0-9_\u3400-\u9fff][a-zA-Z0-9_\u3400-\u9fff. -]*");
    }
    static final String SKILLS=".agents/skills/";
    static boolean skillPath(String path){
        return path!=null&&(path.equals(".agents")||path.startsWith(".agents/"));
    }
    static boolean document(String path){
        return path!=null&&(skillPath(path)||path.toLowerCase(Locale.ROOT).endsWith(".md"));
    }
    boolean hasDocuments(){return files.keySet().stream().anyMatch(Project::document);}
    // A private note can be the only reason a folder exists. Hide its ancestors
    // from AI as well, unless shared with code, runtime assets or an empty folder.
    Set<String> documentFolders(){
        var hidden=new HashSet<String>();
        for(String dir:folders)if(skillPath(dir))hidden.add(dir);
        for(String file:files.keySet())if(document(file))addParents(hidden,file);
        if(hidden.isEmpty())return hidden;
        var visible=new HashSet<String>();
        for(String file:files.keySet())if(!document(file))addParents(visible,file);
        for(String dir:folders)if(!hidden.contains(dir))addParents(visible,dir);
        hidden.removeAll(visible);
        return hidden;
    }
    Project codeOnly(){
        Project code=buildInputs();
        code.folders.removeAll(documentFolders());
        return code;
    }
    // Local compiler inputs keep ordinary folders, including empty ones.
    Project buildInputs(){
        Project code=copy();
        code.files.keySet().removeIf(Project::document);
        code.folders.removeIf(Project::skillPath);
        return code;
    }
    boolean sameContents(Project other){
        return mode.equals(other.mode)&&window.equals(other.window)&&files.equals(other.files)&&folders.equals(other.folders);
    }
    boolean sameCode(Project other){
        if(!name.equals(other.name)||!mode.equals(other.mode)||!window.equals(other.window))return false;
        Project left=buildInputs(),right=other.buildInputs();
        left.files.remove(ApkManifest.FILE);
        right.files.remove(ApkManifest.FILE);
        return left.files.equals(right.files);
    }
    static boolean skillName(String name){
        return name.length()<=64&&name.matches("[a-z0-9]+(?:-[a-z0-9]+)*");
    }
    static boolean folderName(String path){
        if(path==null||path.isEmpty()||path.length()>200)return false;
        String[] parts=path.split("/",-1);
        if(parts.length>MAX_DEPTH)return false;
        int start=0;
        if(parts[0].equals(".agents")){
            if(parts.length>1&&!parts[1].equals("skills"))return false;
            if(parts.length>2&&!skillName(parts[2]))return false;
            start=1;
        }
        for(int i=start;i<parts.length;i++)if(!segment(parts[i]))return false;
        return true;
    }
    static void requireTextFile(String path)throws IOException{
        if(!deviceFileName(path)||binaryFile(path))throw new IOException("需要工程内的源码路径");
    }
    // Shared by interactive tools, model previews and versioned share replies. The caller
    // owns authorization and revision checks. Publish only after checking the entire project.
    static String replaceUnique(String path,String source,String old,String replacement)throws IOException{
        requireTextFile(path);
        if(source==null)throw new IOException("只能修改工程中已有的文本文件。");
        int at=source.indexOf(old);
        if(old.isEmpty()||at<0||source.lastIndexOf(old)!=at)
            throw new IOException(path+" 的修改位置不唯一或原文不匹配，请重新读取最新内容。");
        if((long)source.length()-old.length()+replacement.length()>SOURCE_LIMIT)throw new IOException(sourceLimit());
        return source.substring(0,at)+replacement+source.substring(at+old.length());
    }
    static final String LIBRARY_NAME="[a-z][a-z0-9_-]{0,31}";
    static boolean translationUnit(String path){return path.matches(".*[.](c|cpp|cc|cxx)");}
    static boolean libraryNotice(String path){return path.matches("third_party/"+LIBRARY_NAME+"/LICENSE[.]txt");}
    static boolean deviceFileName(String path){
        if(ApkManifest.FILE.equals(path))return true;
        if(path==null||path.isEmpty()||path.length()>200)return false;
        int slash=path.lastIndexOf('/');
        if(slash>=0&&!folderName(path.substring(0,slash)))return false;
        String file=path.substring(slash+1);
        if(!segment(file))return false;
        if(skillPath(path)){
            if(!path.startsWith(SKILLS)||path.indexOf('/',SKILLS.length())<0)return false;
            if(file.matches(".*[.](txt|yaml|yml|json)"))return true;
        }
        if(sharedLibrary(path)||libraryNotice(path)||path.matches("third_party/"+LIBRARY_NAME+"/library[.]json"))return true;
        return file.toLowerCase(Locale.ROOT).endsWith(".md")||(modelFile(file)||audioFile(file)||
            file.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*[.](c|cpp|cc|cxx|h|hh|hpp|hxx|inc|inl|tpp|vert|frag|comp|(?i:png|jpg|jpeg))"));
    }
    static String assetSymbol(String path){
        StringBuilder id=new StringBuilder();
        if(Character.isDigit(path.charAt(0)))id.append("asset_");
        for(int i=0;i<path.length();i++){
            char c=path.charAt(i);
            if(c>127)id.append('u').append(Integer.toHexString(c));
            else id.append(Character.isLetterOrDigit(c)?c:'_');
        }
        return id.toString();
    }
    private static void addParents(Set<String> dirs,String path){
        for(int i=path.indexOf('/');i>=0;i=path.indexOf('/',i+1))dirs.add(path.substring(0,i));
    }
    // Include implicit parents, and catch file/directory collisions independently of import order.
    private void checkFolders()throws IOException{
        if(folders.size()>MAX_FOLDERS)throw new IOException("文件夹最多 "+MAX_FOLDERS+" 个");
        LinkedHashSet<String> all=new LinkedHashSet<>();
        for(String path:folders){
            if(!folderName(path))throw new IOException("无效的文件夹路径 · "+path);
            addParents(all,path);
            all.add(path);
            if(all.size()>MAX_FOLDERS)throw new IOException("文件夹最多 "+MAX_FOLDERS+" 个");
        }
        for(String file:files.keySet()){
            addParents(all,file);
            if(all.size()>MAX_FOLDERS)throw new IOException("文件夹最多 "+MAX_FOLDERS+" 个");
        }
        for(String dir:all)if(files.containsKey(dir))throw new IOException("路径同时用作文件和目录 · "+dir);
        if(!all.equals(folders)){folders.clear();folders.addAll(all);}
    }
    boolean missingLocalFiles(Project base){
        return onDevice()&&base.files.keySet().stream().anyMatch(path->
            (document(path)||binaryFile(path))&&!files.containsKey(path));
    }
    Project preserveLocalFiles(Project base)throws IOException{
        Project next=copy();
        for(var e:base.files.entrySet())if(document(e.getKey())||binaryFile(e.getKey()))next.files.putIfAbsent(e.getKey(),e.getValue());
        for(String dir:base.folders)if(skillPath(dir))next.folders.add(dir);
        return next.check();
    }
    String source(){return files.get(ENTRY);}
    private boolean separateShader(String path){
        return !onDevice()&&(path.equals(VERT)||path.equals(FRAG));
    }
    // Only the active file changes between tab switches. Account for other text files once.
    int sourceBudget(String active){
        if(separateShader(active))return 16384;
        int remaining=SOURCE_LIMIT;
        for(var e:files.entrySet()){
            String path=e.getKey();
            if(!path.equals(active)&&!binaryFile(path)&&!separateShader(path))
                remaining-=ProjectStorage.sourceBytes(e.getValue());
        }
        return remaining;
    }
    public String key(){return key(name);}
    static String key(String name){return "saved-"+hash(name)+".json";}
    String id(){
        var sorted=new TreeMap<>(files);
        // Bound revision generation even for projects with many megabytes of source.
        sorted.replaceAll((path,data)->ProjectStorage.textHash(data));
        String dirs=folders.isEmpty()?"":new JSONArray(new TreeSet<>(folders)).toString();
        return hash(new JSONObject(sorted).toString()+mode+dirs+(window.equals(WindowSettings.DEFAULT)?"":window.json().toString()));
    }
    JSONObject json(){
        return window.store(obj("name",name,"mode",mode,"files",new JSONObject(files),"folders",new JSONArray(folders)));
    }
    long jsonEstimate(){
        long estimate=1024;
        for(var e:files.entrySet()){
            estimate+=6L*e.getKey().length()+10;
            String data=e.getValue();
            if(!binaryFile(e.getKey()))estimate+=6L*data.length();
            else try{estimate+=8L*((ProjectStorage.size(data)+2)/3);}
            catch(IOException e1){return Long.MAX_VALUE;}
        }
        for(String dir:folders)estimate+=6L*dir.length()+3;
        return estimate;
    }
    boolean needsZip(){return jsonEstimate()>ARCHIVE_LIMIT;}
    JSONObject shareData(){
        if(needsZip())throw new IllegalStateException("大工程请使用 ZIP");
        return context(false);
    }
    // Model prompts contain a path inventory. An edit keeps its original local resources.
    JSONObject context(boolean omitAssets){
        var content=new LinkedHashMap<>(files);
        JSONArray assets=new JSONArray();
        for(String path:files.keySet())if(binaryFile(path)){
            if(omitAssets){assets.put(path);content.remove(path);}
            else if(ProjectStorage.reference(files.get(path))){
                try(InputStream in=ProjectStorage.open(files.get(path))){
                    content.put(path,Base64.getEncoder().encodeToString(in.readAllBytes()));
                }catch(IOException e){throw new UncheckedIOException(e);}
            }
        }
        JSONObject data=obj("format","vkstudio","version",1,"name",name,"mode",mode,
            "files",new JSONObject(content),"folders",new JSONArray(folders));
        if(assets.length()>0)try{data.put("assets",assets);}catch(JSONException e){throw new AssertionError(e);}
        return window.store(data);
    }
    static String asset(Context c,String filename) {
        try(InputStream in=c.getAssets().open(filename)){return new String(in.readAllBytes(),UTF_8);}
        catch(IOException e){throw new IllegalStateException(filename,e);}
    }
    static Project sample(Context c,String stem,String label){
        try{return new Project(label,"cpp",sampleFiles(c,stem,null)).check();}
        catch(IOException e){throw new IllegalStateException(stem,e);}
    }
    // A copy loads everything. A reference lists source paths ("") or reads one exact
    // match. Only names enumerated from the packaged catalog's asset tree are opened.
    static Map<String,String> sampleFiles(Context c,String stem,String wanted)throws IOException{
        var files=new LinkedHashMap<String,String>();
        if(wanted==null||wanted.equals(ENTRY))files.put(ENTRY,asset(c,stem+"/"+ENTRY));
        else if(wanted.isEmpty())files.put(ENTRY,"");
        if(!ENTRY.equals(wanted))sampleFiles(c,stem,"",files,wanted);
        return files;
    }
    private static void sampleFiles(Context c,String stem,String prefix,Map<String,String> files,String wanted)throws IOException{
        String[] entries=c.getAssets().list(stem);
        if(entries==null)throw new IOException(stem);
        for(String name:entries){
            String path=prefix+name;
            if(path.equals(ENTRY))continue;
            String asset=stem+"/"+name;
            String[] children=c.getAssets().list(asset);
            if(children!=null&&children.length>0){
                if(!folderName(path))throw new IOException(path);
                if(wanted==null||wanted.isEmpty()||wanted.startsWith(path+"/"))
                    sampleFiles(c,asset,path+"/",files,wanted);
            }else if(wanted!=null&&(document(path)||binaryFile(path)||!deviceFileName(path)))continue;
            else if(wanted!=null&&wanted.isEmpty())files.put(path,"");
            else if(wanted==null||wanted.equals(path))try(InputStream in=c.getAssets().open(asset)){
                files.put(path,binaryFile(path)?ProjectStorage.read(in,Long.MAX_VALUE,null):text(in.readAllBytes()));
            }
        }
    }
    static boolean validFile(String f) {
        return f.length()<=64&&!f.contains("..")&&!f.equals("studio.hpp")&&
            f.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*[.](c|cpp|cc|cxx|h|hh|hpp|hxx|inc|inl|tpp)");
    }
    private static void checkHeader(String name,String mode,boolean hasEntry,int count)throws IOException{
        if(name.isBlank()||name.length()>40||!UTF_8.newEncoder().canEncode(name)||name.matches("(?s).*[\\p{Cntrl}/\\\\].*"))
            throw new IOException("工程名为 1 至 40 字符，不能含路径或控制符");
        if(!DEVICE_MODES.contains(mode)&&!Set.of("single","course","game","android").contains(mode))
            throw new IOException("未知工程类型");
        if(!hasEntry||count>MAX_FILES)throw new IOException("工程需要 main.cpp，总文件数最多 "+MAX_FILES);
    }
    Project check()throws IOException{return check(null);}
    Project check(ProjectStorage.Batch batch)throws IOException {
        checkHeader(name,mode,files.containsKey(ENTRY),files.size());
        long total=0,inlineLeft=ProjectStorage.INLINE_BUDGET;
        Set<String> symbols=new HashSet<>();
        for(var e:files.entrySet()){
            String n=e.getKey(),s=e.getValue();
            if(n==null||s==null)throw new IOException("文件名或内容无效");
            if(onDevice()){
                if(!deviceFileName(n))throw new IOException("不支持的文件名或保留名 · "+n);
                if(!document(n)&&!sharedLibrary(n)&&(binaryFile(n)||n.matches(".*[.](vert|frag|comp)"))){
                    if(!symbols.add(assetSymbol(n)))throw new IOException("资源名重复 · "+n);
                }
                if(binaryFile(n)){
                    long size=ProjectStorage.size(s,batch);
                    if(size==0)throw new IOException("资源为空 · "+n);
                    s=ProjectStorage.normalize(s,size,inlineLeft,batch);
                    e.setValue(s);
                    if(!ProjectStorage.reference(s))inlineLeft-=size;
                    if(imageFile(n))ProjectStorage.bounds(n,s,batch);
                    continue;
                }
            }
            int bytes=ProjectStorage.sourceBytes(s);
            if(bytes<0)throw new IOException("仅支持 UTF-8 源文件");
            if(!onDevice()&&!NATIVE.contains(n)&&!validFile(n)&&!(deviceFileName(n)&&!binaryFile(n)))
                throw new IOException("不支持的旧版文件名 · "+n);
            if(!separateShader(n))total+=bytes;
            else if(bytes>16384)throw new IOException("旧版着色器超过 16 KiB");
        }
        if(total>SOURCE_LIMIT)throw new IOException(sourceLimit());
        checkFolders();
        return this;
    }
    static LinkedHashSet<String> directories(JSONObject data)throws IOException{
        var dirs=new LinkedHashSet<String>();
        if(!data.has("folders"))return dirs;
        JSONArray paths=data.optJSONArray("folders");
        if(paths==null||paths.length()>MAX_FOLDERS)throw new IOException("folders 需要文件夹路径数组");
        for(int i=0;i<paths.length();i++){
            Object value=paths.opt(i);
            if(!(value instanceof String)||!folderName((String)value)||!dirs.add((String)value))
                throw new IOException("文件夹路径无效或重复");
        }
        return dirs;
    }
    static Project from(JSONObject data)throws IOException{
        try(var batch=new ProjectStorage.Batch()){
            Project result=parse(data,false,batch);
            batch.publish(result);
            return result;
        }
    }
    static Project local(JSONObject data)throws IOException{return parse(data,true,null);}
    private static Project parse(JSONObject data,boolean trusted,ProjectStorage.Batch batch)throws IOException{
        var map=new LinkedHashMap<String,String>();
        JSONObject o=data.optJSONObject("files");
        String mode=data.optString("mode","cpp");
        if(o==null||!o.has(ENTRY)||o.length()>MAX_FILES)throw new IOException("需要 files 和 main.cpp");
        map.put(ENTRY,"");
        for(Iterator<String> it=o.keys();it.hasNext();){
            String key=it.next();
            if(!(o.opt(key) instanceof String))throw new IOException("文件内容必须为文本");
            if(!trusted&&binaryFile(key)&&ProjectStorage.reference(o.optString(key)))
                throw new IOException("外部工程必须提供资源原始内容");
            map.put(key,o.optString(key));
        }
        return new Project(data.optString("name","新工程"),mode,map,directories(data)).withWindow(WindowSettings.from(data)).check(batch);
    }
    // A delayed build must never replace a save that changed since the editor opened it.
    void checkSaveTarget(Context c,Project baseline)throws IOException{
        if(!c.getFileStreamPath(key()).exists())return;
        if(baseline!=null){
            // The on-disk manifest already contains immutable object IDs. Compare those
            // instead of opening thousands of files on the UI thread before every run.
            var manifest=readManifest(c,key());
            JSONObject objects=manifest.optJSONObject("objects");
            if(objects==null){
                Project previous=load(c,key());
                if(previous!=null&&previous.name.equals(name)&&previous.sameContents(baseline))return;
            }else if(name.equals(manifest.optString("name"))&&baseline.mode.equals(manifest.optString("mode"))
                    &&baseline.window.equals(WindowSettings.from(manifest))
                    &&baseline.folders.equals(directories(manifest))&&baseline.files.size()==objects.length()){
                boolean match=true;
                for(var entry:baseline.files.entrySet()){
                    String path=entry.getKey();
                    if(!ProjectStorage.objectId(entry.getValue(),binaryFile(path)).equals(objects.optString(path))){
                        match=false;break;
                    }
                }
                if(match)return;
            }
        }
        throw new IOException(c.getString(R.string.build_save_conflict));
    }
    void save(Context c)throws IOException{
        store(c,"work.json",key());
    }
    void prepareStorage()throws IOException{
        for(var entry:files.entrySet()){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
            ProjectStorage.put(entry.getValue(),binaryFile(entry.getKey()));
        }
    }
    void store(Context c,String... filesToWrite)throws IOException{
        check();
        var objects=new LinkedHashMap<String,String>();
        for(var entry:files.entrySet())
            objects.put(entry.getKey(),ProjectStorage.put(entry.getValue(),binaryFile(entry.getKey())));
        JSONObject manifest=window.store(obj("name",name,"mode",mode,"folders",new JSONArray(folders),"objects",new JSONObject(objects)));
        byte[] data=manifest.toString().getBytes(UTF_8);
        for(String file:filesToWrite){
            Path dst=c.getFileStreamPath(file).toPath(),tmp=c.getFileStreamPath(file+".tmp").toPath();
            Files.write(tmp,data);
            Files.move(tmp,dst,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }
    }
    private static JSONObject readManifest(Context c,String file)throws IOException{
        return decode(new String(Files.readAllBytes(c.getFileStreamPath(file).toPath()),UTF_8));
    }
    record Summary(String name,boolean onDevice,int fileCount){}
    // Listing and filtering do not need to read the contents of every source file and asset.
    // Opening a project still loads and validates all of its objects.
    static Summary summary(Context c,String file){
        try{
            JSONObject manifest=readManifest(c,file);
            JSONObject objects=manifest.optJSONObject("objects");
            if(objects==null){
                Project old=parse(manifest,false,null);
                return new Summary(old.name,old.onDevice(),old.files.size());
            }
            String name=manifest.optString("name"),mode=manifest.optString("mode");
            checkHeader(name,mode,objects.has(ENTRY),objects.length());
            if(!key(name).equals(file))return null;
            return new Summary(name,DEVICE_MODES.contains(mode),objects.length());
        }catch(IOException e){return null;}
    }
    static Project load(Context c,String file){
        try{
            JSONObject manifest=readManifest(c,file);
            JSONObject objects=manifest.optJSONObject("objects");
            if(objects==null)return parse(manifest,false,null); // Pre-0.11 inline project.
            if(objects.length()>MAX_FILES)return null;
            var values=new LinkedHashMap<String,String>();
            var loaded=new HashMap<String,String>();
            for(Iterator<String> it=objects.keys();it.hasNext();){
                String name=it.next(),ref=objects.optString(name);
                if(binaryFile(name)){values.put(name,ref);continue;}
                String value=loaded.get(ref);
                if(value==null)loaded.put(ref,value=ProjectStorage.getText(ref));
                values.put(name,value);
            }
            return new Project(manifest.optString("name"),manifest.optString("mode"),values,directories(manifest)).withWindow(WindowSettings.from(manifest)).check();
        }catch(IOException e){return null;}
    }
    byte[] archive()throws IOException{
        ByteArrayOutputStream b=new ByteArrayOutputStream();
        writeZip(b);
        return b.toByteArray();
    }
    void writeDocument(OutputStream output)throws IOException{
        check();
        String projectInfo=window.store(Protocol.obj("format","vkstudio","version",1,"name",name,
                "mode",mode,"folders",new org.json.JSONArray(folders))).toString();
        output.write((projectInfo.substring(0,projectInfo.length()-1)+",\"files\":{").getBytes(UTF_8));
        boolean first=true;
        for(var entry:files.entrySet()){
            if(!first)output.write(',');
            first=false;
            output.write((JSONObject.quote(entry.getKey())+":").getBytes(UTF_8));
            if(!Project.binaryFile(entry.getKey())){
                output.write(JSONObject.quote(entry.getValue()).getBytes(UTF_8));
                continue;
            }
            output.write('"');
            // Closing the encoder writes the last Base64 quantum, not the rest of the document.
            OutputStream part=new FilterOutputStream(output){
                @Override public void write(byte[] b,int off,int len)throws IOException{out.write(b,off,len);}
                @Override public void close(){}
            };
            try(InputStream in=ProjectStorage.open(entry.getValue());OutputStream encoded=Base64.getEncoder().wrap(part)){
                in.transferTo(encoded);
            }
            output.write('"');
        }
        output.write("}}".getBytes(UTF_8));
    }
    void writeZip(OutputStream output)throws IOException{
        try(ZipOutputStream z=new ZipOutputStream(new BufferedOutputStream(output))){
            writeArchive(z,"");
        }
    }
    void writeArchive(ZipOutputStream z,String prefix)throws IOException{
        check();
        write(z,prefix+"project.json",window.store(obj("format","vkstudio","version",1,"mode",mode,"name",name,
            "folders",new JSONArray(folders))).toString().getBytes(UTF_8));
        for(String path:folders)write(z,prefix+path+"/",new byte[0]);
        for(var e:files.entrySet()){
            String path=e.getKey();
            if(!binaryFile(path)){write(z,prefix+path,e.getValue().getBytes(UTF_8));continue;}
            z.putNextEntry(new ZipEntry(prefix+path));
            try(InputStream in=ProjectStorage.open(e.getValue())){in.transferTo(z);}
            z.closeEntry();
        }
    }
    static void write(ZipOutputStream z,String f,byte[] data)throws IOException{
        z.putNextEntry(new ZipEntry(f)); z.write(data); z.closeEntry();
    }
    static String text(byte[] b)throws IOException{return UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString().replaceFirst("^\uFEFF","");}
    private static String string(JsonReader reader)throws IOException{
        if(reader.peek()!=JsonToken.STRING)throw new IOException("工程字段或文件内容应为字符串");
        return reader.nextString();
    }
    private static JSONArray edits(JsonReader reader)throws IOException,JSONException{
        JSONArray list=new JSONArray();
        reader.beginArray();
        while(reader.hasNext()){
            if(list.length()>=64)throw new IOException("修改片段最多 64 条");
            reader.beginObject();
            JSONObject edit=new JSONObject();
            while(reader.hasNext()){
                String key=reader.nextName();
                if(edit.has(key)||!Set.of("path","old","new").contains(key))
                    throw new IOException("片段字段重复或不支持");
                edit.put(key,string(reader));
            }
            reader.endObject();
            list.put(edit);
        }
        reader.endArray();
        return list;
    }
    // JSONObject silently overwrites duplicate paths. Check keys and sizes while reading
    // external data, before turning it into the same representation as a local project.
    private static JSONObject readFields(JsonReader reader,boolean zip,boolean nested)throws IOException,JSONException{
        JSONObject data=new JSONObject();
        reader.beginObject();
        while(reader.hasNext()){
            String key=reader.nextName();
            if(data.has(key))throw new IOException("工程字段重复 · "+key);
            switch(key){
                case "name","mode","format","template","action","base","message" -> data.put(key,string(reader));
                case "window" -> data.put(key,WindowSettings.read(reader));
                case "project" -> {
                    if(zip||nested)throw new IOException("不支持嵌套多个工程");
                    data.put(key,readFields(reader,false,true));
                }
                case "prompt","开发规范","交付说明" -> {
                    reader.skipValue();
                    data.put(key,true);
                }
                case "edits" -> data.put(key,edits(reader));
                case "version" -> {
                    if(reader.peek()!=JsonToken.NUMBER||!"1".equals(reader.nextString()))
                        throw new IOException("不支持的工程版本");
                    data.put(key,1);
                }
                case "files" -> {
                    if(zip){reader.skipValue();break;}
                    JSONObject files=new JSONObject();
                    boolean array=reader.peek()==JsonToken.BEGIN_ARRAY;
                    if(array)reader.beginArray();else reader.beginObject();
                    while(reader.hasNext()){
                        String path,value;
                        if(array){
                            // Pre-0.18 Chat returned {action:"cpp", files:[{path,source}]}.
                            JSONObject row=new JSONObject();
                            reader.beginObject();
                            while(reader.hasNext()){
                                String field=reader.nextName();
                                if(row.has(field)||!Set.of("path","source").contains(field))throw new IOException("工程文件字段错误");
                                row.put(field,string(reader));
                            }
                            reader.endObject();
                            path=row.getString("path");value=row.getString("source");
                        }else{path=reader.nextName();value=string(reader);}
                        if(files.length()>=MAX_FILES||files.has(path))throw new IOException("文件重复或过多");
                        files.put(path,value);
                    }
                    if(array)reader.endArray();else reader.endObject();
                    data.put(key,files);
                }
                case "folders" -> {
                    JSONArray dirs=new JSONArray();
                    reader.beginArray();
                    while(reader.hasNext()){
                        if(dirs.length()>=MAX_FOLDERS)throw new IOException("文件夹过多");
                        dirs.put(string(reader));
                    }
                    reader.endArray();
                    data.put(key,dirs);
                }
                default -> reader.skipValue();
            }
        }
        reader.endObject();
        return data;
    }
    static JSONObject readMetadata(String text,boolean zip)throws IOException{
        JSONObject data;
        try(JsonReader reader=new JsonReader(new StringReader(text))){
            data=readFields(reader,zip,false);
            if(!zip&&data.has("project")){
                if(!data.has("prompt")||!data.has("开发规范")||!data.has("交付说明")||data.length()!=4)
                    throw new IOException("请只提供一个完整工程或一份 AI 创作包");
                data=data.getJSONObject("project");
                if(!data.has("format")||!data.has("version")||!data.has("files")||data.has("edits")||data.has("action"))
                    throw new IOException("AI 创作包需要完整工程");
            }else if(!zip&&data.has("prompt")&&!data.has("files")&&!data.has("edits")){
                throw new IOException("此 AI 创作包未附工程，请勾选「当前工程」后重新导出");
            }
            if(reader.peek()!=JsonToken.END_DOCUMENT)throw new IOException("工程 JSON 后还有文字");
        }catch(JSONException|IllegalStateException|android.util.MalformedJsonException|EOFException e){
            throw new IOException("工程 JSON 有误，请检查双引号和换行转义",e);
        }
        if((zip||data.has("format"))&&!Set.of("vkstudio","studiolab").contains(data.optString("format"))
                ||zip&&!data.has("version"))throw new IOException("不支持的工程格式或版本");
        if(!zip&&data.has("template")&&!("triangle-v1".equals(data.optString("template"))&&"single".equals(data.optString("mode"))))
            throw new IOException("未知工程模板");
        return data;
    }
    static void applyEdits(JSONObject files,JSONArray edits)throws IOException,JSONException{
        if(edits.length()<1||edits.length()>64)throw new IOException("改动数量不合适，请分几次修改。");
        // Validate all anchors against a working copy. A bad final operation
        // must not change even the pending preview.
        var staged=new LinkedHashMap<String,String>();
        for(int i=0;i<edits.length();i++){
            JSONObject change=edits.getJSONObject(i);
            if(!(change.opt("path") instanceof String path)||!(change.opt("old") instanceof String old)
                    ||!(change.opt("new") instanceof String replacement))throw new IOException("修改片段需要路径、原文和替换文字");
            String source=staged.getOrDefault(path,files.opt(path) instanceof String text?text:null);
            staged.put(path,replaceUnique(path,source,old,replacement));
        }
        for(var entry:staged.entrySet())files.put(entry.getKey(),entry.getValue());
    }
    static Project read(byte[] b)throws IOException{return incoming(b,null).project();}
    // A proposal never executes. A patch is tied to the exact snapshot that was
    // supplied, including hidden documents and assets kept only on this device.
    record Incoming(Project project,JSONArray edits,String message){
        Incoming(Project project,JSONArray edits){this(project,edits,"");}
        boolean patch(){return edits!=null;}
    }
    static Incoming incoming(InputStream input,Project base)throws IOException{
        if(input==null)throw new IOException("无法打开工程");
        BufferedInputStream stream=new BufferedInputStream(input,65536);
        stream.mark(2);
        boolean zip=stream.read()=='P'&&stream.read()=='K';
        stream.reset();
        if(zip)return new Incoming(readZip(stream),null);
        return incoming(stream.readNBytes(ARCHIVE_LIMIT+1),base);
    }
    static Incoming incoming(byte[] b,Project base)throws IOException{return incoming(b,base,false);}
    static Incoming chatReply(String raw,Project snapshot)throws IOException{
        return incoming(raw.getBytes(UTF_8),snapshot,true);
    }
    private static Incoming incoming(byte[] b,Project base,boolean chat)throws IOException{
        if(b.length<2||b[0]!='P'||b[1]!='K'){
            if(b.length==0||b.length>ARCHIVE_LIMIT)throw new IOException("文本文件为空或超过 28 MiB，大工程请使用 ZIP");
            String s=text(b);
            // A chat client may share the whole answer. Never load its surrounding prose or
            // silently pick one of several code blocks as a replacement main.cpp.
            var fence=FENCE.matcher(s);
            if(!s.stripLeading().startsWith("{")&&fence.find()){
                int start=fence.end();
                if(!fence.find()||!fence.group(1).isBlank())throw new IOException("代码块不完整，请只复制一个完整代码块");
                int end=fence.start();
                if(fence.find())throw new IOException("回复包含多个代码块，请只复制一个完整工程或修改片段");
                s=s.substring(start,end).strip();
            }
            if(s.isBlank())throw new IOException("请复制工程 JSON 或 C++ 源码");
            if(s.stripLeading().startsWith("{")){
                JSONObject data=readMetadata(s,false);
                String action=data.optString("action"),message=data.optString("message");
                if("answer".equals(action)){
                    if(!chat&&base==null||message.isBlank()||data.has("edits")||data.has("files"))
                        throw new IOException("答复不能替代工程或附带改动");
                    return new Incoming(null,null,message);
                }
                if(action.isEmpty()||Set.of("cpp","project","full").contains(action)){
                    if(data.has("edits"))throw new IOException("请返回单独的修改片段或完整工程");
                    if(action.equals("cpp")&&!"cpp".equals(data.optString("mode","cpp")))
                        throw new IOException("工程模式与回复类型不符");
                    return new Incoming(from(data),null,message);
                }
                JSONArray changes=data.optJSONArray("edits");
                if(!Set.of("patch","edit").contains(action)||changes==null||data.has("files"))
                    throw new IOException("请返回单独的修改片段或完整工程");
                // Only a legacy Chat edit can omit a revision, because its
                // in-memory request already carries the immutable source.
                boolean legacy=chat&&"edit".equals(action)&&!data.has("base");
                if(base==null||!base.onDevice()||!legacy&&!AiPackage.matchesRevision(base,data.optString("base")))
                    throw new IOException("修改片段与当前工程版本不符。请切回原工程，或附上最新代码重新生成。");
                JSONObject result=base.json();
                try{
                    for(int n=0;n<changes.length();n++){
                        String path=changes.getJSONObject(n).getString("path");
                        if(chat&&document(path))throw new IOException("修改片段不能写入未附的文档或 Skill");
                    }
                    applyEdits(result.getJSONObject("files"),changes);
                }catch(JSONException e){throw new IOException("无法解析修改片段",e);}
                return new Incoming(local(result),changes,message);
            }
            if(chat&&!PROGRAM.matcher(COMMENTS.matcher(s).replaceAll(" ")).find())
                return new Incoming(null,null,s.strip());
            if(s.getBytes(UTF_8).length>SOURCE_LIMIT)throw new IOException(sourceLimit());
            if(base!=null&&!PROGRAM.matcher(COMMENTS.matcher(s).replaceAll(" ")).find())
                throw new IOException("请提供完整 C++ 程序、修改片段 JSON 或工程文件");
            boolean single=s.contains("#ifndef __wasm32__")&&s.contains("vkCreateDevice(")&&s.contains("android_main(");
            if(single)s=s.replace("\r\n","\n");
            String mode=single?"single":s.contains("constexpr int lesson = ")&&s.contains("android_main(")?"course":"cpp";
            return new Incoming(from(obj("name",single?"Hello Vulkan":"导入代码","mode",mode,"files",obj(ENTRY,s))),null);
        }
        return new Incoming(readZip(new ByteArrayInputStream(b)),null);
    }
    // ZipInputStream alone accepts a download cut short between complete entries.
    // Require an end record and check its entry count before accepting a partial project.
    static int zipEnd(ByteBuffer buf)throws IOException{
        int end=buf.limit()-22;
        for(int i=end;i>=Math.max(0,end-65535);i--)
            if(buf.getInt(i)==0x06054b50&&Short.toUnsignedInt(buf.getShort(i+20))==end-i)return i;
        throw new IOException("ZIP 不完整，请重新下载完整工程");
    }
    static int zipEntryCount(byte[] bytes)throws IOException{
        ByteBuffer buf=ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int i=zipEnd(buf),count=Short.toUnsignedInt(buf.getShort(i+10));
        // ZIP64 end record followed by its locator and the legacy end record.
        if(count==65535&&i>=76&&buf.getInt(i-20)==0x07064b50){
            int pos=i-76;
            if(buf.getInt(pos)!=0x06064b50||buf.getLong(pos+4)!=44)throw new IOException("ZIP64 目录无效");
            long actual=buf.getLong(pos+32);
            if(actual<65535||actual>Integer.MAX_VALUE)throw new IOException("ZIP64 文件数无效");
            return (int)actual;
        }
        return count;
    }
    // Preserve the end record check without holding the compressed archive in memory.
    private static final class ZipTail extends FilterInputStream {
        final byte[] ring=new byte[65535+22+76];
        int next,used;
        long remaining;
        ZipTail(InputStream in,long budget){super(in);remaining=budget;}
        @Override public int read()throws IOException{
            byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;
        }
        @Override public int read(byte[] b,int off,int len)throws IOException{
            int n=in.read(b,off,Math.min(len,ring.length));
            if(n<=0)return n;
            if((remaining-=n)<0)throw new IOException("ZIP 超出可用存储空间");
            int first=Math.min(n,ring.length-next);
            System.arraycopy(b,off,ring,next,first);
            System.arraycopy(b,off+first,ring,0,n-first);
            next=(next+n)%ring.length;used=Math.min(used+n,ring.length);
            return n;
        }
        int count()throws IOException{
            byte[] bytes=new byte[used];
            int from=used==ring.length?next:0;
            System.arraycopy(ring,from,bytes,0,used-from);
            System.arraycopy(ring,0,bytes,used-from,from);
            return zipEntryCount(bytes);
        }
    }
    private static Project readZip(InputStream input)throws IOException{
        try(var batch=new ProjectStorage.Batch()){
            Project result=readZip(input,batch);
            batch.publish(result);
            return result;
        }
    }
    private static final Set<String> PACKAGE_DOCS=Set.of("README.md","创作需求.txt","开发规范.md","交付说明.md");
    private static Project readZip(InputStream input,ProjectStorage.Batch batch)throws IOException{
        var map=new LinkedHashMap<String,String>();
        var dirs=new LinkedHashSet<String>();
        var entries=new LinkedHashMap<String,String>();
        String prefix=null;
        long left=ProjectStorage.available();
        int sourceLeft=SOURCE_LIMIT,notesLeft=4*1024*1024,ambiguousBytes=0;
        ZipTail tail=new ZipTail(input,left);
        try(ZipInputStream z=new ZipInputStream(new BufferedInputStream(tail,65536))){
            for(ZipEntry entry;(entry=z.getNextEntry())!=null;){
                String n=entry.getName();
                if(n.length()>266||entries.containsKey(n)||entries.size()>=MAX_FOLDERS+MAX_FILES+WRAPPER.size()+2)
                    throw new IOException("文件路径过长、重复或过多");
                boolean manifest=n.equals("project.json")||n.endsWith("/project.json");
                if(manifest){
                    if(prefix!=null)throw new IOException("ZIP 只能有一个工程");
                    prefix=n.substring(0,n.length()-"project.json".length());
                    if(!prefix.isEmpty()){
                        String root=prefix.substring(0,prefix.length()-1);
                        if(root.contains("/")||!segment(root))throw new IOException("请将工程放在 ZIP 根目录");
                    }
                }
                // A ZIP may wrap the project in one directory, and project.json can
                // follow its assets. Classify SDK libraries before decoding any text.
                // The manifest and final project-relative path are still checked below.
                if(binaryFile(n)||n.endsWith(".so")&&sharedLibrary(n.substring(n.indexOf('/')+1))){
                    String value=ProjectStorage.read(z,left,batch);
                    left-=ProjectStorage.size(value,batch);
                    entries.put(n,value);
                }else{
                    boolean wrapper=WRAPPER.stream().anyMatch(w->n.equals(w)||n.endsWith("/"+w));
                    // A plain project can have the same root Markdown filenames as an AI package.
                    // Decide which budget they consume once the whole ZIP directory is known.
                    boolean ambiguous=PACKAGE_DOCS.contains(n)&&document(n);
                    boolean note=!ambiguous&&PACKAGE_DOCS.contains(n)||n.equals("log.txt");
                    int cap=entry.isDirectory()?0:manifest?SOURCE_LIMIT/2:wrapper?4*1024*1024:note?notesLeft:sourceLeft;
                    if(ambiguous)cap=Math.max(notesLeft,sourceLeft)-ambiguousBytes;
                    if(cap<0)throw new IOException("源码、工程清单或解压数据过大");
                    byte[] bytes=z.readNBytes(cap+1);
                    if(bytes.length>cap||(left-=bytes.length)<0)throw new IOException("源码、工程清单或解压数据过大");
                    if(ambiguous)ambiguousBytes+=bytes.length;
                    else if(note)notesLeft-=bytes.length;
                    else if(!manifest&&!wrapper)sourceLeft-=bytes.length;
                    if(ambiguousBytes>Math.max(notesLeft,sourceLeft))throw new IOException("源码、工程清单或解压数据过大");
                    entries.put(n,wrapper?"":UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
                }
            }
            byte[] drain=new byte[65536];
            while(tail.read(drain)!=-1){} // Central directory may extend past the buffered bytes.
            if(entries.size()!=tail.count())throw new IOException("ZIP 文件清单与内容不符，请重新下载");
        }
        boolean packaged=entries.keySet().containsAll(PACKAGE_DOCS);
        if(ambiguousBytes>(packaged?notesLeft:sourceLeft))throw new IOException(packaged?"创作包说明过大":"源码过大");
        if(packaged&&prefix==null)throw new IOException("此 AI 创作包未附工程，请勾选「当前工程」后重新导出");
        if(prefix==null)throw new IOException("工程 ZIP 缺少 project.json，请让 AI 返回完整工程");
        JSONObject manifest=readMetadata(entries.get(prefix+"project.json").replaceFirst("^\uFEFF",""),true);
        if(manifest.has("edits"))throw new IOException("修改片段请使用 JSON");
        for(var item:entries.entrySet()){
            String path=item.getKey();
            if(packaged&&prefix.equals("project/")&&
               (PACKAGE_DOCS.contains(path)||path.equals("screenshot.png")||path.matches("images/[0-9]{3,6}[.]png")||path.equals("log.txt")))continue;
            if(!path.startsWith(prefix))throw new IOException("ZIP 含工程目录以外的文件 · "+path);
            if(path.equals(prefix)&&!prefix.isEmpty())continue;
            String n=path.substring(prefix.length());
            if(n.endsWith("/")){
                String dir=n.substring(0,n.length()-1);
                if(!folderName(dir)||!dirs.add(dir)||dirs.size()>MAX_FOLDERS)
                    throw new IOException("ZIP 目录无效");
                continue;
            }
            if(WRAPPER.contains(n)||n.equals("project.json"))continue;
            if(!NATIVE.contains(n)&&!deviceFileName(n)&&!validFile(n))throw new IOException("工程路径或文件类型有误");
            map.put(n,item.getValue());
        }
        if(manifest.optString("mode").equals("lesson"))throw new IOException("旧版单帧课程请用 Vulkan Studio 0.2 打开");
        if(Set.of("single","course").contains(manifest.optString("mode")))map.keySet().retainAll(Set.of(ENTRY));
        dirs.addAll(directories(manifest));
        return parse(WindowSettings.from(manifest).store(obj("mode",manifest.optString("mode"),"name",manifest.optString("name"),
            "files",new JSONObject(map),"folders",new JSONArray(dirs))),true,batch);
    }
}
