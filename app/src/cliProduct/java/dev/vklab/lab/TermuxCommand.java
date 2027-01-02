package dev.vklab.lab;

/** Only a verified, installed CLI can enter this short-lived local exchange.
 * No shell text comes from the network. No PIN is part of the clipboard. */
final class TermuxCommand {
    private TermuxCommand(){}
    static String pairing(int port,String proof){
        if(port<1||port>65535||!proof.matches("[0-9a-f]{64}"))throw new IllegalArgumentException();
        return """
            receive(){
              IFS= read -rn 33 -t 40 reply <&3 || { (( $? > 128 )) && fail WAIT; fail LINK; }
            }
            stage=CONNECT
            exec 3<>/dev/tcp/127.0.0.1/@PORT || fail LINK
            stage=PIN
            read -rst 110 -p "VicoFun PIN: " pin || fail INPUT
            echo
            [[ $pin =~ ^[0-9]{10}$ ]] || fail INPUT
            printf "VF86 %s\\n" "$pin" >&3 || fail LINK
            unset pin
            echo "VicoFun [PROOF] 请立即切回 VicoFun，保持 Termux 会话开启。"
            stage=PROOF
            receive
            [[ $reply =~ ^[0-9a-f]{32}$ && $(printf %s "$reply" | sha256sum) == @PROOF* ]] || fail PROOF
            unset reply
            stage=START
            echo START >&3 || fail LINK
            receive
            [[ $reply == "OK START" ]] || fail ACK
            unset reply
            stage=ACP
            echo "VicoFun [ACP] 配对成功，正在连接 CLI。"
            """.replace("@PORT",String.valueOf(port)).replace("@PROOF",proof);
    }
}
