package dev.vklab.lab;

import java.io.*;
import java.net.URL;
import java.security.cert.Certificate;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static dev.vklab.lab.ApiVendor.DEEPSEEK;
import static dev.vklab.lab.ModelProvider.Selection;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

// Desktop-only substitute for Android process protection.
final class ChatGptAuth {static void protectProcess()throws IOException{}}

/** No network. Exercise the account's actual GET /models and POST via ApiProvider.Open. */
public final class ProviderChecks {
    static final String ID="deepseek-v4-pro",KEY=UUID.randomUUID().toString();
    static final String SSE="event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n";
    static final Selection PRO=new Selection(ID,"high");
    static final AgentProvider.Admission YES=(size,image)->check(size>0&&!image);
    static int checks;
    static void check(boolean ok){if(!ok)throw new AssertionError("check "+checks);checks++;}
    interface Test {void run()throws Exception;}
    static void reject(Test test)throws Exception{
        try{test.run();throw new AssertionError("unexpected success "+checks);}
        catch(IOException e){check(!String.valueOf(e.getMessage()).contains(KEY));}
    }
    static JSONObject body(String level){
        var value=obj("model",ID,"stream",true,"max_tokens",8192,"system","test",
            "messages",new JSONArray().put(obj("role","user","content","test")),"tools",new JSONArray(),
            "thinking",obj("type","none".equals(level)?"disabled":"enabled"));
        if(!"none".equals(level))value.put("output_config",obj("effort",level));
        return value;
    }
    static final String BODY=body("high").toString();
    static JSONObject listing(JSONObject... rows){return obj("data",new JSONArray(Arrays.asList(rows)));}
    static JSONObject listed(){return obj("id",ID);}
    static ApiCatalog catalog(JSONObject... rows)throws Exception{return ApiCatalog.fetch(DEEPSEEK,path->listing(rows));}
    static final class Mock extends HttpsURLConnection {
        final ByteArrayOutputStream sent=new ByteArrayOutputStream();
        byte[] response=SSE.getBytes(UTF_8);
        InputStream stream;
        String type="text/event-stream; charset=utf-8";
        int status=200;
        boolean closed;
        Mock(URL url){super(url);}
        public void connect(){}
        public void disconnect(){closed=true;}
        public boolean usingProxy(){return false;}
        public String getCipherSuite(){return null;}
        public Certificate[] getLocalCertificates(){return null;}
        public Certificate[] getServerCertificates(){return null;}
        public String getContentType(){return type;}
        public int getResponseCode(){return status;}
        public OutputStream getOutputStream(){return sent;}
        public InputStream getInputStream(){return stream!=null?stream:new ByteArrayInputStream(response);}
    }
    static final class Fixture implements ApiProvider.Open,ModelProvider.Observer {
        final List<String> replies=new ArrayList<>();
        final ApiProvider provider;
        Fixture(){this(DEEPSEEK);}
        Fixture(ApiVendor account){provider=new ApiProvider(account,this,this);}
        java.util.function.Consumer<Mock> setup=c->{};
        Mock last;
        int opened,received,posted;
        boolean cancel,deny;
        ModelProvider.Observer progress;
        public HttpsURLConnection connection(URL url){
            opened++;
            last=new Mock(url);
            setup.accept(last);
            return last;
        }
        public void beforePost()throws IOException{if(deny)throw new IOException("denied");posted++;}
        public void stage(ModelProvider.Stage stage){if(progress!=null)progress.stage(stage);}
        public void received(int n){received+=n;if(progress!=null)progress.received(n);if(cancel)provider.close();}
        void send(Selection choice,String body)throws Exception{provider.streamDsh(choice,body,replies::add,YES);}
        void blocked(Selection choice,String body)throws Exception{
            int before=opened;
            reject(()->send(choice,body));
            check(opened==before&&replies.isEmpty());
        }
        void broken(java.util.function.Consumer<Mock> setup)throws Exception{
            this.setup=setup;
            int before=opened;
            reject(()->send(PRO,BODY));
            check(opened==before+1&&last.closed&&replies.isEmpty());
        }
    }
    static void run()throws Exception{
        var f=new Fixture();
        f.blocked(PRO,BODY); // Even a preset is forbidden before discovery.
        f.setup=c->{c.response=listing(listed(),obj("id","deepseek-v4-flash")).toString().getBytes(UTF_8);};
        f.provider.models(false);
        check(f.last.getURL().toString().equals("https://api.deepseek.com/models")&&!f.last.getInstanceFollowRedirects());
        check(("Bearer "+KEY).equals(f.last.getRequestProperty("Authorization"))&&f.last.getRequestProperty("x-api-key")==null);
        var directory=DEEPSEEK.directorySnapshot();
        check(directory.allowsDsh(ID)&&directory.allowsDsh("deepseek-v4-flash")&&!directory.allowsDsh(""));
        f.setup=c->{c.response=(": \u597d\n\n"+SSE).replace("\n","\r\n").getBytes(UTF_8);};
        f.provider.streamDsh(PRO,BODY,f.replies::add,(size,image)->check(size==BODY.length()&&!image));
        var post=f.last;
        check(post.getURL().toString().equals("https://api.deepseek.com/anthropic/v1/messages"));
        check(post.getRequestMethod().equals("POST")&&!post.getInstanceFollowRedirects()&&!post.getUseCaches());
        check(KEY.equals(post.getRequestProperty("x-api-key"))&&post.getRequestProperty("Authorization")==null);
        check("2023-06-01".equals(post.getRequestProperty("anthropic-version")));
        check("text/event-stream".equals(post.getRequestProperty("Accept"))&&post.sent.toString(UTF_8).equals(BODY));
        check(post.closed&&f.posted==1&&f.received==post.response.length&&f.replies.equals(List.of(new String(post.response,UTF_8))));
        for(String level:List.of("","low","none","off","max")){
            f.replies.clear();
            f.send(new Selection(ID,level),body(level.isEmpty()?"high":level.equals("off")?"none":level).toString());
            check(f.replies.size()==1);
        }
        f.replies.clear();
        f.blocked(Selection.AUTO,BODY);
        f.blocked(PRO,BODY.replace(ID,"deepseek-v4-flash"));
        f.blocked(PRO,"{\"model\":\"other\","+BODY.substring(1));
        f.blocked(PRO,body("high").put("stream",false).toString());
        f.blocked(PRO,body("none").toString());
        f.blocked(PRO,body("max").toString());
        f.blocked(new Selection(ID,"none"),body("none").put("output_config",obj("effort","high")).toString());
        f.blocked(new Selection(ID,"medium"),body("medium").toString());
        check(DEEPSEEK.rememberCustom("local-only"));
        f.blocked(new Selection("local-only",""),BODY.replace(ID,"local-only"));
        try(var other=new ApiProvider(ApiVendor.CLAUDE,f,f)){
            reject(()->other.streamDsh(PRO,BODY,f.replies::add,YES));
        }
        for(var denial:List.of(obj("supports_tools",false),obj("supports_anthropic_messages",false),
                obj("input_modalities",new JSONArray().put("image")),obj("capabilities",obj("function_calling",false)),
                obj("api_capabilities",obj("anthropic_messages",false)),obj("capabilities",obj("anthropic_messages",false)),
                obj("api_capabilities",obj("anthropic_messages",obj("supported",false))),
                obj("api_capabilities",obj("anthropic_messages",obj("tool_use",obj("supported",false)))),
                obj("api_capabilities",obj("anthropic_messages",obj("tools",false))))){
            var row=denial.put("id",ID);
            var denied=catalog(row,listed());
            check(!denied.allowsDsh(ID)&&!catalog(listed(),row).allowsDsh(ID));
            DEEPSEEK.install(DEEPSEEK.profile(),denied);
            f.blocked(PRO,BODY);
        }
        var messagesOnly=catalog(listed().put("api_capabilities",
            obj("chat_completions",false,"responses",false,"anthropic_messages",obj("supported",true))));
        check(messagesOnly.allowsDsh(ID)&&messagesOnly.rejectsChat(ID)&&messagesOnly.rejectsResponses(ID));
        DEEPSEEK.install(DEEPSEEK.profile(),messagesOnly);
        int before=f.opened;
        reject(()->f.provider.streamDsh(PRO,BODY,f.replies::add,(size,image)->DEEPSEEK.install(DEEPSEEK.profile(),directory)));
        reject(()->f.provider.streamDsh(PRO,BODY,f.replies::add,(size,image)->{throw new IOException("denied");}));
        f.deny=true;
        f.blocked(PRO,BODY);
        check(f.opened==before);
        f.deny=false;
        f.broken(c->c.status=307);
        f.broken(c->c.type="text/event-stream-malformed");
        f.broken(c->c.response=new byte[]{(byte)0xc3,10,10});
        f.broken(c->c.response=SSE.strip().getBytes(UTF_8));
        f.broken(c->{c.response=new byte[8*1024*1024+1];Arrays.fill(c.response,(byte)10);});
        var stale=new Fixture();
        DEEPSEEK.configure(KEY);
        DEEPSEEK.install(DEEPSEEK.profile(),directory);
        stale.blocked(PRO,BODY);
        var cancelled=new Fixture();
        cancelled.cancel=true;
        cancelled.broken(c->{});
    }
    public static void main(String[] args)throws Exception{
        DEEPSEEK.configure(KEY);
        try{run();System.out.println("DSH provider PASS "+checks);}
        finally{DEEPSEEK.configure(null);}
    }
}
