package dev.vklab.lab;

/** Fixed, user-visible Bash command. No script, options or filenames are accepted from the peer. */
final class AgySetup {
    private AgySetup(){}
    static final String VERSION="1.6.7";
    static final String SHA="fe315e1d117fcf52e03f611d521c2a30db47a0571123cc615c9fba408cdab0e7";
    static final String ARCHIVE="e33d0dacd90c3eb0423e4cbab0fab9009c9a19c94ebf6f848af8b97cff81f4e3e3453eb65f03149ee6f8517f2873ce3828c0103d7e8fe1f341f7898cfcf294c1";
    static final String URL="https://storage.googleapis.com/antigravity-public/antigravity-cli/1.6.7-6098544143237120/android-arm/cli_android_arm64.tar.gz";
    static final String ROOT="/data/data/com.termux/files/home/.vf-acp";
    static final String CWD=ROOT+"/studio";

    private static final String PREFIX="/data/data/com.termux/files/usr";
    static String prepare(){return manual(null,null);}
    private static String manual(String pairing,String lib){
        var args=build(pairing,lib,null);
        return PREFIX+"/bin/env "+String.join(" ",java.util.Arrays.copyOf(args,args.length-3))+
            " '"+args[args.length-3]+"' vf \"$(type -P agy 2>/dev/null || :)\"";
    }
    static String[] direct(TermuxRunner.Mode mode,AcpLink link,android.content.Context context){
        java.util.Objects.requireNonNull(mode);
        if(mode!=TermuxRunner.Mode.CONNECT)return build(null,null,mode);
        if(!link.direct)throw new IllegalArgumentException();
        var lib=NativeTools.installed(context,context.getPackageName());
        return build(TermuxCommand.pairing(link.port(),link.proof(),true),lib==null?null:lib.toString(),mode);
    }
    static String command(int port,String proof,String lib){
        return manual(TermuxCommand.pairing(port,proof),lib);
    }
    private static String[] build(String pairing,String lib,TermuxRunner.Mode mode){
        if(lib!=null&&!lib.matches("/[a-zA-Z0-9_./~=+-]+"))throw new IllegalArgumentException();
        // Use a clean child environment. Do not inherit a provider key, a base URL,
        // a startup script or a custom CA. The existing Termux shell is unchanged.
        String prefix=PREFIX;
        // Preparation runs entirely in Termux, even if Android destroys the
        // activity. A connection rechecks the executable and never downloads.
        String code="""
            set -eu
            umask 077
            stage=CHECK why=SETUP tmp="" bin=""
            finish(){
              result=$?
              trap - EXIT
              trap "" PIPE
              set +eu
              if (( result )) && [[ $stage != DONE ]]; then
                echo "VicoFun [$stage/$why] 已停止。请回到向导，核对提示后使用新命令重连。"
                case $why in
                  NETWORK) echo "请检查 Google 下载地址的网络连接。";;
                  STORAGE) echo "请检查存储空间和目录权限。";;
                  CACHE) echo "专用目录有其他文件，请先备份。没有覆盖原文件。";;
                  LOGIN) echo "Google 登录未完成。请重新选择安装与登录。";;
                  LINK|WAIT|PROOF|ACK|INPUT) echo "请回到 VicoFun 重新复制命令，配对时请及时切回应用。";;
                esac
              fi
              if [[ -n $tmp ]]; then rm -f -- "$tmp/archive" "$tmp/agy"; rmdir "$tmp"; fi
              if [[ -n $bin ]]; then rm -f -- "$bin/rg"; rmdir "$bin"; fi
            }
            trap finish EXIT
            trap "why=LINK; exit 1" PIPE
            trap "why=INTERRUPTED; exit 1" HUP INT TERM
            fail(){
              why=$1
              case $why in
                NETWORK) exit 21;; STORAGE|HOME|MODE) exit 22;; CACHE) exit 23;;
                ARCHIVE|BINARY) exit 24;; VERSION) exit 25;; TOOLS) exit 26;; ABI) exit 27;;
                *) exit 1;;
              esac
            }
            @STATUS
            vf_step CLI
            [[ $(uname -m) == aarch64 ]] || fail ABI
            [[ ! -L $HOME && ! -L $HOME/studio ]] || fail HOME
            mkdir -p "$HOME/studio" && cd "$HOME/studio" || fail HOME
            sha=@SHA
            match(){ [[ -f $1 && $(sha256sum < "$1") == "$sha"* ]]; }
            dest="$HOME/agy-@VERSION"
            find_cli(){
              exe=""
              for f in "$dest" "$1" "/data/data/com.termux/files/home/.local/bin/agy" "$PREFIX/bin/agy"; do
                [[ -n $f && $f == /* && -f $f ]] || continue
                if [[ -x $f ]] && match "$f"; then exe=$f; break; fi
              done
            }
            find_cli "$1"
            @PREPARE
            vf_step VERSION
            stage=VERSION
            match "$exe" || fail BINARY
            ver=$("$exe" --version </dev/null) && [[ $ver == @VERSION ]] || fail VERSION
            @FINISH
            """;
        String install="""
            if [[ -z $exe ]]; then
              [[ ! -e $dest && ! -L $dest ]] || fail CACHE
              for x in curl tar gzip sha512sum mktemp chmod mv; do command -v "$x" >/dev/null || { echo "缺少 $x"; fail TOOLS; }; done
              echo "Install Google agy @VERSION (90 MB) in ~/.vf-acp? Existing versions stay unchanged."
              @CONSENT
              [[ $ans == [yY] ]] || fail DECLINED
              stage=DOWNLOAD
              echo "VicoFun [DOWNLOAD] 正在复查本机安装，无需切换应用。"
              find_cli "$1"
            fi
            if [[ -z $exe ]]; then
              [[ ! -e $dest && ! -L $dest ]] || fail CACHE
              tmp=$(mktemp -d "$HOME/.setup.XXXXXXXX") || fail STORAGE
              echo "正在从 Google 下载 agy @VERSION，约 90 MB。"
              vf_step DOWNLOAD
              curl -q -fS --proto "=https" --connect-timeout 20 --max-time 300 --max-filesize 89879892 --progress-bar -o "$tmp/archive" "@URL" || {
                code=$?
                echo "VicoFun [DOWNLOAD] curl $code"
                case $code in 23) fail STORAGE;; 63) fail ARCHIVE;; *) fail NETWORK;; esac
              }
              vf_step ARCHIVE
              stage=VERIFY
              echo "下载完成。正在核对归档与可执行文件…"
              [[ $(sha512sum < "$tmp/archive") == @ARCHIVE* ]] || fail ARCHIVE
              tar -xOzf "$tmp/archive" antigravity > "$tmp/agy" && match "$tmp/agy" || fail BINARY
              chmod 700 "$tmp/agy" || fail MODE
              mv -nT "$tmp/agy" "$dest" && [[ ! -e $tmp/agy ]] || fail STORAGE
              exe=$dest
              rm -f -- "$tmp/archive"; rmdir "$tmp"; tmp=""
            else
              echo "已找到匹配的 agy @VERSION，跳过下载。"
            fi
            """;
        install=install.replace("@CONSENT",mode==TermuxRunner.Mode.INSTALL?"ans=y":"read -r -p \"[y/N] \" ans || fail DECLINED");
        String login="""
            stage=LOGIN
            echo "请在系统浏览器完成 Google 授权。如未自动打开，请从终端打开官方链接，授权码只交给 CLI。"
            if [[ -x $PREFIX/bin/termux-open-url ]]; then export BROWSER="$PREFIX/bin/termux-open-url"; fi
            "$exe" acp --login --disable-telemetry || fail LOGIN
            echo "VicoFun [LOGIN] 登录流程已结束。请回到 VicoFun 点击连接，以原厂实际认证为准。"
            """;
        String auth="""
            echo "VicoFun [VERIFIED] 已核验 Google agy @VERSION。"
            stage=LOGIN
            read -r -p "开始 Google 登录？已有登录可直接回车跳过。[y/N] " ans || fail LOGIN
            if [[ $ans == [yY] ]]; then
              @LOGIN
            else
              echo "VicoFun [SKIPPED] 已跳过登录。若没有已登录的专用账号，请重新选择登录。"
            fi
            echo "VicoFun [READY] 安装已核验。请回到 VicoFun，选择「连接」。"
            """.replace("@LOGIN",login);
        String require="""
            if [[ -z $exe ]]; then
              echo "找不到已核验的 agy @VERSION，请回 VicoFun 点「安装或核验」或「手动安装与登录」。"
              fail VERSION
            fi
            """;
        String tools=lib==null?"":"lib="+lib+"; if [[ -x $lib/libvfrg.so ]] && bin=$(mktemp -d \"$HOME/bin.XXXXXXXX\") && ln -s \"$lib/libvfrg.so\" \"$bin/rg\"; then export PATH=\"$bin:$PATH\" LD_LIBRARY_PATH=\"$lib\"; fi";
        String start=pairing==null?auth:tools+"\n"+pairing+TermuxCommand.run();
        if(mode==TermuxRunner.Mode.LOGIN)start=login;
        if(mode==TermuxRunner.Mode.INSTALL||mode==TermuxRunner.Mode.CHECK)start="vf_step DONE; exit 0";
        if(mode==TermuxRunner.Mode.CONNECT)start="vf_step CONNECT\n"+start;
        boolean canInstall=mode==TermuxRunner.Mode.INSTALL||(mode==null&&pairing==null);
        if(mode!=null&&mode!=TermuxRunner.Mode.LOGIN)code="exec >/dev/null 2>&1\n"+code;
        code=code.replace("@STATUS",mode!=null&&mode!=TermuxRunner.Mode.LOGIN?
            TermuxCommand.STATUS:"vf_step(){ :; }").replace("@PREPARE",canInstall?install:require).replace("@FINISH",start)
            .replace("@SHA",SHA).replace("@ARCHIVE",ARCHIVE).replace("@URL",URL)
            .replace("@VERSION",VERSION).strip();
        if(code.indexOf('\'')>=0)throw new IllegalStateException();
        return new String[]{"-i","HOME="+ROOT,"PATH="+prefix+"/bin:/system/bin","PREFIX="+prefix,
            "TMPDIR="+prefix+"/tmp","TERM=xterm-256color","LANG=C.UTF-8","ANDROID_DATA=/data","ANDROID_ROOT=/system",
            "AGY_CLI_DISABLE_AUTO_UPDATE=true",prefix+"/bin/bash","--noprofile","--norc","-c",code,"vf",
            prefix+"/bin/agy"};
    }
}
