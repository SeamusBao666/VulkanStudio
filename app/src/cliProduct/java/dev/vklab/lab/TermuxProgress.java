package dev.vklab.lab;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Best-effort status only. Never grants access, acknowledges an install or carries a command.
 * No login traffic. A lost editor or a disabled status socket cannot block provisioning. */
final class TermuxProgress implements AutoCloseable {
    private final DatagramSocket socket;
    final String token=UUID.randomUUID().toString().replace("-","");
    volatile String step;

    private TermuxProgress()throws IOException{
        socket=new DatagramSocket(0,InetAddress.getByName("127.0.0.1"));
    }
    static TermuxProgress open(){
        try{
            var status=new TermuxProgress();
            new Thread(status::read,"Termux-Status").start();
            return status;
        }catch(IOException|RuntimeException optional){return null;}
    }
    int port(){return socket.getLocalPort();}
    public void close(){socket.close();}
    private void read(){
        byte[] data=new byte[64];
        try(socket){
            socket.setSoTimeout(420_000);
            for(int i=0;i<96;i++){
                var packet=new DatagramPacket(data,data.length);
                socket.receive(packet);
                String frame=new String(data,0,packet.getLength(),StandardCharsets.US_ASCII);
                if(!frame.startsWith(token+" "))continue;
                String label=switch(frame.substring(33)){
                    case "START" -> "Termux 已启动，检查本机环境";
                    case "NODE" -> "检查 Node 与本地依赖";
                    case "INDEX" -> "更新 Termux 签名软件源索引";
                    case "PACKAGES" -> "下载并核验 Node 及六个依赖";
                    case "SDK" -> "检查 SDK 缓存，缺失时下载 151 个包";
                    case "VERIFY" -> "离线核验已安装的 SDK";
                    case "CLI" -> "核对本机 Google CLI 文件";
                    case "DOWNLOAD" -> "正在从 Google 下载 CLI";
                    case "ARCHIVE" -> "下载完成，核验并解包";
                    case "VERSION" -> "核验 Google CLI 版本";
                    case "CONNECT" -> "本机组件已核验，正在连接";
                    case "DONE" -> "脚本已完成，等待系统回执";
                    default -> null;
                };
                if(label!=null)step=label;
                if("DONE".equals(frame.substring(33))||"CONNECT".equals(frame.substring(33)))break;
            }
        }catch(IOException ignored){} // PendingIntent and the authenticated transport remain authoritative.
    }
}
