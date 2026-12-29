package dev.vklab.lab;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static android.provider.DocumentsContract.buildChildDocumentsUriUsingTree;
import static android.provider.DocumentsContract.buildDocumentUriUsingTree;
import static android.provider.DocumentsContract.createDocument;
import static android.provider.DocumentsContract.getDocumentId;
import static android.provider.DocumentsContract.getTreeDocumentId;
import static android.provider.DocumentsContract.Document.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** SAF is a stream boundary, never a pathname. One instance per user action. */
final class RunDocuments {
    static long available(Path path)throws IOException{
        while(path!=null&&!Files.exists(path,NOFOLLOW_LINKS))path=path.getParent();
        long free=path==null?0:path.toFile().getUsableSpace();
        long budget=free-Math.max(64L<<20,free/10);
        if(budget<=0)throw new IOException("设备存储空间不足");
        return budget;
    }
    private final ContentResolver resolver;
    private final byte[] buffer=new byte[131072];
    private long remaining=Long.MAX_VALUE;
    private int entries;
    volatile boolean cancelled;
    RunDocuments(ContentResolver resolver){this.resolver=resolver;}

    private void check()throws IOException{
        if(cancelled)throw new InterruptedIOException("已取消");
    }
    private long copy(InputStream in,OutputStream out)throws IOException{
        if(in==null||out==null)throw new IOException("无法打开文件");
        long total=0;
        check();
        for(int n;(n=in.read(buffer))!=-1;){
            check();
            if((remaining-=n)<0)throw new IOException("存储空间不足");
            out.write(buffer,0,n);
            total+=n;
        }
        check();
        return total;
    }
    static String mime(String name){
        String ext=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        if(ext.equals("glb"))return "model/gltf-binary";
        if(ext.equals("gltf"))return "model/gltf+json";
        String type=MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return type==null?"application/octet-stream":type;
    }
    static Intent picker(boolean tree,boolean multiple,String type,String saveName){
        var intent=new Intent(tree?Intent.ACTION_OPEN_DOCUMENT_TREE:
                saveName==null?Intent.ACTION_OPEN_DOCUMENT:Intent.ACTION_CREATE_DOCUMENT);
        if(!tree){
            intent.addCategory(Intent.CATEGORY_OPENABLE).setType(type);
            if(multiple)intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
            if(saveName!=null)intent.putExtra(Intent.EXTRA_TITLE,saveName);
        }
        return intent.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
    }
    private static Uri treeRoot(Uri tree){
        return buildDocumentUriUsingTree(tree,getTreeDocumentId(tree));
    }
    private Cursor children(Uri parent)throws IOException{
        Uri uri=buildChildDocumentsUriUsingTree(parent,getDocumentId(parent));
        Cursor c=resolver.query(uri,new String[]{COLUMN_DOCUMENT_ID,COLUMN_DISPLAY_NAME,COLUMN_MIME_TYPE,COLUMN_SIZE},
                null,null,null);
        if(c==null)throw new IOException("无法列出文件夹");
        if(c.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING)||c.getExtras().containsKey(DocumentsContract.EXTRA_ERROR)){
            c.close();throw new IOException("目录未加载完整，请稍后重试");
        }
        return c;
    }
    private record Info(String name,long size){}
    private Info info(Uri file)throws IOException{
        try(var c=resolver.query(file,new String[]{COLUMN_DISPLAY_NAME,COLUMN_SIZE},null,null,null)){
            if(c==null||!c.moveToFirst())throw new IOException("无法读取文件信息");
            return new Info(RunFiles.name(c.getString(0)),c.isNull(1)?-1:c.getLong(1));
        }
    }
    // Stage a complete selection alongside input/. Neither incomplete copies nor
    // private provider identifiers become visible to the project.
    Path importOne(Path base,Uri uri,boolean tree)throws IOException{
        return importDocument(base,tree?treeRoot(uri):uri,tree);
    }
    Path importDocument(Path base,Uri uri,boolean tree)throws IOException{
        remaining=available(base);
        Path input=base.resolve("input");
        RunFiles.safe(input);
        Files.createDirectories(input);
        Info src=info(uri);
        Path target=input.resolve(src.name);
        if(Files.exists(target,NOFOLLOW_LINKS))throw new IOException("输入已有同名项目 · "+src.name);
        try(var paths=Files.walk(input)){
            entries=(int)paths.limit(RunFiles.MAX_ENTRIES+1).count()-1;
        }
        check();
        Path stage=Files.createTempDirectory(base,"import-");
        try{
            Path root=stage.resolve(src.name);
            read(uri,root,tree,src.size,1);
            check();
            Files.move(root,target);
            return target;
        }finally{RunFiles.erase(stage);}
    }
    // A runtime pick never changes the persistent input folder. Publish a whole batch
    // atomically, retaining names and rejecting collisions (including duplicate names).
    Path pick(Path root,List<Uri> uris,boolean tree,boolean multiple)throws IOException{
        check();
        remaining=available(root);
        RunFiles.safe(root);
        Files.createDirectories(root.getParent());
        Path stage=Files.createTempDirectory(root.getParent().getParent(),"picking-");
        try{
            String name=null;
            for(Uri selected:uris){
                check();
                Uri uri=tree?treeRoot(selected):selected;
                Info item=info(uri);
                name=item.name;
                read(uri,stage.resolve(name),tree,item.size,2);
            }
            check();
            if(name==null)throw new IOException("未选择文件");
            Files.move(stage,root);
            return multiple?root:root.resolve(name);
        }finally{RunFiles.erase(stage);}
    }
    private void read(Uri uri,Path path,boolean dir,long expected,int depth)throws IOException{
        check();
        if(++entries>RunFiles.MAX_ENTRIES||depth>RunFiles.MAX_DEPTH||path.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>=4096)
            throw new IOException("输入超过 "+RunFiles.MAX_ENTRIES+" 项、"+RunFiles.MAX_DEPTH+" 层或路径过长");
        if(!dir){
            if(expected>remaining)throw new IOException("存储空间不足");
            try(InputStream in=resolver.openInputStream(uri);
                OutputStream out=Files.newOutputStream(path,StandardOpenOption.CREATE_NEW)){
                long total=copy(in,out);
                if(expected>=0&&expected!=total)throw new IOException("读取不完整 · "+path.getFileName());
            }
            return;
        }
        Files.createDirectory(path);
        try(var c=children(uri)){
            while(c.moveToNext()){
                Uri child=buildDocumentUriUsingTree(uri,c.getString(0));
                read(child,path.resolve(RunFiles.name(c.getString(1))),MIME_TYPE_DIR.equals(c.getString(2)),
                    c.isNull(3)?-1:c.getLong(3),depth+1);
            }
        }
    }

    private static boolean folder(Path path)throws IOException{
        RunFiles.safe(path);
        if(Files.isDirectory(path,NOFOLLOW_LINKS))return true;
        if(!Files.isRegularFile(path,NOFOLLOW_LINKS))throw new IOException("文件不可用");
        return false;
    }
    // A pending local document can have a null SIZE even after it has been written.
    // "rw" can materialize a new MediaStore entry without truncating existing bytes.
    private long savedSize(Uri destination)throws IOException{
        long reported=info(destination).size;
        if(reported>0)return reported;
        try(var fd=resolver.openFileDescriptor(destination,reported<0?"rw":"r")){
            long size=fd==null?-1:fd.getStatSize();
            if(size>=0)return size;
        }catch(SecurityException|FileNotFoundException e){
            if(reported<0)throw new IOException("不能确认目标文件是否为空",e);
        }
        return reported;
    }
    void save(Path file,Uri destination)throws IOException{
        check();
        if(folder(file))throw new IOException("请选择单个文件");
        if(savedSize(destination)!=0)throw new IOException("请新建空白文件，当前目标非空或大小未知");
        check();
        try(InputStream in=Files.newInputStream(file,NOFOLLOW_LINKS);
            OutputStream out=resolver.openOutputStream(destination,"wt")){
            if(copy(in,out)!=Files.size(file))throw new IOException("写入不完整");
        }
        long actual=savedSize(destination);
        if(actual>=0&&actual!=Files.size(file))throw new IOException("目标文件大小不符");
    }
    void saveTree(Path source,Uri tree,String name)throws IOException{
        check();
        Uri parent=treeRoot(tree);
        try(var c=children(parent)){
            while(c.moveToNext())if(name.equalsIgnoreCase(c.getString(1)))
                throw new IOException("目标已有同名项目 · "+name);
        }
        write(source,parent,name);
    }
    private void write(Path source,Uri parent,String name)throws IOException{
        check();
        boolean dir=folder(source);
        Uri dst=createDocument(resolver,parent,dir?MIME_TYPE_DIR:mime(name),RunFiles.name(name));
        if(dst==null)throw new IOException("无法创建 · "+name);
        if(!name.equals(info(dst).name))throw new IOException("目标更改了名称 · "+name);
        if(!dir){save(source,dst);return;}
        try(var children=Files.newDirectoryStream(source)){
            for(Path child:children)write(child,dst,child.getFileName().toString());
        }
    }
    void share(Path source,OutputStream out)throws IOException{
        if(!folder(source)){
            try(var in=Files.newInputStream(source,NOFOLLOW_LINKS)){copy(in,out);}
        }else try(var zip=new ZipOutputStream(out)){
            zip.setLevel(0);
            try(var paths=Files.walk(source)){
                for(Path item:(Iterable<Path>)paths::iterator){
                    check();
                    if(item.equals(source))continue;
                    boolean dir=folder(item);
                    String name=source.relativize(item).toString();
                    zip.putNextEntry(new ZipEntry(name+(dir?"/":"")));
                    if(!dir)try(var in=Files.newInputStream(item,NOFOLLOW_LINKS)){copy(in,zip);}
                    zip.closeEntry();
                }
            }
        }
    }
}
