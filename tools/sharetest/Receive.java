package dev.vklab.sharetest;
import android.app.Activity;
import android.os.Bundle;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
public final class Receive extends Activity{
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        Intent intent=getIntent();
        Uri uri=intent.getParcelableExtra(Intent.EXTRA_STREAM,Uri.class);
        if(uri!=null&&"dev.vklab.lab.share".equals(uri.getAuthority())&&"content".equals(uri.getScheme())){
            try(InputStream in=getContentResolver().openInputStream(uri);
                Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
                if(c.moveToFirst()){
                    String name=c.getString(0);
                    boolean zip=name.endsWith(".zip"),json=name.endsWith(".json");
                    if(zip||json){
                        String mime=zip?"application/zip":"application/json";
                        if(!mime.equals(intent.getType())||!mime.equals(getContentResolver().getType(uri)))
                            throw new IOException("Wrong MIME type");
                        String text=intent.getStringExtra(Intent.EXTRA_TEXT);
                        if(text==null||!text.contains(zip?"README.md":"prompt"))throw new IOException("No AI caption");
                    }
                    int max=28*1024*1024;
                    byte[] data=in.readNBytes(max+1);
                    if(data.length==c.getLong(1)&&data.length<=max){
                        String filename=zip?"received.zip":json?"received.json":name.endsWith(".txt")?"received.txt":"received.vkstudio";
                        try(FileOutputStream out=openFileOutput(filename,MODE_PRIVATE)){out.write(data);}
                    }
                }
            }catch(Exception e){throw new RuntimeException(e);}
        }
        finish();
    }
}
