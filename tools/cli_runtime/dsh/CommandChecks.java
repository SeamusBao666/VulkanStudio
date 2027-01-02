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
    static String[] command(boolean install,boolean pi,int port,String proof)throws Exception{
        var method=DshCommand.class.getDeclaredMethod("build",boolean.class,int.class,String.class,byte[].class,byte[].class,byte[].class,byte[].class);
        method.setAccessible(true);
        String[] args=(String[])method.invoke(null,install,port,proof,assets[0],assets[1],assets[2],pi?assets[3]:null);
        String prefix="/data/data/com.termux/files/usr";
        String root="/data/data/com.termux/files/home/.vf-dsh";
        var fixed=List.of("-i","ROOT="+root,"HOME="+root,"PREFIX="+prefix,"PATH="+prefix+"/bin:/system/bin",
            "TMPDIR="+prefix+"/tmp","LANG=C.UTF-8","TERM=xterm-256color","ANDROID_DATA=/data","ANDROID_ROOT=/system",
            "NODE_NO_WARNINGS=1",prefix+"/bin/bash","--noprofile","--norc","-c");
        int pos=Arrays.asList(args).indexOf("-c")+1;
        check(fixed.equals(Arrays.asList(args).subList(0,pos))&&args[pos+1].equals("vf"));
        int count=pi?4:3;
        String action=(install?"install":"verify")+(pi?"-pi":"");
        String code=args[pos];
        check(args.length==pos+2+count&&code.startsWith("exec >/dev/null 2>&1\n"));
        String cleanup="if [[ $fetch == \"$tmp\"/fetch.* && -d $fetch && ! -L $fetch && -O $fetch ]]; then rm -rf -- \"$fetch\"; fi";
        check(code.contains("tmp=$(mktemp -d \"$ROOT/task.XXXXXXXXXX\")")&&
            code.contains("$tmp == \"$ROOT\"/task.* && -d $tmp && ! -L $tmp && -O $tmp"));
        check(code.contains(cleanup)&&code.indexOf(cleanup)==code.lastIndexOf(cleanup));
        String safe=code.replace(cleanup,"");
        check(!safe.contains("rm -r")&&!safe.contains("rm -fr")&&!safe.contains("eval ")&&!safe.contains("curl "));
        check(code.contains("fetch=$(mktemp -d \"$tmp/fetch.XXXXXXXXXX\")")==install);
        check(code.contains("mv -nT -- \"$stage\" \"$private\" && [[ ! -e $stage ]]")==install);
        if(install){
            check(code.indexOf("use_private \"$stage\" && usable")<code.indexOf("mv -nT"));
            check(code.contains("Acquire::AllowInsecureRepositories=false")&&
                code.contains("Acquire::AllowDowngradeToInsecureRepositories=false")&&code.contains("APT::Get::AllowUnauthenticated=false"));
            check(code.contains("download \"$pkg=$ver\"")&&code.contains("\"$PREFIX/bin/dpkg-deb\" -x"));
            check(code.contains("sha256sum < \"${deb[0]}\"")&&code.indexOf("sha256sum < \"${deb[0]}\"")<code.indexOf("\"$PREFIX/bin/dpkg-deb\" -x"));
        }
        check(!code.contains("export LD_LIBRARY_PATH")&&code.contains("LD_LIBRARY_PATH=$base/lib"));
        check(code.contains("major<24")&&code.contains("major===24 && minor<24"));
        check(!code.contains("--allow-unauthenticated")&&!code.contains("trusted=yes")&&!code.contains(" install nodejs"));
        check(!code.contains("dpkg -i")&&!code.contains("apt install")&&!code.contains("apt-get install"));
        check(code.contains("unpack \"$4\" pi-lock.json ")==pi);
        check(code.contains("--no-addons \"$tmp/install.mjs\" "+action+" \"$ROOT\" </dev/null"));
        check(!code.contains("--allow-net")&&!code.contains("--allow-child-process")&&!code.contains("--allow-addons"));
        for(int i=0;i<count;i++){
            check(code.contains(hash(assets[i])));
            check(Arrays.equals(assets[i],Base64.getDecoder().decode(args[pos+2+i])));
        }
        check(code.contains("apt-get")==install&&code.contains("apt-cache")==install&&code.contains("dpkg-deb")==install);
        check(!code.contains(" upgrade ")&&!code.contains("dist-upgrade"));
        check(code.contains("/dev/tcp/")==!install);
        if(!install){
            check(code.indexOf(" "+action+" ")<code.indexOf("VF87 "));
            check(code.indexOf("OK START")>0&&code.indexOf("OK START")<code.indexOf("--permission \"--allow-fs-read="));
            check(code.contains("<&3 >&3 3>&- 4>&-")&&code.contains("REPORT %s"));
        }
        int bytes=Arrays.stream(args).mapToInt(s->s.getBytes(UTF_8).length+1).sum();
        check(bytes<(pi?80:64)*1024);
        for(String arg:args)check(arg.getBytes(UTF_8).length<32768);
        return args;
    }
    static final List<String> PACKAGES=List.of("nodejs-lts","libc++","openssl","c-ares","libicu","libsqlite","zlib");
    static final String APT="""
        #!/usr/bin/bash
        set -eu
        [[ $PWD == "$HOME"/fetch.* && -z ${LD_LIBRARY_PATH:-} && ! -L "$PWD" ]]
        case ${0##*/} in
          apt-get)
            [[ "$1 $2 $3 $4 $5 $6" == "-o Acquire::AllowInsecureRepositories=false -o Acquire::AllowDowngradeToInsecureRepositories=false -o APT::Get::AllowUnauthenticated=false" ]]
            shift 6
            if [[ "$*" == "-o APT::Update::Error-Mode=any update" ]]; then
              echo update >> "$PREFIX/log"
              [[ $CASE != unsigned ]] || exit 100
              exit 0
            fi
            [[ $1 == download && $# == 2 && $2 == *=24.24.0-1 && -f $PREFIX/log ]]
            echo "download ${2%=*}" >> "$PREFIX/log"
            printf %s "$2" > part.deb
            [[ $CASE != network ]] || exit 100
            if [[ $CASE == tamper ]]; then echo damaged >> part.deb; fi
            ;;
          apt-cache)
            [[ $1 == --no-all-versions && $2 == show && $# == 3 && -f $PREFIX/log ]]
            [[ $CASE != metadata ]] || exit 2
            digest=$(printf %s "$3=24.24.0-1" | sha256sum)
            echo "Package: $3"
            echo "Version: 24.24.0-1"
            if [[ $CASE == arch ]]; then echo "Architecture: x86_64"; else echo "Architecture: aarch64"; fi
            if [[ $CASE != nohash ]]; then echo "SHA256: ${digest%% *}"; fi
            echo
            echo "Package: $3"
            echo "Version: 24.23.0-1"
            echo "SHA256: ${digest%% *}"
            ;;
          dpkg-deb)
            [[ $# == 3 && $1 == -x && $2 == "$PWD/part.deb" && $3 == "$PWD/tree" ]]
            pkg=$(cat "$2"); pkg=${pkg%=*}
            echo "extract $pkg" >> "$PREFIX/log"
            dest="$3$PREFIX"
            mkdir -p "$dest/lib" "$dest/bin" "$dest/share/doc/$pkg"
            echo keep > "$dest/share/doc/$pkg/copyright"
            [[ $CASE != unpack ]] || exit 2
            if [[ $pkg == nodejs-lts ]]; then
              cp "$PREFIX/node.fixture" "$dest/bin/node"
              chmod 700 "$dest/bin/node"
            fi
            ;;
          *) exit 1;;
        esac
        """;
    static final String NODE="""
        #!/usr/bin/bash
        set -eu
        [[ "$1" == --no-addons && "$PWD" == "$HOME" && "$TMPDIR" == "$HOME/home" && "$DSH_HOME" == "$TMPDIR" ]]
        [[ $(cat "$DSH_HOME/package.json") == '{"private":true,"type":"module"}' ]]
        if [[ $0 == "$PREFIX/bin/node" ]]; then
          [[ -z ${LD_LIBRARY_PATH:-} ]]
        else
          [[ $LD_LIBRARY_PATH == "${0%/bin/node}/lib" && -d $LD_LIBRARY_PATH ]]
          [[ $0 == "$HOME"/fetch.*/tree"$PREFIX/bin/node" || $0 == "$ROOT/node-aarch64$PREFIX/bin/node" ]]
        fi
        if [[ $2 == --permission && $3 == -e ]]; then
          [[ $4 == *process.versions.node* && $4 == *node:crypto* && $4 == *node:zlib* ]]
          [[ $CASE != broken ]] || exit 1
          exit 0
        fi
        sdk="$ROOT/sdk-0.4.0-rc.2-78204550d14c"
        suffix=""
        if [[ $CASE == pi-* ]]; then
          [[ -s $HOME/pi-lock.json ]]
          sdk="$ROOT/sdk-0.4.0-rc.2-47a3ceb09639"
          suffix=-pi
        else
          [[ ! -e $HOME/pi-lock.json ]]
        fi
        if [[ "$2" == "$HOME/install.mjs" ]]; then
          [[ $# == 4 && "$4" == "$ROOT" ]]
          if [[ "$3" == "install$suffix" ]]; then mkdir -p "$sdk"; else [[ "$3" == "verify$suffix" ]]; fi
          [[ -d $sdk ]] || { echo DSH_SDK_MISSING >&2; exit 1; }
          echo "$sdk"
        else
          [[ $# == 7 && "$2" == --permission && "$3" == "--allow-fs-read=$HOME" && "$4" == "--allow-fs-read=$sdk" ]]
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
        boolean pi=test.startsWith("pi-");
        boolean paired=Set.of("connect","ack","proof","pi-connect").contains(test);
        try(var server=new ServerSocket(0,2,InetAddress.getByName("127.0.0.1"))){
            server.setSoTimeout(6500);
            String nonce=UUID.randomUUID().toString().replace("-","");
            String challenge=UUID.randomUUID().toString().replace("-","");
            String[] command=command(install,pi,server.getLocalPort(),hash(challenge.getBytes(UTF_8)));
            check(!String.join(" ",command).contains(nonce));
            int pos=Arrays.asList(command).indexOf("-c")+1;
            Path here=lab.resolve(pi||Set.of("reuse","private","ack","proof","connect").contains(test)?"fresh":test);
            var root=Files.createDirectories(here.resolve("root"));
            var prefix=here.resolve("prefix");
            Files.createDirectories(prefix.resolve("bin"));
            var node=prefix.resolve("bin/node");
            var saved=root.resolve("node-aarch64");
            var sentinel=Files.writeString(Files.createDirectories(root.resolve("fetch.keep")).resolve("user"),"untouched");
            Files.writeString(prefix.resolve("node.fixture"),NODE);
            Files.writeString(prefix.resolve("bin/env"),"#!/usr/bin/bash\nexec /usr/bin/env \"$@\"\n");
            for(String tool:List.of("apt-get","apt-cache","dpkg-deb")){
                if(!test.equals("tools")||!tool.equals("dpkg-deb"))Files.writeString(prefix.resolve("bin/"+tool),APT);
            }
            Path log=prefix.resolve("log");
            Files.deleteIfExists(log);
            Files.deleteIfExists(node);
            if(test.equals("conflict"))Files.writeString(Files.createDirectory(saved).resolve("user"),"keep");
            if(test.equals("old"))Files.writeString(node,"#!/usr/bin/bash\nexit 0\n");
            if(test.equals("incompatible"))Files.writeString(node,"#!/usr/bin/bash\nexit 1\n");
            if(Set.of("missing","invalid","reuse").contains(test))Files.writeString(node,NODE);
            String before=Files.exists(node)?Files.readString(node):null;
            if(test.equals("invalid"))command[pos+2]="YmFk";
            if(test.equals("pi-invalid"))command[pos+5]="YmFk";
            String script="""
                set -eu
                export ROOT="$PWD/root" PREFIX="$PWD/prefix" PATH=/usr/bin:/bin
                uname(){ echo aarch64; }
                stat(){ echo 700; }
                chmod 700 "$PREFIX/bin/"*
                # Simulate cancellation in this script only, after extraction but before publishing.
                if [[ $CASE == cancel ]]; then
                  chmod(){ [[ $2 != "$HOME"/fetch.*/tree ]] || kill -TERM "$BASHPID"; command chmod "$@"; }
                fi
                """+"set -- "+String.join(" ",Arrays.copyOfRange(command,pos+2,command.length))+"\n"+command[pos]+"\n";
            var scriptFile=Files.writeString(here.resolve("run.sh"),script);
            var pb=new ProcessBuilder(bash,"--noprofile","--norc",scriptFile.getFileName().toString()).directory(here.toFile());
            pb.environment().keySet().removeIf(k->!Set.of("SYSTEMROOT","WINDIR").contains(k.toUpperCase(Locale.ROOT)));
            pb.environment().put("HOME",here.toString());
            pb.environment().put("CASE",test);
            var p=pb.start();
            try{
                try(var stdin=p.getOutputStream()){if(!install)stdin.write((nonce+"\n").getBytes(UTF_8));}
                if(paired)pair(server,nonce,test.equals("proof")?nonce:challenge,test);
                check(p.waitFor(35,TimeUnit.SECONDS));
                if(p.exitValue()!=expected)throw new AssertionError(test+" exit="+p.exitValue());
                check(p.getInputStream().readAllBytes().length==0&&p.getErrorStream().readAllBytes().length==0);
                try(var files=Files.list(root)){check(files.noneMatch(f->f.getFileName().toString().startsWith("task.")));}
                check(Files.readString(sentinel).equals("untouched"));
                check(Objects.equals(before,Files.exists(node)?Files.readString(node):null));
                var audit=Files.exists(log)?Files.readAllLines(log):List.<String>of();
                var calls=new ArrayList<String>();
                if(Set.of("unsigned","metadata","arch","nohash","network","tamper","unpack","broken","cancel","fresh","incompatible").contains(test)){
                    calls.add("update");
                    if(!Set.of("unsigned","metadata","arch","nohash").contains(test)){
                        for(String pkg:PACKAGES){
                            calls.add("download "+pkg);
                            if(Set.of("network","tamper").contains(test))break;
                            calls.add("extract "+pkg);
                            if(test.equals("unpack"))break;
                        }
                    }
                }
                check(calls.equals(audit));
                if(test.equals("conflict"))check(Files.readString(saved.resolve("user")).equals("keep"));
                else if(pi||Set.of("fresh","private","incompatible","reuse","ack","proof","connect").contains(test)){
                    check(Files.isDirectory(saved.resolve(".vf-node-v1")));
                    try(var paths=Files.walk(saved)){
                        check(paths.filter(path->path.endsWith("copyright")).count()==PACKAGES.size());
                    }
                }else check(!Files.exists(saved));
                System.out.println("PASS "+test+" exit="+expected+" bytes="+String.join(" ",command).getBytes(UTF_8).length);
            }finally{if(p.isAlive())p.destroyForcibly();}
        }
    }
    public static void main(String[] args)throws Exception{
        Path src=Path.of(args[0]);
        assets=new byte[][]{Files.readAllBytes(src.resolve("install.mjs")),Files.readAllBytes(src.resolve("lock.json")),
            Files.readAllBytes(src.resolve("sdk.mjs")),Files.readAllBytes(src.resolve("pi-lock.json"))};
        bash=Path.of(args[2]).toAbsolutePath().toString();
        Path parent=Path.of(args[1]).toRealPath();
        lab=Files.createTempDirectory(parent,"command-");
        try{
            run("node",false,25);
            run("missing",false,25);
            run("invalid",true,24);
            run("old",true,25);
            run("tools",true,26);
            run("conflict",true,23);
            run("unsigned",true,21);
            run("metadata",true,28);
            run("arch",true,23);
            run("nohash",true,23);
            run("network",true,21);
            run("tamper",true,23);
            run("unpack",true,28);
            run("broken",true,28);
            run("cancel",true,1);
            run("incompatible",true,0);
            run("fresh",true,0);
            run("private",true,0);
            run("reuse",true,0);
            run("proof",false,1);
            run("ack",false,1);
            // A verified small SDK must not be mistaken for the optional extension or vice versa.
            run("pi-invalid",true,24);
            run("pi-missing",false,25);
            run("pi-install",true,0);
            run("pi-connect",false,0);
            run("connect",false,0);
        }finally{
            // The fixture owns just this unique lab. Do not traverse links or the supplied parent.
            check(lab.getParent().equals(parent)&&lab.getFileName().toString().startsWith("command-")&&!Files.isSymbolicLink(lab));
            try(var files=Files.walk(lab)){
                for(Path path:files.sorted(Comparator.reverseOrder()).toList())Files.delete(path);
            }
        }
    }
}
