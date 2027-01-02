package dev.vklab.lab;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Foreground pairing with the package signed for this editor. No component path, URL or command
 * comes from an Intent. One binder capability represents at most one live workspace.
 */
final class RuntimePeer implements AutoCloseable {
    private final Context app;
    private volatile IBinder endpoint;
    private final IBinder owner=new Binder();
    private final int uid;
    private final AtomicBoolean started=new AtomicBoolean(),closed=new AtomicBoolean();
    private final IBinder.DeathRecipient death=this::lost;
    private void lost(){
        if(endpoint!=null&&!closed.get())RuntimeGate.lost(app,"runtime");
        close();
    }
    private final CompletableFuture<IBinder> connected=new CompletableFuture<>();
    private final ServiceConnection lease=new ServiceConnection(){
        @Override public void onServiceConnected(ComponentName component,IBinder token){
            connected.complete(component.equals(leaseIntent(app).getComponent())?token:null);
        }
        @Override public void onNullBinding(ComponentName component){connected.complete(null);}
        @Override public void onBindingDied(ComponentName component){onServiceDisconnected(component);}
        @Override public void onServiceDisconnected(ComponentName component){
            connected.complete(null);
            lost();
        }
    };
    private static Intent leaseIntent(Context app){
        return new Intent().setClassName(name(app),"dev.vklab.lab.RuntimeLease");
    }
    private volatile InputStream input;
    private volatile OutputStream output;
    private volatile boolean resumed;

    private static String name(Context c){return c.getPackageName()+".runtime";}
    static Intent intent(Context c){
        var intent=new Intent().setClassName(name(c),"dev.vklab.lab.OpenRuntime");
        // Query before the foreground Activity clears FLAG_STOPPED. Only the system may force stop.
        try{
            var info=c.getPackageManager().getApplicationInfo(name(c),0);
            intent.putExtra("stopped",(info.flags&ApplicationInfo.FLAG_STOPPED)!=0);
        }catch(PackageManager.NameNotFoundException|SecurityException ignored){}
        return intent;
    }

    private static int verify(Context c,int minimum)throws IOException{
        var pm=c.getPackageManager();
        String pkg=name(c),perm=pkg+".BIND";
        try{
            var entry=pm.getActivityInfo(intent(c).getComponent(),PackageManager.GET_META_DATA);
            var service=pm.getServiceInfo(leaseIntent(c).getComponent(),0);
            var pi=pm.getPermissionInfo(perm,0);
            int uid=entry.applicationInfo.uid;
            if(pm.getPackageInfo(pkg,0).getLongVersionCode()<minimum
               ||service.applicationInfo.uid!=uid||!service.enabled||!service.exported
               ||!entry.processName.equals(service.processName)||!perm.equals(service.permission)
               ||!pkg.equals(service.packageName)||!entry.enabled||!entry.exported||!entry.applicationInfo.enabled||uid==android.os.Process.myUid()
               ||!pkg.equals(entry.packageName)||!perm.equals(entry.permission)||!pkg.equals(pi.packageName)
               ||pi.getProtection()!=PermissionInfo.PROTECTION_SIGNATURE
               ||c.checkSelfPermission(perm)!=PackageManager.PERMISSION_GRANTED
               ||pm.checkSignatures(c.getPackageName(),pkg)!=PackageManager.SIGNATURE_MATCH
               ||entry.metaData==null||entry.metaData.getInt("runtimeProtocol")!=RuntimeWire.VERSION)
                throw new IOException("Runtime identity");
            return uid;
        }catch(PackageManager.NameNotFoundException|SecurityException problem){
            throw new IOException("Runtime unavailable");
        }
    }

    private static int verify(Context c)throws IOException{return verify(c,11);}
    static boolean available(Context c){
        try{return verify(c)>=0;}catch(IOException ex){return false;}
    }
    static boolean supportsFlash(Context c){
        try{return verify(c,RuntimeWire.FLASH_VERSION)>=0;}catch(IOException ex){return false;}
    }
    // Check before attempting any bind. Only OpenRuntime handles Android's stopped state.
    static boolean canBind(Context app){
        try{
            var info=app.getPackageManager().getPackageInfo(name(app),0);
            return info.getLongVersionCode()>=RuntimeWire.DIRECT_VERSION&&
                (info.applicationInfo.flags&ApplicationInfo.FLAG_STOPPED)==0;
        }catch(PackageManager.NameNotFoundException|SecurityException unavailable){return false;}
    }

