package dev.vklab.lab;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;

public final class ShareProvider extends ContentProvider {
    private static String authority(Context c){return c.getPackageName()+".share";}
    private static final long DAY=86400000L;
    private static File directory(Context c){return new File(c.getCacheDir(),"outbox");}

    interface Writer { void write(OutputStream out)throws IOException; }
    static Uri create(Context c,String name,byte[] content)throws IOException {
        return create(c,name,out->out.write(content));
    }
    static Uri create(Context c,String name,Writer writer)throws IOException {
        File dir=directory(c);
        dir.mkdirs();
        File[] old=dir.listFiles();
        if(old!=null)for(File f:old)if(f.lastModified()<System.currentTimeMillis()-DAY)f.delete();
        String key=UUID.randomUUID()+"-"+name.replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|]","_");
        File target=new File(dir,key);
        try(OutputStream out=new BufferedOutputStream(new FileOutputStream(target))){
            writer.write(out);
        }catch(IOException|RuntimeException e){target.delete();throw e;}
        return new Uri.Builder().scheme("content").authority(authority(c)).appendPath(key).build();
    }
    static Intent send(Uri uri,String name,String mime,String caption){
        return send(List.of(uri),name,mime,caption);
    }
    static Intent send(List<Uri> uris,String name,String mime,String caption){
        if(uris.isEmpty())throw new IllegalArgumentException();
        boolean multiple=uris.size()>1;
        Intent send=new Intent(multiple?Intent.ACTION_SEND_MULTIPLE:Intent.ACTION_SEND).setType(mime)
            .putExtra(Intent.EXTRA_TITLE,name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(multiple)send.putParcelableArrayListExtra(Intent.EXTRA_STREAM,new ArrayList<>(uris));
        else send.putExtra(Intent.EXTRA_STREAM,uris.get(0));
        if(caption!=null)send.putExtra(Intent.EXTRA_TEXT,caption);
        ClipData clip=new ClipData(name,new String[]{mime},new ClipData.Item(uris.get(0)));
        for(int i=1;i<uris.size();i++)clip.addItem(new ClipData.Item(uris.get(i)));
        send.setClipData(clip);
        return send;
    }
    private File find(Uri uri){
        String key=uri.getLastPathSegment();
        if(!authority(getContext()).equals(uri.getAuthority())||uri.getPathSegments().size()!=1||key==null||
            !key.matches("[0-9a-f-]{36}-[^/\\\\\\p{Cntrl}]+"))return null;
        File file=new File(directory(getContext()),key);
        return file.isFile() && file.lastModified()>System.currentTimeMillis()-DAY?file:null;
    }
    @Override public boolean onCreate(){ProjectStorage.init(getContext());return true;}
    @Override public String getType(Uri uri){
        String name=uri.getLastPathSegment();
        if(name!=null&&name.endsWith(".png"))return "image/png";
        if(name!=null&&name.endsWith(".zip"))return "application/zip";
        if(name!=null&&name.endsWith(".json"))return "application/json";
        return name==null?"application/octet-stream":RunDocuments.mime(name);
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException {
        File f=find(uri);
        if(f==null||!"r".equals(mode))throw new FileNotFoundException();
        return ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Cursor query(Uri uri,String[] fields,String selection,String[] args,String sort) {
        File f=find(uri);
        String[] columns=fields==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:fields;
        MatrixCursor result=new MatrixCursor(columns);
        if(f!=null) {
            MatrixCursor.RowBuilder row=result.newRow();
            for(String col:columns)row.add(switch(col){
                case OpenableColumns.DISPLAY_NAME -> f.getName().substring(37);
                case OpenableColumns.SIZE -> f.length();
                default -> null;
            });
        }
        return result;
    }
    @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
}
