package dev.vklab.lab;

import java.io.*;
import java.net.*;
import java.security.KeyStore;
import java.util.concurrent.*;
import javax.net.ssl.*;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static dev.vklab.lab.StudioAiChecks.check;

/** Test APK only. No platform trust changes or account data. One loopback GET per test. */
final class CodexTlsChecks {
    static void run(StudioAiChecks test)throws Exception{
        for(String mode:new String[]{"match","untrusted","wronghost"}){
            var store=KeyStore.getInstance("PKCS12");
            char[] password="fixture-only".toCharArray();
            try(var in=test.getContext().getAssets().open(mode.equals("wronghost")?"wrong.p12":"match.p12")){
                store.load(in,password);
            }
            var keys=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store,password);
            var server=SSLContext.getInstance("TLS");
            server.init(keys.getKeyManagers(),null,null);
            var anchors=KeyStore.getInstance(KeyStore.getDefaultType());
            anchors.load(null,null);
            anchors.setCertificateEntry("loopback",store.getCertificate("loopback"));
            var trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(anchors);
            var client=SSLContext.getInstance("TLS");
            client.init(null,trust.getTrustManagers(),null);
            try(var listener=server.getServerSocketFactory().createServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){
                listener.setSoTimeout(8000);
                var received=new FutureTask<Boolean>(()->{
                    try(var peer=(SSLSocket)listener.accept()){
                        peer.setSoTimeout(8000);
                        try{
                            peer.startHandshake();
                            if(peer.getInputStream().read()<0)return false;
                        }catch(SSLException|SocketException closed){return false;}
                        peer.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".getBytes(US_ASCII));
                        peer.getOutputStream().flush();
                        return true;
                    }
                });
                new Thread(received,"TLS-local-check").start();
                var url=new URL("https","127.0.0.1",listener.getLocalPort(),"/test");
                var conn=(HttpsURLConnection)url.openConnection(Proxy.NO_PROXY);
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setInstanceFollowRedirects(false);
                if(!mode.equals("untrusted"))conn.setSSLSocketFactory(client.getSocketFactory());
                try{
                    check(conn.getResponseCode()==204&&mode.equals("match"),"unexpected HTTP");
                }catch(SSLHandshakeException denied){
                    check(mode.equals("untrusted"),"unexpected trust rejection");
                }catch(SSLPeerUnverifiedException denied){
                    check(mode.equals("wronghost"),"unexpected hostname rejection");
                }finally{conn.disconnect();}
                check(received.get(10,TimeUnit.SECONDS)==mode.equals("match"),"HTTP bytes");
                test.checkpoint("Android TLS "+mode+" PASS");
            }
        }
    }
}
