package dev.vklab.lab;

import android.content.Context;
import java.io.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Read the same ABI as the running process. Only packaged assets, never project files or URLs. */
final class CodexNotices {
    record Document(String title,String text){}

    private static String required(Map<String,String> files,String name)throws IOException{
        String text=files.get(name);
        if(text==null||text.isBlank())throw new IOException(name);
        return text;
    }
    // The component is independently installable. Never extract paths or execute embedded files.
    private static void runtimeNotices(android.content.res.AssetManager runtime,List<Document> docs)throws IOException{
        int remaining=16*1024*1024;
        var seen=new HashSet<String>();
        try(var zip=new ZipInputStream(new BufferedInputStream(runtime.open("runtime/runtime-notices.zip")))){
            for(var entry=zip.getNextEntry();entry!=null;entry=zip.getNextEntry()){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                String path=entry.getName();
                if(seen.size()>=2048||!seen.add(path)||path.length()>512)throw new IOException("Notice index");
                int limit=Math.min(remaining,2*1024*1024);
                byte[] bytes=zip.readNBytes(limit+1);
                if(bytes.length>limit)throw new IOException("Notice size");
                remaining-=bytes.length;
                if(!entry.isDirectory()&&!path.startsWith("rust/sources/"))
                    docs.add(new Document("VicoFun Runtime · "+path,new String(bytes,UTF_8)));
            }
        }
        if(!seen.contains("README.txt")||!seen.contains("NOTICE"))throw new IOException("Incomplete notices");
    }
    static List<Document> read(Context context)throws IOException,JSONException{
        var docs=new ArrayList<Document>();
        var assets=context.getAssets();
        for(String name:List.of("LICENSE","NOTICE")){
            try(var in=assets.open("licenses/"+name)){
                docs.add(new Document("VicoFun · "+name,new String(in.readAllBytes(),UTF_8)));
            }
        }
        if(BuildConfig.CODEX_ISOLATED)docs.addAll(codex(context));
        if(BuildConfig.CLI_RUNTIME&&RuntimePeer.available(context)){
            try{
                var runtime=context.createPackageContext(context.getPackageName()+".runtime",0).getAssets();
                for(String name:List.of("LICENSE","NOTICE","MODIFICATIONS.txt","MANIFEST.json"))
                    try(var in=runtime.open("runtime/"+name)){
                        docs.add(new Document("VicoFun Runtime · "+name,new String(in.readAllBytes(),UTF_8)));
                    }
                runtimeNotices(runtime,docs);
            }catch(android.content.pm.PackageManager.NameNotFoundException removed){/* independently uninstalled */}
        }
        String[] bundled=assets.list("licenses");
        if(bundled==null)throw new IOException("licenses");
        Arrays.sort(bundled);
        for(String name:bundled){
            if(!name.endsWith(".txt")&&!name.endsWith(".md"))continue;
            try(var in=assets.open("licenses/"+name)){
                docs.add(new Document(name,new String(in.readAllBytes(),UTF_8)));
            }
        }
        return docs;
    }
    private static List<Document> codex(Context context)throws IOException,JSONException{
        var abi=LocalClang.targetAbi();
        var base="codex-licenses/"+abi+"/";
        var files=new LinkedHashMap<String,String>();
        var sources=new HashSet<String>();
        try(var zip=new ZipInputStream(new BufferedInputStream(context.getAssets().open(base+"notices.zip")))){
            for(var entry=zip.getNextEntry();entry!=null;entry=zip.getNextEntry()){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                String path=entry.getName();
                if(entry.isDirectory())continue;
                if(path.startsWith("sources/"))sources.add(path.substring(8));
                else files.put(path,new String(zip.readAllBytes(),UTF_8));
            }
        }
        var docs=new ArrayList<Document>();
        String changes=required(files,"runtime/CHANGES.txt");
        String catalog=required(files,"sources.json");
        var manifest=new JSONObject(catalog);
        if(sources.isEmpty()||sources.size()!=manifest.length()||!sources.stream().allMatch(manifest::has))
            throw new IOException("sources.json");
        // The first paragraph identifies the pinned upstream tag and URL for this APK.
        docs.add(new Document(context.getString(R.string.codex_sources),changes.split("\n\n",2)[0]+"\n\n"+
            required(files,"SOURCE-CODE.txt").replace("<ABI>",abi)+"\n"+catalog));
        for(String name:List.of("NOTICE","LICENSE","dependencies.txt","Cargo.lock","elf.txt")){
            try(var in=context.getAssets().open(base+name)){
                String text=new String(in.readAllBytes(),UTF_8);
                if(text.isBlank())throw new IOException(name);
                docs.add(new Document("OpenAI Codex · "+name,text));
            }
        }
        docs.add(3,new Document(context.getString(R.string.codex_changes),changes+"\n"+required(files,"CHANGES.txt")));
        docs.add(4,new Document(context.getString(R.string.codex_attributions)+" · Apache-2.0",
            required(files,"APACHE-ATTRIBUTION.txt")));
        var ratatui=new JSONObject(required(files,"ratatui.json"));
        docs.add(5,new Document(ratatui.getString("component"),required(files,"texts/"+ratatui.getString("text_sha256"))));

        // Make hash-addressed documents discoverable by component, version and original path.
        var roots=new JSONObject(required(files,"root-notices.json"));
        for(var it=roots.keys();it.hasNext();){
            String pkg=it.next();
            docs.add(new Document(pkg+" · LICENSE",required(files,"texts/"+roots.getJSONObject(pkg).getString("text_sha256"))));
        }
        var extra=new JSONArray(required(files,"supplements.json"));
        for(int i=0;i<extra.length();i++){
            var item=extra.getJSONObject(i);
            docs.add(new Document(item.getString("package")+" · "+item.getString("basis"),
                required(files,"texts/"+item.getString("text_sha256"))));
        }
        for(String row:required(files,"index.tsv").split("\n")){
            var fields=row.split("\t");
            if(fields.length!=3)throw new IOException("index.tsv");
            docs.add(new Document(fields[0]+" · "+fields[1],required(files,"texts/"+fields[2])));
        }
        var paths=new LinkedHashMap<String,StringBuilder>();
        for(String row:required(files,"headers.tsv").split("\n")){
            var fields=row.split("\t");
            if(fields.length!=2)throw new IOException("headers.tsv");
            paths.computeIfAbsent(fields[1],key->new StringBuilder()).append(fields[0]).append('\n');
        }
        for(var item:paths.entrySet()){
            var names=item.getValue();
            docs.add(new Document(names.substring(0,names.indexOf("\n")),required(files,"headers/"+item.getKey())+"\n\n"+names));
        }
        for(var item:files.entrySet()){
            String name=item.getKey();
            if(!name.startsWith("texts/")&&!name.startsWith("headers/")&&!item.getValue().isBlank()&&
                    !Set.of("CHANGES.txt","runtime/CHANGES.txt","SOURCE-CODE.txt","APACHE-ATTRIBUTION.txt").contains(name))
                docs.add(new Document(name,item.getValue()));
        }
        return docs;
    }
}
