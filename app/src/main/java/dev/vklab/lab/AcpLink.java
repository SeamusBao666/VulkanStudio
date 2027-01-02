package dev.vklab.lab;

import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import org.json.*;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** One authenticated local stdio stream, plus one strictly framed exit receipt.
 * Manual PINs are never copied. Direct launch uses a fresh 128-bit nonce on
 * Termux stdin, valid for this foreground request only. */
final class AcpLink implements AutoCloseable {
    static final String CWD=AgySetup.CWD;
    enum Phase { PIN,PROOF,START,DISCOVERY }
    static final class SetupError extends IOException{
        final String reason;
        SetupError(String reason){super("ACP_"+reason);this.reason=reason;}
    }
    private final long deadline;
    final boolean direct;
    private volatile Socket report;
    private final AtomicReference<String> end=new AtomicReference<>();
    private final CompletableFuture<Integer> exit=new CompletableFuture<>();
    private volatile boolean watching;
    volatile int exitCode=-1;
    private final int port;
    private final String challenge;
    private final String proof;
    final ServerSocket listener;
    final String pin;
    volatile Phase stage=Phase.PIN;
    volatile Socket pipe;
    volatile AcpClient client;
    volatile AcpClient.Session session;
    volatile boolean closed;
    volatile Runnable disconnected=()->{};
    String initialModel="",chosen="";
    volatile Runnable catalogChanged=()->{};
    private boolean discovery,explicit;
    // The editor owns the displayed selection. The reader publishes immutable
    // snapshots only; delayed callbacks cannot replace an explicit choice.
    void syncCatalog(){
        if(!ready()||!discovery&&explicit)return;
        var now=client.snapshot();
        if(now==null||!now.sessionId().equals(session.sessionId()))return;
        session=now;
        initialModel=now.model();
        if(!explicit)chosen=initialModel;
    }
    boolean explicitChoice(){return explicit;}
    void choose(String id){
        chosen=id;
        explicit=!id.isEmpty();
    }
    void sealCatalog(){
        if(!discovery)return;
        if(explicit)client.sealDiscovery();
        syncCatalog();
        discovery=false;
    }
    boolean resumeProject;