    static final class NeedsForeground extends IOException {}
    RuntimePeer(Context c,IBinder binder)throws IOException{
        app=c.getApplicationContext();
        uid=verify(app);
        boolean direct=binder==null;
        try{
            if(direct&&!canBind(app))throw new NeedsForeground();
            // Keep the same binding throughout the task, even during long, silent turns.
            if(!app.bindService(leaseIntent(app),lease,Context.BIND_AUTO_CREATE)){
                if(direct)throw new NeedsForeground();
                throw new IOException("Runtime unavailable");
            }
            IBinder token;
            try{token=connected.get(direct?3:15,TimeUnit.SECONDS);}
            catch(TimeoutException timeout){
                if(direct)throw new NeedsForeground();
                throw timeout;
            }
            if(token==null||closed.get())throw new IOException("Runtime disconnected");
            endpoint=direct?acquire(token):binder;
            endpoint.linkToDeath(death,0);
            if(closed.get())throw new IOException("Runtime disconnected");
        }catch(Exception failed){
            if(failed instanceof InterruptedException)Thread.currentThread().interrupt();
            close();
            if(failed instanceof NeedsForeground retry)throw retry;
            throw new IOException("Runtime disconnected",failed);
        }
    }

    private IBinder acquire(IBinder token)throws IOException,RemoteException{
        if(uid!=verify(app,RuntimeWire.DIRECT_VERSION))throw new IOException("Runtime identity");
        var request=Parcel.obtain(token);
        var result=Parcel.obtain();
        try{
            request.writeInterfaceToken(RuntimeWire.ID);
            if(!token.transact(RuntimeWire.OPEN,request,result,0))throw new IOException("Runtime protocol");
            result.readException();
            if(result.readInt()!=uid)throw new IOException("Runtime identity");
            var fresh=result.readStrongBinder();
            result.enforceNoDataAvail();
            if(fresh==null)throw new IOException("Missing runtime");
            return fresh;
        }finally{request.recycle();result.recycle();}
    }

    // START stage 9 is the supervisor's previous-job guard. Only the system can reset it.
    static final class Unfinished extends IOException {}
    private interface Request {void write(Parcel p)throws IOException;}
    private interface Response {void read(Parcel p)throws IOException;}

    private void call(int code,Request request,Response response)throws IOException{
        if(closed.get()||uid!=verify(app))throw new IOException("Runtime disconnected");
        var in=Parcel.obtain(endpoint);
        var out=Parcel.obtain();
        try{
            in.writeInterfaceToken(RuntimeWire.ID);
            in.writeStrongBinder(owner);
            request.write(in);
            if(!endpoint.transact(code,in,out,0))throw new IOException("Runtime protocol");
            out.readException();
            int result=out.readInt();
            if(code==RuntimeWire.START&&result==9)throw new Unfinished();
            if(result!=0)throw new IOException("Runtime operation "+code+" failed ["+result+"]");
            if(out.readInt()!=uid||closed.get())throw new IOException("Runtime disconnected");
            response.read(out);
            out.enforceNoDataAvail();
        }catch(RemoteException|RuntimeException problem){throw new IOException("Runtime link");}
        finally{in.recycle();out.recycle();}
    }

