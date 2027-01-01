package dev.vklab.lab;

import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.json.JSONArray;
import static dev.vklab.lab.StudioAiChecks.*;
import static dev.vklab.lab.Protocol.obj;

/** AndroidTest only. No provider secrets, URL handler, persisted login or inference. */
final class DirectoryFixture implements AutoCloseable {
    private final StudioAiChecks test;
    private final ApiVendor vendor;
    private final CodexPanel panel;
    private final AiMenus.Provider old;
    private final java.lang.reflect.Field factory;
    final AtomicInteger gets=new AtomicInteger();
    volatile boolean fail,reverse;
    private volatile boolean delay;
    private volatile ProviderContract.Mock held;
    private final String synthetic="offline-test-"+UUID.randomUUID();
    private DirectoryFixture(StudioAiChecks test,StudioActivity a,ApiVendor vendor)throws Exception{
        this.test=test;this.vendor=vendor;
        panel=(CodexPanel)field(field(a,"assistant"),"codex");
        factory=CodexPanel.class.getDeclaredField("builtin");factory.setAccessible(true);
        old=(AiMenus.Provider)factory.get(panel);
        check(!vendor.ready()&&!ApiKeyStorage.saved(a,vendor)&&vendor==ApiVendor.selected,"requires empty test account");
    }
    private static JSONObject listing(ApiVendor vendor,boolean reverse)throws Exception{
        var list=new JSONArray();
        for(int n=0;n<vendor.ids.size();n++){
            var id=vendor.ids.get(reverse?vendor.ids.size()-n-1:n);
            list.put(vendor==ApiVendor.GEMINI?
                obj("name","models/"+id,"supportedGenerationMethods",new JSONArray().put("generateContent"),"supports_tools",true):
                obj("id",id,"supports_tools",true));
        }
        return obj(vendor==ApiVendor.GEMINI?"models":"data",list);
    }
    static void ready(ApiVendor vendor,String id)throws Exception{
        check(vendor.ready()&&vendor==ApiVendor.selected,"fixture identity");
        if(vendor==ApiVendor.GLM)return;
        vendor.install(vendor.profile(),ApiCatalog.fetch(vendor,path->listing(vendor,false)));
        if(!vendor.ids.contains(id))check(vendor.rememberCustom(id),"trial ID");
    }
    static DirectoryFixture picker(StudioAiChecks test,StudioActivity a,ApiVendor vendor)throws Exception{
        var fixture=new DirectoryFixture(test,a,vendor);
        try{fixture.open();return fixture;}
        catch(Exception|Error error){fixture.close();throw error;}
    }
    private void open()throws Exception{
        var login=CodexPanel.class.getDeclaredMethod("keyChanged",ApiVendor.class,String.class);
        login.setAccessible(true);
        var activate=new FutureTask<Void>(()->{
            factory.set(panel,new AiMenus.Provider(old.name(),observer->new ApiProvider(vendor,observer,url->{
                String path=switch(vendor){
                    case OPENAI -> "/v1/models";
                    case DEEPSEEK -> "/models";
                    case GEMINI -> "/v1beta/models?pageSize=1000";
                    case CLAUDE -> "/v1/models?limit=100";
                    case GLM -> throw new AssertionError("GLM should use presets");
                };
                if(!url.toString().equals("https://"+vendor.host+path))throw new AssertionError("unexpected request");
                String body;
                try{
                    var page=listing(vendor,reverse);
                    if(vendor==ApiVendor.GEMINI)page.getJSONArray("models")
                        .put(obj("name","models/new-family"))
                        .put(obj("name","models/inactive","supportedGenerationMethods",new JSONArray().put("embedContent")));
                    if(vendor==ApiVendor.CLAUDE)page.getJSONArray("data")
                        .put(obj("id","new-family")).put(obj("id","inactive","lifecycle","retired"));
                    body=page.toString();
                }catch(Exception e){throw new java.io.IOException(e);}
                return new ProviderContract.Mock(url,body,delay){
                    @Override public int getResponseCode(){
                        check("GET".equals(getRequestMethod()),"inference in picker");
                        if(delay)held=this;
                        gets.incrementAndGet();return fail?503:200;
                    }
                };
            }),old.settings()));
            vendor.configure(synthetic);
            login.invoke(panel,vendor,"");
            return null;
        });
        test.runOnMainSync(activate);activate.get();
        test.awaitUi(()->(vendor==ApiVendor.GLM||vendor.cached())&&!panel.choices().model().slug().isEmpty(),"authenticated directory");
        test.waitForIdleSync();
        check(gets.get()==(vendor==ApiVendor.GLM?0:1)&&panel.choices().automatic()&&panel.choices().model().slug().equals(vendor.ids.get(0)),
            "first authenticated directory and selection");
    }
    void relogin()throws Exception{relogin(null);}
    void relogin(CodexUiChecks switcher)throws Exception{
        delay=switcher!=null;
        int before=gets.get();
        var change=CodexPanel.class.getDeclaredMethod("keyChanged",ApiVendor.class,String.class);
        change.setAccessible(true);
        var grant=new FutureTask<Void>(()->{
            String owner=vendor.profile();
            vendor.configure(null);
            change.invoke(panel,vendor,owner);
            check(!vendor.cached()&&!vendor.ready()&&vendor.models(false,false).isEmpty(),"signed-out model list");
            vendor.configure(synthetic);
            check(vendor.profile().equals(owner)&&!vendor.cached(),"stale login directory");
            change.invoke(panel,vendor,"");
            return null;
        });
        test.runOnMainSync(grant);grant.get();
        if(delay){
            test.awaitUi(()->held!=null&&held.entered.getCount()==0,"pending GET");
            try{
                var pending=field(panel,"listingAccount");
                check(pending!=null&&vendor.attempted(),"pending account");
                switcher.ui.click("builtinTab");switcher.option(ApiVendor.GLM.title);
                check(ApiVendor.selected==ApiVendor.GLM&&field(panel,"listingAccount")==null,"GET crossed providers");
                switcher.ui.click("builtinTab");switcher.option(vendor.title);
                check(ApiVendor.selected==vendor&&pending==field(panel,"listingAccount"),"pending GET lost or repeated");
            }finally{held.gate.countDown();delay=false;}
        }
        test.awaitUi(()->{
            try{return gets.get()>before&&field(panel,"listingAccount")==null;}
            catch(Exception e){throw new AssertionError(e);}
        },"new login directory");
        test.waitForIdleSync();
        check(gets.get()==before+1&&vendor.cached()!=fail,"login GET count or status");
    }
    @Override public void close()throws Exception{
        var restore=new FutureTask<Void>(()->{
            vendor.configure(null);
            factory.set(panel,old);
            var update=CodexPanel.class.getDeclaredMethod("controls");
            update.setAccessible(true);update.invoke(panel);return null;
        });
        test.runOnMainSync(restore);restore.get();
        test.waitForIdleSync();
    }
}
