package dev.vklab.lab;

public final class ProofSizeRuntime extends android.app.Instrumentation {
    public void onCreate(android.os.Bundle options){super.onCreate(options);start();}
    public void onStart(){
        var out=new android.os.Bundle();
        try{
            var c=getTargetContext();
            if(!"dev.vklab.lab.cliproof.runtime".equals(c.getPackageName()))throw new java.io.IOException();
            var info=c.getApplicationInfo();
            var stats=c.getSystemService(android.app.usage.StorageStatsManager.class).queryStatsForUid(info.storageUuid,info.uid);
            out.putLong("appBytes",stats.getAppBytes());
            out.putLong("dataBytes",stats.getDataBytes());
            out.putInt("uid",info.uid);
            finish(-1,out);
        }catch(Exception e){finish(0,out);}
    }
}