    /** Return the component's absolute workspace. The host never opens this path. */
    String start(String scope,Map<String,String> files,int providerPort,String token,
                 int mcpPort,String mcpToken)throws IOException{
        return start(scope,files,providerPort,token,mcpPort,mcpToken,false);
    }
    String start(String scope,Map<String,String> files,int providerPort,String token,
                 int mcpPort,String mcpToken,boolean deepSeekPro)throws IOException{
        return start(scope,files,providerPort,token,mcpPort,mcpToken,
            deepSeekPro?RuntimeWire.Catalog.PRO:RuntimeWire.Catalog.DEFAULT);
    }
    String start(String scope,Map<String,String> files,int providerPort,String token,
                 int mcpPort,String mcpToken,String provider,String modelId)throws IOException{
        return start(scope,files,providerPort,token,mcpPort,mcpToken,RuntimeWire.Catalog.select(provider,modelId));
    }
    private String start(String scope,Map<String,String> files,int providerPort,String token,
                         int mcpPort,String mcpToken,RuntimeWire.Catalog catalog)throws IOException{
        if(!started.compareAndSet(false,true))throw new IOException("Runtime already started");
        try{
            if(catalog==RuntimeWire.Catalog.FLASH&&uid!=verify(app,RuntimeWire.FLASH_VERSION))
                throw new IOException("Runtime disconnected");
            var receive=ParcelFileDescriptor.createPipe();
            try(var toEditor=receive[1]){
                input=new ParcelFileDescriptor.AutoCloseInputStream(receive[0]);
                var send=ParcelFileDescriptor.createPipe();
                try(var fromEditor=send[0];var tree=RuntimeWire.send(files,null)){
                    output=new ParcelFileDescriptor.AutoCloseOutputStream(send[1]);
                    String[] cwd={null};
                    call(RuntimeWire.START,p->{
                        p.writeString(scope);
                        p.writeInt(providerPort);p.writeString(token);
                        p.writeInt(mcpPort);p.writeString(mcpToken);p.writeInt(catalog.code);
                        p.writeTypedObject(tree,0);
                        p.writeTypedObject(fromEditor,0);p.writeTypedObject(toEditor,0);
                        // v11 reads any nonzero int as true. Its enforceNoDataAvail rejects this
                        // extension before it can start a Flash request with the Pro catalog.
                        if(catalog==RuntimeWire.Catalog.FLASH)p.writeInt(RuntimeWire.FLASH_TRAILER);
                    },p->{
                        cwd[0]=p.readString();
                        if(cwd[0]==null||!cwd[0].startsWith("/"))throw new IOException("Workspace unavailable");
                        resumed=p.readBoolean();
                    });
                    return cwd[0];
                }
            }
        }catch(IOException|RuntimeException problem){
            close();
            throw problem;
        }finally{if(closed.get())disconnect();}
    }
    boolean sameScope(){return resumed;}
    int uid(){return uid;}
    InputStream stdout(){return input;}
    OutputStream stdin(){return output;}

    Map<String,String> snapshot()throws IOException{
        var result=new LinkedHashMap<String,String>();
        call(RuntimeWire.SNAPSHOT,p->{},p->{
            var source=p.readTypedObject(ParcelFileDescriptor.CREATOR);
            if(source==null)throw new IOException("No workspace snapshot");
            try(var in=RuntimeWire.reader(source)){
                RuntimeWire.read(in,result);
                RuntimeWire.end(in);
            }
        });
        return result;
    }

    void replace(Map<String,String> expected,Map<String,String> files)throws IOException{
        try(var tree=RuntimeWire.send(expected,files)){
            call(RuntimeWire.REPLACE,p->p.writeTypedObject(tree,0),p->{});
        }
    }

    /** Terminal, signed acknowledgement. Never called for cancelled or private turns. */
    void keep()throws IOException{
        call(RuntimeWire.KEEP,p->{},p->{});
    }

    private void disconnect(){
        closed.set(true);
        RuntimeWire.dispose(input);
        RuntimeWire.dispose(output);
    }
    @Override public void close(){
        if(!closed.compareAndSet(false,true))return;
        disconnect();
        try{if(endpoint!=null)release(endpoint);}
        finally{try{app.unbindService(lease);}catch(IllegalArgumentException ignored){}}
    }
    private void release(IBinder endpoint){
        var data=Parcel.obtain(endpoint);
        try{
            data.writeInterfaceToken(RuntimeWire.ID);
            data.writeStrongBinder(owner);
            endpoint.transact(RuntimeWire.CLOSE,data,null,IBinder.FLAG_ONEWAY);
        }catch(RemoteException|RuntimeException ignored){/* lost endpoint */}
        finally{
            data.recycle();
            try{endpoint.unlinkToDeath(death,0);}catch(RuntimeException ignored){}
        }
    }
}

