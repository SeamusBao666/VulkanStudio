package dev.vklab.lab;

import java.io.IOException;
import java.util.List;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static dev.vklab.lab.ControlRequest.*;

/** JVM checks with public package metadata and synthetic, content-free Android replies. */
public final class ControlLabChecks {
    static void check(boolean value,String label){if(!value)throw new AssertionError(label);}
    interface Try {void run()throws Exception;}
    static void reject(Try action)throws Exception{
        try{action.run();throw new AssertionError("unexpected admission");}
        catch(IOException|IllegalArgumentException expected){}
    }
    static int bytes(List<AgentDriver.Definition> definitions)throws Exception{
        var list=new org.json.JSONArray();
        for(var d:definitions)list.put(Protocol.obj("name",d.name(),"description",d.description(),
            "inputSchema",new org.json.JSONObject(d.inputSchema())));
        return list.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }
    static void verifyMenu(String mode,List<AgentDriver.Definition> catalog,int count)throws Exception{
        var menu=new ToolMenu(catalog);
        check(menu.definitions.size()==count,mode);
        int full=bytes(catalog),compact=bytes(menu.definitions);
        if(count!=catalog.size())check(compact*2<full,"menu size");
        for(var atom:catalog){
            var name=atom.name();
            String tool=menu.route(name);
            var args=new org.json.JSONObject();
            if(menu.group(tool))args.put("op",name);
            check(menu.resolve(tool,args).equals(name)&&args.length()==0,name);
            check(menu.describe(name).getJSONObject("inputSchema").similar(new org.json.JSONObject(atom.inputSchema())),name);
        }
        System.out.println("PASS "+mode+" "+catalog.size()+" -> "+count+" definitions, "+full+" -> "+compact+" bytes");
    }
    public static void main(String[] args)throws Exception{
        check(BrowserIntent.demo("网页自测。")&&!BrowserIntent.demo("网页自测，然后新建工程"),"mixed workspace");
        var intent=new TaskRequest("删除存档「Foo Bar」，移除源码库 earcut。");
        check(intent.namedRemoval("delete_saved","Foo Bar")&&!intent.namedRemoval("delete_saved","Foo")&&
            intent.namedRemoval("library_remove","earcut"),"exact targets");
        for(String s:List.of("不要删除存档 Foo","删除存档 Foo Bar","删除存档 Foo.txt","如何删除存档 Foo","打开 Foo，再删除存档 Bar")){
            intent.replace(s);check(!intent.namedRemoval("delete_saved","Foo"),"ambiguous "+s);
        }
        intent.replace("删除书签 #13，开启自动朗读，运行次数为 30 次");
        check(intent.browser("browser_bookmarks","remove",13,0)&&!intent.browser("browser_bookmarks","remove",1,0)&&
            intent.speech("autoplay_on")&&!intent.speech("autoplay_off")&&
            !intent.build("run"),"bounded request");
        for(String text:List.of("查看已保存的工程","查看未保存修改","不要保存","怎么保存","编译运行，保留草稿"))
            check(!new TaskRequest(text).save(),"draft stays pending "+text);
        check(new TaskRequest("新建并保存工程，不要删除存档 A").save(),"explicit save");
        intent.replace("浏览器打开 example.org，加入书签，开启声音再静音");
        check(intent.browser("browser_bookmarks","add",0,0)&&intent.unmute(),"domain is not an instruction");
        intent.replace("");
        check(!intent.browser("browser_bookmarks","remove",13,0),"switch");
        for(String query:List.of("C","Vulkan ".repeat(90)+"compute"))StudioActionSchema.parse(Protocol.obj("query",query).toString(),"web_search");
        check(!StudioActionSchema.available("task_limit",false),"removed budget tool");
        for(String name:List.of("task_limit","conversation","library_remove","export_check","order","approval","authorize"))
            check(!StudioActionSchema.available(name,true),"no remote authority "+name);
        for(String name:List.of("settings","output_stat","library_list","select_range","apk_status"))
            check(StudioActionSchema.available(name,true),"remote action "+name);
        verifyMenu("normal",StudioActionSchema.builtIn(),19);
        verifyMenu("pages",StudioActionSchema.agentTools(false,true,false,null),20);
        verifyMenu("focused",StudioActionSchema.agentTools(true,true,false,null),12);
        verifyMenu("adb",StudioActionSchema.agentTools(false,false,true,List.of("one","two")),20);
        var pages=new ToolMenu(StudioActionSchema.agentTools(false,true,false,null));
        check(pages.group("browser")&&!pages.group("device"),"browser scope");
        var manifest=Protocol.obj("manifest","{}");
        check(StudioActionSchema.parse(manifest.toString(),"library_import").getString("manifest").equals("{}")
            &&!StudioActionSchema.available("library_import",true),"library manifest is a built-in input");
        StudioActionSchema.parse(Protocol.obj("name","earcut").toString(),"library_import");
        reject(()->StudioActionSchema.parse(Protocol.obj("manifest"," ").toString(),"library_import"));
        reject(()->StudioActionSchema.parse(Protocol.obj("name","earcut","manifest","{}").toString(),"library_import"));
        reject(()->StudioActionSchema.parse(Protocol.obj("manifest","x".repeat(32769)).toString(),"library_import"));
        reject(()->StudioActionSchema.parse(Protocol.obj("name","earcut","auto",true).toString(),"library_import"));
        var network=pages.describe("network").getJSONObject("actions");
        check(network.getJSONObject("browser").length()==11&&network.has("web_search")&&network.has("web_fetch")&&
            network.getJSONObject("workspace").has("library_import")&&!network.has("terminal")&&
            !pages.advertised("network")&&!pages.advertised("exa"),"one scoped network index");
        check(!new ToolMenu(StudioActionSchema.builtIn()).describe("network").getJSONObject("actions").has("browser"),
            "network index respects vision");
        reject(()->pages.resolve("browser",Protocol.obj("op","device_view")));
        check(pages.describe("device_view").has("error"),"device discovery");
        var adb=new ToolMenu(StudioActionSchema.agentTools(false,false,true,List.of("one","two")));
        check(!adb.group("browser")&&adb.group("device"),"device scope");
        reject(()->adb.resolve("device",Protocol.obj("op","browser_open")));
        check(BuildConfig.CONTROL_LAB&&!BuildConfig.DEBUG&&!BuildConfig.PLAY,"variant");
        var apps=List.of(new App("example.calc","计算器"),new App("example.notes","Notes"),new App("test.photo","Photo"));
        var r=match("打开浏览器，访问 https://www.iana.org/help/example-domains，打开计算器，再打开 Notes",apps);
        check(r.names().equals(List.of(DEFAULT,"example.calc","example.notes")),"Chinese target order");
        check(r.browser().equals(DEFAULT)&&r.page().equals("https://www.iana.org/help/example-domains"),"page");
        check(match("Open the browser and scroll down",apps).names().equals(List.of(DEFAULT)),"English browser");
        check(match("打开浏览器，切换到计算器，再切换到浏览器",apps).names().equals(List.of(DEFAULT,"example.calc")),"deduplication");
        check(match("帮忙写个函数",apps).names().isEmpty(),"no default on unrelated task");
        check(match("https://example.org/example.notes",apps).names().equals(List.of(DEFAULT)),"no targets from URL");
        check(match("打开 example.notes",apps).names().equals(List.of("example.notes")),"explicit package");
        check(match("open photographer",apps).names().isEmpty(),"prefix");
        reject(()->match("打开计算器",List.of(new App("a.x","计算器"),new App("b.y","计算器"))));
        System.out.println("PASS local task matching, ambiguity, URL isolation, deduplication");

        var all=StudioActionSchema.agentTools(false,true,false,null).stream().map(AgentDriver.Definition::name).toList();
        var pageOnly=StudioActionSchema.agentTools(true,true,false,null).stream().map(AgentDriver.Definition::name).toList();
        var pageGuide=StudioActionSchema.guide(StudioActionSchema.agentTools(true,true,false,null));
        check(pageGuide.contains("browser_open(")&&pageGuide.contains("browser_click(")&&
            !pageGuide.contains("device_tap(")&&!pageGuide.contains("git_add("),"runtime guide");
        check(pageOnly.size()==12&&pageOnly.containsAll(List.of("browser_bookmarks","browser_reload","browser_open","browser_navigate","browser_view","browser_click",
            "browser_type","browser_scroll","browser_key","browser_window","browser_tabs","ask_user")),"page atoms");
        check(all.containsAll(pageOnly)&&all.containsAll(List.of("terminal_command","terminal_ls","terminal_pwd","terminal_cd",
            "terminal_save","git_changes","git_commit","run"))&&!all.contains("device_view"),"ordinary Agent registry");
        check(StudioActionSchema.agentTools(false,false,false,null).stream().noneMatch(t->t.name().startsWith("browser_")),"text only");
        check(StudioActionSchema.names(true).stream().noneMatch(StudioActionSchema::browsing),"no external");
        check(StudioActionSchema.names(true).containsAll(List.of("terminal_command","terminal_ls","terminal_pwd","terminal_cd",
            "terminal_save","git_changes")),"MCP project tools");
        check(!StudioActionSchema.inScope("browser_open",true,null),"no implicit entry");
        for(String target:List.of("status","small","show","strip","hide","fullscreen","back","forward","desktop","mobile","clear","close","mute","unmute"))
            StudioActionSchema.parse("{\"target\":\""+target+"\"}","browser_window");
        StudioActionSchema.parse("{\"target\":\"new\"}","browser_tabs");
        StudioActionSchema.parse("{\"target\":\"move\",\"x\":12,\"y\":640}","browser_window");
        reject(()->StudioActionSchema.parse("{\"target\":\"move\"}","browser_window"));
        reject(()->StudioActionSchema.parse("{\"target\":\"approve\"}","browser_window"));
        reject(()->StudioActionSchema.parse("{\"target\":\"new\",\"tab\":1}","browser_tabs"));
        String right="{\"deviceFrame\":\"1234abcd\",\"x\":100,\"y\":100,\"target\":\"right\"}";
        StudioActionSchema.parse(right,"device_tap",StudioActionSchema.WEB_SLOT);
        String control="{\"deviceFrame\":\"1234abcd\",\"ref\":1}";
        StudioActionSchema.parse(control,"device_tap",StudioActionSchema.WEB_SLOT);
        StudioActionSchema.parse(control.replace("}",",\"text\":\"猫咪\"}"),"device_text",StudioActionSchema.WEB_SLOT);
        reject(()->StudioActionSchema.parse(control,"device_tap",List.of("one")));
        reject(()->StudioActionSchema.parse(control.replace("}",",\"x\":1,\"y\":1}"),"device_tap",StudioActionSchema.WEB_SLOT));
        StudioActionSchema.parse("{\"target\":\"close_all\"}","browser_tabs");
        StudioActionSchema.parse("{\"target\":\"add\"}","browser_bookmarks");
        StudioActionSchema.parse("{\"target\":\"open\",\"bookmark\":2}","browser_bookmarks");
        reject(()->StudioActionSchema.parse("{\"target\":\"remove\"}","browser_bookmarks"));
        reject(()->StudioActionSchema.parse("{\"target\":\"add\",\"bookmark\":1}","browser_bookmarks"));
        reject(()->StudioActionSchema.parse(right,"device_tap",List.of("primary")));
        StudioActionSchema.parse("{}","browser_reload");
        reject(()->StudioActionSchema.parse("{\"url\":\"https://example.org/\"}","browser_reload"));
        StudioActionSchema.parse("{\"target\":\"current\"}","browser_open");
        StudioActionSchema.parse("{\"url\":\"https://www.bilibili.com/\",\"layout\":\"desktop\"}","browser_open");
        reject(()->StudioActionSchema.parse("{\"target\":\"current\",\"layout\":\"desktop\"}","browser_open"));
        reject(()->StudioActionSchema.parse("{\"url\":\"https://example.org/\",\"layout\":\"other\"}","browser_open"));
        reject(()->StudioActionSchema.parse("{\"target\":\"current\",\"url\":\"https://example.org/\"}","browser_open"));
        reject(()->StudioActionSchema.parse("{\"target\":\"switch\"}","browser_tabs"));
        reject(()->StudioActionSchema.parse("{\"target\":\"close\",\"tab\":0}","browser_tabs"));
        reject(()->StudioActionSchema.parse("{\"text\":\"pwd\",\"action\":\"run\"}","terminal_command"));
        System.out.println("PASS browser, Git and terminal registry, caller isolation and malformed actions");
        var web=List.of("web");
        var browserNames=StudioActionSchema.builtIn(true,web).stream().map(AgentDriver.Definition::name).toList();
        check(browserNames.size()==6&&browserNames.containsAll(List.of("device_view","device_key","device_swipe",
            "device_text","device_tap","ask_user")),"interactive tools");
        check(StudioActionSchema.builtIn(false,web).isEmpty()&&!StudioActionSchema.inScope("web_search",true,web)&&
            !StudioActionSchema.inScope("web_fetch",true,web),"no search fallback");
        check(StudioActionSchema.builtIn(false).stream().anyMatch(i->i.name().equals("web_search")),"normal search unaffected");
        String chinese="{\"deviceFrame\":\"abc12345\",\"text\":\"你好 World\"}";
        StudioActionSchema.parse(chinese,"device_text",web);
        var longInput=chinese.replace("你好 World","“やあ” Vulkan ".repeat(20));
        StudioActionSchema.parse(longInput,"device_text",web);
        reject(()->StudioActionSchema.parse(longInput,"device_text",List.of("primary")));
        reject(()->StudioActionSchema.parse(chinese,"device_text",List.of("primary")));
        reject(()->StudioActionSchema.parse(chinese.replace("你好 World","密码"),"device_text",web));
        reject(()->StudioActionSchema.parse("{\"target\":\"primary\"}","device_view",web));
        reject(()->StudioActionSchema.parse("{\"target\":\"web\"}","device_view",List.of("primary")));
        check(!StudioActionSchema.webInput("012345")&&!StudioActionSchema.webInput("javascript:alert(1)"),"web input");
        var slots=List.of(slot(0),slot(1),slot(2));
        var view=StudioActionSchema.builtIn(true,slots).stream().filter(d->d.name().equals("device_view")).findFirst().orElseThrow();
        check(view.inputSchema().contains("app3")&&!view.inputSchema().contains("app4"),"schema");
        check(StudioActionSchema.guide(false,true,slots).contains("app3"),"tool help");
        check(StudioActionSchema.builtIn(false,slots).stream().noneMatch(d->StudioActionSchema.device(d.name())),"no grant");
        StudioActionSchema.parse("{\"target\":\"app3\"}","device_view",slots);
        reject(()->StudioActionSchema.parse("{\"target\":\"app4\"}","device_view",slots));
        reject(()->StudioActionSchema.parse("{\"target\":\"app3\"}","device_view"));
        reject(()->StudioActionSchema.parse("{\"target\":\"secondary\"}","device_view",List.of("primary")));
        reject(()->StudioActionSchema.parse("{\"target\":\"home\",\"deviceFrame\":\"abcd1234\"}","device_key",slots));
        for(var key:List.of("left","right","up","down","forward","line_start","line_end","select","escape","delete_forward","space","zoom_in","zoom_out")){
            var input=StudioActionSchema.parse("{\"target\":\""+key+"\",\"deviceFrame\":\"abcd1234\"}","device_key",slots);
            check(AdbPolicy.command(2,DeviceExecutor.input(input)).startsWith("shell:/system/bin/input -d 2 keyevent "),"typed key");
        }
        reject(()->AdbPolicy.command(0,new DeviceControlBackend.Tap(0,0)));
        reject(()->AdbPolicy.command(1,new DeviceControlBackend.Text("a;b")));
        check(!AdbPolicy.textEditor("inputType=0x81")&&!AdbPolicy.textEditor("inputType=0x0")&&
            AdbPolicy.textEditor("inputType=0x20011")&&!AdbPolicy.textEditor(""),"editor");
        System.out.println("PASS scoped view schema, operation parsing, typed keys, display and editor guards");

        String pkg="com.picoxr.browser",main=pkg+".platform.BrowserActivity",alias="com.google.android.apps.chrome.IntentDispatcher";
        var route=new DeviceTarget.BrowserRoute(main,alias,pkg+".init.PicoLauncherActivity");
        var target=new DeviceTarget(pkg,10065,"synthetic",1,1,"fixture",main,false,"https://example.org/",route);
        var policy=new AdbPolicy(target);
        var url=new DeviceTarget(pkg,10065,"synthetic",1,1,"fixture",main,false,"https://example.org/p?v=1&lang=en#intro",route);
        check(new AdbPolicy(url).launch(3).contains(" -d 'https://example.org/p?v=1&lang=en#intro' -p "),"quoted URL");
        check(!AdbPolicy.publicPage("https://example.org/?v=1&reboot")&&!AdbPolicy.publicPage("https://example.org/?v=1'"),"invalid URL");
        check(AdbPolicy.command(2,new DeviceControlBackend.Text("C++17")).endsWith("text C++17"),"ADB C++");
        reject(()->AdbPolicy.command(2,new DeviceControlBackend.Text("x=$(id)")));
        check(policy.launch(3).contains("--display 3")&&policy.launch(3).endsWith("-p "+pkg),"launch");
        String receipt="Status: ok\nActivity: "+pkg+"/"+alias+"\nComplete\n";
        check(policy.launched(receipt.getBytes(US_ASCII)),"dispatcher");
        check(!policy.launched(("Warning: old task\n"+receipt).getBytes(US_ASCII)),"old task");
        check(!policy.launched(receipt.replace(alias,".FirstRunActivity").getBytes(US_ASCII)),"consent");
        check(!policy.launched(receipt.replace(alias,".OtherActivity").getBytes(US_ASCII)),"unrelated same package");
        String top="TASK 10065:"+pkg+" id=21 userId=0 displayId=3(type=VIRTUAL)\n  ACTIVITY "+pkg+"/.platform.BrowserActivity 5cfe pid=123 userId=0 uid=10065 displayId=3(type=VIRTUAL)\n    mResumed=true mStopped=false mFinished=false\n      mHasWindowFocus=true";
        check(AdbPolicy.Window.parse(top.getBytes(US_ASCII),3,policy).focused,"browser window");
        for(var invalid:List.of(top.replace("uid=10065","uid=10066"),top.replace("BrowserActivity","DialogActivity"),
                top.replace("displayId=3","displayId=0"),top+"\n"+top,top.replace("userId=0","userId=1")))
            check(AdbPolicy.Window.parse(invalid.getBytes(US_ASCII),3,policy)==null,"unsafe window");
        System.out.println("PASS synthetic B3110 launch and window metadata, alias, old task, wrong UID, display, user and activity");

        class Wire implements DeviceControlBackend {
            boolean live=true,released;
            public android.graphics.Bitmap view(){throw new AssertionError("unexpected view");}
            public void send(Input action,android.graphics.Bitmap expected){throw new AssertionError("unexpected input");}
            public boolean alive(){return live;}
            public void close(){live=false;}
            public boolean releaseTask(){return released=true;}
        }
        var w=new Wire();
        var old=new DeviceExecutor(w,slots);
        reject(()->old.execute(Protocol.obj("action","device_view","target","app4")));
        reject(()->old.execute(Protocol.obj("action","device_tap","x",123,"y",400,"deviceFrame","00000000")));
        check(old.release()&&w.released&&w.live&&!old.active(),"release");
        reject(()->old.execute(Protocol.obj("action","device_view")));
        var next=new DeviceExecutor(w,List.of("primary"));
        old.close();
        check(next.active(),"old close cannot disconnect next task");
        reject(()->next.execute(Protocol.obj("action","device_view","target","app3")));
        next.close();
        check(!w.live,"stop");
        System.out.println("PASS simulated task end, stale requests, scope change and stop");
    }
}
