package dev.vklab.lab;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import java.io.*;
import java.util.zip.*;

/** Export only fixed, public license documents from the verified installed base APK. */
final class ComponentNotices {
    private static final int REQUEST=0x6e35;
    private static final int LIMIT=8*1024*1024;
    private record Job(String kind,RuntimeManager.Status installed){}
    private Job pending;
    private boolean writing;

    void export(StudioActivity a,String kind){
        if(a.controls.clicking()){
            a.controls.reject(a.getString(R.string.component_notice_manual));
            return;
        }
        if(!a.foreground()||a.isFinishing()||a.isDestroyed())return;
        if(pending!=null||writing){a.hint(a.getString(R.string.component_notice_busy));return;}
        String title=switch(kind){
            case "runtime" -> "VicoFun-Runtime";
            case "tools" -> "VicoFun-Tools";
            case "dsh" -> "VicoFun-DSH";
            default -> null;
        };
        if(title==null)return;
        var installed=RuntimeManager.installed(a,kind);
        if(!installed.trusted()||!installed.packageName().equals(a.getPackageName()+"."+kind)
                ||("dsh".equals(kind)&&installed.code()<2)){
            a.hint(a.getString(R.string.component_notice_missing));return;
        }
        boolean text="tools".equals(kind);
        pending=new Job(kind,installed);
        try{
            a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType(text?"text/plain":"application/zip")
                    .putExtra(Intent.EXTRA_TITLE,title+"-"+installed.code()+"-notices"+(text?".txt":".zip")),REQUEST);
        }catch(RuntimeException unavailable){
            pending=null;
            a.hint(a.getString(R.string.component_notice_failed));
        }
    }

    boolean result(StudioActivity a,int request,int result,Intent data){
        if(request!=REQUEST)return false;
        var job=pending;
        pending=null;
        if(job==null||result!=Activity.RESULT_OK||a.isFinishing()||a.isDestroyed())return true;
        Uri target=data==null?null:data.getData();
        if(target==null||!"content".equals(target.getScheme())||target.getAuthority()==null
                ||target.getAuthority().isEmpty()||(data.getFlags()&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0){
            a.hint(a.getString(R.string.component_notice_failed));return true;
        }
        writing=true;
        new Thread(()->{
            int message=save(a,job,target);
            a.runOnUiThread(()->{
                writing=false;
                if(!a.isFinishing()&&!a.isDestroyed())a.hint(a.getString(message));
            });
        },"Component-notices").start();
        return true;
    }

    private static int save(StudioActivity a,Job job,Uri target){
        var expected=job.installed();
        try{
            if(!expected.equals(RuntimeManager.installed(a,job.kind())))return R.string.component_notice_missing;
            var app=a.getPackageManager().getApplicationInfo(expected.packageName(),PackageManager.MATCH_DISABLED_COMPONENTS);
            if(app.uid!=expected.uid()||!expected.packageName().equals(app.packageName)||app.publicSourceDir==null)
                return R.string.component_notice_missing;
            // Hold the verified APK open instead of resolving its path again after the SAF provider returns.
            try(var apk=new ZipFile(app.publicSourceDir)){
                var entries=documents(apk,job.kind(),expected.code());
                if(!expected.equals(RuntimeManager.installed(a,job.kind())))return R.string.component_notice_missing;
                try(var out=a.getContentResolver().openOutputStream(target,"wt")){
                    if(out==null)throw new IOException();
                    if(!expected.equals(RuntimeManager.installed(a,job.kind())))return R.string.component_notice_missing;
                    write(apk,entries,out);
                }
            }
            return R.string.component_notice_saved;
        }catch(PackageManager.NameNotFoundException gone){
            return R.string.component_notice_missing;
        }catch(IOException|RuntimeException unavailable){
            return R.string.component_notice_failed;
        }
    }

    private static ZipEntry[] documents(ZipFile apk,String kind,long version)throws IOException{
        String[] names=switch(kind){
            case "runtime" -> new String[]{"assets/runtime/LICENSE","assets/runtime/NOTICE",
                    "assets/runtime/MODIFICATIONS.txt","assets/runtime/Apache-2.0.txt","assets/runtime/runtime-notices.zip"};
            case "tools" -> new String[]{"assets/tools/NOTICE.txt"};
            case "dsh" -> new String[]{"assets/dsh-notices.zip"};
            default -> throw new IOException();
        };
        if("runtime".equals(kind)&&version>=15){
            names=java.util.Arrays.copyOf(names,names.length+1);
            names[names.length-1]="assets/tools/NOTICE.txt";
        }
        var entries=new ZipEntry[names.length];
        long remaining=LIMIT;
        for(int i=0;i<names.length;i++){
            var entry=apk.getEntry(names[i]);
            if(entry==null||entry.isDirectory()||!names[i].equals(entry.getName())||
                    entry.getSize()<=0||entry.getSize()>remaining)throw new IOException();
            remaining-=entry.getSize();
            entries[i]=entry;
        }
        return entries;
    }

    private static void write(ZipFile apk,ZipEntry[] entries,OutputStream out)throws IOException{
        byte[] buffer=new byte[32768];
        if(entries.length==1){copy(apk,entries[0],out,buffer);return;}
        // Keep the exact paths referenced by Runtime's README, including MPL source archives.
        try(var zip=new ZipOutputStream(new BufferedOutputStream(out))){
            for(var entry:entries){
                zip.putNextEntry(new ZipEntry(entry.getName()));
                copy(apk,entry,zip,buffer);
                zip.closeEntry();
            }
        }
    }

    private static void copy(ZipFile apk,ZipEntry entry,OutputStream out,byte[] buffer)throws IOException{
        var crc=new CRC32();
        long left=entry.getSize();
        try(var in=apk.getInputStream(entry)){
            for(int n;(n=in.read(buffer))!=-1;){
                if((left-=n)<0)throw new IOException();
                crc.update(buffer,0,n);
                out.write(buffer,0,n);
            }
        }
        if(left!=0||crc.getValue()!=entry.getCrc())throw new IOException();
    }
}
