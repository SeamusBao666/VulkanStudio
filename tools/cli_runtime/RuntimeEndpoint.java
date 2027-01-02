package dev.vklab.lab;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.*;
import android.os.Process;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static dev.vklab.lab.RuntimeWire.require;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A single editor lease. Never expose a Binder verb for arbitrary commands, absolute paths or tokens. */
final class RuntimeEndpoint extends Binder implements IBinder.DeathRecipient {
    private final Context context;
    private static final Object LOCK=new Object();
    private static RuntimeEndpoint active;
    private IBinder owner;
    private WorkspaceFiles workspace;
    private java.lang.Process server;
    private final List<Closeable> pipes=new ArrayList<>();
    private boolean closed;
    private final int boot;
    private final boolean stopped;

    RuntimeEndpoint(Context app,boolean stopped){
        context=app;
        this.stopped=stopped;
        int count=0;
        try{
            count=android.provider.Settings.Global.getInt(app.getContentResolver(),
                android.provider.Settings.Global.BOOT_COUNT,0);
        }catch(SecurityException ignored){}
        boot=Math.max(0,count);
    }

    static void authorize(Context context,Parcel request){
        request.enforceInterface(RuntimeWire.ID);
        var pm=context.getPackageManager();
        int calling=Binder.getCallingUid();
        context.enforceCallingPermission(context.getPackageName()+".BIND","Runtime");
        try{
            if(calling==Process.myUid()||pm.getPackageUid(RuntimePackage.HOST,0)!=calling||
               !Arrays.equals(pm.getPackagesForUid(calling),new String[]{RuntimePackage.HOST})||
               pm.checkSignatures(calling,Process.myUid())!=PackageManager.SIGNATURE_MATCH||
               request.dataAvail()>4096)throw new SecurityException("Runtime caller");
        }catch(PackageManager.NameNotFoundException missing){throw new SecurityException("Missing editor");}
    }

    private static ParcelFileDescriptor pipe(Parcel p)throws IOException{
        var fd=p.readTypedObject(ParcelFileDescriptor.CREATOR);
        require(fd!=null);
        return fd;
    }

