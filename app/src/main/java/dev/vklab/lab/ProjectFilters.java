package dev.vklab.lab;

import java.io.IOException;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;

/** Deterministic, read-only operations on the current editor snapshot, never a process.
 * A pipeline is a list of these same filters. No substitution, OS paths or redirection. */
final class ProjectFilters {
    private static final Set<String> READS=Set.of("tree","grep","head","tail","wc","sort","uniq","diff");
    static boolean accepts(String name){return READS.contains(name);}
    static boolean tool(String op){
        return op.equals("terminal_pipe")||op.startsWith("terminal_")&&accepts(op.substring(9));
    }
    private static void check(boolean ok){
        if(!ok)throw new IllegalArgumentException("请检查工程命令格式，输入 help 查看用法");
    }
    // Split only unquoted pipes. StudioTerminal.words owns quoting and forbidden metacharacters.
    static List<List<String>> split(String line){
        check(line.length()<=4096);
        var parts=new ArrayList<List<String>>();
        int start=0;
        char quote=0;
        for(int i=0;i<=line.length();i++){
            if(i==line.length()||quote==0&&line.charAt(i)=='|'){
                var tokens=StudioTerminal.words(line.substring(start,i));
                check(!tokens.isEmpty()&&parts.size()<8);
                parts.add(tokens);start=i+1;continue;
            }
            char ch=line.charAt(i);
            if(ch=='\\'&&quote!='\''){i++;continue;}
            if(quote!=0){if(ch==quote)quote=0;}
            else if(ch=='\''||ch=='"')quote=ch;
        }
        check(start==line.length()+1);
        return parts;
    }
    static JSONObject command(List<List<String>> parts,String raw,int offset)throws Exception{
        if(parts.size()>1)return StudioActionSchema.parse(obj("text",raw,"offset",offset).toString(),"terminal_pipe");
        var args=parts.get(0);
        String verb=args.get(0);
        check(accepts(verb));
        var data=stage(args,true);
        data.put("offset",offset);
        return StudioActionSchema.parse(data.toString(),"terminal_"+verb);
    }
    private static JSONObject stage(List<String> tokens,boolean source)throws Exception{
        var data=new JSONObject();
        String name=tokens.get(0);
        int index=1, n=tokens.size();
        switch(name){
            case "tree" -> {check(source&&n<=2);if(n==2)data.put("path",tokens.get(1));return data;}
            case "head","tail" -> {
                if(index<n&&tokens.get(index).equals("-n")){
                    check(++index<n);
                    int limit=Integer.parseInt(tokens.get(index++));
                    check(limit>=1&&limit<=8000);data.put("limit",limit);
                }
            }
            case "grep" -> {
                if(index<n&&tokens.get(index).equals("-n"))index++;
                check(index<n&&!tokens.get(index).isEmpty());
                String pattern=tokens.get(index++);
                check(pattern.length()<=512);
                data.put("text",pattern);
                if(source&&index==n)return data;
            }
            case "diff" -> {
                check(source&&n==3);return obj("path",tokens.get(1),"to",tokens.get(2));
            }
            case "wc" -> {
                if(index<n&&tokens.get(index).equals("-l")){data.put("target","lines");index++;}
            }
            case "uniq","sort" -> {}
            case "cat" -> check(source);
            default -> throw new IllegalArgumentException("不支持的管道操作");
        }
        check(n==index+(source?1:0));
        if(source)data.put("path",tokens.get(index));
        return data;
    }
    private final Project project;
    private final String cwd;
    private int budget=2*1024*1024;
    private int exit;
    ProjectFilters(Project project,String dir){this.project=project;cwd=dir;}
    private void charge(int length)throws IOException{
        if(length>budget)throw new IOException("文本过多，请缩小到单个文件或改用 find、read 分页查看");
        budget-=length;
    }
    private String path(String value)throws IOException{
        String name=StudioTerminal.path(cwd,value);
        if(Project.document(name))throw new IOException("文档仅通过已授权文档入口读取");
        return name;
    }
    private String file(String value)throws IOException{
        String key=path(value);
        Project.requireTextFile(key);
        String source=project.files.get(key);
        if(source==null)throw new IOException("找不到工程文本文件");
        charge(source.length());return source;
    }
    private List<String> rows(String text)throws IOException{
        var lines=new ArrayList<String>();
        for(int i=0;i<text.length();){
            charge(48);
            int end=text.indexOf('\n',i);
            if(end<0)end=text.length();
            lines.add(text.substring(i,end>i&&text.charAt(end-1)=='\r'?end-1:end));
            i=end+1;
        }
        return lines;
    }
    private static String joined(List<String> lines){return lines.isEmpty()?"":String.join("\n",lines)+"\n";}
    private String scope(JSONObject c)throws IOException{
        String dir=c.has("path")?path(c.optString("path")):cwd;
        if(dir.isEmpty())return "";
        if(!project.folders.contains(dir)||project.documentFolders().contains(dir))throw new IOException("工程目录无效");
        return dir+"/";
    }
    private List<String> source(String op,JSONObject c)throws Exception{
        if(op.equals("tree")){
            var prefix=scope(c);
            var names=new TreeSet<String>();
            var hidden=project.documentFolders();
            for(String d:project.folders)if(d.startsWith(prefix)&&!hidden.contains(d)){
                charge(48+d.length());names.add(d+"/");
            }
            for(String key:project.files.keySet())if(key.startsWith(prefix)&&!Project.document(key)){
                charge(48+key.length());names.add(key);
            }
            return new ArrayList<>(names);
        }
        if(op.equals("diff")){
            String left=file(c.getString("path")),right=file(c.getString("to"));
            exit=left.equals(right)?0:1;
            if(exit==0)return List.of();
            if(left.length()>512000||right.length()>512000)throw new IOException("差异过大，请分页读取文件");
            charge(48*(int)(left.chars().filter(ch->ch=='\n').count()+right.chars().filter(ch->ch=='\n').count()));
            return rows(TaskChanges.describe(left,right,false).getString("preview"));
        }
        if(op.equals("grep")){
            String key=c.has("path")?path(c.getString("path")):cwd;
            boolean exact=project.files.containsKey(key);
            String prefix=exact?"":scope(c);
            var hits=new ArrayList<String>();
            String needle=c.getString("text");
            for(var entry:project.files.entrySet()){
                String name=entry.getKey();
                if((exact?!name.equals(key):!name.startsWith(prefix))||Project.document(name)||Project.binaryFile(name))continue;
                String text=entry.getValue();
                charge(text.length());
                int number=0;
                for(String line:rows(text)){
                    number++;
                    if(line.contains(needle)){
                        charge(48+name.length());hits.add(name+":"+number+":"+line);
                    }
                }
            }
            exit=hits.isEmpty()?1:0;
            return hits;
        }
        String data=file(c.getString("path"));
        if(op.equals("cat"))return rows(data);
        if(op.equals("wc"))return count(data,c);
        return filter(op,c,rows(data));
    }
    private List<String> count(String data,JSONObject c){
        int words=0,lines=0;
        boolean previous=false;
        for(int i=0;i<data.length();i++){
            char ch=data.charAt(i);
            if(ch=='\n')lines++;
            boolean word=!Character.isWhitespace(ch);
            if(word&&!previous)words++;
            previous=word;
        }
        return List.of(c.has("target")?String.valueOf(lines):
            lines+" "+words+" "+data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }
    private List<String> filter(String op,JSONObject c,List<String> input)throws Exception{
        int count=Math.min(c.optInt("limit",10),input.size());
        exit=0;
        switch(op){
            case "head":return input.subList(0,count);
            case "tail":return input.subList(input.size()-count,input.size());
            case "wc":return count(joined(input),c);
            case "sort":{
                var copy=new ArrayList<>(input);copy.sort(null);return copy;
            }
            case "uniq":{
                var lines=new ArrayList<String>();
                for(String row:input)if(lines.isEmpty()||!lines.get(lines.size()-1).equals(row))lines.add(row);
                return lines;
            }
            case "grep":{
                var lines=new ArrayList<String>();
                String pattern=c.getString("text");
                for(String row:input)if(row.contains(pattern))lines.add(row);
                exit=lines.isEmpty()?1:0;
                return lines;
            }
            default:throw new IllegalArgumentException("仅支持工程文字筛选");
        }
    }
    JSONObject execute(JSONObject c)throws Exception{
        String op=c.getString("action").substring("terminal_".length());
        List<String> lines;
        if(op.equals("pipe")){
            var parts=split(c.getString("text"));
            check(parts.size()>1);
            var first=parts.get(0);
            lines=source(first.get(0),stage(first,true));
            for(int i=1;i<parts.size();i++){
                var step=parts.get(i);
                lines=filter(step.get(0),stage(step,false),lines);
            }
        }else lines=source(op,c);
        String result=joined(lines);
        int from=c.optInt("offset");
        check(from<=result.length());
        if(from<result.length()&&Character.isLowSurrogate(result.charAt(from)))from--;
        int to=Math.min(result.length(),from+6000);
        if(to<result.length()&&Character.isLowSurrogate(result.charAt(to)))to--;
        return obj("cwd","/"+cwd,"exitCode",exit,"rows",lines.size(),"text",result.substring(from,to),
            "offset",from,"next",to<result.length()?to:null);
    }
}
