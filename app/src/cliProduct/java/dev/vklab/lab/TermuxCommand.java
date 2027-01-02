package dev.vklab.lab;

/** Only a verified, installed CLI can enter this short-lived local exchange.
 * No shell text comes from the network. No PIN is part of the clipboard. */
final class TermuxCommand {
    private TermuxCommand(){}
    // A separate, one-use status token precedes the connection nonce on stdin.
    // Only fixed stage names leave the shell. No command is read from this socket.
    static final String STATUS="""
            vf_step(){ :; }
            if [[ ${VF_STATUS_PORT:-} =~ ^[0-9]{1,5}$ ]]; then
              IFS= read -r -t 5 vf_tag || [[ -n ${vf_tag:-} ]] || fail INPUT
              [[ $vf_tag =~ ^[0-9a-f]{32}$ ]] || fail INPUT
              vf_step(){ printf "%s %s" "$vf_tag" "$1" >"/dev/udp/127.0.0.1/$VF_STATUS_PORT" || :; }
              vf_step START
            fi
            """;
    static String pairing(int port,String proof){return pairing(port,proof,false);}
    static String pairing(int port,String proof,boolean direct){
        if(port<1||port>65535||!proof.matches("[0-9a-f]{64}"))throw new IllegalArgumentException();
        String input=direct?"""
            IFS= read -r -t 5 pin || [[ -n ${pin:-} ]] || fail INPUT
            [[ $pin =~ ^[0-9a-f]{32}$ ]] || fail INPUT
            """:"""
            read -rst 110 -p "VicoFun PIN: " pin || fail INPUT
            echo
            [[ $pin =~ ^[0-9]{10}$ ]] || fail INPUT
            """;
        return """
            receive(){
              IFS= read -rn 33 -t 40 reply <&3 || { (( $? > 128 )) && fail WAIT; fail LINK; }
            }
            stage=CONNECT
            exec 3<>/dev/tcp/127.0.0.1/@PORT || fail LINK
            stage=PIN
            @INPUT
            printf "VF87 %s\\n" "$pin" >&3 || fail LINK
            unset pin
            echo "VicoFun [PROOF] 请立即切回 VicoFun，保持 Termux 会话开启。"
            stage=PROOF
            receive
            [[ $reply =~ ^[0-9a-f]{32}$ && $(printf %s "$reply" | sha256sum) == @PROOF* ]] || fail PROOF
            exec 4<>/dev/tcp/127.0.0.1/@PORT || fail LINK
            printf "REPORT %s\\n" "$reply" >&4 || fail LINK
            unset reply
            stage=START
            echo START >&3 || fail LINK
            receive
            [[ $reply == "OK START" ]] || fail ACK
            unset reply
            stage=ACP
            echo "VicoFun [ACP] 本机配对成功。正在核对 CLI 版本和账号。"
            """.replace("@INPUT",input).replace("@PORT",String.valueOf(port)).replace("@PROOF",proof);
    }

    // Keep the original data socket open until the exit report is sent. No
    // transcript, CLI error strings or RPC frames are sent over descriptor 4.
    static String run(){return run("\"$exe\" acp --stdio --sandbox --disable-telemetry");}
    static String run(String fixedCommand){
        return """
            rc=0
            @CLI <&3 >&3 3>&- 4>&- || rc=$?
            stage=DONE
            trap "" PIPE
            end=""
            if printf "EXIT %d\\n" "$rc" >&4; then IFS= read -rn 32 -t 5 end <&4 || end=""; fi
            case "$end" in
              "END AUTH") message="需要 Google 授权。请先在 VicoFun 选登录，完成后再连接。";;
              "END HOST") message="VicoFun 已关闭连接。";;
              "END CLI") message="CLI 先退出。请查看终端上方的原厂提示。";;
              "END TIMEOUT") message="等待 CLI 响应超时。请在 VicoFun 查看阶段。";;
              "END PROTOCOL"|"END VERSION"|"END RPC"|"END EOF"|"END MODEL") message="请在 VicoFun 查看阶段和错误。";;
              *) end="END LOST"; message="未收到宿主结束回执。请切回 VicoFun 检查状态。";;
            esac
            echo "VicoFun [ACP/${end#END }] exit=$rc · $message"
            exit "$rc"
            """.replace("@CLI",fixedCommand);
    }
}
