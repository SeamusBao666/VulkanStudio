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
                    byte[] data=in.readNBytes(2097153);
                    if(data.length==c.getLong(1)&&data.length<2097153){
                        try(FileOutputStream out=openFileOutput(name.endsWith(".txt")?"received.txt":"received.vkstudio",MODE_PRIVATE)){out.write(data);}
                    }
                }
            }catch(Exception e){throw new RuntimeException(e);}
        }
        finish();
    }
}