package dev.vklab.lab;

import android.content.Context;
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
    static final int ARCHIVE_LIMIT=5*1024*1024, ZIP_LIMIT=2*1024*1024, IMAGE_LIMIT=1024*1024;
    static final List<String> NATIVE=List.of("device.hpp",ENTRY,"triangle.vert","triangle.frag","CMakeLists.txt",
        "AndroidManifest.xml","build.gradle","settings.gradle","gradle.properties","README.md");
    private static final List<String> WRAPPER=List.of("gradlew","gradlew.bat","gradle/wrapper/gradle-wrapper.jar",
        "gradle/wrapper/gradle-wrapper.properties");
    final String name,mode;
    final LinkedHashMap<String,String> files;
    Project(String name,String mode,Map<String,String> files){
        this.name=name;
        this.mode=Set.of("console","vulkan","cpp").contains(mode)?"cpp":mode;
        this.files=new LinkedHashMap<>(files);
    }
    Project copy(){return new Project(name,mode,files);}
    boolean onDevice(){return "cpp".equals(mode);}
    // A window is needed only for the Android entry point. Ignore examples in comments and strings.
    private static final java.util.regex.Pattern COMMENTS=java.util.regex.Pattern.compile(
        "(?s)//[^\\n]*|/\\*.*?\\*/|\"(?:\\\\.|[^\"\\\\]++)*+\"");
    private static final java.util.regex.Pattern GRAPHICS=java.util.regex.Pattern.compile(
        "\\bstudio_main\\s*\\([^;{}]*\\)\\s*(?:noexcept\\s*)?\\{");
    boolean graphics(){
        if(!onDevice())return false;
        for(var f:files.entrySet()){
            if(!f.getKey().matches(".*[.](cpp|cc|cxx)"))continue;
            if(GRAPHICS.matcher(COMMENTS.matcher(f.getValue()).replaceAll(" ")).find())return true;
        }
        return false;
    }
    static boolean imageFile(String n){return n.endsWith(".png")||n.endsWith(".jpg")||n.endsWith(".jpeg");}
    static boolean deviceFileName(String n){
        return n.length()<=64&&!n.contains("..")&&!n.equals("studio.hpp")&&!n.matches("studio_.*[.](h|hh|hpp)")&&
            n.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*[.](cpp|cc|cxx|h|hh|hpp|vert|frag|comp|png|jpg|jpeg)");
    }
    String source(){return files.get(ENTRY);}
    String key(){return "saved-"+hash(name)+".json";}
    String id(){return hash(new JSONObject(new TreeMap<>(files)).toString()+mode);}
    JSONObject json(){return obj("name",name,"mode",mode,"files",new JSONObject(files));}
    JSONObject shareData(){
        return obj("format","vkstudio","version",1,"name",name,"mode",mode,"files",new JSONObject(files));
    }
    static String asset(Context c,String filename) {
        try(InputStream in=c.getAssets().open(filename)){return new String(in.readAllBytes(),UTF_8);}
        catch(IOException e){throw new IllegalStateException(filename,e);}
    }
    static Project sample(Context c,String stem,String label){
        var files=new LinkedHashMap<String,String>();
        try{
            files.put(ENTRY,asset(c,stem+"/"+ENTRY));
            String[] entries=c.getAssets().list(stem);
            if(entries==null)throw new IOException(stem);
            for(String n:entries){
                if(n.equals(ENTRY))continue;
                try(InputStream in=c.getAssets().open(stem+"/"+n)){
                    byte[] b=in.readAllBytes();
                    files.put(n,imageFile(n)?Base64.getEncoder().encodeToString(b):text(b));
                }
            }
            return new Project(label,"cpp",files).check();
        }catch(IOException e){throw new IllegalStateException(stem,e);}
    }
    static boolean validFile(String f) {
        return f.length()<=64&&!f.contains("..")&&!f.equals("studio.hpp")&&
            f.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*[.](cpp|cc|cxx|h|hh|hpp)");
    }
    Project check()throws IOException {
        if(name.isBlank()||name.length()>40||name.matches("(?s).*[\\p{Cntrl}/\\\\].*"))
            throw new IOException("工程名为 1 至 40 字符，不能含路径或控制符");
        if(!onDevice()&&!Set.of("single","course","game","android").contains(mode))
            throw new IOException("未知工程类型");
        if(!files.containsKey(ENTRY)||files.size()>32)throw new IOException("工程需要 main.cpp，总文件数最多 32");
        int total=0,pixels=0,imageBytes=0;
        Set<String> symbols=new HashSet<>();
        for(var e:files.entrySet()){
            String n=e.getKey(),s=e.getValue();
            if(onDevice()){
                if(!deviceFileName(n))throw new IOException("不支持的文件名或保留名 · "+n);
                if(!validFile(n)){
                    String id=n.replace('.','_').replace('-','_');
                    if(Character.isDigit(id.charAt(0)))id="asset_"+id;
                    if(!symbols.add(id))throw new IOException("资源名重复 · "+n);
                }
                if(imageFile(n)){
                    if(s.length()>1398104)throw new IOException("单张图片最多 1 MiB");
                    byte[] b;
                    try{b=Base64.getDecoder().decode(s);}catch(IllegalArgumentException ex){throw new IOException("图片 Base64 格式无效 · "+n);}
                    if(b.length>IMAGE_LIMIT||(imageBytes+=b.length)>1572864)throw new IOException("单张图片最多 1 MiB，合计最多 1.5 MiB");
                    android.graphics.BitmapFactory.Options o=new android.graphics.BitmapFactory.Options();
                    o.inJustDecodeBounds=true;
                    android.graphics.BitmapFactory.decodeByteArray(b,0,b.length,o);
                    if(!(n.endsWith(".png")?"image/png":"image/jpeg").equals(o.outMimeType)||o.outWidth<1||o.outHeight<1)
                        throw new IOException("图片无效或后缀不符 · "+n);
                    if(o.outWidth>1024||o.outHeight>1024||(pixels+=o.outWidth*o.outHeight)>1500000)
                        throw new IOException("图片单边最多 1024，合计最多 150 万像素");
                    continue;
                }
            }
            int bytes=s.getBytes(UTF_8).length;
            if(s.indexOf(0)>=0||!UTF_8.newEncoder().canEncode(s))throw new IOException("仅支持 UTF-8 源文件");
            if(!onDevice()&&!deviceFileName(n)&&!NATIVE.contains(n)&&!validFile(n))throw new IOException("不支持的文件名 · "+n);
            if(onDevice()||!n.equals(VERT)&&!n.equals(FRAG))total+=bytes;
            else if(bytes>16384)throw new IOException("旧版着色器超过 16 KiB");
        }
        if(total>LIMIT)throw new IOException("工程源码总量超过 256 KiB");
        return this;
    }
    static Project from(JSONObject data)throws IOException{
        var map=new LinkedHashMap<String,String>();
        JSONObject o=data.optJSONObject("files");
        String mode=data.optString("mode","cpp");
        if(o==null||!o.has(ENTRY)||o.length()>32)throw new IOException("需要 files 和 main.cpp");
        map.put(ENTRY,"");
        for(Iterator<String> it=o.keys();it.hasNext();){
            String key=it.next();
            if(!(o.opt(key) instanceof String))throw new IOException("文件内容必须为文本");
            map.put(key,o.optString(key));
        }
        return new Project(data.optString("name","新工程"),mode,map).check();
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
        check();
        ByteArrayOutputStream b=new ByteArrayOutputStream();
        try(ZipOutputStream z=new ZipOutputStream(b)){
            write(z,"project.json",obj("format","vkstudio","version",1,"mode",mode,"name",name).toString().getBytes(UTF_8));
            for(var e:files.entrySet())write(z,e.getKey(),onDevice()&&imageFile(e.getKey())
                ?Base64.getDecoder().decode(e.getValue()):e.getValue().getBytes(UTF_8));
        }
        return b.toByteArray();
    }
    private void write(ZipOutputStream z,String f,byte[] data)throws IOException{
        z.putNextEntry(new ZipEntry(f)); z.write(data); z.closeEntry();
    }
    static String text(byte[] b)throws IOException{return UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString().replaceFirst("^\uFEFF","");}
    private static Project shared(String text)throws IOException {
        try{
            JSONTokener tok=new JSONTokener(text);
            JSONObject data=new JSONObject(tok);
            if(tok.nextClean()!=0)throw new IOException("工程 JSON 后还有文字，请只保留工程内容");
            if(data.has("format")&&!Set.of("vkstudio","studiolab").contains(data.optString("format"))||
                data.has("version")&&data.optInt("version")!=1)throw new IOException("不支持的工程格式或版本");
            if(data.has("template")&&!("triangle-v1".equals(data.optString("template"))&&"single".equals(data.optString("mode"))))
                throw new IOException("未知工程模板");
            return from(data);
        }catch(JSONException e){throw new IOException("工程 JSON 有误，请检查双引号和换行转义");}
    }
    static Project read(byte[] b)throws IOException{
        if(b.length==0||b.length>ARCHIVE_LIMIT)throw new IOException("文件为空或过大");
        if(b.length<2||b[0]!='P'||b[1]!='K'){
            String s=text(b);
            String stripped=s.strip();
            if(stripped.startsWith("```")&&stripped.endsWith("```")&&stripped.indexOf('\n')>=3&&stripped.length()>6){
                s=stripped.substring(stripped.indexOf('\n')+1,stripped.length()-3).strip();
            }
            if(s.isBlank())throw new IOException("请复制工程 JSON 或 C++ 源码");
            if(s.stripLeading().startsWith("{"))return shared(s);
            boolean single=s.contains("#ifndef __wasm32__")&&s.contains("vkCreateDevice(")&&s.contains("android_main(");
            if(single)s=s.replace("\r\n","\n");
            String mode=single?"single":s.contains("constexpr int lesson = ")&&s.contains("android_main(")?"course":"cpp";
            return from(obj("name",single?"Hello Vulkan":"导入代码","mode",mode,"files",obj(ENTRY,s)));
        }
        var map=new LinkedHashMap<String,String>();
        var seen=new HashSet<String>();
        JSONObject manifest=null;
        if(b.length>ZIP_LIMIT)throw new IOException("ZIP 最大 2 MiB");
        int left=ZIP_LIMIT;
        try(ZipInputStream z=new ZipInputStream(new ByteArrayInputStream(b))){
            for(ZipEntry entry;(entry=z.getNextEntry())!=null;){
                String n=entry.getName();
                if(!seen.add(n)||seen.size()>37)throw new IOException("文件重复或过多");
                if(!WRAPPER.contains(n)&&!NATIVE.contains(n)&&!n.equals("project.json")&&
                    !deviceFileName(n)&&!validFile(n))throw new IOException("工程路径或文件类型有误");
                int cap=imageFile(n)?IMAGE_LIMIT:LIMIT;
                byte[] data=z.readNBytes(Math.min(left,cap)+1);
                if(data.length>cap||(left-=data.length)<0)throw new IOException("工程过大");
                if(WRAPPER.contains(n))continue;
                if(n.equals("project.json"))manifest=decode(text(data));
                else map.put(n,imageFile(n)?Base64.getEncoder().encodeToString(data):text(data));
            }
        }
        if(manifest==null||manifest.optInt("version")!=1||!List.of("studiolab","vkstudio").contains(manifest.optString("format")))
            throw new IOException("请选择 Vulkan Studio 工程");
        if(manifest.optString("mode").equals("lesson"))throw new IOException("旧版单帧课程请用 Vulkan Studio 0.2 打开");
        if(Set.of("single","course").contains(manifest.optString("mode")))map.keySet().retainAll(Set.of(ENTRY));
        return from(obj("mode",manifest.optString("mode"),"name",manifest.optString("name"),"files",new JSONObject(map)));
    }
}
