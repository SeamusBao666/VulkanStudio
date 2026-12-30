package dev.vklab.lab;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.*;
import okio.Buffer;
import static java.nio.charset.StandardCharsets.UTF_8;

/** All requests are intercepted locally, with physical networking disabled. */
public final class FeedbackClientChecks {
    private static final String ROOT="https://feedback.vicofun-support.workers.dev/v1/";
    private static final byte[] REPORT=("{\"v\":1,\"nonce\":\"0123456789abcdef0123456789abcdef\","
        +"\"kind\":\"feedback\",\"description\":\"反馈 ✅\",\"steps\":\"\"}").getBytes(UTF_8);
    private static final String HASH=FeedbackClient.digest(REPORT);
    private static final String ID="VF-0123456789abcdef01234567";
    private static final String JSON="application/json";
    private static final String OK="{\"id\":\""+ID+"\",\"sha256\":\""+HASH+"\"}";
    private static final String READY="{\"ready\":true}";
    private static int cases;

    private static void check(boolean yes){if(!yes)throw new AssertionError("feedback case "+cases);}
    private static Response reply(Request request,int status,String type,String data){
        var result=new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
            .message("private fixture").body(ResponseBody.create(data,MediaType.get(JSON)));
        if(type!=null)result.header("Content-Type",type);
        if(status==307)result.header("Location","https://untrusted.invalid/");
        if(status==503)result.header("Retry-After","0");
        return result.build();
    }
    private static void request(Interceptor.Chain chain,byte[] expected)throws IOException{
        var r=chain.request();
        boolean health=expected==null;
        check(r.url().toString().equals(ROOT+(health?"health":"reports")));
        check(r.method().equals(health?"GET":"POST"));
        check(JSON.equals(r.header("Accept"))&&"no-store".equals(r.header("Cache-Control")));
        for(String forbidden:List.of("Cookie","Cookie2","Authorization","Proxy-Authorization","Referer"))
            check(r.header(forbidden)==null);
        check(chain.call().timeout().timeoutNanos()==TimeUnit.SECONDS.toNanos(health?8:25));
        if(health){
            check(r.body()==null&&r.header("X-Report-SHA256")==null&&r.header("Content-Type")==null);
            return;
        }
        check(r.body()!=null&&r.body().isOneShot()&&r.body().contentLength()==expected.length);
        check("application/json; charset=utf-8".equals(r.header("Content-Type")));
        check(FeedbackClient.digest(expected).equals(r.header("X-Report-SHA256")));
        Buffer bytes=new Buffer();
        r.body().writeTo(bytes);
        check(Arrays.equals(expected,bytes.readByteArray()));
    }
    private static void attempt(FeedbackClient c,byte[] bytes,String error)throws IOException{
        cases++;
        try{check(c.send(bytes).equals(ID)&&error==null);}
        catch(IOException failure){
            check(error!=null&&error.equals(failure.getMessage()));
            check(failure.getCause()==null&&failure.getSuppressed().length==0);
        }
    }
    private static void send(int code,String mime,String data,String error)throws IOException{
        var calls=new AtomicInteger();
        var client=new FeedbackClient(chain->{
            check(calls.incrementAndGet()==1);
            request(chain,REPORT);
            return reply(chain.request(),code,mime,data);
        });
        check(calls.get()==0);
        attempt(client,REPORT,error);
        check(calls.get()==1);
    }
    private static void health(int status,String mime,String data,boolean expected){
        var calls=new AtomicInteger();
        var c=new FeedbackClient(chain->{
            check(calls.incrementAndGet()==1);
            request(chain,null);
            return reply(chain.request(),status,mime,data);
        });
        cases++;
        check(c.available()==expected&&calls.get()==1);
    }
    private static void policy()throws Exception{
        // Inspect the production configuration without creating a network call.
        var field=FeedbackClient.class.getDeclaredField("client");
        field.setAccessible(true);
        var client=(OkHttpClient)field.get(new FeedbackClient());
        check(client.interceptors().isEmpty()&&!client.retryOnConnectionFailure());
        check(!client.followRedirects()&&!client.followSslRedirects()&&client.cache()==null);
        check(client.authenticator()==Authenticator.NONE&&client.proxyAuthenticator()==Authenticator.NONE);
        check(client.cookieJar()==CookieJar.NO_COOKIES);
        check(client.connectionSpecs().equals(List.of(ConnectionSpec.MODERN_TLS)));
        check(ConnectionSpec.MODERN_TLS.tlsVersions().equals(List.of(TlsVersion.TLS_1_3,TlsVersion.TLS_1_2)));
        check(client.connectTimeoutMillis()==8000&&client.writeTimeoutMillis()==12000&&client.readTimeoutMillis()==12000);
    }
    private static void cancellation()throws Exception{
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var c=new FeedbackClient(chain->{
            entered.countDown();
            try{check(release.await(3,TimeUnit.SECONDS));}
            catch(InterruptedException e){throw new AssertionError();}
            check(chain.call().isCanceled());
            return reply(chain.request(),201,JSON,OK);
        });
        var executor=Executors.newSingleThreadExecutor();
        try{
            var pending=executor.submit(()->{
                try{c.send(REPORT);return "success";}
                catch(IOException error){return error.getMessage();}
            });
            check(entered.await(3,TimeUnit.SECONDS));
            attempt(c,REPORT,"pending");
            check(!c.available());
            c.cancel();
            c.cancel();
            release.countDown();
            check("cancelled".equals(pending.get(3,TimeUnit.SECONDS)));
            attempt(c,REPORT,"cancelled");
        }finally{release.countDown();executor.shutdownNow();}
    }
    public static void main(String[] args)throws Exception{
        policy();
        check(FeedbackClient.MAX_BYTES==768*1024);
        check(FeedbackClient.digest("abc".getBytes(UTF_8)).equals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
        var local=new FeedbackClient(chain->{throw new AssertionError("must not be sent");});
        attempt(local,null,"invalid");
        attempt(local,new byte[0],"invalid");
        attempt(local,new byte[FeedbackClient.MAX_BYTES+1],"invalid");
        attempt(local,new byte[]{(byte)0xc3,0x28},"invalid");
        local.cancel();
        check(!local.available());
        attempt(local,REPORT,"cancelled");
        var max=new byte[FeedbackClient.MAX_BYTES];
        Arrays.fill(max,(byte)' ');
        max[0]='{';max[1]='}';
        var copy=max.clone();
        var full=new FeedbackClient(chain->{
            max[0]='x';
            request(chain,copy);
            return reply(chain.request(),201,JSON,OK.replace(HASH,FeedbackClient.digest(copy)));
        });
        attempt(full,max,null);
        health(200,JSON,READY,true);
        health(200,"application/json; charset=utf-8"," { \"ready\" : true }\r\n",true);
        for(String s:List.of("{}","{\"ready\":false}","{\"ready\":\"true\"}",
            "{\"ready\":true,\"ready\":true}","{\"ready\":true,\"x\":1}",READY+READY,"<html>"))
            health(200,JSON,s,false);
        for(int code:new int[]{201,204,301,404,429,503})health(code,JSON,READY,false);
        health(200,"text/html",READY,false);
        send(200,JSON,OK,null);
        send(201,"Application/Json; Charset=\"utf-8\"","{\"sha256\":\""+HASH+"\", \"id\":\""+ID+"\"}\n",null);
        for(int code:new int[]{202,204,206,301,302,303,307,308,401,403,408,410,500,502,503,504})
            send(code,JSON,OK,"network");
        for(int code:new int[]{404,405})send(code,JSON,"private fixture","unavailable");
        for(int code:new int[]{400,413,422})send(code,JSON,OK,"invalid");
        send(409,JSON,OK,"pending");
        send(429,JSON,OK,"limited");
        for(String type:new String[]{null,"text/json","application/jsonp","text/html",
            "application/json; charset=iso-8859-1","application/json, application/json"})
            send(200,type,OK,"network");
        for(String data:List.of("","{}",READY,OK+OK,OK+"!","<html>",OK.replace(ID,ID+"0"),
            OK.replace(ID,"vf-0123456789abcdef01234567"),OK.replace(ID,ID.toUpperCase()),
            OK.replace(HASH,"f".repeat(64)),OK.replace(HASH,HASH.toUpperCase()),
            OK.replace("}"," ,\"id\":\""+ID+"\"}"),OK.replace("}",",\"sha256\":\""+HASH+"\"}"),
            OK.replace("}",",\"extra\":false}"),OK.replace("}",",\"\\u0069d\":null}"),
            OK.replace("\"id\"","'id'"),OK.replace("\""+ID+"\"","null")," ".repeat(1025)+OK))
            send(200,JSON,data,"network");
        attempt(new FeedbackClient(chain->reply(chain.request(),200,JSON,OK).newBuilder()
            .addHeader("Content-Type",JSON).build()),REPORT,"network");
        for(long length:new long[]{-1,10,1000}){
            var client=new FeedbackClient(chain->{
                var buffer=new Buffer().writeUtf8(OK);
                if(length<0)buffer.writeByte(0xff);
                return reply(chain.request(),200,JSON,OK).newBuilder()
                    .body(ResponseBody.create(buffer,MediaType.get(JSON),length)).build();
            });
            attempt(client,REPORT,"network");
        }
        attempt(new FeedbackClient(chain->reply(chain.request(),200,JSON,OK).newBuilder()
            .body(ResponseBody.create(new Buffer().writeUtf8(OK+" ".repeat(2048)),MediaType.get(JSON),-1)).build()),
            REPORT,"network");
        var count=new AtomicInteger();
        attempt(new FeedbackClient(chain->{
            count.incrementAndGet();throw new SocketTimeoutException("private fixture");
        }),REPORT,"network");
        check(count.get()==1);
        attempt(new FeedbackClient(chain->{throw new IllegalStateException("private fixture");}),REPORT,"network");
        var order=new AtomicInteger();
        var flow=new FeedbackClient(chain->{
            boolean h=order.getAndIncrement()==0;
            request(chain,h?null:REPORT);
            return reply(chain.request(),h?200:201,JSON,h?READY:OK);
        });
        check(flow.available());
        attempt(flow,REPORT,null);
        check(order.get()==2);
        cancellation();
        System.out.println("PASS "+cases+" offline feedback exchanges and local checks");
    }
}
