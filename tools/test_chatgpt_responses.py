"""Offline test of ChatGptResponses using Android SDK's org.json and an in-memory HTTPS handler.
Requires JDK 17 and one installed Android Sources package. No OAuth or network access.
"""
import os
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT/'app/src/main/java/dev/vklab/lab/ChatGptResponses.java'
HARNESS = r'''
package dev.vklab.lab;
import java.io.*;
import java.net.*;
import java.security.cert.Certificate;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;

class ResponsesTest {
    static final String TOKEN="mock-access", SECRET="fake-private-input";
    static final String LIST="{\"models\":[{\"slug\":\"hidden\",\"visibility\":\"hide\"},"+
        "{\"slug\":\"gpt-image-only\",\"visibility\":\"list\",\"output_modalities\":[\"image\"]},"+
        "{\"slug\":\"gpt-example\",\"visibility\":\"list\",\"input_modalities\":[\"text\"]},"+
        "{\"slug\":\"codex-example\",\"recommended\":true,\"display_name\":\"Codex Example\",\"visibility\":\"list\"}]}";
    static final String PART="data: {\"type\":\"response.output_text.delta\",\"delta\":\"partial\"}\n\n";
    static final String DONE="data: {\"type\":\"response.completed\"}\n\n";
    static final Queue<Fake> requests=new ArrayDeque<>();
    static final ChatGptResponses client=new ChatGptResponses();
    static final CountDownLatch waiting=new CountDownLatch(1);

    static void check(boolean ok){ if(!ok) throw new AssertionError(); }
    static class Fake extends HttpsURLConnection {
        final int status;
        final String result;
        final ByteArrayOutputStream body=new ByteArrayOutputStream();
        volatile boolean closed;
        Fake(String path,int status,String result)throws Exception{
            super(new URL("https://api.openai.com/v1/"+path)); this.status=status;this.result=result;
            requests.add(this);
        }
        public boolean usingProxy(){return false;}
        public void connect(){}
        public void disconnect(){closed=true;}
        public String getCipherSuite(){return "fake";}
        public Certificate[] getLocalCertificates(){return null;}
        public Certificate[] getServerCertificates(){return null;}
        public String getHeaderField(String name){return name.equals("x-request-id")?"req_123":null;}
        public String getContentType(){return "text/event-stream; charset=utf-8";}
        public OutputStream getOutputStream(){return body;}
        public int getResponseCode(){
            check(!getInstanceFollowRedirects() && !getUseCaches());
            check(getConnectTimeout()>0);
            check(getReadTimeout()==(url.getPath().endsWith("models")?60000:15*60*1000));
            check(("Bearer "+TOKEN).equals(getRequestProperty("Authorization")));
            check(url.getPath().endsWith("models") ? "GET".equals(getRequestMethod()) : "POST".equals(getRequestMethod()));
            return status;
        }
        public InputStream getErrorStream(){return getInputStream();}
        public InputStream getInputStream(){
            if(result!=null)return new ByteArrayInputStream(result.getBytes(UTF_8));
            return new InputStream(){
                public int read() throws IOException {
                    waiting.countDown();
                    long until=System.nanoTime()+3_000_000_000L;
                    while(!closed && System.nanoTime()<until) Thread.yield();
                    throw new IOException(SECRET);
                }
            };
        }
    }

    static Fake prepare(String s)throws Exception{
        new Fake("models",200,LIST);
        return new Fake("responses",200,s);
    }
    static String call()throws Exception{
        return client.generate(TOKEN,"规则",SECRET);
    }
    static ChatGptResponses.Failure fail()throws Exception{
        try {call();throw new AssertionError();}
        catch(ChatGptResponses.Failure e){
            check(!e.getMessage().contains(SECRET) && !e.getMessage().contains(TOKEN) && e.getCause()==null);
            return e;
        }
    }
    static void intercept(){
        URL.setURLStreamHandlerFactory(protocol -> {
            if(!"https".equals(protocol) && !"http".equals(protocol))return null;
            return new URLStreamHandler(){
                protected URLConnection openConnection(URL url){
                    Fake f=requests.remove();
                    check(f.getURL().toString().equals(url.toString()));
                    return f;
                }
            };
        });
    }
    public static void main(String[] args)throws Exception{
        intercept();
        Fake first=prepare("\ufeff: ping\r\n\r\nevent: response.output_text.delta\r\ndata: {\"delta\":\r\ndata: \"你好\"}\r\n\r\n"+
               "data: {\"type\":\"response.output_text.delta\",\"delta\":\"🌍\"}\n\n"+DONE);
        check("你好🌍".equals(call()));
        JSONObject sent=new JSONObject(first.body.toString("UTF-8"));
        check(sent.length()==5 && sent.getBoolean("stream") && !sent.getBoolean("store"));
        check("codex-example".equals(sent.getString("model")) && "规则".equals(sent.getString("instructions")));
        check("Codex Example · tools unknown".equals(client.modelName()));
        String catalog=LIST.replace("\"gpt-example\"","\"gpt-example\",\"supported_reasoning_levels\":[{\"effort\":\"high\"}]");
        Fake list=new Fake("models",200,catalog);
        var models=client.models(TOKEN,false);
        check(list.body.size()==0&&list.closed&&requests.isEmpty()&&models.size()==2);
        check(models.get(0).slug().equals("gpt-example")&&models.get(0).efforts().equals(List.of("high")));
        new Fake("models",200,catalog);
        Fake manual=new Fake("responses",200,PART+DONE);
        var selected=new ModelProvider.Selection("gpt-example","high");
        check("partial".equals(client.generate(TOKEN,"规则",SECRET,java.util.List.of(),selected)));
        JSONObject custom=new JSONObject(manual.body.toString("UTF-8"));
        check(custom.getString("model").equals("gpt-example")&&custom.getJSONObject("reasoning").getString("effort").equals("high"));
        new Fake("models",200,LIST);
        try { client.generate(TOKEN,"规则",SECRET,java.util.List.of(),selected); throw new AssertionError(); }
        catch(ChatGptResponses.Failure e) { check(e.getMessage().contains("思考强度")&&requests.isEmpty()); }
        JSONObject msg=sent.getJSONArray("input").getJSONObject(0);
        check("user".equals(msg.getString("role")) && SECRET.equals(msg.getString("content")) && first.closed);
        prepare(PART+"data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"model\":\"codex-example-2026-12-20\",\"output\":["+
            "{\"type\":\"message\",\"phase\":\"commentary\",\"content\":[{\"type\":\"output_text\",\"text\":\"skip\"}]},"+
            "{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"final\"}]}]}}\n\n");
        check("final".equals(call())&&"codex-example-2026-12-20".equals(client.modelName()));
        prepare(PART+"data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"model\":\"other-model\"}}\n\n");
        check("model_mismatch".equals(fail().code));
        prepare(PART+DONE+"data: {\"type\":\"response.failed\"}\n\n");
        fail();
        prepare("{\"object\":\"response\",\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"ignored\"}]}]}");
        fail();
        prepare(PART+"data: [DONE]\n\n");
        check("interrupted".equals(fail().code));
        prepare(PART+"data: {\"type\":\"response.incomplete\"}\n\n");
        check("response.incomplete".equals(fail().code));
        prepare(PART+"data: {\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"subscription_sharing_usage_limit_exceeded\"}}}\n\n");
        ChatGptResponses.Failure limit=fail();
        check(limit.httpStatus==200 && "subscription_sharing_usage_limit_exceeded".equals(limit.code));
        prepare("data: {\"type\":\"error\",\"code\":\"test_error\",\"message\":\""+SECRET+"\"}\n\n");
        check("test_error".equals(fail().code));
        new Fake("models",401,"{\"detail\":\""+SECRET+"\"}");
        ChatGptResponses.Failure auth=fail();
        check(auth.httpStatus==401 && "detail".equals(auth.bodyShape) && "req_123".equals(auth.requestId));
        new Fake("models",200,LIST);
        new Fake("responses",400,"{\"error\":{\"code\":\"subscription_sharing_unsupported_capability\",\"param\":\"model\"}}");
        ChatGptResponses.Failure cap=fail();
        check(cap.httpStatus==400 && "model".equals(cap.param) && "error".equals(cap.bodyShape));
        new Fake("models",302,"");
        check(fail().httpStatus==302);
        // A hidden subscription default cannot authorize the next visible price tier.
        new Fake("models",200,new JSONObject(LIST).put("default_model","hidden").toString());
        fail();
        check(requests.isEmpty());
        new Fake("models",200,"{\"models\":[]}");
        fail();
        prepare("data: "+SECRET+"\n\n");
        fail();
        Fake blocked=prepare(null);
        FutureTask<ChatGptResponses.Failure> job=new FutureTask<>(ResponsesTest::fail);
        new Thread(job).start();
        check(waiting.await(2,TimeUnit.SECONDS));
        client.cancel();
        check(job.get(2,TimeUnit.SECONDS).getMessage().contains("取消") && blocked.closed);
        new Fake("models",200,"{\"models\":[{\"slug\":\"other-model\",\"visibility\":\"list\"}]}");
        Fake retry=new Fake("responses",200,PART+DONE);
        check("partial".equals(call()) && retry.body.toString("UTF-8").contains("other-model"));
        check("other-model · tools unknown".equals(client.modelName()));
        check(requests.isEmpty());
        System.out.println("PASS: catalog GET, selected model and reasoning, stale choice rejection, request, SSE, Unicode, final text, interrupted, incomplete, " +
            "failed, quota, HTTP, redirect, malformed body, cancellation and reuse. No live network.");
    }
}
'''


