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

final class Project {
    static final String ENTRY="main.cpp", VERT="main.vert", FRAG="main.frag";
    // JSON can escape every '/' in Base64. Bound both the ZIP itself and its inflated data.
    static final int ARCHIVE_LIMIT=28*1024*1024, ZIP_LIMIT=12*1024*1024;
    static final int IMAGE_LIMIT=1024*1024, MODEL_LIMIT=8*1024*1024;
    private static final int MAX_FILES=32, MAX_FOLDERS=256, MAX_DEPTH=8;
    static final List<String> NATIVE=List.of("device.hpp",ENTRY,"triangle.vert","triangle.frag","CMakeLists.txt",
        "AndroidManifest.xml","build.gradle","settings.gradle","gradle.properties","README.md");
    private static final List<String> WRAPPER=List.of("gradlew","gradlew.bat","gradle/wrapper/gradle-wrapper.jar",
        "gradle/wrapper/gradle-wrapper.properties");
    final String name,mode;
    final LinkedHashMap<String,String> files;
    final LinkedHashSet<String> folders;
    Project(String name,String mode,Map<String,String> files){
        this(name,mode,files,List.of());
    }
    Project(String name,String mode,Map<String,String> files,Collection<String> folders){
        this.name=name;
        this.mode=Set.of("console","vulkan","cpp").contains(mode)?"cpp":mode;
        this.files=new LinkedHashMap<>(files);
        this.folders=new LinkedHashSet<>(folders);
    }
    Project copy(){return new Project(name,mode,files,folders);}
    boolean onDevice(){return "cpp".equals(mode);}
    // A window is needed only for the Android entry point. Ignore examples in comments and strings.
    private static final java.util.regex.Pattern COMMENTS=java.util.regex.Pattern.compile(
        "(?s)//[^\\n]*|/\\*.*?\\*/|\"(?:\\\\.|[^\"\\\\]++)*+\"");
    private static final java.util.regex.Pattern GRAPHICS=java.util.regex.Pattern.compile(
        "\\bstudio_main\\s*\\([^;{}]*\\)\\s*(?:noexcept\\s*)?\\{");
    private static final java.util.regex.Pattern XR=java.util.regex.Pattern.compile("\\b(?:studio_xr_main|studio_init_openxr)\\s*\\(");
    private static final java.util.regex.Pattern PROGRAM=java.util.regex.Pattern.compile(
        "\\b(?:main|studio_main|studio_xr_main|studio_vr_enter|studio_vr_exit|android_main)\\s*\\([^;{}]*\\)\\s*(?:noexcept\\s*)?(?:->\\s*int\\s*)?\\{");
    private static final java.util.regex.Pattern FENCE=java.util.regex.Pattern.compile("(?m)^[ \\t]*```([^\\r\\n]*)");
    boolean graphics(){return contains(GRAPHICS);}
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
            if(!f.getKey().matches(headers?".*[.](cpp|cc|cxx|h|hh|hpp)":".*[.](cpp|cc|cxx)"))continue;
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
    static boolean binaryFile(String path){return imageFile(path)||modelFile(path);}

