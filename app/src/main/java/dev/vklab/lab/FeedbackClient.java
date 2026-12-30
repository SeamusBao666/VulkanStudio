package dev.vklab.lab;

import java.io.IOException;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import okhttp3.*;
import okio.BufferedSink;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;

/** One user-initiated submission. No discovery, connectivity checks or sends on construction. */
final class FeedbackClient {
    static final int MAX_BYTES=768*1024;
    private static final String BASE="https://feedback.vicofun-support.workers.dev/v1/";
    private static final MediaType JSON=MediaType.get("application/json; charset=utf-8");
    private static final int MAX_REPLY=1024;
    private static final Pattern MEDIA=Pattern.compile(
        "(?i)application/json(?:[ \\t]*;[ \\t]*charset[ \\t]*=[ \\t]*(?:utf-8|\"utf-8\"))?");
    // Deliberately small wire grammar. Only JSON whitespace and the two literal
    // keys are allowed, in either order. No coercion or last-key-wins decoding.
    private static final String WS="[ \\t\\r\\n]*";
    private static final String ID="\"id\""+WS+":"+WS+"\"(VF-[a-f0-9]{24})\"";
    private static final String HASH="\"sha256\""+WS+":"+WS+"\"([a-f0-9]{64})\"";
    private static final String SEP=WS+","+WS;
    private static final Pattern ACK=Pattern.compile(WS+"\\{"+WS+"(?:"+ID+SEP+HASH+"|"+HASH+SEP+ID+")"+WS+"\\}"+WS);
    private static final Pattern READY=Pattern.compile(WS+"\\{"+WS+"\"ready\""+WS+":"+WS+"true"+WS+"\\}"+WS);

    private final OkHttpClient client;
    private volatile boolean cancelled;
    private Call active;

    FeedbackClient(){this(null);}
    // Instrumentation can return a synthetic response before DNS. Accidental
    // fall-through in a fixture must never reach the public endpoint.
    FeedbackClient(Interceptor fixture){
        var builder=new OkHttpClient.Builder()
            .connectTimeout(8,SECONDS).readTimeout(12,SECONDS).writeTimeout(12,SECONDS)
            .callTimeout(25,SECONDS).retryOnConnectionFailure(false)
            .followRedirects(false).followSslRedirects(false)
            .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .cookieJar(CookieJar.NO_COOKIES).cache(null)
            .connectionSpecs(List.of(ConnectionSpec.MODERN_TLS));
        if(fixture!=null)builder.addInterceptor(fixture).proxy(Proxy.NO_PROXY)
            .dns(host->{throw new UnknownHostException();});
        client=builder.build();
    }

    static String digest(byte[] body){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError();}
    }

    void cancel(){
        Call call;
        synchronized(this){cancelled=true;call=active;}
        if(call!=null)call.cancel();
    }
    private boolean stopped(){return cancelled||Thread.currentThread().isInterrupted();}

    boolean available(){
        try{return READY.matcher(exchange(null,null)).matches()&&!stopped();}
        catch(IOException ignored){return false;}
    }

    String send(byte[] body)throws IOException{
        if(stopped())throw new IOException("cancelled");
        if(body==null||body.length==0||body.length>MAX_BYTES)throw new IOException("invalid");
        byte[] copy=body.clone();
        try{UTF_8.newDecoder().decode(ByteBuffer.wrap(copy));}
        catch(java.nio.charset.CharacterCodingException bad){throw new IOException("invalid");}
        String hash=digest(copy);
        var ack=ACK.matcher(exchange(copy,hash));
        if(stopped())throw new IOException("cancelled");
        if(!ack.matches())throw new IOException("network");
        boolean idFirst=ack.group(1)!=null;
        if(!hash.equals(ack.group(idFirst?2:3)))throw new IOException("network");
        return ack.group(idFirst?1:4);
    }

    private static String category(int status){
        return switch(status){
            case 404,405 -> "unavailable";
            case 400,413,422 -> "invalid";
            case 409 -> "pending";
            case 429 -> "limited";
            default -> "network";
        };
    }
    private String exchange(byte[] body,String hash)throws IOException{
        try{return execute(body,hash);}
        catch(RuntimeException invalid){throw new IOException(stopped()?"cancelled":"network");}
    }
    private String execute(byte[] body,String hash)throws IOException{
        boolean health=body==null;
        var request=new Request.Builder().url(BASE+(health?"health":"reports"))
            .header("Accept","application/json").header("Accept-Encoding","identity")
            .header("Cache-Control","no-store").header("User-Agent","VicoFun");
        if(!health)request.header("Content-Type",JSON.toString()).header("X-Report-SHA256",hash)
            .post(new RequestBody(){
                @Override public MediaType contentType(){return JSON;}
                @Override public long contentLength(){return body.length;}
                @Override public boolean isOneShot(){return true;}
                @Override public void writeTo(BufferedSink sink)throws IOException{sink.write(body);}
            });
        // OkHttp can follow up a 503 Retry-After: 0 even with connection retries
        // disabled. Gate each exchange at the network boundary as well.
        var sent=new AtomicBoolean();
        var original=request.build();
        var call=client.newBuilder().addNetworkInterceptor(chain->{
            var wire=chain.request();
            if(stopped()||!sent.compareAndSet(false,true)||!original.url().equals(wire.url())||
                !original.method().equals(wire.method())||wire.header("Cookie")!=null||
                wire.header("Authorization")!=null||wire.header("Proxy-Authorization")!=null)throw new IOException();
            return chain.proceed(wire);
        }).build().newCall(original);
        if(health)call.timeout().timeout(8,SECONDS);
        synchronized(this){
            if(stopped())throw new IOException("cancelled");
            if(active!=null)throw new IOException("pending");
            active=call;
        }
        String failure="network";
        try{
            if(stopped())throw new IOException();
            try(var response=call.execute()){
                if(response.code()!=200&&(health||response.code()!=201)){
                    failure=category(response.code());
                    throw new IOException();
                }
                var types=response.headers("Content-Type");
                var reply=response.body();
                if(types.size()!=1||!MEDIA.matcher(types.get(0)).matches()||
                    reply==null||reply.contentLength()>MAX_REPLY)throw new IOException();
                var data=reply.byteStream().readNBytes(MAX_REPLY+1);
                if(stopped()||data.length>MAX_REPLY||
                    reply.contentLength()>=0&&reply.contentLength()!=data.length)throw new IOException();
                return UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            }
        }catch(IOException|RuntimeException ignored){
            // Never expose request bytes, HTTP diagnostics, throwable causes or suppressed errors.
            throw new IOException(stopped()?"cancelled":failure);
        }finally{
            synchronized(this){active=null;}
        }
    }
}
