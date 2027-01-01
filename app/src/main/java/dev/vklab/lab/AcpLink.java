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
    static final String SHA="fe315e1d117fcf52e03f611d521c2a30db47a0571123cc615c9fba408cdab0e7";
    static final String ROOT="/data/data/com.termux/files/home/.vf-acp";
    static final String CWD=ROOT+"/studio";
    private static final String PREPARE="( set -eu; exe=$(command -v agy); "+
        "test \"$(sha256sum \"$exe\" | cut -d ' ' -f 1)\" = "+SHA+" || { echo 'Need official Android agy 1.6.7'; exit 1; }; "+
        "unset GEMINI_API_KEY GOOGLE_API_KEY GOOGLE_APPLICATION_CREDENTIALS GOOGLE_GENAI_USE_VERTEXAI; "+
        "umask 077; export HOME="+ROOT+" AGY_CLI_DISABLE_AUTO_UPDATE=true; mkdir -p "+CWD+"; cd "+CWD+"; ";
    static final String LOGIN=PREPARE+"exec \"$exe\" acp --login --disable-telemetry )";

    final ServerSocket listener;
    final String pin;
    volatile Socket pipe;
    volatile AcpClient client;
    volatile AcpClient.Session session;
    volatile boolean closed;
    volatile Runnable disconnected=()->{};
    String chosen="";
    boolean delivered;

    AcpLink()throws IOException{
        listener=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
        listener.setSoTimeout(120_000);
        pin=String.format(Locale.ROOT,"%010d",new SecureRandom().nextLong()&0x1ffffffffL);
    }
    String command(android.content.Context context){
        // Same system-installed rg as the signed runtime. The shell owns its scratch directory.
        // No copied executable and no persistent PATH or profile modification.
        var lib=NativeTools.installed(context,context.getPackageName());
        String tools=lib==null?"":"lib='"+lib+"'; if test -x \"$lib/libvfrg.so\" && "+
            "vfbin=$(mktemp -d \"$HOME/bin.XXXXXXXX\") && ln -s \"$lib/libvfrg.so\" \"$vfbin/rg\"; then "+
            "export PATH=\"$vfbin:$PATH\" LD_LIBRARY_PATH=\"$lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}\"; "+
            "trap 'unlink \"$vfbin/rg\"; rmdir \"$vfbin\"' EXIT; fi; ";
        return PREPARE+tools+"read -rsp 'VicoFun PIN: ' code; echo; exec 3<>/dev/tcp/127.0.0.1/"+listener.getLocalPort()+
            "; printf '%s\\n' \"$code\" >&3; unset code; \"$exe\" acp --stdio --sandbox --disable-telemetry <&3 >&3 3>&- )";
    }
    void connect()throws Exception{
        Socket socket;
        try(listener){socket=listener.accept();}
        pipe=socket;
        if(closed){socket.close();throw new IOException();}
        socket.setSoTimeout(5000);
        byte[] expected=(pin+"\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] got=new byte[expected.length];
        new DataInputStream(socket.getInputStream()).readFully(got);
        if(!java.security.MessageDigest.isEqual(expected,got))throw new IOException();
        socket.setSoTimeout(45_000);
        client=new AcpClient(socket.getInputStream(),socket.getOutputStream(),this::release);
        JSONObject info=client.initialize().getJSONObject("agentInfo");
        if(!"1.6.7".equals(info.opt("version"))||!"Antigravity ACP Server".equals(info.opt("name")))
            throw new IOException("ACP_VERSION");
        // 1.6.7 has no session/options. A new session is the only discovery request, never a prompt.
        session=client.open(CWD,List.of(),new JSONArray(),null);
        socket.setSoTimeout(0);
        chosen=session.model();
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