    // Slash-delimited relative paths only. Directories and model names allow Chinese characters.
    private static boolean segment(String s){
        if(s.isEmpty()||s.length()>64||s.contains("..")||s.endsWith(".")||s.endsWith(" "))return false;
        String lower=s.toLowerCase(Locale.ROOT);
        if(lower.equals("project.json")||lower.equals("studio.hpp")||lower.matches("studio_.*[.](h|hh|hpp)"))
            return false;
        return s.matches("[a-zA-Z0-9_\u3400-\u9fff][a-zA-Z0-9_\u3400-\u9fff. -]*");
    }
    static boolean folderName(String path){
        if(path==null||path.isEmpty()||path.length()>200)return false;
        String[] parts=path.split("/",-1);
        if(parts.length>MAX_DEPTH)return false;
        for(String s:parts)if(!segment(s))return false;
        return true;
    }
    static boolean deviceFileName(String path){
        if(path==null||path.isEmpty()||path.length()>200)return false;
        int slash=path.lastIndexOf('/');
        if(slash>=0&&!folderName(path.substring(0,slash)))return false;
        String file=path.substring(slash+1);
        return segment(file)&&(modelFile(file)||
            file.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*[.](cpp|cc|cxx|h|hh|hpp|vert|frag|comp|(?i:png|jpg|jpeg))"));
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
        }
        for(String file:files.keySet())addParents(all,file);
        if(all.size()>MAX_FOLDERS)throw new IOException("文件夹最多 "+MAX_FOLDERS+" 个");
        for(String dir:all)if(files.containsKey(dir))throw new IOException("路径同时用作文件和目录 · "+dir);
        if(!all.equals(folders)){folders.clear();folders.addAll(all);}
    }
    String source(){return files.get(ENTRY);}
    private boolean separateShader(String path){
        return !onDevice()&&(path.equals(VERT)||path.equals(FRAG));
    }
    // Only the active file changes between tab switches. Account for other text files once.
    int sourceBudget(String active){
        if(separateShader(active))return 16384;
        int remaining=LIMIT;
        for(var e:files.entrySet()){
            String path=e.getKey();
            if(!path.equals(active)&&!binaryFile(path)&&!separateShader(path))
                remaining-=e.getValue().getBytes(UTF_8).length;
        }
        return remaining;
    }
    String key(){return key(name);}
    static String key(String name){return "saved-"+hash(name)+".json";}
    String id(){
        var sorted=new TreeMap<>(files);
        // Avoid quoting multi-megabyte models when obtaining the current revision.
        sorted.replaceAll((path,data)->modelFile(path)?hash(data):data);
        String dirs=folders.isEmpty()?"":new JSONArray(new TreeSet<>(folders)).toString();
        return hash(new JSONObject(sorted).toString()+mode+dirs);
    }
    JSONObject json(){
        return obj("name",name,"mode",mode,"files",new JSONObject(files),"folders",new JSONArray(folders));
    }
    JSONObject shareData(){
        return obj("format","vkstudio","version",1,"name",name,"mode",mode,
            "files",new JSONObject(files),"folders",new JSONArray(folders));
    }
    static String asset(Context c,String filename) {
        try(InputStream in=c.getAssets().open(filename)){return new String(in.readAllBytes(),UTF_8);}
        catch(IOException e){throw new IllegalStateException(filename,e);}
    }
    static Project sample(Context c,String stem,String label){
        var files=new LinkedHashMap<String,String>();
        try{
            files.put(ENTRY,asset(c,stem+"/"+ENTRY));
            sampleFiles(c,stem,"",files);
            return new Project(label,"cpp",files).check();
        }catch(IOException e){throw new IllegalStateException(stem,e);}
    }
    private static void sampleFiles(Context c,String stem,String prefix,Map<String,String> files)throws IOException{
        String[] entries=c.getAssets().list(stem);
        if(entries==null)throw new IOException(stem);
        for(String name:entries){
            String path=prefix+name;
            if(path.equals(ENTRY))continue;
            String asset=stem+"/"+name;
            String[] children=c.getAssets().list(asset);
            if(children!=null&&children.length>0){
                if(!folderName(path))throw new IOException(path);
                sampleFiles(c,asset,path+"/",files);
            }else try(InputStream in=c.getAssets().open(asset)){
                byte[] b=in.readAllBytes();
                files.put(path,binaryFile(path)?Base64.getEncoder().encodeToString(b):text(b));
            }
        }
    }
    static boolean validFile(String f) {
        return f.length()<=64&&!f.contains("..")&&!f.equals("studio.hpp")&&
            f.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*[.](cpp|cc|cxx|h|hh|hpp)");
    }
    static byte[] decodeBinary(String path,String data,int limit)throws IOException{
        if(data.length()>4*((limit+2)/3))throw new IOException("资源超过大小限制 · "+path);
        try{
            byte[] bytes=Base64.getDecoder().decode(data);
            if(bytes.length==0||bytes.length>limit)throw new IOException("资源为空或过大 · "+path);
            return bytes;
        }catch(IllegalArgumentException e){throw new IOException("资源 Base64 格式无效 · "+path);}
    }
    Project check()throws IOException {
        if(name.isBlank()||name.length()>40||!UTF_8.newEncoder().canEncode(name)||name.matches("(?s).*[\\p{Cntrl}/\\\\].*"))
            throw new IOException("工程名为 1 至 40 字符，不能含路径或控制符");
        if(!onDevice()&&!Set.of("single","course","game","android").contains(mode))
            throw new IOException("未知工程类型");
        if(!files.containsKey(ENTRY)||files.size()>MAX_FILES)throw new IOException("工程需要 main.cpp，总文件数最多 32");
        int total=0,pixels=0,imageBytes=0,modelBytes=0;
        Set<String> symbols=new HashSet<>();
        for(var e:files.entrySet()){
            String n=e.getKey(),s=e.getValue();
            if(n==null||s==null)throw new IOException("文件名或内容无效");
            if(onDevice()){
                if(!deviceFileName(n))throw new IOException("不支持的文件名或保留名 · "+n);
                if(binaryFile(n)||n.matches(".*[.](vert|frag|comp)")){
                    if(!symbols.add(assetSymbol(n)))throw new IOException("资源名重复 · "+n);
                }
                if(modelFile(n)){
                    modelBytes+=decodeBinary(n,s,MODEL_LIMIT).length;
                    if(modelBytes>MODEL_LIMIT)throw new IOException("模型合计最多 8 MiB");
                    continue;
                }
                if(imageFile(n)){
                    byte[] b=decodeBinary(n,s,IMAGE_LIMIT);
                    if((imageBytes+=b.length)>1572864)throw new IOException("图片合计最多 1.5 MiB");
                    android.graphics.BitmapFactory.Options o=new android.graphics.BitmapFactory.Options();
                    o.inJustDecodeBounds=true;
                    android.graphics.BitmapFactory.decodeByteArray(b,0,b.length,o);
                    if(!(n.toLowerCase(Locale.ROOT).endsWith(".png")?"image/png":"image/jpeg").equals(o.outMimeType)||o.outWidth<1||o.outHeight<1)
                        throw new IOException("图片无效或后缀不符 · "+n);
                    if(o.outWidth>1024||o.outHeight>1024||(pixels+=o.outWidth*o.outHeight)>1500000)
                        throw new IOException("图片单边最多 1024，合计最多 150 万像素");
                    continue;
                }
            }
            int bytes=s.getBytes(UTF_8).length;
            if(s.indexOf(0)>=0||!UTF_8.newEncoder().canEncode(s))throw new IOException("仅支持 UTF-8 源文件");
            if(!onDevice()&&!NATIVE.contains(n)&&!validFile(n)&&!(deviceFileName(n)&&!binaryFile(n)))
                throw new IOException("不支持的旧版文件名 · "+n);
            if(!separateShader(n))total+=bytes;
            else if(bytes>16384)throw new IOException("旧版着色器超过 16 KiB");
        }
        if(total>LIMIT)throw new IOException("工程源码总量超过 256 KiB");
        checkFolders();
        return this;
    }
    private static LinkedHashSet<String> directories(JSONObject data)throws IOException{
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
        var map=new LinkedHashMap<String,String>();
        JSONObject o=data.optJSONObject("files");
        String mode=data.optString("mode","cpp");
        if(o==null||!o.has(ENTRY)||o.length()>MAX_FILES)throw new IOException("需要 files 和 main.cpp");
        map.put(ENTRY,"");
        for(Iterator<String> it=o.keys();it.hasNext();){
            String key=it.next();
            if(!(o.opt(key) instanceof String))throw new IOException("文件内容必须为文本");
            map.put(key,o.optString(key));
        }
        return new Project(data.optString("name","新工程"),mode,map,directories(data)).check();
    }
    void store(Context c,String file)throws IOException {
        check();
        Path dst=c.getFileStreamPath(file).toPath(),tmp=c.getFileStreamPath(file+".tmp").toPath();
        Files.write(tmp,json().toString().getBytes(UTF_8));
        Files.move(tmp,dst,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    static Project load(Context c,String file){
        try{return from(decode(new String(Files.readAllBytes(c.getFileStreamPath(file).toPath()),UTF_8)));}
        catch(IOException e){return null;}
    }
    byte[] archive()throws IOException{
        ByteArrayOutputStream b=new ByteArrayOutputStream();
        try(ZipOutputStream z=new ZipOutputStream(b)){
            writeArchive(z,"");
        }
        return b.toByteArray();
    }
    void writeArchive(ZipOutputStream z,String prefix)throws IOException{
        check();
        write(z,prefix+"project.json",obj("format","vkstudio","version",1,"mode",mode,"name",name,
            "folders",new JSONArray(folders)).toString().getBytes(UTF_8));
        for(String path:folders)write(z,prefix+path+"/",new byte[0]);
        for(var e:files.entrySet())write(z,prefix+e.getKey(),binaryFile(e.getKey())
            ?Base64.getDecoder().decode(e.getValue()):e.getValue().getBytes(UTF_8));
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
    private static JSONObject readMetadata(String text,boolean zip)throws IOException{
        JSONObject data=new JSONObject();
        try(JsonReader reader=new JsonReader(new StringReader(text))){
            reader.beginObject();
            while(reader.hasNext()){
                String key=reader.nextName();
                if(data.has(key))throw new IOException("工程字段重复 · "+key);
                switch(key){
                    case "name","mode","format","template","action","base" -> data.put(key,string(reader));
                    case "edits" -> data.put(key,edits(reader));
                    case "version" -> {
                        if(reader.peek()!=JsonToken.NUMBER||!"1".equals(reader.nextString()))
                            throw new IOException("不支持的工程版本");
                        data.put(key,1);
                    }
                    case "files" -> {
                        if(zip){reader.skipValue();break;}
                        JSONObject files=new JSONObject();
                        reader.beginObject();
                        while(reader.hasNext()){
                            String path=reader.nextName();
                            if(files.length()>=MAX_FILES||files.has(path))throw new IOException("文件重复或过多");
                            files.put(path,string(reader));
                        }
                        reader.endObject();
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
    static Project read(byte[] b)throws IOException{return incoming(b,null).project();}
    record Incoming(Project project,JSONArray edits){}
    static Incoming incoming(byte[] b,Project base)throws IOException{
        if(b.length==0||b.length>ARCHIVE_LIMIT)throw new IOException("文件为空或过大");
        if(b.length<2||b[0]!='P'||b[1]!='K'){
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
                if(!data.has("edits")&&!"edit".equals(data.optString("action")))
                    return new Incoming(from(data),null);
                JSONArray changes=data.optJSONArray("edits");
                if(!"edit".equals(data.optString("action"))||changes==null||data.has("files"))
                    throw new IOException("请返回单独的修改片段或完整工程");
                if(base==null||!base.onDevice()||!AiPackage.revision(base).equals(data.optString("base")))
                    throw new IOException("修改片段与当前工程版本不符。请切回原工程，或附上最新代码重新生成。");
                JSONObject result=base.json();
                try{StudioAi.applyEdits(result.getJSONObject("files"),changes);}
                catch(JSONException e){throw new IOException("无法解析修改片段",e);}
                return new Incoming(from(result),changes);
            }
            if(s.getBytes(UTF_8).length>LIMIT)throw new IOException("工程源码总量超过 256 KiB");
            if(base!=null&&!PROGRAM.matcher(COMMENTS.matcher(s).replaceAll(" ")).find())
                throw new IOException("请提供完整 C++ 程序、修改片段 JSON 或工程文件");
            boolean single=s.contains("#ifndef __wasm32__")&&s.contains("vkCreateDevice(")&&s.contains("android_main(");
            if(single)s=s.replace("\r\n","\n");
            String mode=single?"single":s.contains("constexpr int lesson = ")&&s.contains("android_main(")?"course":"cpp";
            return new Incoming(from(obj("name",single?"Hello Vulkan":"导入代码","mode",mode,"files",obj(ENTRY,s))),null);
        }
        return new Incoming(readZip(b),null);
    }
    // ZipInputStream alone accepts a download cut short between complete entries.
    // Require an end record and check its entry count before accepting a partial project.
    private static int zipEntryCount(byte[] bytes)throws IOException{
        ByteBuffer buf=ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int end=bytes.length-22;
        for(int i=end;i>=Math.max(0,end-65535);i--){
            if(buf.getInt(i)==0x06054b50&&Short.toUnsignedInt(buf.getShort(i+20))==end-i)
                return Short.toUnsignedInt(buf.getShort(i+10));
        }
        throw new IOException("ZIP 不完整，请重新下载完整工程");
    }
    private static Project readZip(byte[] b)throws IOException{
        var map=new LinkedHashMap<String,String>();
        var dirs=new LinkedHashSet<String>();
        // Resolve a single optional enclosing folder before validating the relative project paths.
        // No archive entry is ever extracted to disk.
        var entries=new LinkedHashMap<String,byte[]>();
        String prefix=null;
        if(b.length>ZIP_LIMIT)throw new IOException("ZIP 最大 12 MiB");
        int count=zipEntryCount(b);
        int left=ZIP_LIMIT;
        try(ZipInputStream z=new ZipInputStream(new ByteArrayInputStream(b))){
            for(ZipEntry entry;(entry=z.getNextEntry())!=null;){
                String n=entry.getName();
                if(n.length()>266||entries.containsKey(n)||entries.size()>=MAX_FOLDERS+MAX_FILES+WRAPPER.size()+2)
                    throw new IOException("文件路径过长、重复或过多");
                if(n.equals("project.json")||n.endsWith("/project.json")){
                    if(prefix!=null)throw new IOException("ZIP 只能有一个工程");
                    prefix=n.substring(0,n.length()-"project.json".length());
                    if(!prefix.isEmpty()){
                        String root=prefix.substring(0,prefix.length()-1);
                        if(root.contains("/")||!segment(root))throw new IOException("请将工程放在 ZIP 根目录");
                    }
                }
                int cap=entry.isDirectory()?0:imageFile(n)?IMAGE_LIMIT:modelFile(n)?MODEL_LIMIT:LIMIT;
                byte[] data=z.readNBytes(Math.min(left,cap)+1);
                if(data.length>cap||(left-=data.length)<0)throw new IOException("文件或工程过大");
                entries.put(n,data);
            }
        }
        if(entries.size()!=count)throw new IOException("ZIP 文件清单与内容不符，请重新下载");
        if(prefix==null)throw new IOException("工程 ZIP 缺少 project.json，请让 AI 返回完整工程");
        JSONObject manifest=readMetadata(text(entries.get(prefix+"project.json")),true);
        if(manifest.has("edits"))throw new IOException("修改片段请使用 JSON");
        for(var item:entries.entrySet()){
            String path=item.getKey();
            if(!path.startsWith(prefix))throw new IOException("请只打包工程目录里的文件，不要附带创作说明");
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
            byte[] data=item.getValue();
            map.put(n,binaryFile(n)?Base64.getEncoder().encodeToString(data):
                UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString());
        }
        if(manifest.optString("mode").equals("lesson"))throw new IOException("旧版单帧课程请用 Vulkan Studio 0.2 打开");
        if(Set.of("single","course").contains(manifest.optString("mode")))map.keySet().retainAll(Set.of(ENTRY));
        dirs.addAll(directories(manifest));
        return from(obj("mode",manifest.optString("mode"),"name",manifest.optString("name"),
            "files",new JSONObject(map),"folders",new JSONArray(dirs)));
    }
}
