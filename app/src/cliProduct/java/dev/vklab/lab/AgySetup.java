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

    static String command(int port,String proof,boolean login,String lib){
        if(port<1||port>65535||!proof.matches("[0-9a-f]{64}")||
            lib!=null&&!lib.matches("/[a-zA-Z0-9_./~=+-]+"))throw new IllegalArgumentException();
        // Use a clean child environment. Do not inherit a provider key, a base URL,
        // a startup script or a custom CA. The existing Termux shell is unchanged.
        String prefix="/data/data/com.termux/files/usr";
        // Keep all socket reads bounded. If Android suspends the editor during
        // a prompt, allow time to bring it back, but never continue without OK.
        // The EXIT trap reports the last local stage even if the peer has gone.
        String code="""
            set -eu
            umask 077
            stage=CONNECT why=SETUP paired=0 tmp="" bin=""
            finish(){
              result=$?
              trap - EXIT
              trap "" PIPE
              set +eu
              if (( result )); then
                echo "VicoFun [$stage/$why] 已停止。请回到向导，核对提示后使用新命令重连。"
                if (( paired )); then echo "ERROR $why" >&3; fi
              elif [[ $stage == ACP ]]; then echo "VicoFun [ACP] 会话已结束。如需继续请重新连接。"; fi
              if [[ -n $tmp ]]; then rm -f -- "$tmp/archive" "$tmp/agy"; rmdir "$tmp"; fi
              if [[ -n $bin ]]; then rm -f -- "$bin/rg"; rmdir "$bin"; fi
            }
            trap finish EXIT
            trap "why=LINK; exit 1" PIPE
            trap "why=INTERRUPTED; exit 1" HUP INT TERM
            fail(){ why=$1; exit 1; }
            receive(){
              IFS= read -rn 33 -t 4 reply <&3 || {
                (( $? > 128 )) || fail LINK
                echo "VicoFun [$stage] 正在等待应用响应。请切回 VicoFun，再回到 Termux。"
                head=$reply
                IFS= read -rn 33 -t 36 reply <&3 || { (( $? > 128 )) && fail WAIT; fail LINK; }
                reply=$head$reply
              }
            }
            step(){
              stage=$1
              echo "$stage" >&3 || fail LINK
              receive
              [[ $reply == OK ]] || fail ACK
            }
            exec 3<>/dev/tcp/127.0.0.1/@PORT || fail LINK
            stage=PIN
            read -rst 110 -p "VicoFun PIN: " pin || fail INPUT
            echo
            printf "VF82 %s\\n" "$pin" >&3 || fail LINK
            unset pin
            receive
            [[ $(printf %s "$reply" | sha256sum) == @PROOF* ]] || fail PROOF
            unset reply head
            paired=1
            stage=CHECK
            [[ $(uname -m) == aarch64 ]] || fail ABI
            [[ ! -L $HOME && ! -L $HOME/studio ]] || fail HOME
            mkdir -p "$HOME/studio" && cd "$HOME/studio" || fail HOME
            sha=@SHA
            match(){ [[ -f $1 && $(sha256sum < "$1") == "$sha"* ]]; }
            dest="$HOME/agy-@VERSION"
            find_cli(){
              state=MISSING exe=""
              for f in "$dest" "$1" "/data/data/com.termux/files/home/.local/bin/agy" "$PREFIX/bin/agy"; do
                [[ -n $f && $f == /* && -f $f ]] || continue
                if [[ -x $f ]] && match "$f"; then exe=$f; state=FOUND; break; fi
                state=OTHER
              done
            }
            find_cli "$1"
            step "$state"
            if [[ -z $exe ]]; then
              [[ ! -e $dest && ! -L $dest ]] || fail CACHE
              for x in curl tar gzip sha512sum mktemp chmod mv; do command -v "$x" >/dev/null || { echo "缺少 $x"; fail TOOLS; }; done
              echo "Install Google agy @VERSION (90 MB) in ~/.vf-acp? Existing versions stay unchanged."
              read -rt 100 -p "[y/N] " ans || { (( $? > 128 )) && fail INPUT; fail DECLINED; }
              [[ $ans == [yY] ]] || fail DECLINED
              echo "VicoFun [DOWNLOAD] 正在确认连接并复查本机安装…"
              step DOWNLOAD
              find_cli "$1"
            fi
            if [[ -z $exe ]]; then
              [[ ! -e $dest && ! -L $dest ]] || fail CACHE
              tmp=$(mktemp -d "$HOME/.setup.XXXXXXXX") || fail STORAGE
              echo "正在从 Google 下载 agy @VERSION，约 90 MB。"
              curl -q -fS --proto "=https" --connect-timeout 20 --max-time 300 --max-filesize 89879892 --progress-bar -o "$tmp/archive" "@URL" 3>&- || {
                code=$?
                echo "VicoFun [DOWNLOAD] curl $code"
                case $code in 23) fail STORAGE;; 63) fail ARCHIVE;; *) fail NETWORK;; esac
              }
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
            stage=VERSION
            match "$exe" || fail BINARY
            ver=$("$exe" --version 3>&-) && [[ $ver == @VERSION ]] || fail VERSION
            step VERIFIED
            @LOGIN
            @RG
            step START
            stage=ACP paired=0
            echo "Return to VicoFun. Keep this Termux session open."
            "$exe" acp --stdio --sandbox --disable-telemetry <&3 >&3 3>&-
            """;
        String auth=login?"echo \"请按 Google 提示完成登录。\"; step LOGIN; \"$exe\" acp --login --disable-telemetry 3>&- || fail LOGIN":"";
        String tools=lib==null?"":"lib="+lib+"; if [[ -x $lib/libvfrg.so ]] && bin=$(mktemp -d \"$HOME/bin.XXXXXXXX\") && ln -s \"$lib/libvfrg.so\" \"$bin/rg\"; then export PATH=\"$bin:$PATH\" LD_LIBRARY_PATH=\"$lib\"; fi";
        code=code.strip().replace("@PORT",String.valueOf(port)).replace("@PROOF",proof)
            .replace("@SHA",SHA).replace("@ARCHIVE",ARCHIVE).replace("@URL",URL)
            .replace("@VERSION",VERSION).replace("@LOGIN",auth).replace("@RG",tools);
        if(code.indexOf('\'')>=0)throw new IllegalStateException();
        return prefix+"/bin/env -i HOME="+ROOT+" PATH="+prefix+"/bin:/system/bin PREFIX="+prefix+
            " TMPDIR="+prefix+"/tmp TERM=xterm-256color LANG=C.UTF-8 ANDROID_DATA=/data ANDROID_ROOT=/system"+
            " AGY_CLI_DISABLE_AUTO_UPDATE=true "+prefix+"/bin/bash --noprofile --norc -c '"+code+"' vf \"$(type -P agy 2>/dev/null || :)\"";
    }
}
