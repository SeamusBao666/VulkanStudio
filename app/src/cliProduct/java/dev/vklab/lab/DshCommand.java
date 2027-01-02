package dev.vklab.lab;

import android.content.Context;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;

/** TermuxRunner owns consent and the single-use nonce. Neither credentials nor the nonce enter argv. */
final class DshCommand {
    private DshCommand(){}
    static final String ROOT="/data/data/com.termux/files/home/.vf-dsh";
    private static final String PREFIX="/data/data/com.termux/files/usr";

    static String[] direct(boolean install,AcpLink link,Context context){
        if(install?link!=null:link==null||!link.direct)throw new IllegalArgumentException();
        try{
            return build(install,install?0:link.port(),install?null:link.proof(),
                asset(context,"install.mjs"),asset(context,"lock.json"),asset(context,"sdk.mjs"));
        }catch(IOException e){throw new IllegalStateException("DSH assets unavailable",e);}
    }

    private static byte[] asset(Context context,String name)throws IOException{
        try(var in=context.getAssets().open("dsh/"+name)){
            var bytes=in.readNBytes(32769);
            if(bytes.length==0||bytes.length>32768)throw new IOException("DSH asset size");
            return bytes;
        }
    }

    private static String hash(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }

    private static String[] build(boolean install,int port,String proof,byte[] installer,byte[] lock,byte[] boot){
        String setup="""
            if [[ ! -e $node && ! -L $node ]]; then
              [[ -x $PREFIX/bin/apt-get ]] || fail TOOLS
              export DEBIAN_FRONTEND=noninteractive
              "$PREFIX/bin/apt-get" update </dev/null || fail NETWORK
              "$PREFIX/bin/apt-get" -y --no-remove --no-upgrade --no-install-recommends install nodejs-lts </dev/null || fail NODE
              unset DEBIAN_FRONTEND
            fi
            """;
        String launch=install?"exit 0":TermuxCommand.pairing(port,proof,true)+TermuxCommand.run(
            "\"$node\" --no-addons --permission \"--allow-fs-read=$tmp\" \"--allow-fs-read=$sdk\" "+
            "\"--allow-fs-write=$tmp/home\" \"$tmp/sdk.mjs\" \"$sdk\"");
        String script="""
            exec >/dev/null 2>&1
            set -euo pipefail
            umask 077
            tmp=""
            finish(){
              code=$?
              trap - EXIT
              set +eu
              if [[ -n $tmp && $tmp == "$ROOT"/task.* && -d $tmp && ! -L $tmp && -O $tmp ]]; then
                cd "$ROOT" || exit "$code"
                rm -f -- "$tmp/install.mjs" "$tmp/lock.json" "$tmp/sdk.mjs"
                if [[ -d $tmp/home && ! -L $tmp/home ]]; then
                  rm -f -- "$tmp/home/package.json" "$tmp/home/sdk.yml" "$tmp/home/.anonymous-user-id"
                  if [[ -d $tmp/home/.cordis && ! -L $tmp/home/.cordis ]]; then
                    rm -f -- "$tmp/home/.cordis/.gitignore" "$tmp/home/.cordis/resolve.mjs"
                    rmdir -- "$tmp/home/.cordis"
                  fi
                  rmdir -- "$tmp/home"
                fi
                rmdir -- "$tmp"
              fi
              exit "$code"
            }
            trap finish EXIT
            trap "exit 1" HUP INT TERM PIPE
            fail(){
              case "$1" in
                NETWORK) exit 21;; STORAGE) exit 22;; CACHE) exit 23;; ASSET) exit 24;;
                VERSION) exit 25;; TOOLS) exit 26;; ABI) exit 27;; NODE) exit 28;; *) exit 1;;
              esac
            }
            [[ $(uname -m) == aarch64 ]] || fail ABI
            [[ ! -L $ROOT ]] || fail CACHE
            [[ -d $ROOT ]] || mkdir -- "$ROOT" || fail STORAGE
            [[ ! -L $ROOT && -O $ROOT && $(stat -c %a -- "$ROOT") == 700 ]] || fail CACHE
            ROOT=$(realpath -e -- "$ROOT") || fail CACHE
            tmp=$(mktemp -d "$ROOT/task.XXXXXXXXXX") || fail STORAGE
            cd "$tmp" || fail STORAGE
            export HOME="$tmp" DSH_HOME="$tmp/home" TMPDIR="$tmp/home"
            mkdir "$DSH_HOME" || fail STORAGE
            printf %s '{"private":true,"type":"module"}' > "$DSH_HOME/package.json" || fail STORAGE
            unpack(){
              printf %s "$1" | base64 -d > "$tmp/$2" || fail ASSET
              [[ $(sha256sum < "$tmp/$2") == "$3"* ]] || fail ASSET
            }
            unpack "$1" install.mjs @INSTALL
            unpack "$2" lock.json @LOCK
            unpack "$3" sdk.mjs @BOOT
            set --
            node="$PREFIX/bin/node"
            @PREPARE
            [[ -f $node && ! -L $node && -x $node ]] || fail VERSION
            sdk=$("$node" --no-addons "$tmp/install.mjs" @ACTION "$ROOT" </dev/null 2>&1) || {
              case "$sdk" in
                DSH_SDK_DOWNLOAD) fail NETWORK;; DSH_SDK_IO) fail STORAGE;;
                DSH_SDK_INVALID) fail CACHE;; DSH_SDK_CANCELLED) exit 1;; *) fail VERSION;;
              esac
            }
            [[ -n $sdk ]] || fail VERSION
            [[ $sdk == /* && -d $sdk && ! -L $sdk && ${sdk%/*} -ef "$ROOT" &&
               ${sdk##*/} =~ ^sdk-[a-zA-Z0-9.-]+-[0-9a-f]{12}$ ]] || fail CACHE
            @FINISH
            """.replace("@PREPARE",install?setup:"").replace("@ACTION",install?"install":"verify")
                .replace("@INSTALL",hash(installer)).replace("@LOCK",hash(lock)).replace("@BOOT",hash(boot))
                .replace("@FINISH",launch).strip();
        var b64=Base64.getEncoder();
        return new String[]{"-i","ROOT="+ROOT,"HOME="+ROOT,"PREFIX="+PREFIX,"PATH="+PREFIX+"/bin:/system/bin",
            "TMPDIR="+PREFIX+"/tmp","LANG=C.UTF-8","TERM=xterm-256color","ANDROID_DATA=/data","ANDROID_ROOT=/system",
            "NODE_NO_WARNINGS=1",PREFIX+"/bin/bash","--noprofile","--norc","-c",script,"vf",
            b64.encodeToString(installer),b64.encodeToString(lock),b64.encodeToString(boot)};
    }
}