    AcpLink()throws IOException{this(false);}
    AcpLink(boolean direct)throws IOException{
        this.direct=direct;
        deadline=android.os.SystemClock.elapsedRealtime()+(direct?20_000:120_000);
        listener=new ServerSocket(0,2,InetAddress.getByName("127.0.0.1"));
        port=listener.getLocalPort();
        var rng=new SecureRandom();
        pin=direct?HexFormat.of().formatHex(rng.generateSeed(16)):String.format(Locale.ROOT,"%010d",rng.nextLong()&0x1ffffffffL);
        byte[] bytes=new byte[16];
        rng.nextBytes(bytes);
        challenge=HexFormat.of().formatHex(bytes);
        try{
            proof=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(challenge.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        }catch(java.security.NoSuchAlgorithmException impossible){listener.close();throw new IOException();}
    }
    String autoSecret(){
        if(!direct||closed||stage!=Phase.PIN)throw new IllegalStateException();
        return pin;
    }
    int port(){return port;}
    String proof(){return proof;}
    String command(android.content.Context context){
        if(direct)throw new IllegalStateException();
        var lib=NativeTools.installed(context,context.getPackageName());
        return AgySetup.command(port,proof,lib==null?null:lib.toString());
    }
    private static void send(Socket socket,String value)throws IOException{
        socket.getOutputStream().write((value+"\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }
    private void expect(Socket socket,String value,String error)throws IOException{
        byte[] expected=(value+"\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] got=new byte[expected.length];
        for(int i=0;i<got.length;i++){
            long left=remaining();
            socket.setSoTimeout((int)left);
            int c=socket.getInputStream().read();
            if(c<0)throw new EOFException();
            if(c=='\n'&&i<got.length-1)throw new SetupError(error);
            got[i]=(byte)c;
        }
        // A queued frame may arrive before the editor wakes up. Check again
        // after reading, before using any buffered confirmation.
        remaining();
        if(!java.security.MessageDigest.isEqual(expected,got))throw new SetupError(error);
    }
    private long remaining()throws IOException{
        if(closed)throw new EOFException();
        long left=deadline-android.os.SystemClock.elapsedRealtime();
        if(left<=0)throw new SocketTimeoutException();
        return left;
    }
    void connect(java.util.function.Consumer<Phase> progress)throws Exception{
        try{open(progress);}
        catch(Exception failure){record(failure);close();throw failure;}
    }
    Socket pairing()throws IOException{
        if(!direct)throw new IllegalStateException();
        try{return transport(ignored->{});}
        catch(IOException failure){record(failure);close();throw failure;}
    }
    private Socket transport(java.util.function.Consumer<Phase> progress)throws IOException{
        Socket socket;
        try(listener){
            listener.setSoTimeout((int)remaining());
            pipe=socket=listener.accept();
            expect(socket,"VF87 "+pin,"PIN");
            stage=Phase.PROOF;
            send(socket,challenge);
            progress.accept(stage);
            expect(socket,"START","PROTOCOL");
            listener.setSoTimeout((int)remaining());
            report=listener.accept();
            expect(report,"REPORT "+challenge,"PROTOCOL");
            report.setSoTimeout(0);
            stage=Phase.START;
            watching=true;
            new Thread(this::watch,"ACP-Exit").start();
            send(socket,"OK START");
            progress.accept(stage);
        }
        socket.setSoTimeout(45_000);
        return socket;
    }
    private void open(java.util.function.Consumer<Phase> progress)throws Exception{
        var socket=transport(progress);
        client=new AcpClient(socket.getInputStream(),socket.getOutputStream(),this::release);
        JSONObject info=client.initialize().getJSONObject("agentInfo");
        if(!AgySetup.VERSION.equals(info.opt("version"))||!"Antigravity ACP Server".equals(info.opt("name")))
            throw new SetupError("VERSION");
        stage=Phase.DISCOVERY;
        progress.accept(stage);
        // 1.6.7 has no session/options. A new session is the only discovery request, never a prompt.
        client.catalogChanged=()->catalogChanged.run();
        var discovered=client.discover(CWD);
        socket.setSoTimeout(0);
        chosen=initialModel=discovered.model();
        discovery=true;
        session=discovered;
    }
    boolean ready(){return !closed&&session!=null&&client.failure()==null;}
    String reason(){return end.get();}
    private void record(Exception e){
        String value="PROTOCOL";
        if(e instanceof AcpClient.RpcError rpc)value=rpc.auth&&stage==Phase.DISCOVERY?"AUTH":"RPC";
        else if(e instanceof SetupError setup)value=setup.reason;
        else if(e instanceof SocketTimeoutException||"ACP_TIMEOUT".equals(e.getMessage()))value="TIMEOUT";
        else if(e instanceof EOFException||e instanceof SocketException)value="EOF";
        else if("ACP_CANCELLED".equals(e.getMessage())||"ACP_CLOSED".equals(e.getMessage()))value="HOST";
        else if(e instanceof AcpClient.ModelChanged||client!=null&&client.modelChanged())value="MODEL";
        end.compareAndSet(null,value);
    }
    private void watch(){
        try(var ctl=report){
            StringBuilder line=new StringBuilder();
            while(line.length()<9){
                int c=ctl.getInputStream().read();
                if(c<0)throw new EOFException();
                if(c=='\n')break;
                line.append((char)c);
            }
            if(!line.toString().matches("EXIT [0-9]{1,3}"))throw new IOException();
            int rc=Integer.parseInt(line.substring(5));
            if(rc>255)throw new IOException();
            exitCode=rc;
            end.compareAndSet(null,"CLI");
            send(ctl,"END "+end.get());
        }catch(IOException lost){end.compareAndSet(null,"LOST");}
        finally{
            exit.complete(exitCode);
            // Valid EXIT can overtake the last JSON line on the other socket.
            // Let the wrapper close stdout after END, bounding a stuck peer.
            if(exitCode<0)shut(pipe);
            else CompletableFuture.delayedExecutor(2,TimeUnit.SECONDS).execute(()->shut(pipe));
        }
    }
    private static void shut(Socket s){
        if(s!=null)try{s.close();}catch(IOException ignored){}
    }
    // Never wait on the UI thread. A stale receipt may not replace a new attempt.
    void reported(java.util.function.IntConsumer update){exit.thenAccept(update::accept);}
    private void release(){
        var c=client;
        if(c!=null&&c.failure()!=null)record(c.failure());
        end.compareAndSet(null,"HOST");
        closed=true;
        try{listener.close();}catch(IOException ignored){}
        shut(pipe);
        if(!watching){shut(report);exit.complete(-1);}
        else if(!exit.isDone())CompletableFuture.delayedExecutor(6,TimeUnit.SECONDS).execute(()->shut(report));
        if(session!=null)disconnected.run();
    }
    @Override public void close(){
        closed=true;
        var c=client;
        if(c!=null)c.close();else release();
    }
}
