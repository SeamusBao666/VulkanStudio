package dev.vklab.lab;

import android.content.Context;
import java.io.*;
import java.net.*;
import java.util.*;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.transport.*;
import org.eclipse.jgit.transport.http.*;
import static org.eclipse.jgit.lib.Constants.*;

/** One user-initiated smart HTTPS operation. No default credentials, URI
 * passwords, redirects, alternate object servers or implicit tag pushes. */
final class GitRemote implements ProgressMonitor,HttpConnectionFactory {
    private final String url;
    private final Context context;
    private final String service;
    private long remaining;
    private int status;
    private boolean cancelled;
    private boolean unsupported;
    static String validate(Context context,String input)throws IOException{
        try{
            URI uri=new URI(input);
            if(input.length()<=1024&&input.startsWith("https://")&&uri.getHost()!=null&&uri.getRawUserInfo()==null&&
               uri.getPort()!=0&&uri.getPort()<=65535&&uri.getRawQuery()==null&&uri.getRawFragment()==null&&
               uri.getRawPath().matches("/[a-zA-Z0-9._~/-]+")&&uri.normalize().equals(uri)&&
               !uri.getPath().contains("/../")&&!uri.getPath().endsWith("/.."))
                return input.endsWith("/")?input.substring(0,input.length()-1):input;
        }catch(URISyntaxException ignored){}
        throw new IOException(context.getString(R.string.git_bad_url));
    }
    GitRemote(Context c,String url,boolean push)throws IOException{
        this.context=c;
        this.url=validate(c,url);
        service=push?"git-receive-pack":"git-upload-pack";
        remaining=Math.min(512L<<20,ProjectStorage.available()/2);
    }
    @Override public HttpConnection create(URL target)throws IOException{return create(target,Proxy.NO_PROXY);}
    @Override public HttpConnection create(URL target,Proxy proxy)throws IOException{
        String endpoint=target.toExternalForm();
        boolean advertise=endpoint.equals(url+"/info/refs?service="+service);
        if(!advertise&&!endpoint.equals(url+"/"+service))throw new IOException(context.getString(R.string.git_bad_url));
        if(isCancelled())throw new InterruptedIOException();
        return new JDKHttpConnection(target,proxy){
            // JGit also supports hosts configured with http.sslVerify=false.
            // Studio never permits replacing either part of Android TLS validation.
            @Override public void configure(javax.net.ssl.KeyManager[] keys,javax.net.ssl.TrustManager[] trust,
                    java.security.SecureRandom random){throw new SecurityException();}
            @Override public void setHostnameVerifier(javax.net.ssl.HostnameVerifier verifier){throw new SecurityException();}
            @Override public void setInstanceFollowRedirects(boolean follow){
                if(follow)throw new SecurityException();
                super.setInstanceFollowRedirects(false);
            }
            @Override public int getResponseCode()throws IOException{
                status=super.getResponseCode();
                return status;
            }
            @Override public InputStream getInputStream()throws IOException{
                String type=getContentType();
                String expected="application/x-"+service+(advertise?"-advertisement":"-result");
                if(type==null||!expected.equalsIgnoreCase(type.split(";",2)[0].trim())){
                    unsupported=true;
                    throw new IOException(context.getString(R.string.git_smart));
                }
                return new FilterInputStream(super.getInputStream()){
                    void count(int n)throws IOException{
                        if(isCancelled())throw new InterruptedIOException();
                        if(n>0&&(remaining-=n)<0)throw new IOException(context.getString(R.string.git_large));
                    }
                    @Override public int read()throws IOException{
                        int b=super.read();count(b==-1?0:1);return b;
                    }
                    @Override public int read(byte[] b,int off,int len)throws IOException{
                        int n=super.read(b,off,len);count(n);return n;
                    }
                };
            }
        };
    }
    private TransportHttp connect(GitStore store,String user,String token)throws Exception{
        if(token.isEmpty()!=user.isEmpty()||user.contains(":")||user.matches("(?s).*\\p{Cc}.*"))
            throw new IOException(context.getString(R.string.git_auth));
        TransportHttp transport=(TransportHttp)Transport.open(store.db,new URIish(url));
        transport.setHttpConnectionFactory(this);
        transport.setTimeout(30);
        transport.setCheckFetchedObjects(true);
        transport.setTagOpt(TagOpt.NO_TAGS);
        transport.setCredentialsProvider(null);
        if(!token.isEmpty())transport.setPreemptiveBasicAuthentication(user,token);
        return transport;
    }
    private IOException failure(){
        int message=remaining<0?R.string.git_large:unsupported?R.string.git_smart:status==401||status==403?R.string.git_auth:
            status==404?R.string.git_missing:status>=300&&status<400?R.string.git_redirect:R.string.git_network;
        // Do not echo server messages, authentication headers or stack traces.
        return new IOException(context.getString(message)+(status>=300?" · HTTP "+status:""));
    }
    private void remember(GitStore store)throws IOException{
        StoredConfig config=store.db.getConfig();
        config.setString("remote","origin","url",url);
        config.save();
    }
    ObjectId fetch(GitStore store,String branch,String user,String token)throws IOException{
        GitStore.checkBranch(context,branch);
        String source=R_HEADS+branch;
        ObjectId id;
        try(Transport transport=connect(store,user,token)){
            var refs=List.of(new RefSpec("+"+source+":"+R_REMOTES+"origin/"+branch));
            FetchResult result=transport.fetch(this,refs);
            id=result.getAdvertisedRef(source).getObjectId();
            if(!store.db.getObjectDatabase().has(id))throw new IOException();
        }catch(Exception e){throw failure();}
        remember(store);
        return id;
    }
    RemoteRefUpdate.Status push(GitStore store,GitStore.Head head,String user,String token)throws IOException{
        store.require(head);
        if(head.id()==null)throw new IOException(context.getString(R.string.git_entry));
        String ref=R_HEADS+head.branch();
        RemoteRefUpdate.Status result;
        try(Transport transport=connect(store,user,token)){
            RemoteRefUpdate change=new RemoteRefUpdate(store.db,ref,head.id(),ref,false,null,null);
            result=transport.push(this,List.of(change)).getRemoteUpdate(ref).getStatus();
        }catch(Exception e){throw failure();}
        if(result==RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD)throw new IOException(context.getString(R.string.git_diverged));
        if(result!=RemoteRefUpdate.Status.OK&&result!=RemoteRefUpdate.Status.UP_TO_DATE)
            throw new IOException(context.getString(R.string.git_rejected)+" · "+result);
        remember(store);
        return result;
    }
    @Override public boolean isCancelled(){
        if(Thread.currentThread().isInterrupted())cancelled=true;
        return cancelled;
    }
    @Override public void start(int total){}
    @Override public void beginTask(String name,int total){}
    @Override public void update(int n){}
    @Override public void endTask(){}
    @Override public void showDuration(boolean show){}
}
