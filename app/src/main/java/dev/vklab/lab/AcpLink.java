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
    static final String SHA=AgySetup.SHA;
    static final String CWD=AgySetup.CWD;
    enum Phase { PIN,FOUND,MISSING,OTHER,DOWNLOAD,VERIFIED,LOGIN,START }
    static final class SetupError extends IOException{
        final String reason;
        SetupError(String reason){super("AGY_"+reason);this.reason=reason;}
    }
    private final long deadline=android.os.SystemClock.elapsedRealtime()+120_000;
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
    String command(android.content.Context context,boolean login){
        var lib=NativeTools.installed(context,context.getPackageName());
        return AgySetup.command(listener.getLocalPort(),proof,login,lib==null?null:lib.toString());
    }
    private static void send(Socket socket,String value)throws IOException{
        socket.getOutputStream().write((value+"\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }
    private static Phase receive(Socket socket,int timeout,Phase... expected)throws IOException{
        var line=new StringBuilder();
        long end=android.os.SystemClock.elapsedRealtime()+timeout;
        while(line.length()<32){
            long left=end-android.os.SystemClock.elapsedRealtime();
            if(left<=0)throw new SocketTimeoutException();
            socket.setSoTimeout((int)left);
            int c=socket.getInputStream().read();
            if(c==-1)throw new EOFException();
            if(c=='\n'){
                String word=line.toString();
                if(word.matches("ERROR (ABI|HOME|CACHE|TOOLS|DECLINED|MODE|STORAGE|NETWORK|ARCHIVE|BINARY|VERSION|LOGIN|LINK|ACK|INPUT|WAIT|INTERRUPTED|SETUP)"))
                    throw new SetupError(word.substring(6));
                for(var phase:expected)if(word.equals(phase.name()))return phase;
                break;
            }
            if(c!=' '&&(c<'A'||c>'Z'))break;
            line.append((char)c);
        }
        throw new SetupError("PROTOCOL");
    }
    private void acknowledge(Socket socket,Phase next,java.util.function.Consumer<Phase> progress)throws IOException{
        // Do not let presentation delay the terminal's ACK. While the activity is
        // paused its UI queue may still show the previous step on foreground return.
        stage=next;
        send(socket,"OK");
        progress.accept(next);
    }
    void connect(boolean login,java.util.function.Consumer<Phase> progress)throws Exception{
        Socket socket;
        try(listener){socket=listener.accept();}
        pipe=socket;
        if(closed){socket.close();throw new IOException();}
        byte[] expected=("VF82 "+pin+"\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] got=new byte[expected.length];
        for(int i=0;i<got.length;i++){
            long left=deadline-android.os.SystemClock.elapsedRealtime();
            if(left<=0)throw new SocketTimeoutException();
            socket.setSoTimeout((int)left);
            int c=socket.getInputStream().read();
            if(c<0)throw new EOFException();
            if(c=='\n'&&i<got.length-1)throw new SetupError("PIN");
            got[i]=(byte)c;
        }
        if(!java.security.MessageDigest.isEqual(expected,got))throw new SetupError("PIN");
        // A stale pasted command must not launch agy against a recycled port.
        send(socket,challenge);
        var source=receive(socket,45_000,Phase.FOUND,Phase.MISSING,Phase.OTHER);
        acknowledge(socket,source,progress);
        if(source!=Phase.FOUND)acknowledge(socket,receive(socket,120_000,Phase.DOWNLOAD),progress);
        acknowledge(socket,receive(socket,360_000,Phase.VERIFIED),progress);
        if(login)acknowledge(socket,receive(socket,15_000,Phase.LOGIN),progress);
        acknowledge(socket,receive(socket,login?600_000:15_000,Phase.START),progress);
        socket.setSoTimeout(45_000);
        client=new AcpClient(socket.getInputStream(),socket.getOutputStream(),this::release);
        JSONObject info=client.initialize().getJSONObject("agentInfo");
        if(!AgySetup.VERSION.equals(info.opt("version"))||!"Antigravity ACP Server".equals(info.opt("name")))
            throw new SetupError("VERSION");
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