/** Compiled unchanged into both APKs. Binary framing avoids Binder's payload limit and JSON expansion. */
final class RuntimeWire {
    static final int VERSION=3;
    static final int DIRECT_VERSION=13,OPEN=IBinder.FIRST_CALL_TRANSACTION+5;
    static final int FLASH_VERSION=12,FLASH_TRAILER=0x56464632; // VFF2
    // 0 and 1 retain the IPC3 Parcel.writeBoolean layout. No model name crosses Binder.
    enum Catalog {
        DEFAULT(0,null),PRO(1,"deepseek-v4-pro"),FLASH(2,"deepseek-flash");
        final int code;
        final String slug;
        Catalog(int code,String slug){this.code=code;this.slug=slug;}
        static Catalog select(String provider,String model)throws IOException{
            if("DEEPSEEK".equals(provider)){
                // These are IPC profiles in the signed runtime, not a list of allowed models.
                if(PRO.slug.equals(model))return PRO;
                if(FLASH.slug.equals(model))return FLASH;
            }
            // The generic profile carries no vendor metadata. thread/start pins the exact ID.
            if(("DEEPSEEK".equals(provider)||"GLM".equals(provider)||"OPENAI".equals(provider)||
                    "CHATGPT".equals(provider))&&model!=null&&!model.contains("..")&&
                    model.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,191}")&&
                    (!model.contains(":")||"OPENAI".equals(provider)&&model.startsWith("ft:")))return DEFAULT;
            throw new IOException("Unsupported runtime model");
        }
        static Catalog decode(int code,Integer trailer)throws IOException{
            if(code==DEFAULT.code&&trailer==null)return DEFAULT;
            if(code==PRO.code&&trailer==null)return PRO;
            if(code==FLASH.code&&trailer!=null&&trailer==FLASH_TRAILER)return FLASH;
            throw new IOException("Invalid runtime catalog");
        }
    }
    static final String ID="dev.vklab.runtime.v"+VERSION;
    static final int START=IBinder.FIRST_CALL_TRANSACTION,SNAPSHOT=START+1,REPLACE=START+2,CLOSE=START+3,KEEP=START+4;
    static final int LIMIT=(int)Math.min(128L<<20,Runtime.getRuntime().maxMemory()/8);
    static final int COUNT=Math.max(4096,LIMIT/1024);

    static void require(boolean valid)throws IOException{
        if(!valid)throw new IOException("Invalid workspace transfer");
    }
    static void dispose(Closeable c){
        if(c!=null)try{c.close();}catch(IOException ignored){}
    }
    static DataInputStream reader(ParcelFileDescriptor fd){
        return new DataInputStream(new BufferedInputStream(new ParcelFileDescriptor.AutoCloseInputStream(fd)));
    }

    static ParcelFileDescriptor send(Map<String,String> first,Map<String,String> second)throws IOException{
        var pipe=ParcelFileDescriptor.createReliablePipe();
        new Thread(()->{
            try{
                var out=new DataOutputStream(new BufferedOutputStream(new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])));
                write(out,first);
                if(second!=null)write(out,second);
                out.close();
            }catch(IOException|RuntimeException error){
                try{pipe[1].closeWithError("Invalid workspace");}catch(IOException ignored){}
            }finally{dispose(pipe[1]);}
        },"VicoFun-tree").start();
        return pipe[0];
    }
    static void name(String key)throws IOException{
        require(key!=null&&!key.isEmpty()&&key.length()<=200&&!key.toLowerCase(Locale.ROOT).endsWith(".md"));
        String[] parts=key.split("/",-1);
        require(parts.length<=33);
        for(String part:parts)require(part.length()<=64&&part.matches("[a-zA-Z0-9_\u3400-\u9fff][a-zA-Z0-9_\u3400-\u9fff. -]*")
            &&!part.contains("..")&&!part.endsWith(".")&&!part.endsWith(" "));
    }
    private static void write(DataOutputStream out,Map<String,String> files)throws IOException{
        require(files.size()<=COUNT);
        out.writeInt(files.size());
        int left=LIMIT;
        for(var item:files.entrySet()){
            name(item.getKey());
            out.writeUTF(item.getKey());
            byte[] bytes=item.getValue().getBytes(UTF_8);
            require(bytes.length<=left&&item.getValue().equals(new String(bytes,UTF_8)));
            left-=bytes.length;
            out.writeInt(bytes.length);
            out.write(bytes);
        }
    }
    static void read(DataInputStream in,Map<String,String> files)throws IOException{
        int count=in.readInt(),left=LIMIT;
        require(count>=0&&count<=COUNT);
        for(int i=0;i<count;i++){
            String key=in.readUTF();
            name(key);
            int size=in.readInt();
            require(size>=0&&size<=left&&!files.containsKey(key));
            left-=size;
            byte[] data=new byte[size];
            in.readFully(data);
            String value=UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            require(value.indexOf('\0')<0);
            files.put(key,value);
        }
    }
    static void end(DataInputStream in)throws IOException{require(in.read()==-1);}
}
