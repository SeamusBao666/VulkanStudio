package dev.vklab.lab;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.system.Os;
import java.io.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.UUID;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static android.system.OsConstants.*;

/** Read-only view of exactly the folder a user sent to the system file manager.
 * No persistent inventory, no real path as document ID and no app-wide file grants. */
public final class RunDirectory extends DocumentsProvider {
    private static final String[] ROOTS={Root.COLUMN_ROOT_ID,Root.COLUMN_DOCUMENT_ID,Root.COLUMN_TITLE,
            Root.COLUMN_FLAGS,Root.COLUMN_MIME_TYPES,Root.COLUMN_ICON};
    private static final String[] DOCS={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,Document.COLUMN_FLAGS,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED};
    private record Scope(String id,Path dir,String label){}
    private static volatile Scope scope;
    private static String authority(Context context){return context.getPackageName()+".runfiles";}
    static Uri show(Context context,Path dir,String label){
        Scope next=new Scope(UUID.randomUUID().toString(),dir,label);
        scope=next;
        changed(context);
        return DocumentsContract.buildDocumentUri(authority(context),next.id);
    }
    static void clear(Context context){
        if(scope==null)return;
        scope=null;
        changed(context);
    }
    private static void changed(Context context){
        context.getContentResolver().notifyChange(DocumentsContract.buildRootsUri(authority(context)),null);
    }
    @Override public boolean onCreate(){return true;}
    @Override public Cursor queryRoots(String[] projection){
        MatrixCursor cursor=new MatrixCursor(projection==null?ROOTS:projection);
        Scope s=scope;
        if(s!=null)cursor.newRow().add(Root.COLUMN_ROOT_ID,s.id).add(Root.COLUMN_DOCUMENT_ID,s.id)
            .add(Root.COLUMN_TITLE,getContext().getString(R.string.app_name)).add(Root.COLUMN_SUMMARY,s.label)
            .add(Root.COLUMN_MIME_TYPES,"*/*").add(Root.COLUMN_ICON,R.drawable.ic_studio)
            .add(Root.COLUMN_FLAGS,Root.FLAG_LOCAL_ONLY|Root.FLAG_SUPPORTS_IS_CHILD);
        return cursor;
    }
    private static Path resolve(Scope s,String id)throws FileNotFoundException{
        try{
            if(s==null||id==null||(!id.equals(s.id)&&!id.startsWith(s.id+"/")))throw new IOException();
            Path p=s.dir;
            if(!id.equals(s.id))for(String part:id.substring(s.id.length()+1).split("/",-1))
                p=p.resolve(RunFiles.name(part));
            RunFiles.safe(p);
            if(!Files.isDirectory(p,NOFOLLOW_LINKS)&&!Files.isRegularFile(p,NOFOLLOW_LINKS))throw new IOException();
            return p;
        }catch(IOException|RuntimeException invalid){throw new FileNotFoundException("位置已失效");}
    }
    private static void row(MatrixCursor out,Scope s,String id,Path path){
        boolean dir=Files.isDirectory(path,NOFOLLOW_LINKS);
        String name=path.equals(s.dir)?s.label:path.getFileName().toString();
        out.newRow().add(Document.COLUMN_DOCUMENT_ID,id).add(Document.COLUMN_DISPLAY_NAME,name)
            .add(Document.COLUMN_FLAGS,0).add(Document.COLUMN_SIZE,dir?null:path.toFile().length())
            .add(Document.COLUMN_LAST_MODIFIED,path.toFile().lastModified())
            .add(Document.COLUMN_MIME_TYPE,dir?Document.MIME_TYPE_DIR:RunDocuments.mime(name));
    }
    @Override public Cursor queryDocument(String id,String[] projection)throws FileNotFoundException{
        Scope s=scope;
        MatrixCursor out=new MatrixCursor(projection==null?DOCS:projection);
        row(out,s,id,resolve(s,id));
        return out;
    }
    @Override public Cursor queryChildDocuments(String id,String[] projection,String order)throws FileNotFoundException{
        Scope s=scope;
        MatrixCursor out=new MatrixCursor(projection==null?DOCS:projection);
        try(var children=Files.newDirectoryStream(resolve(s,id))){
            for(Path p:children){
                String child=id+"/"+p.getFileName();
                row(out,s,child,resolve(s,child));
            }
        }catch(IOException failure){throw new FileNotFoundException("无法读取目录");}
        return out;
    }
    @Override public boolean isChildDocument(String parent,String child){
        Scope s=scope;
        try{return !parent.equals(child)&&resolve(s,child).startsWith(resolve(s,parent));}
        catch(FileNotFoundException invalid){return false;}
    }
    @Override public DocumentsContract.Path findDocumentPath(String parent,String child)throws FileNotFoundException{
        Scope s=scope;
        Path target=resolve(s,child);
        String id=parent==null?s.id:parent;
        Path root=resolve(s,id);
        if(!target.startsWith(root))throw new FileNotFoundException();
        var chain=new ArrayList<String>();chain.add(id);
        if(!target.equals(root))for(Path part:root.relativize(target)){
            id+="/"+part;
            chain.add(id);
        }
        return new DocumentsContract.Path(parent==null?s.id:null,chain);
    }
    @Override public ParcelFileDescriptor openDocument(String id,String mode,CancellationSignal signal)throws FileNotFoundException{
        if(!"r".equals(mode))throw new FileNotFoundException("只读");
        Path file=resolve(scope,id);
        if(!Files.isRegularFile(file,NOFOLLOW_LINKS))throw new FileNotFoundException();
        try{
            var fd=Os.open(file.toString(),O_RDONLY|O_NOFOLLOW|O_NONBLOCK|O_CLOEXEC,0);
            try{return ParcelFileDescriptor.dup(fd);}finally{Os.close(fd);}
        }catch(Exception error){throw new FileNotFoundException("无法打开文件");}
    }
}
