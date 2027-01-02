package dev.vklab.lab;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.*;

/** Task-local HTTP for upstream Responses and MCP clients. No redirects, forwarding URLs or credentials. */
final class CliEndpoint implements AutoCloseable {
    interface Handler { String post(byte[] request)throws Exception; }
    private final ServerSocket socket;
    private final Set<Socket> active=ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor io=new ThreadPoolExecutor(0,6,12,TimeUnit.SECONDS,new SynchronousQueue<>());
    private final String path,type,session,auth;
    interface Tracked { String post(byte[] request,Write write)throws Exception; }
    static final class Write { Runnable flushed; }
    private final Tracked handler;
    final String token=UUID.randomUUID().toString()+UUID.randomUUID();
    int port(){return socket.getLocalPort();}
    CliEndpoint(String path,String type,Handler handler)throws IOException{
        this(path,type,null,"authorization",handler);
    }
    static CliEndpoint messages(String session,Handler handler)throws IOException{
        return new CliEndpoint("/v1/messages","text/event-stream",Objects.requireNonNull(session),"x-api-key",handler);
    }
    static CliEndpoint pi(DshRoute route,String model,Handler handler)throws IOException{
        if(route==DshRoute.DEEPSEEK)throw new IllegalArgumentException();
        return new CliEndpoint(route.localPath(model),"text/event-stream",null,route.auth,handler);
    }
    private CliEndpoint(String path,String type,String session,String auth,Handler handler)throws IOException{
        this(path,type,session,auth,(request,write)->handler.post(request));
    }
    static CliEndpoint tools(Tracked handler)throws IOException{
        return new CliEndpoint("/mcp","application/json",null,"authorization",handler);
    }
    private CliEndpoint(String path,String type,String session,String auth,Tracked handler)throws IOException{
        this.auth=auth;
        this.path=path;this.type=type;this.session=session;this.handler=handler;
        socket=new ServerSocket(0,6,InetAddress.getByName("127.0.0.1"));
        new Thread(this::accept,"Runtime-"+port()).start();
    }
    private void accept(){
        while(!socket.isClosed())try{
            Socket client=socket.accept();
            active.add(client);
            try{io.execute(()->serve(client));}
            catch(RejectedExecutionException busy){active.remove(client);client.close();}
        }catch(IOException closed){close();}
    }
    private static String line(InputStream in)throws IOException{
        var line=new StringBuilder();
        for(int n=0;n<4096;n++){
            int b=in.read();
            if(b=='\r'&&in.read()=='\n')return line.toString();
            if(b<32||b>126)break;
            line.append((char)b);
        }
        throw new IOException();
    }
    private void serve(Socket c){
        try(c){
            c.setSoTimeout(5000);
            var in=new BufferedInputStream(c.getInputStream());
            String first=line(in);
            var headers=new HashMap<String,String>();
            for(int n=0;;n++){
                if(n>=48)return;
                String h=line(in);
                if(h.isEmpty())break;
                int k=h.indexOf(':');
                if(k<=0||headers.put(h.substring(0,k).toLowerCase(Locale.ROOT),h.substring(k+1).strip())!=null)return;
            }
            var out=c.getOutputStream();
            String expected=auth.equals("authorization")?"Bearer "+token:token;
            boolean authorized=expected.equals(headers.get(auth))&&
                (session==null||session.equals(headers.get("x-deepseek-harness-session-id")));
            for(String name:List.of("authorization","x-api-key","x-goog-api-key"))
                if(!auth.equals(name)&&headers.containsKey(name))authorized=false;
            if(!authorized||headers.containsKey("origin")||
               !("127.0.0.1:"+port()).equals(headers.get("host"))){
                reply(out,"401 Unauthorized","");return;
            }
            if(!first.equals("POST "+path+" HTTP/1.1")||headers.containsKey("transfer-encoding")){
                reply(out,"405 Method Not Allowed","");return;
            }
            int n=Integer.parseInt(headers.getOrDefault("content-length","0"));
            if(n<1||n>ModelProvider.requestBudget()){reply(out,"413 Payload Too Large","");return;}
            var bytes=new byte[n];
            new DataInputStream(in).readFully(bytes);
            if(socket.isClosed())return;
            var write=new Write();
            String response=handler.post(bytes,write);
            if(response==null)reply(out,"202 Accepted","");
            else{
                reply(out,"200 OK",response);
                // Only the local socket write completed. This is not a peer acknowledgement.
                if(write.flushed!=null)write.flushed.run();
            }
        }catch(Exception ignored){/* errors are reported locally, never reflected to the caller */}
        finally{active.remove(c);}
    }
    private void reply(OutputStream out,String status,String body)throws IOException{
        byte[] bytes=body.getBytes(UTF_8);
        out.write(("HTTP/1.1 "+status+"\r\nContent-Type: "+type+"\r\nConnection: close\r\nContent-Length: "+
                bytes.length+"\r\n\r\n").getBytes(US_ASCII));
        out.write(bytes);out.flush();
    }
    public void close(){
        try{socket.close();}catch(IOException ignored){}
        io.shutdownNow();
        for(var c:active)try{c.close();}catch(IOException ignored){}
    }
}
