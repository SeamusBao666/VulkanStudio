package dev.vklab.lab;

import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import org.json.*;

/**
 * One user-paired stdio stream. The one-time code is typed in the user's terminal,
 * never sent in an Intent, command line, clipboard, log or persistent preference.
 * The editor cannot start an executable in another UID's private directory.
 */
final class AcpLink implements AutoCloseable {
    static final String CWD=AgySetup.CWD;
    enum Phase { PIN,PROOF,START,DISCOVERY }
    static final class SetupError extends IOException{
        final String reason;
        SetupError(String reason){super("ACP_"+reason);this.reason=reason;}
    }
    private final long deadline=android.os.SystemClock.elapsedRealtime()+120_000;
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
    boolean resumeProject;

    AcpLink()throws IOException{
        listener=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
        port=listener.getLocalPort();
        listener.setSoTimeout(120_000);
        var rng=new SecureRandom();
        pin=String.format(Locale.ROOT,"%010d",rng.nextLong()&0x1ffffffffL);
        byte[] bytes=new byte[16];
        rng.nextBytes(bytes);
        challenge=HexFormat.of().formatHex(bytes);
        try{
            proof=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(challenge.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        }catch(java.security.NoSuchAlgorithmException impossible){listener.close();throw new IOException();}
    }
    String command(android.content.Context context){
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
        Socket socket;
        try(listener){socket=listener.accept();}
        pipe=socket;
        if(closed){socket.close();throw new IOException();}
        // Installation and account sign-in have no ticket or socket. Both
        // directions of this short handshake share a single absolute deadline.
        expect(socket,"VF86 "+pin,"PIN");
        stage=Phase.PROOF;
        send(socket,challenge);
        progress.accept(stage);
        expect(socket,"START","PROTOCOL");
        stage=Phase.START;
        send(socket,"OK START");
        progress.accept(stage);
        socket.setSoTimeout(45_000);
        client=new AcpClient(socket.getInputStream(),socket.getOutputStream(),this::release);
        JSONObject info=client.initialize().getJSONObject("agentInfo");
        if(!AgySetup.VERSION.equals(info.opt("version"))||!"Antigravity ACP Server".equals(info.opt("name")))
            throw new SetupError("VERSION");
        stage=Phase.DISCOVERY;
        progress.accept(stage);
        // 1.6.7 has no session/options. A new session is the only discovery request, never a prompt.
        session=client.open(CWD,List.of(),new JSONArray(),null);
        socket.setSoTimeout(0);
        chosen=initialModel=session.model();
    }
    boolean ready(){return !closed&&session!=null&&client.failure()==null;}
    private void release(){
        closed=true;
        try{listener.close();}catch(IOException ignored){}
        var s=pipe;
        if(s!=null)try{s.close();}catch(IOException ignored){}
        if(session!=null)disconnected.run();
    }
    @Override public void close(){
        closed=true;
        var c=client;
        if(c!=null)c.close();else release();
    }
}
