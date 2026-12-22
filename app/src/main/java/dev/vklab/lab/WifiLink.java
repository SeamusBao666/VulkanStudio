package dev.vklab.lab;

import android.content.Context;
import android.net.*;
import android.security.keystore.*;
import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import javax.net.ssl.*;
import javax.security.auth.x500.X500Principal;

/** One explicit network, socket and fresh identity. Never bind a wildcard address. */
final class WifiLink implements AutoCloseable {
    private static final String STORE="AndroidKeyStore", ALIAS="vulkan-studio-wifi";
    private final ConnectivityManager manager;
    private final Network network;
    private final IpPrefix subnet;
    final InetAddress address;
    final String fingerprint,certificateDer;
    final SSLServerSocket socket;
    private ConnectivityManager.NetworkCallback monitor;
    private static final java.util.concurrent.ExecutorService KEYS=java.util.concurrent.Executors.newSingleThreadExecutor();

    interface Callback {void ready(WifiLink link);}
    static void prepare(Context context,Callback callback){
        var manager=context.getSystemService(ConnectivityManager.class);
        var main=new android.os.Handler(android.os.Looper.getMainLooper());
        KEYS.execute(()->{
            try{
                WifiLink link=new WifiLink(manager);
                main.post(()->callback.ready(link));
            }catch(Exception error){main.post(()->callback.ready(null));}
        });
    }
    private static LinkAddress ipv4(LinkProperties link){
        if(link!=null)for(LinkAddress ip:link.getLinkAddresses())
            if(ip.getAddress() instanceof Inet4Address&&ip.getAddress().isSiteLocalAddress()&&ip.getPrefixLength()>=8)return ip;
        return null;
    }
    @SuppressWarnings("deprecation")
    private WifiLink(ConnectivityManager manager)throws Exception{
        this.manager=manager;
        LinkAddress selected=null;
        Network candidate=null;
        // Wi-Fi with no Internet can be a non-default network.
        for(Network n:manager.getAllNetworks()){
            NetworkCapabilities caps=manager.getNetworkCapabilities(n);
            if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))continue;
            selected=ipv4(manager.getLinkProperties(n));
            if(selected!=null){candidate=n;break;}
        }
        if(selected==null)throw new IOException("需要 Wi-Fi IPv4");
        network=candidate;
        address=selected.getAddress();
        subnet=new IpPrefix(address,selected.getPrefixLength());
        KeyStore keys=KeyStore.getInstance(STORE);
        keys.load(null);
        KeyPairGenerator generator=KeyPairGenerator.getInstance("EC",STORE);
        generator.initialize(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
            // TLS signs a digest precomputed by Conscrypt. The certificate uses SHA-256.
            .setDigests(KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_NONE)
            // The session key is replaced on every start and removed on close. A one-hour
            // certificate would break additional HTTP requests during a long connection.
            .setCertificateSubject(new X500Principal("CN=Vulkan Studio")).build());
        PrivateKey key=generator.generateKeyPair().getPrivate();
        X509Certificate certificate=(X509Certificate)keys.getCertificate(ALIAS);
        certificateDer=Base64.getEncoder().encodeToString(certificate.getEncoded());
        fingerprint=Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        var identity=new X509ExtendedKeyManager(){
            public String chooseServerAlias(String type,Principal[] p,Socket s){return "EC".equals(type)?ALIAS:null;}
            public String[] getServerAliases(String type,Principal[] p){return "EC".equals(type)?new String[]{ALIAS}:null;}
            public PrivateKey getPrivateKey(String alias){return ALIAS.equals(alias)?key:null;}
            public X509Certificate[] getCertificateChain(String alias){return ALIAS.equals(alias)?new X509Certificate[]{certificate}:null;}
            public String chooseClientAlias(String[] type,Principal[] p,Socket s){return null;}
            public String[] getClientAliases(String type,Principal[] p){return null;}
        };
        SSLContext tls=SSLContext.getInstance("TLS");
        tls.init(new KeyManager[]{identity},null,null);
        socket=(SSLServerSocket)tls.getServerSocketFactory().createServerSocket(0,8,address);
        socket.setEnabledProtocols(new String[]{"TLSv1.3"});
    }
    boolean sameLan(InetAddress peer){return subnet.contains(peer)&&peer.isSiteLocalAddress();}
    void watch(Runnable lost){
        monitor=new ConnectivityManager.NetworkCallback(){
            @Override public void onLost(Network n){if(network.equals(n))lost.run();}
            @Override public void onLinkPropertiesChanged(Network n,LinkProperties properties){
                LinkAddress ip=ipv4(properties);
                if(network.equals(n)&&(ip==null||!address.equals(ip.getAddress())||subnet.getPrefixLength()!=ip.getPrefixLength()))
                    lost.run();
            }
        };
        manager.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build(),monitor,new android.os.Handler(android.os.Looper.getMainLooper()));
        if(manager.getNetworkCapabilities(network)==null)throw new IllegalStateException();
    }
    @Override public void close(){
        if(monitor!=null)try{manager.unregisterNetworkCallback(monitor);}catch(RuntimeException ignored){}
        try{socket.close();}catch(IOException ignored){}
        KEYS.execute(()->{
            try{
                KeyStore keys=KeyStore.getInstance(STORE);keys.load(null);
                String current=Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(keys.getCertificate(ALIAS).getEncoded()));
                if(current.equals(fingerprint))keys.deleteEntry(ALIAS);
            }catch(Exception ignored){}
        });
    }
}
