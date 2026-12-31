package dev.vklab.lab;

import java.util.List;
import java.io.*;
import java.util.zip.ZipOutputStream;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Only the explicit selections at the time of the tap. Never consult live UI while writing. */
record AiPackage(String prompt,Project project,String log,List<AiImage> images,String baseRevision) {
    AiPackage{images=List.copyOf(images);}
    private String path(int i){return images.size()==1?"screenshot.png":String.format(java.util.Locale.ROOT,"images/%03d.png",i+1);}
    AiPackage(String prompt,Project project,String log,List<AiImage> images){
        this(prompt,project==null?null:project.codeOnly(),log,images,project==null?"":revision(project));
    }
    static final String CAPTION="VicoFun · 解压后先读 README.md 和创作需求.txt，仅按交付说明.md 返回结果。";
    static final String JSON_CAPTION="VicoFun · 先读附件的 prompt 和开发规范，仅按交付说明返回结果。";
    static final int COPY_LIMIT=290000;
    String filename(ShareFormat format){return (project==null?"VicoFun":project.name)+"-AI"+format.title;}

    static boolean preferZip(Project p){
        if(p==null)return false;
        return p.files.size()>=6||p.files.keySet().stream().anyMatch(Project::binaryFile)||
            p.files.values().stream().mapToLong(s->s.getBytes(UTF_8).length).sum()>=64*1024;
    }
    static String revision(Project p){
        return Protocol.hash(p.name+"\n"+p.id()).substring(0,16);
    }
    // A reply can arrive after updating Studio. Accept the 0.10 revision only for an
    // unchanged project that fit its limits. Never expand larger models to test a stale edit.
    static boolean matchesRevision(Project p,String base)throws IOException{
        if(!base.matches("[0-9a-f]{16}"))return false;
        if(revision(p).equals(base))return true;
        if(!p.window.equals(WindowSettings.DEFAULT)||p.files.size()>32)return false;
        long models=0,images=0,text=0;
        for(var entry:p.files.entrySet()){
            String key=entry.getKey(),value=entry.getValue();
            if(Project.sharedLibrary(key)||Project.audioFile(key))return false; // These projects cannot predate audio support.
            if(Project.modelFile(key))models+=ProjectStorage.size(value);
            else if(Project.imageFile(key))images+=ProjectStorage.size(value);
            else text+=ProjectStorage.sourceBytes(value);
        }
        if(models>8L*1024*1024||images>1572864||text>256*1024)return false;
        var sorted=new java.util.TreeMap<>(p.files);
        for(var entry:sorted.entrySet()){
            String key=entry.getKey(),value=entry.getValue();
            if(!Project.binaryFile(key))continue;
            if(ProjectStorage.reference(value))try(InputStream in=ProjectStorage.open(value)){
                value=java.util.Base64.getEncoder().encodeToString(in.readAllBytes());
            }
            entry.setValue(Project.modelFile(key)?Protocol.hash(value):value);
        }
        String dirs=p.folders.isEmpty()?"":new org.json.JSONArray(new java.util.TreeSet<>(p.folders)).toString();
        String old=Protocol.hash(new org.json.JSONObject(sorted).toString()+p.mode+dirs);
        return Protocol.hash(p.name+"\n"+old).substring(0,16).equals(base);
    }
    String baseNote(){
        return project!=null&&project.onDevice()?SharePrompt.patch(baseRevision):"请勿返回补丁。\n";
    }
    String delivery(){
        return "只返回一种结果\n"+SharePrompt.REPLY+baseNote()+
            (preferZip(project)?"此工程完整交付首选 ZIP。\n":"")+"""
            小工程用 UTF-8 的 result.vkstudio 或 result.json，无法附文件时给一个完整 JSON 代码块。单文件新程序也可只给完整 main.cpp。
            含二进制、至少 6 个文件或源码达到 64 KiB 时建议用 result.zip。根目录放 main.cpp 和 project.json，清单只存 format、version、name、mode、folders 和已有 window。源码用 UTF-8，资源保留原始字节。不要附创作包说明、日志或参考图。无法完整交付时说明限制。
            """;
    }
    private String diagnostics(){
        return log.isEmpty()?"":"排错时先看日志中首个错误，保留原有功能。\n";
    }
    // Null means the entire selection must go by file. Do not serialize multi-MiB assets here.
    String copyText()throws IOException{return copyText(false);}
    String copyText(boolean includePhotos)throws IOException{
        if(project!=null){
            long characters=0;
            for(var entry:project.files.entrySet()){
                characters+=Project.binaryFile(entry.getKey())?
                        4*((ProjectStorage.size(entry.getValue())+2)/3):entry.getValue().length();
                if(characters>COPY_LIMIT)return null;
            }
            project.check();
        }
        String result=(prompt.isBlank()?"":"需求\n"+prompt+"\n\n")+SharePrompt.SPEC+
            SharePrompt.source(project)+(log.isEmpty()?"":diagnostics()+"诊断日志\n"+log+"\n")+
            (images.isEmpty()?"":includePhotos?"随附参考图 "+images.size()+" 张，按顺序参考，不入工程。\n":"仅发送文字，未包含所选参考图。\n")+
            delivery();
        return result.length()>COPY_LIMIT?null:result;
    }
    private String guide(){
        StringBuilder out=new StringBuilder("# VicoFun 创作包\n\n先读「创作需求.txt」和「开发规范.md」，按「交付说明.md」交付。\n");
        if(project==null)out.append(SharePrompt.MISSING);
        else{
            if(!project.onDevice())out.append(SharePrompt.MIGRATE);
            out.append("工程在 project/，清单为 project.json，资源保留原始字节。\n");
        }
        if(!log.isEmpty())out.append("诊断见 log.txt。").append(diagnostics());
        if(!images.isEmpty()){
            out.append("参考图按以下顺序提供，不入工程。\n");
            for(int i=0;i<images.size();i++)out.append("- ").append(path(i)).append(" · ").append(images.get(i).source).append('\n');
        }
        return out.toString();
    }
    void write(OutputStream output)throws IOException{
        try(ZipOutputStream z=new ZipOutputStream(output)){
            Project.write(z,"README.md",guide().getBytes(UTF_8));
            Project.write(z,"创作需求.txt",prompt.getBytes(UTF_8));
            Project.write(z,"开发规范.md",SharePrompt.SPEC.getBytes(UTF_8));
            if(project!=null)project.writeArchive(z,"project/");
            if(!log.isEmpty())Project.write(z,"log.txt",log.getBytes(UTF_8));
            for(int i=0;i<images.size();i++)Project.write(z,path(i),images.get(i).png);
            Project.write(z,"交付说明.md",delivery().getBytes(UTF_8));
        }
    }
    // Fallback for clients that accept JSON attachments but don't register for ZIP.
    void writeJson(OutputStream output)throws IOException{
        var metadata=Protocol.obj("prompt",prompt,"开发规范",SharePrompt.SPEC+(project==null?SharePrompt.MISSING:"")+diagnostics());
        try{
            if(!log.isEmpty())metadata.put("log",log);
            if(images.size()==1)metadata.put("screenshot",images.get(0).dataUrl());
            if(!images.isEmpty()){
                var list=AiImage.metadata(images);
                for(int i=0;i<images.size();i++){
                    var item=list.getJSONObject(i).put("path",path(i));
                    if(images.size()==1)item.put("field","screenshot");
                    else item.put("data",images.get(i).dataUrl());
                }
                metadata.put("referenceImages",list);
            }
            if(project!=null&&!project.onDevice())metadata.put("迁移",SharePrompt.MIGRATE);
        }catch(org.json.JSONException ex){throw new IOException(ex);}
        String top=metadata.toString();
        output.write(top.substring(0,top.length()-1).getBytes(UTF_8));
        if(project!=null){
            output.write(",\"project\":".getBytes(UTF_8));
            project.writeDocument(output);
        }
        output.write((",\"交付说明\":"+org.json.JSONObject.quote(delivery())+"}").getBytes(UTF_8));
    }
}
