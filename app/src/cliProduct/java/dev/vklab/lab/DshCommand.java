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
                asset(context,"install.mjs"),asset(context,"lock.json"),asset(context,"sdk.mjs"),
                ApiVendor.selected==ApiVendor.DEEPSEEK?null:asset(context,"pi-lock.json"));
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

    private static String[] build(boolean install,int port,String proof,byte[] installer,byte[] lock,byte[] boot,byte[] piLock){
        String action=(install?"install":"verify")+(piLock==null?"":"-pi");
        String setup="""
            for tool in apt-get apt-cache dpkg-deb; do [[ -x $PREFIX/bin/$tool ]] || fail TOOLS; done
            fetch=$(mktemp -d "$tmp/fetch.XXXXXXXXXX") || fail STORAGE
            stage="$fetch/tree"
            mkdir -- "$stage" || fail STORAGE
            cd "$fetch" || fail STORAGE
            apt=("$PREFIX/bin/apt-get" -o Acquire::AllowInsecureRepositories=false
                 -o Acquire::AllowDowngradeToInsecureRepositories=false -o APT::Get::AllowUnauthenticated=false)
            vf_step INDEX
            "${apt[@]}" -o APT::Update::Error-Mode=any update </dev/null || fail NETWORK
            vf_step PACKAGES
            for pkg in nodejs-lts libc++ openssl c-ares libicu libsqlite zlib; do
              meta=$("$PREFIX/bin/apt-cache" --no-all-versions show "$pkg") || fail NODE
              name="" ver="" sum="" arch=""
              while IFS= read -r row; do
                case "$row" in
                  "") break;;
                  "Package: "*) name=${row#*: };;
                  "Version: "*) ver=${row#*: };;
                  "Architecture: "*) arch=${row#*: };;
                  "SHA256: "*) sum=${row#*: };;
                esac
              done <<< "$meta"
              [[ $name == "$pkg" && $arch == aarch64 && $ver =~ ^[a-zA-Z0-9.+:~-]+$ && $sum =~ ^[0-9a-f]{64}$ ]] || fail CACHE
              "${apt[@]}" download "$pkg=$ver" </dev/null || fail NETWORK
              deb=("$fetch"/*.deb)
              [[ ${#deb[@]} == 1 && -f ${deb[0]} && ! -L ${deb[0]} && $(sha256sum < "${deb[0]}") == "$sum"* ]] || fail CACHE
              "$PREFIX/bin/dpkg-deb" -x "${deb[0]}" "$stage" || fail NODE
              rm -- "${deb[0]}" || fail STORAGE
            done
            cd "$tmp" || fail STORAGE
            chmod 700 "$stage" || fail STORAGE
            use_private "$stage" && usable || fail NODE
            mkdir "$stage/.vf-node-v1" || fail CACHE
            mv -nT -- "$stage" "$private" && [[ ! -e $stage ]] || fail CACHE
            """;
        String launch=install?"exit 0":TermuxCommand.pairing(port,proof,true)+TermuxCommand.run(
            "\"${node[@]}\" --no-addons --permission \"--allow-fs-read=$tmp\" \"--allow-fs-read=$sdk\" "+
            "\"--allow-fs-write=$tmp/home\" \"$tmp/sdk.mjs\" \"$sdk\"");
        String script="""
            exec >/dev/null 2>&1
            set -euo pipefail
            umask 077
            tmp="" fetch=""
            finish(){
              code=$?
              trap - EXIT
              set +eu
              if [[ -n $tmp && $tmp == "$ROOT"/task.* && -d $tmp && ! -L $tmp && -O $tmp ]]; then
                cd "$ROOT" || exit "$code"
                if [[ $fetch == "$tmp"/fetch.* && -d $fetch && ! -L $fetch && -O $fetch ]]; then rm -rf -- "$fetch"; fi
                rm -f -- "$tmp/install.mjs" "$tmp/lock.json" "$tmp/pi-lock.json" "$tmp/sdk.mjs"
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
            @STATUS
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
            @EXTRA
            set --
            # Keep the private dynamic linker path out of the shell, apt and all editor tools.
            private="$ROOT/node-aarch64"
            node=("$PREFIX/bin/node")
            usable(){
              [[ -f ${node[-1]} && -x ${node[-1]} && ! -L ${node[-1]} ]] &&
                "${node[@]}" --no-addons --permission -e '
                  const [major,minor]=process.versions.node.split(".").map(Number)
                  if (major<24 || (major===24 && minor<24)) process.exit(1)
                  require("node:crypto"); require("node:zlib")
                ' </dev/null
            }
            use_private(){
              local base="$1$PREFIX"
              [[ -d $1 && ! -L $1 && -O $1 && $(stat -c %a -- "$1") == 700 &&
                 $(realpath -e -- "$base/bin/node") == "$base/bin/node" &&
                 $(realpath -e -- "$base/lib") == "$base/lib" ]] || return 1
              node=("$PREFIX/bin/env" "LD_LIBRARY_PATH=$base/lib" "$base/bin/node")
            }
            vf_step NODE
            if ! usable; then
              if [[ ! -e $private && ! -L $private ]]; then
                @PREPARE
              fi
              [[ ! -L $private && -d $private/.vf-node-v1 && ! -L $private/.vf-node-v1 ]] || fail CACHE
              use_private "$private" && usable || fail NODE
            fi
            vf_step @STEP
            sdk=$("${node[@]}" --no-addons "$tmp/install.mjs" @ACTION "$ROOT" </dev/null 2>&1) || {
              case "$sdk" in
                DSH_SDK_DOWNLOAD) fail NETWORK;; DSH_SDK_IO) fail STORAGE;;
                DSH_SDK_INVALID) fail CACHE;; DSH_SDK_CANCELLED) exit 1;; *) fail VERSION;;
              esac
            }
            [[ -n $sdk ]] || fail VERSION
            [[ $sdk == /* && -d $sdk && ! -L $sdk && ${sdk%/*} -ef "$ROOT" &&
               ${sdk##*/} =~ ^sdk-[a-zA-Z0-9.-]+-[0-9a-f]{12}$ ]] || fail CACHE
            vf_step @READY
            @FINISH
            """.replace("@STATUS",TermuxCommand.STATUS).replace("@STEP",install?"SDK":"VERIFY")
                .replace("@PREPARE",install?setup:"fail VERSION").replace("@ACTION",action)
                .replace("@EXTRA",piLock==null?"":"unpack \"$4\" pi-lock.json "+hash(piLock))
                .replace("@INSTALL",hash(installer)).replace("@LOCK",hash(lock)).replace("@BOOT",hash(boot))
                .replace("@READY",install?"DONE":"CONNECT").replace("@FINISH",launch).strip();
        var b64=Base64.getEncoder();
        String[] args={"-i","ROOT="+ROOT,"HOME="+ROOT,"PREFIX="+PREFIX,"PATH="+PREFIX+"/bin:/system/bin",
            "TMPDIR="+PREFIX+"/tmp","LANG=C.UTF-8","TERM=xterm-256color","ANDROID_DATA=/data","ANDROID_ROOT=/system",
            "NODE_NO_WARNINGS=1",PREFIX+"/bin/bash","--noprofile","--norc","-c",script,"vf",
            b64.encodeToString(installer),b64.encodeToString(lock),b64.encodeToString(boot)};
        if(piLock==null)return args;
        var extended=java.util.Arrays.copyOf(args,args.length+1);
        extended[args.length]=b64.encodeToString(piLock);
        return extended;
    }
}