    private static void ok(Parcel result){
        result.writeNoException();
        result.writeInt(0);
        result.writeInt(Process.myUid());
    }
    @Override protected boolean onTransact(int code,Parcel data,Parcel result,int flags)throws RemoteException{
        if(code<RuntimeWire.START||code>RuntimeWire.KEEP)return super.onTransact(code,data,result,flags);
        authorize(context,data);
        IBinder client=data.readStrongBinder();
        if(client==null)throw new SecurityException("Missing owner");
        synchronized(LOCK){
            if(code==RuntimeWire.CLOSE){
                data.enforceNoDataAvail();
                if(owner==null)closed=true;
                else if(client.equals(owner))stop();
                return true;
            }
            if(result==null)return false;
            int stage=1;
            try{
                require(!closed);
                if(code==RuntimeWire.START){
                    require(active==null&&owner==null);
                    active=this;
                    owner=client;
                    client.linkToDeath(this,0);
                    stage=2;
                    String scope=data.readString();
                    int port=data.readInt();
                    String ticket=data.readString();
                    int mcp=data.readInt();
                    String mcpTicket=data.readString();
                    int catalogCode=data.readInt();
                    require(port>0&&port<=65535&&ticket!=null&&ticket.length()>=24&&ticket.length()<=256);
                    require(mcp==0||mcp>0&&mcp<=65535&&mcp!=port&&mcpTicket!=null&&
                            mcpTicket.length()>=24&&mcpTicket.length()<=256&&!ticket.equals(mcpTicket));
                    try(var in=RuntimeWire.reader(pipe(data))){
                        var fromHost=new ParcelFileDescriptor.AutoCloseInputStream(pipe(data));
                        pipes.add(fromHost);
                        var toHost=new ParcelFileDescriptor.AutoCloseOutputStream(pipe(data));
                        pipes.add(toHost);
                        Integer trailer=data.dataAvail()==Integer.BYTES?data.readInt():null;
                        data.enforceNoDataAvail();
                        var catalog=RuntimeWire.Catalog.decode(catalogCode,trailer);
                        stage=3;
                        var tree=new LinkedHashMap<String,String>();
                        RuntimeWire.read(in,tree);
                        RuntimeWire.end(in);
                        stage=9;
                        // A dead supervisor cannot attest that all detached jobs exited. Refuse to
                        // switch users until the OS has stopped this package or rebooted.
                        var marker=marker();
                        if(stopped&&Files.isRegularFile(marker,LinkOption.NOFOLLOW_LINKS))Files.delete(marker);
                        require(Files.notExists(marker,LinkOption.NOFOLLOW_LINKS));
                        stage=4;
                        workspace=new WorkspaceFiles(context.getNoBackupFilesDir(),scope,tree);
                        stage=5;
                        server=launch(port,ticket,mcp,mcpTicket,catalog);
                        stage=6;
                        pump(fromHost,server.getOutputStream());
                        pump(server.getInputStream(),toHost);
                        new Thread(()->{
                            try{server.waitFor();}
                            catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                            synchronized(LOCK){stop();}
                        },"Runtime-server").start();
                        ok(result);
                        result.writeString(workspace.cwd.toString());
                        result.writeBoolean(workspace.resumed);
                    }
                }else{
                    require(this==active&&client.equals(owner)&&server!=null&&server.isAlive());
                    stage=7;
                    if(code==RuntimeWire.KEEP){
                        stage=10;
                        data.enforceNoDataAvail();
                        require(owner.isBinderAlive()&&stop(true));
                        ok(result);
                    }else if(code==RuntimeWire.SNAPSHOT){
                        data.enforceNoDataAvail();
                        var tree=RuntimeWire.send(workspace.snapshot(),null);
                        try(tree){
                            ok(result);
                            result.writeTypedObject(tree,Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
                        }
                    }else{
                        try(var in=RuntimeWire.reader(pipe(data))){
                            data.enforceNoDataAvail();
                            var expected=new LinkedHashMap<String,String>();
                            var next=new LinkedHashMap<String,String>();
                            RuntimeWire.read(in,expected);
                            RuntimeWire.read(in,next);
                            RuntimeWire.end(in);
                            stage=8;
                            workspace.replace(expected,next);
                            ok(result);
                        }
                    }
                }
            }catch(Exception|LinkageError failure){
                // A workspace conflict or partial transfer invalidates the lease. Never return private data.
                if(client.equals(owner))stop();
                result.setDataSize(0);
                result.setDataPosition(0);
                result.writeNoException();
                result.writeInt(stage);
            }
        }
        return true;
    }

    // One selected model per workspace. The signed host pins the provider, endpoint, account and budget.
    // Metadata from https://api-docs.deepseek.com/quick_start/agent_integrations/codex/
    // No desktop script, account config, Alpha Search, remote model discovery or browser.
    private static String deepSeekCatalog(RuntimeWire.Catalog catalog)throws IOException{
        String model=switch(catalog){
            case PRO -> """
                "display_name":"DeepSeek-V4-Pro","description":"DeepSeek V4 Pro","priority":2,
                "input_modalities":["text"],"supports_image_detail_original":false,"supports_reasoning_summaries":false,
                """;
            case FLASH -> """
                "display_name":"DeepSeek-Flash","description":"DeepSeek Flash","priority":1,
                "input_modalities":["text","image"],"supports_image_detail_original":true,"supports_reasoning_summaries":true,
                "tool_mode":"code_mode_only","node_repl_disabled":true,"supports_search_tool":false,
                """;
            default -> throw new IOException("No DeepSeek catalog");
        };
        return "{\"models\":[{\"slug\":\""+catalog.slug+"\","+model+"""
          "prefer_websockets":false,"support_verbosity":true,"default_verbosity":"low",
          "apply_patch_tool_type":"freeform","web_search_tool_type":"text",
          "truncation_policy":{"mode":"tokens","limit":10000},
          "supports_parallel_tool_calls":true,"multi_agent_version":"v2","use_responses_lite":false,
          "include_skills_usage_instructions":false,"context_window":1048576,"max_context_window":1048576,
          "effective_context_window_percent":95,"comp_hash":"3000","reasoning_summary_format":"experimental",
          "default_reasoning_summary":"none","default_reasoning_level":"high","supported_reasoning_levels":[
            {"effort":"low","description":"Low"},{"effort":"high","description":"High"},{"effort":"max","description":"Max"}],
          "shell_type":"shell_command","visibility":"list","minimal_client_version":"0.164.0",
          "supported_in_api":true,"experimental_supported_tools":[],
          "base_instructions":"Assist the user with the authorized project. Follow the editor instructions and preserve unrelated work."
        }]}
        """;
    }

    private java.lang.Process launch(int port,String ticket,int mcp,String mcpTicket,RuntimeWire.Catalog catalog)throws Exception{
        var dir=new File(context.getApplicationInfo().nativeLibraryDir);
        var supervisor=new File(dir,"libvfrun.so");
        var engine=new File(dir,"libcodex.so");
        var helper=new File(dir,"libcodexmodehost0.so");
        var search=new File(dir,"libvfrg.so");
        for(var f:List.of(engine,supervisor,helper,search,new File(dir,"libpcre2-8.so"),
                          new File(dir,"libssl.so.4"),new File(dir,"libcrypto.so.4"))){
            require(f.isFile()&&f.canRead()&&!f.canWrite()&&f.getCanonicalFile().equals(new File(dir.getCanonicalFile(),f.getName())));
            if(f==engine||f==supervisor||f==helper||f==search)require(f.canExecute());
        }
        var skill=workspace.home.resolve("skills/vf-project");
        Files.createDirectories(skill);
        Files.write(skill.resolve("SKILL.md"),("""
            ---
            name: vf-project
            description: Build and inspect a VicoFun C++ workspace with authorized editor tools.
            ---
            Inspect the current source tree first. Preserve unrelated changes. Use the editor's build and
            run tools for the Android SDK, then verify the actual console and diagnostics. Only edit project
            source files. Ask the user about conflicts. Never request credentials or change approvals.
            """).getBytes(UTF_8),StandardOpenOption.CREATE_NEW);
        if(mcp>0)Files.write(workspace.home.resolve("config.toml"),("[mcp_servers.vf]\n"+
            "url = \"http://127.0.0.1:"+mcp+"/mcp\"\nbearer_token_env_var = \"VF_MCP_TICKET\"\n"+
            "startup_timeout_sec = 8\n").getBytes(UTF_8),StandardOpenOption.CREATE_NEW);
        var args=new ArrayList<>(List.of(supervisor.getPath(),Integer.toString(Process.myPid()),engine.getPath(),
            "app-server","--listen","stdio://"));
        for(String setting:new String[]{
            "model_provider=\"studio\"","model_providers.studio.name=\"Studio\"",
            "model_providers.studio.base_url=\"http://127.0.0.1:"+port+"/v1\"",
            "model_providers.studio.env_key=\"VF_MODEL_TICKET\"","model_providers.studio.wire_api=\"responses\"",
            "model_providers.studio.requires_openai_auth=false","model_providers.studio.supports_websockets=false",
            "model_providers.studio.request_max_retries=0","model_providers.studio.stream_max_retries=0",
            "analytics.enabled=false","feedback.enabled=false","check_for_update_on_startup=false",
            "features.remote_models=false","features.plugins=false","features.hooks=false",
            "features.multi_agent=true","features.shell_tool=true","features.code_mode_host=true",
            "features.code_mode="+(catalog==RuntimeWire.Catalog.FLASH),
            "features.remote_control=false","web_search=\"disabled\"","shell_environment_policy.inherit=\"none\""
        })Collections.addAll(args,"-c",setting);
        for(var entry:RuntimeTools.shell(dir.toPath().toRealPath(),workspace.home).entrySet())
            Collections.addAll(args,"-c","shell_environment_policy.set."+entry.getKey()+"=\""+entry.getValue()+"\"");
        if(catalog!=RuntimeWire.Catalog.DEFAULT){
            var path=workspace.home.resolve("models.json");
            Files.write(path,deepSeekCatalog(catalog).getBytes(UTF_8),StandardOpenOption.CREATE_NEW);
            Collections.addAll(args,"-c","model_catalog_json=\""+path+"\"","-c","model=\""+catalog.slug+"\"");
        }
        var cmd=new ProcessBuilder(args).directory(workspace.cwd.toFile());
        var env=cmd.environment();
        env.clear();
        env.put("VF_BOOT",Integer.toString(boot));
        env.put("PATH","/system/bin");
        env.put("SHELL","/system/bin/sh");
        env.put("LD_LIBRARY_PATH",dir.getPath());
        env.put("HOME",workspace.home.toString());
        env.put("CODEX_HOME",workspace.home.toString());
        env.put("TMPDIR",workspace.home.toString());
        env.put("CODEX_INTERNAL_APP_SERVER_REMOTE_CONTROL_DISABLED","1");
        env.put("VF_MODEL_TICKET",ticket);
        if(mcp>0)env.put("VF_MCP_TICKET",mcpTicket);
        return cmd.redirectError(new File("/dev/null")).start();
    }

    private void pump(InputStream in,OutputStream out){
        new Thread(()->{
            try(in;out){
                byte[] block=new byte[32768];
                for(int n;(n=in.read(block))!=-1;){out.write(block,0,n);out.flush();}
            }catch(IOException disconnected){/* EOF or cancellation */}
            finally{synchronized(LOCK){stop();}}
        },"Runtime-stdio").start();
    }

    @Override public void binderDied(){synchronized(LOCK){stop();}}
    private Path marker()throws IOException{
        return WorkspaceFiles.privateRoot(context.getNoBackupFilesDir()).resolve("vf-active."+boot);
    }

    private void stop(){stop(false);}

    /** Under LOCK. Only the first, synchronous KEEP request may authorize retention.
     * If waiting times out the process watcher finishes cleanup without retention. */
    private boolean stop(boolean keep){
        if(active!=this)return false;
        if(!closed){
            closed=true;
            if(owner!=null)try{owner.unlinkToDeath(this,0);}catch(NoSuchElementException ignored){}
            for(var stream:pipes)RuntimeWire.dispose(stream);
            if(server!=null&&server.isAlive()){
                // Closing stdio tells the monitor to reap. Process.destroy may kill the monitor itself.
                RuntimeWire.dispose(server.getOutputStream());
                try{server.waitFor(800,TimeUnit.MILLISECONDS);}
                catch(InterruptedException interrupted){Thread.currentThread().interrupt();keep=false;}
            }
        }else keep=false;
        if(server!=null&&server.isAlive())return false;
        try{
            // Never walk files when a lost supervisor cannot attest that all its jobs exited.
            if(workspace==null||!Files.notExists(marker(),LinkOption.NOFOLLOW_LINKS))return false;
            keep=keep&&owner.isBinderAlive();
            workspace.finish(keep);
            return keep;
        }catch(IOException|RuntimeException invalid){
            // An unfinished directory is never a saved session. The next safe START purges it.
            return false;
        }finally{active=null;}
    }
}
