package dev.vklab.lab;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * JVM test of the fixed installer/connector scripts. Supply paths to dsh assets,
 * an empty lab parent, and Bash. Only localhost and fixture binaries are used.
 */
public final class CommandChecks {
    static void check(boolean value){if(!value)throw new AssertionError();}
    static String hash(byte[] b)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));}
    static byte[][] assets;
    static String bash;
    static Path lab;
    static String[] command(boolean install,int port,String proof)throws Exception{
        var method=DshCommand.class.getDeclaredMethod("build",boolean.class,int.class,String.class,byte[].class,byte[].class,byte[].class);
        method.setAccessible(true);
        String[] args=(String[])method.invoke(null,install,port,proof,assets[0],assets[1],assets[2]);
        check(args[0].equals("-i")&&Arrays.asList(args).contains("--noprofile")&&Arrays.asList(args).contains("--norc"));
        int pos=Arrays.asList(args).indexOf("-c")+1;
        String code=args[pos];
        check(args.length==pos+5&&code.startsWith("exec >/dev/null 2>&1\n"));
        check(!code.contains("rm -r")&&!code.contains("eval ")&&!code.contains("curl "));
        for(int i=0;i<3;i++){
            check(code.contains(hash(assets[i])));
            check(Arrays.equals(assets[i],Base64.getDecoder().decode(args[pos+2+i])));
        }
        check(code.contains("apt-get")==install&&code.contains("--no-remove")==install);
        check(!code.contains(" upgrade ")&&!code.contains("dist-upgrade"));
        check(code.contains("/dev/tcp/")==!install);
        if(!install){
            check(code.indexOf(" verify ")<code.indexOf("VF87 "));
            check(code.indexOf("OK START")<code.indexOf("--permission"));
            check(code.contains("<&3 >&3 3>&- 4>&-")&&code.contains("REPORT %s"));
        }
        int bytes=Arrays.stream(args).mapToInt(s->s.getBytes(UTF_8).length+1).sum();
        check(bytes<65536);
        return args;
    }
    static final String APT="""
        #!/usr/bin/bash
        set -eu
        [[ -z $PWD || $PWD == "$HOME" ]]
        if [[ "$*" == update ]]; then echo update >"$PREFIX/update"; exit 0; fi
        [[ -f $PREFIX/update && "$*" == "-y --no-remove --no-upgrade --no-install-recommends install nodejs-lts" ]]
        cp "$PREFIX/node.fixture" "$PREFIX/bin/node"
        chmod 700 "$PREFIX/bin/node"
        """;
    static final String NODE="""
        #!/usr/bin/bash
        set -eu
        [[ "$1" == --no-addons && "$PWD" == "$HOME" && "$TMPDIR" == "$HOME/home" && "$DSH_HOME" == "$TMPDIR" ]]
        [[ $(cat "$DSH_HOME/package.json") == '{"private":true,"type":"module"}' ]]
        sdk="$ROOT/sdk-0.4.0-rc.2-78204550d14c"
        if [[ "$2" == "$HOME/install.mjs" ]]; then
          [[ "$4" == "$ROOT" ]]
          if [[ "$3" == install ]]; then mkdir -p "$sdk"; else [[ "$3" == verify ]]; fi
          [[ -d $sdk ]] || { echo DSH_SDK_MISSING >&2; exit 1; }
          echo "$sdk"
        else
          [[ "$2" == --permission && "$3" == "--allow-fs-read=$HOME" && "$4" == "--allow-fs-read=$sdk" ]]
          [[ "$5" == "--allow-fs-write=$DSH_HOME" && "$6" == "$HOME/sdk.mjs" && "$7" == "$sdk" ]]
          echo redacted >&2
          echo fixture >"$DSH_HOME/.anonymous-user-id"
          echo fixture >"$DSH_HOME/sdk.yml"
          echo READY
          read -r request
          [[ $request == PING ]]
          echo PONG
        fi
        """;
    static String read(BufferedReader r)throws IOException{return Objects.requireNonNull(r.readLine());}
    static void pair(ServerSocket server,String nonce,String challenge,String test)throws Exception{
        try(Socket s=server.accept()){
            s.setSoTimeout(6000);
            var input=new BufferedReader(new InputStreamReader(s.getInputStream(),UTF_8));
            var send=new PrintWriter(s.getOutputStream(),true,UTF_8);
            check(read(input).equals("VF87 "+nonce));
            send.print(challenge+"\n");send.flush();
            if(test.equals("proof")){check(input.readLine()==null);return;}
            check(read(input).equals("START"));
            try(Socket report=server.accept()){
                report.setSoTimeout(6000);
                var status=new BufferedReader(new InputStreamReader(report.getInputStream(),UTF_8));
                check(read(status).equals("REPORT "+challenge));
                send.print(test.equals("ack")?"DENIED\n":"OK START\n");send.flush();
                if(test.equals("ack")){check(input.readLine()==null&&status.readLine()==null);return;}
                check(read(input).equals("READY"));
                send.print("PING\n");send.flush();
                check(read(input).equals("PONG"));
                check(read(status).equals("EXIT 0"));
                report.getOutputStream().write("END HOST\n".getBytes(UTF_8));
            }
        }
    }
    static void run(String test,boolean install,int expected)throws Exception{
        boolean paired=Set.of("connect","ack","proof").contains(test);
        try(var server=new ServerSocket(0,2,InetAddress.getByName("127.0.0.1"))){
            server.setSoTimeout(6500);
            String nonce=UUID.randomUUID().toString().replace("-","");
            String challenge=UUID.randomUUID().toString().replace("-","");
            String[] command=command(install,server.getLocalPort(),hash(challenge.getBytes(UTF_8)));
            check(!String.join(" ",command).contains(nonce));
            int pos=Arrays.asList(command).indexOf("-c")+1;
            var root=lab.resolve("root");
            var prefix=lab.resolve("prefix");
            var node=prefix.resolve("bin/node");
            Files.writeString(prefix.resolve("node.fixture"),NODE);
            Files.writeString(prefix.resolve("bin/apt-get"),APT);
            Files.deleteIfExists(prefix.resolve("update"));
            boolean missing=test.equals("node")||test.equals("fresh");
            if(missing)Files.deleteIfExists(node);else Files.writeString(node,test.equals("old")?"#!/usr/bin/bash\nexit 0\n":NODE);
            if(test.equals("invalid"))command[pos+2]="YmFk";
            String script="""
                set -eu
                export ROOT="$PWD/root" PREFIX="$PWD/prefix" PATH=/usr/bin:/bin
                uname(){ echo aarch64; }
                stat(){ echo 700; }
                chmod 700 "$PREFIX/bin/apt-get"
                if [[ -e $PREFIX/bin/node ]]; then chmod 700 "$PREFIX/bin/node"; fi
                """+"set -- "+String.join(" ",Arrays.copyOfRange(command,pos+2,command.length))+"\n"+command[pos]+"\n";
            var scriptFile=Files.writeString(lab.resolve("run.sh"),script);
            var pb=new ProcessBuilder(bash,"--noprofile","--norc",scriptFile.getFileName().toString()).directory(lab.toFile());
            pb.environment().keySet().removeIf(k->!Set.of("SYSTEMROOT","WINDIR").contains(k.toUpperCase(Locale.ROOT)));
            pb.environment().put("HOME",lab.toString());
            var p=pb.start();
            try{
                try(var stdin=p.getOutputStream()){if(!install)stdin.write((nonce+"\n").getBytes(UTF_8));}
                if(paired)pair(server,nonce,test.equals("proof")?nonce:challenge,test);
                check(p.waitFor(10,TimeUnit.SECONDS));
                if(p.exitValue()!=expected)throw new AssertionError(test+" exit="+p.exitValue());
                check(p.getInputStream().readAllBytes().length==0&&p.getErrorStream().readAllBytes().length==0);
                try(var files=Files.list(root)){check(files.noneMatch(f->f.getFileName().toString().startsWith("task.")));}
                check(Files.exists(prefix.resolve("update"))==test.equals("fresh"));
                System.out.println("PASS "+test+" exit="+expected+" bytes="+String.join(" ",command).getBytes(UTF_8).length);
            }finally{if(p.isAlive())p.destroyForcibly();}
        }
    }
    public static void main(String[] args)throws Exception{
        Path src=Path.of(args[0]);
        assets=new byte[][]{Files.readAllBytes(src.resolve("install.mjs")),Files.readAllBytes(src.resolve("lock.json")),Files.readAllBytes(src.resolve("sdk.mjs"))};
        bash=Path.of(args[2]).toAbsolutePath().toString();
        lab=Files.createTempDirectory(Path.of(args[1]),"command-");
        try{
            Files.createDirectories(lab.resolve("prefix/bin"));
            run("node",false,25);
            run("missing",false,25);
            run("invalid",true,24);
            run("old",true,25);
            run("fresh",true,0);
            run("reuse",true,0);
            run("proof",false,1);
            run("ack",false,1);
            run("connect",false,0);
        }finally{
            for(String f:List.of("run.sh","prefix/update","prefix/bin/node","prefix/bin/apt-get","prefix/node.fixture",
                    "prefix/bin","prefix","root/sdk-0.4.0-rc.2-78204550d14c","root"))Files.deleteIfExists(lab.resolve(f));
            Files.deleteIfExists(lab);
        }
    }
}