def main():
    sdk = Path(os.getenv('ANDROID_HOME') or os.environ['ANDROID_SDK_ROOT'])
    java = Path(os.environ['JAVA_HOME'])/'bin'
    sources = sorted((sdk/'sources').glob('android-*/org/json'))
    if not sources:
        raise SystemExit('Install Android SDK Sources for this offline JDK test.')
    with tempfile.TemporaryDirectory(prefix='studiolab-responses-') as td:
        work = Path(td)
        # Strip Android-only annotations in temporary test sources, never edit the SDK.
        for file in sources[-1].glob('*.java'):
            src = re.sub(r'^import (?:static )?(?:dalvik|libcore|android)\..*?;\s*', '', file.read_text(encoding='utf8'), flags=re.M)
            src = re.sub(r'@SystemApi\(client\s*=\s*MODULE_LIBRARIES\)', '', src)
            src = re.sub(r'@(?:Nullable|NonNull|UnsupportedAppUsage|libcore\.api\.CorePlatformApi)\b', '', src)
            (work/file.name).write_text(src,encoding='utf8')
        (work/'ResponsesTest.java').write_text(HARNESS,encoding='utf8')
        subprocess.run([java/'javac','-encoding','UTF-8','--release','17','-d',work,
                        JAVA,JAVA.with_name('ModelProvider.java'),JAVA.with_name('Approval.java'),
                        JAVA.with_name('AgentProvider.java'),JAVA.with_name('AgentDriver.java'),*work.glob('*.java')],check=True,timeout=30)
        subprocess.run([java/'java','-cp',work,'dev.vklab.lab.ResponsesTest'],check=True,timeout=20)


if __name__ == '__main__':
    main()
