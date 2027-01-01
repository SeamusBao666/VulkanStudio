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
        String code="""
            set -eu
            umask 077
            exec 3<>/dev/tcp/127.0.0.1/@PORT || { echo "Return to VicoFun and reconnect"; exit 1; }
            read -rst 110 -p "VicoFun PIN: " pin || exit 1
            echo
            printf "VF82 %s\\n" "$pin" >&3
            unset pin
            IFS= read -rt 10 proof <&3 && [[ $(printf %s "$proof" | sha256sum) == @PROOF* ]] || { echo "Pairing expired. Reconnect in VicoFun."; exit 1; }
            unset proof
            fail(){ echo "VicoFun: $1"; echo "ERROR $1" >&3; exit 1; }
            step(){ echo "$1" >&3; IFS= read -rt 15 ack <&3 && [[ $ack == OK ]] || exit 1; }
            [[ $(uname -m) == aarch64 ]] || fail ABI
            [[ ! -L $HOME && ! -L $HOME/studio ]] || fail HOME
            mkdir -p "$HOME/studio" && cd "$HOME/studio" || fail HOME
            sha=@SHA
            match(){ [[ -f $1 && $(sha256sum < "$1") == "$sha"* ]]; }
            dest="$HOME/agy-@VERSION"
            exe=""
            state=MISSING
            for f in "$dest" "$1" "/data/data/com.termux/files/home/.local/bin/agy"; do
              [[ -n $f && $f == /* && -f $f ]] || continue
              if [[ -x $f ]] && match "$f"; then exe=$f; state=FOUND; break; fi
              state=OTHER
            done
            step "$state"
            tmp=""
            bin=""
            cleanup(){ if [[ -n $tmp ]]; then rm -f -- "$tmp/archive" "$tmp/agy"; rmdir "$tmp"; fi; if [[ -n $bin ]]; then rm -f -- "$bin/rg"; rmdir "$bin"; fi; }
            trap cleanup EXIT
            if [[ -z $exe ]]; then
              [[ ! -e $dest && ! -L $dest ]] || fail CACHE
              for x in curl tar gzip sha512sum mktemp; do command -v "$x" >/dev/null || fail TOOLS; done
              echo "Install Google agy @VERSION (90 MB) in ~/.vf-acp? Existing versions stay unchanged."
              read -rt 100 -p "[y/N] " ans && [[ $ans == [yY] ]] || fail DECLINED
              step DOWNLOAD
              tmp=$(mktemp -d "$HOME/.setup.XXXXXXXX") || fail STORAGE
              curl -q -fS --proto "=https" --connect-timeout 20 --max-time 300 --max-filesize 89879892 -o "$tmp/archive" "@URL" 3>&- || fail NETWORK
              [[ $(sha512sum < "$tmp/archive") == @ARCHIVE* ]] || fail ARCHIVE
              tar -xOzf "$tmp/archive" antigravity > "$tmp/agy" && match "$tmp/agy" || fail BINARY
              chmod 700 "$tmp/agy" || fail MODE
              mv -nT "$tmp/agy" "$dest" && [[ ! -e $tmp/agy ]] || fail STORAGE
              exe=$dest
              rm -f -- "$tmp/archive" "$tmp/agy"; rmdir "$tmp"; tmp=""
            fi
            match "$exe" || fail BINARY
            ver=$("$exe" --version 3>&-) && [[ $ver == @VERSION ]] || fail VERSION
            step VERIFIED
            @LOGIN
            @RG
            step START
            echo "Return to VicoFun. Keep this Termux session open."
            "$exe" acp --stdio --sandbox --disable-telemetry <&3 >&3 3>&-
            """;
        String auth=login?"step LOGIN; \"$exe\" acp --login --disable-telemetry 3>&- || fail LOGIN":"";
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
