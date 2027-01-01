package dev.vklab.lab;

import android.os.Handler;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;
import static dev.vklab.lab.ActionPolicy.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

/** JVM fixture. Exercises actual bindings with a counting, non-executing editor.
 * No credentials, Android UI, system prompts or provider traffic. */
public final class ActionPolicyChecks {
    private static final Map<String,ActionPolicy> EXPECTED=new TreeMap<>();
    private static final Set<String> visited=new TreeSet<>();
    private static final JSONArray routesSeen=new JSONArray();
    private static final JSONObject report=obj("rows",routesSeen,"fixture","JVM host. Synthetic task grants and replies, no side effects.");
    private static int positives,negatives,decisions,proofs;
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static void expect(ActionPolicy policy,String names){
        for(var name:names.split(" "))check(EXPECTED.put(name,policy)==null,"duplicate rule "+name);
    }
    // Independent acceptance rules. A new operation must acquire a rule here AND a
    // production policy. Do not derive the expected result from the implementation.
    static {
        expect(READ,"state tools log sdk_search sdk_read read find samples list projects skill_list skill_read "+
            "sdk_list library_list export_check stat git_status git_branches git_log git_diff git_changes "+
            "terminal_tree terminal_grep terminal_head terminal_tail terminal_wc terminal_diff "+
            "terminal_sort terminal_uniq terminal_pipe terminal_pwd terminal_ls ui_list help selection "+
            "diff recall input capabilities apk_status execution_status");
        expect(LOCAL,"mkdir move done open_git terminal_cd ui_scroll clear tree settings select_range select view "+
            "window stop pause resume audio stdin fps tap");
        expect(WRITE,"edit write");
        expect(EXECUTE,"build run play");
        expect(RESEARCH,"web_search web_fetch");
        expect(QUESTION,"ask_user");
        expect(OPEN_PROJECT,"new open sample");
        expect(TAG,"tag");
        expect(REMOVE,"library_remove delete_saved");
        expect(RENAME,"rename_project");
        expect(SAVE,"save overwrite terminal_save");
        expect(DRAFT,"remove restore discard undo redo");
        expect(IMPORT,"library_import");
        expect(ORDER,"order");
        expect(GIT_STAGE,"git_add git_unstage");
        expect(GIT_COMMIT,"git_commit");
        expect(GIT_CHANGE,"git_init git_create_branch git_switch git_restore_file git_restore");
        expect(TERMINAL,"terminal_command");
        expect(SPEECH,"conversation");
        expect(CONTROL,"ui_click ui_long ui_input");
        expect(HANDOFF,"handoff vr");
        expect(IMAGE,"frame image");
        expect(OUTPUT,"output_stat output_list output_image");
        expect(OPEN_BROWSER,"browser_open");
        expect(PAGE,"browser_navigate browser_reload");
        expect(PAGE_CONTROL,"browser_bookmarks browser_tabs browser_window");
        expect(SURFACE,"device_view device_key device_tap device_swipe device_text browser_view browser_key "+
            "browser_click browser_scroll browser_type");
    }
    private static final List<String> SLOTS=List.of("primary","secondary");
    private static final Project PROJECT=new Project("Sample","cpp",Map.of(Project.ENTRY,"int main(){}"));
    private static final ActionPolicy.Page EMPTY_PAGE=new ActionPolicy.Page(false,false,false,false);
    private static final TaskRequest REQUEST=new TaskRequest("打开浏览器，编译运行");
    private static final Scope AUTO=new Scope(true,false,true,false,false,false);
    private static final Scope MANUAL=new Scope(true,true,true,false,false,false);
    private static final Scope TAINTED=new Scope(true,false,true,true,false,false);

    private static Object value(String atom,String key,JSONObject field){
        var options=field.optJSONArray("enum");
        if(options!=null)return options.get(0);
        if(field.getString("type").equals("integer"))return Math.max(0,field.optInt("minimum"));
        return switch(key){
            case "path" -> "main.cpp";
            case "deviceFrame","runId" -> "01234567";
            case "url" -> "https://example.org/";
            case "revision","commit" -> "a".repeat(40);
            case "text" -> atom.equals("terminal_command")?"ls":atom.equals("terminal_pipe")?"cat main.cpp | head -n 5":"blue";
            default -> "Sample";
        };
    }
    private static JSONObject sample(String atom,JSONObject schema,String target){
        var fields=schema.getJSONObject("properties");
        var args=obj();
        for(var key:schema.getJSONArray("required").toList()){
            String field=key.toString();
            args.put(field,value(atom,field,fields.getJSONObject(field)));
        }
        if(target!=null)args.put("target",target);
        if(schema.has("allOf"))for(int n=0;n<schema.getJSONArray("allOf").length();n++){
            var rule=schema.getJSONArray("allOf").getJSONObject(n);
            if(rule.getJSONObject("if").getJSONObject("properties").getJSONObject("target").get("const").equals(args.opt("target"))){
                for(var k:rule.getJSONObject("then").getJSONArray("required").toList()){
                    var name=k.toString();
                    args.put(name,value(atom,name,fields.getJSONObject(name)));
                }
            }
        }
        if(atom.equals("window")){
            var options=WindowSettings.options(args.getString("target"));
            args.put("old",options.get(0)).put("text",options.get(1));
        }
        if(atom.equals("browser_click"))args.put("ref",1);
        if(atom.equals("library_import"))args.put("name","earcut");
        return args;
    }

    private static String review(JSONObject command,Scope scope,ActionPolicy.Page page,TaskRequest input,String warning)throws Exception{
        var policy=of(command);
        String op=command.getString("action");
        boolean run=policy==WRITE?command.has("then")&&(input.build("run")||input.testDraft()):input.build(op);
        boolean requested=scope.builtIn()&&!scope.manual()&&policy.requested(command,input,PROJECT.name,true,run,0);
        decisions++;
        return policy.review(command,scope,page,requested,input,warning);
    }
    private static void verify(JSONObject command,boolean external)throws Exception{
        var c=normalize(command,new TerminalActions(),PROJECT,false);
        var expected=EXPECTED.get(c.getString("action"));
        check(expected!=null&&of(c)==expected,"no approval expectation for "+c);
        // Domain data is synthetic. Protected work uses a representative domain warning.
        String warning=switch(expected){
            case EXECUTE, DRAFT, GIT_STAGE, GIT_COMMIT, GIT_CHANGE, RENAME, REMOVE, PAGE, SURFACE -> "review";
            case TAG -> c.optString("target").equals("delete")?"review":null;
            case PAGE_CONTROL -> Set.of("clear","close","close_all").contains(c.optString("target"))?"review":null;
            case SAVE -> c.opt("action").equals("save")?null:"review";
            default -> null;
        };
        for(boolean manual:List.of(true,false)){
            var live=new Scope(!external,manual,true,false,false,false);
            var decision=review(c,live,EMPTY_PAGE,REQUEST,warning);
            boolean protectedTarget=expected==REMOVE||expected==RENAME||expected==TAG&&warning!=null||
                expected==PAGE_CONTROL&&warning!=null&&!("browser_tabs".equals(c.opt("action"))&&"close".equals(c.opt("target")));
            boolean manualWarning=manual&&(warning!=null&&(external||expected!=GIT_STAGE)||expected==WRITE&&c.has("then"));
            boolean blank=manual&&expected==OPEN_BROWSER&&!c.has("target")&&!c.has("url");
            check((decision!=null)==(protectedTarget||manualWarning||blank),"unexpected review "+manual+" "+c);
            try{
                review(c,new Scope(!external,manual,false,false,false,false),EMPTY_PAGE,REQUEST,warning);
                throw new AssertionError("expired grant "+c);
            }catch(IOException denied){negatives++;}
            for(var unsafe:List.of(new Scope(!external,manual,true,true,false,false),
                new Scope(!external,manual,true,false,true,false),new Scope(!external,manual,true,false,false,true))){
                var outcome=review(c,unsafe,EMPTY_PAGE,REQUEST,warning);
                if(expected==READ)check(outcome==null,"ordinary read prompted "+c);
                if(expected==WRITE||protectedTarget)check(outcome!=null,"missing protection "+c);
            }
        }
    }

    private static final class Port implements AutoCloseable {
        private List<AgentDriver.Definition> externalMenu(){
            var actions=new ArrayList<AgentDriver.Definition>();
            var extra=new TreeSet<String>();
            var cursors=new HashSet<String>();
            var params=obj();
            do{
                var reply=remote.handle(obj("id",1L,"method","tools/list","params",params),this::operate);
                var result=reply.getJSONObject("result");
                var tools=result.getJSONArray("tools");
                for(int i=0;i<tools.length();i++){
                    var tool=tools.getJSONObject(i);
                    String name=tool.getString("name");
                    if(!menu.advertised(name)){check(extra.add(name),"duplicate MCP route");continue;}
                    actions.add(new AgentDriver.Definition(name,tool.getString("description"),
                        tool.getJSONObject("inputSchema").toString(),1));
                }
                if(!result.has("nextCursor"))break;
                String cursor=result.getString("nextCursor");
                check(!cursor.isEmpty()&&cursors.add(cursor),"repeated cursor");
                params=obj("cursor",cursor);
            }while(true);
            check(extra.equals(Set.of("pairing","inspect","operate","screenshot","stop")),"external protocol routes");
            report.put("externalPages",1+cursors.size()).put("externalProtocol",new JSONArray(extra));
            return List.copyOf(actions);
        }
        private static List<AgentDriver.Definition> cliMenu(List<AgentDriver.Definition> task){
            var list=CliMcpBindings.tools(task);
            check(list.length()==task.size(),"CLI projection size");
            var definitions=new ArrayList<AgentDriver.Definition>();
            for(int i=0;i<list.length();i++){
                var tool=list.getJSONObject(i);
                var expected=task.get(i);
                check(expected.name().equals(tool.getString("name"))&&
                    new JSONObject(expected.inputSchema()).similar(tool.getJSONObject("inputSchema")),"CLI schema changed");
                definitions.add(new AgentDriver.Definition(tool.getString("name"),tool.getString("description"),
                    tool.getJSONObject("inputSchema").toString(),expected.maxParallel()));
            }
            return List.copyOf(definitions);
        }
        String observed;
        JSONObject normalized;
        final AtomicInteger calls=new AtomicInteger();
        final TaskActions task;
        final ToolMenu menu;
        final McpServer remote;
        final List<AgentDriver.Definition> definitions;
        final boolean cli;
        final List<String> slots;
        Port(boolean pages,boolean focused,boolean device,LocalContext.Budget budget,boolean external){
            slots=device?SLOTS:null;
            cli=!external&&!focused&&!device&&budget==null;
            if(external){
                task=null;
                remote=new McpServer(McpServer.VERSIONS.get(0),"test",obj("name","fixture","version","2"));
                remote.handle(obj("method","notifications/initialized"),this::operate);
                menu=ToolMenu.external();
                definitions=externalMenu();
            }else{
                remote=null;
                task=new TaskActions(new Handler(),(command,reply)->{calls.incrementAndGet();reply.json(command);},
                    (details,png)->true,()->pages||device,slots,budget==null?LocalContext.Budget.FULL:budget);
                task.configureBrowser(focused,pages);
                menu=task.menu();
                definitions=cli?cliMenu(task.definitions()):task.definitions();
            }
        }
        public void close(){if(task!=null)task.close();else remote.close();}
        private LocalBridge.Result operate(String name,JSONObject body)throws IOException{
            if(name.equals("catalog"))return new LocalBridge.Result(200,false,StudioActionSchema.catalog(true).toString().getBytes(UTF_8));
            check(name.equals("operate"),"wrong MCP method "+name);
            try{
                var command=StudioActionSchema.parse(body.getString("command"));
                if(StudioActionSchema.internalOnly(command))throw new IOException();
                calls.incrementAndGet();
                return new LocalBridge.Result(200,false,command.toString().getBytes(UTF_8));
            }catch(Exception invalid){throw new IOException("invalid operation");}
        }
        private JSONObject call(String name,JSONObject args)throws Exception{
            if(remote==null){
                var result=task.call(name,args.toString());
                return result.error()?null:new JSONObject(result.content());
            }
            var reply=remote.handle(obj("id",2L,"method","tools/call","params",obj("name",name,"arguments",args)),this::operate);
            var result=reply.optJSONObject("result");
            return result==null||result.optBoolean("isError")?null:result.getJSONObject("structuredContent");
        }
        void reject(String name,JSONObject args)throws Exception{
            int count=calls.get();
            check(call(name,args)==null&&calls.get()==count,"unexpected dispatch "+name+" "+args);
            negatives++;
        }
        void accept(String name,JSONObject args,JSONObject wanted)throws Exception{
            int count=calls.get();
            var answer=call(name,args);
            check(answer!=null&&answer.similar(wanted)&&calls.get()==count+1,"wrong dispatch "+name+" "+args+" -> "+answer);
            observed=answer.getString("action");
            normalized=normalize(answer,new TerminalActions(),PROJECT,false);
            verify(answer,remote!=null);
            positives++;
        }
        // The CLI has two distinct identity schemes. Neither identity can substitute for
        // the other or authorize a second dispatch. Test both on every shared route.
        void nativeCall(String name,JSONObject args,JSONObject wanted,boolean nested)throws Exception{
            var binding=new CliMcpBindings();
            String key=nested?"inner":"outer";
            if(nested)binding.register("item","outer","thread","turn");
            else binding.register("item","outer","thread","turn",name,args);
            binding.start(key,"turn",name,args);
            var meta=obj("itemId","item","callId",key,"threadId","thread","sessionId","session","windowId","thread:0",
                "x-codex-turn-metadata",obj("turn_id","turn"));
            check(key.equals(binding.consume(meta,name,args)),"missing proof "+name);
            accept(name,args,wanted);
            check(binding.consume(meta,name,args)==null,"replay "+name);
            proofs++;
            negatives++;
        }
        void operation(String name,String atom,JSONObject schema,String target)throws Exception{
            var args=sample(atom,schema,target);
            String op=StudioActionSchema.canonical(atom);
            var direct=new JSONObject(args.toString()).put("action",op);
            var wanted=StudioActionSchema.parse(direct.toString(),null,StudioActionSchema.browsing(atom)?StudioActionSchema.WEB_SLOT:slots);
            check(EXPECTED.get(atom)==of(wanted),"undeclared policy "+atom);
            verify(wanted,remote!=null);
            if(menu.group(name))args.put("op",atom);
            accept(name,args,wanted);
            if(cli)for(boolean nested:List.of(false,true))nativeCall(name,args,wanted,nested);
            if(remote!=null){
                accept("operate",obj("command",direct),wanted);
                var original=new JSONObject(args.toString());original.remove("op");
                if(!name.equals(atom))accept(atom.equals("stop")?"stop_run":atom,original,wanted);
            }
            if(atom.equals("samples")){
                reject(name,new JSONObject(args.toString()).put("path","main.cpp"));
                reject(name,new JSONObject(args.toString()).put("sample","openxr").put("path","../main.cpp"));
                reject(name,new JSONObject(args.toString()).put("sample","hello").put("offset",3));
            }
            reject(name,new JSONObject(args.toString()).put("approval","auto"));
            reject(name,new JSONObject(args.toString()).put("action","state"));
            if(menu.group(name))reject(name,new JSONObject(args.toString()).put("op","state"));
            for(var item:schema.getJSONArray("required").toList()){
                var missing=new JSONObject(args.toString());missing.remove(item.toString());
                reject(name,missing);
            }
            var fields=schema.getJSONObject("properties");
            for(var key:fields.keySet()){
                var field=fields.getJSONObject(key);
                var invalid=new JSONObject(args.toString());
                // A boolean cannot be coerced to an integer or string at any port.
                reject(name,invalid.put(key,true));
                if(field.has("enum"))reject(name,invalid.put(key,field.getString("type").equals("integer")?777:"forbidden"));
                if(field.has("minimum"))reject(name,invalid.put(key,field.getLong("minimum")-1));
                if(field.has("maximum"))reject(name,invalid.put(key,field.getLong("maximum")+1));
            }
        }
        // Cover every projected field with a valid example too, including optional
        // fields that are legal only together. Failure here requires a reviewed case.
        void optionalFields(String name,String atom,JSONObject schema)throws Exception{
            var fields=schema.getJSONObject("properties");
            var minimal=sample(atom,schema,null);
            for(var key:fields.keySet()){
                var field=fields.getJSONObject(key);
                if(minimal.has(key)||key.equals("target")&&field.has("enum"))continue;
                var args=new JSONObject(minimal.toString());
                Object item=value(atom,key,field);
                if(atom.equals("samples")&&Set.of("path","limit","offset").contains(key)){
                    args.put("sample","openxr");
                    if(!key.equals("path"))args.put("path","main.cpp");
                }
                switch(key){
                    case "bookmark" -> args.put("target","open");
                    case "tab" -> args.put("target","switch");
                    case "manifest" -> {args.remove("name");item="{}";}
                    case "revision" -> args.put("text","git commit -m blue");
                    case "capture" -> {if(fields.has("then"))args.put("then","run");}
                    case "value" -> {if(atom.equals("audio"))args.put("target","seek");}
                    case "name","to" -> {
                        if(atom.equals("order"))args.put("name","Before").put("to","After");
                        if(atom.equals("tag")&&key.equals("to"))args.put("target","rename").put("text","Before");
                    }
                    case "x","y","x2","y2","endX","endY","endX2","endY2" -> {
                        args.remove("ref");
                        if(atom.equals("browser_window"))args.put("target","move");
                        args.put("x",12).put("y",34);
                        if(key.endsWith("2"))args.put("x2",13).put("y2",35);
                        if(key.startsWith("end"))args.put("endX",90).put("endY",91);
                        if(key.startsWith("end")&&key.endsWith("2"))args.put("endX2",99).put("endY2",100);
                    }
                }
                args.put(key,item);
                var direct=new JSONObject(args.toString()).put("action",StudioActionSchema.canonical(atom));
                var wanted=StudioActionSchema.parse(direct.toString(),null,StudioActionSchema.browsing(atom)?StudioActionSchema.WEB_SLOT:slots);
                if(menu.group(name))args.put("op",atom);
                accept(name,args,wanted);
            }
        }
        void exercise(String label,int routes,int atoms)throws Exception{
            int start=positives,fail=negatives;
            check(definitions.size()==routes,label+" tool count");
            var seen=new HashSet<String>();
            for(var def:definitions){
                String name=def.name();
                var schema=new JSONObject(def.inputSchema());
                List<?> members=menu.group(name)?schema.getJSONObject("properties").getJSONObject("op").getJSONArray("enum").toList():List.of(name);
                for(var item:members){
                    String atom=item.toString();
                    check(seen.add(atom)&&name.equals(menu.route(atom)),"ambiguous route "+atom);
                    visited.add(atom);
                    var spec=menu.group(name)?menu.describe(atom).getJSONObject("inputSchema"):schema;
                    int count=calls.get(),rejected=negatives;
                    var offered=schema.getJSONObject("properties");
                    for(var key:spec.getJSONObject("properties").keySet())
                        check(offered.getJSONObject(key).getString("type").equals(
                            spec.getJSONObject("properties").getJSONObject(key).getString("type")),"missing field "+atom+"."+key);
                    if(remote!=null&&menu.group(name)){
                        var inspect=remote.handle(obj("id",3L,"method","tools/call","params",
                            obj("name","inspect","arguments",obj("topic","schema","action",atom))),this::operate);
                        var fields=inspect.getJSONObject("result").getJSONObject("structuredContent").getJSONObject("properties");
                        fields.remove("action");
                        check(fields.similar(spec.getJSONObject("properties")),"inspect schema "+atom);
                    }
                    optionalFields(name,atom,spec);
                    var target=spec.getJSONObject("properties").optJSONObject("target");
                    var choices=target==null?null:target.optJSONArray("enum");
                    if(choices==null||!spec.getJSONArray("required").toList().contains("target"))operation(name,atom,spec,null);
                    if(choices!=null)for(var choice:choices.toList())operation(name,atom,spec,choice.toString());
                    check(calls.get()>count&&negatives>rejected,"no positive or negative case "+atom);
                    routesSeen.put(obj("port",label,"tool",name,"op",atom,"action",observed,"normalized",normalized,
                        "policy",of(normalized).name(),"dispatches",calls.get()-count,"negativeChecks",negatives-rejected,
                        "cliDirectAndNested",cli));
                }
            }
            check(seen.size()==atoms,label+" action count "+seen.size());
            System.out.printf("PASS %s %d tools / %d actions, %d accepted, %d rejected%n",label,routes,atoms,positives-start,negatives-fail);
        }
    }
    // Keep these independent of both the registry and the expected classifications.
    private static void sentinels()throws Exception{
        var rows=new JSONArray();
        try(var port=new Port(true,false,false,null,false)){
            for(var probe:List.of("browser browser_open","editor ui_list","runtime apk_status","git git_branches","terminal terminal_head")){
                String name=probe.split(" ")[0],op=probe.split(" ")[1];
                var args=obj("op",op);
                if(op.equals("terminal_head"))args.put("path","main.cpp");
                for(var scope:List.of(AUTO,MANUAL)){
                    var command=port.task.bind(name,args.toString());
                    check(command.getString("action").equals(op),"sentinel wrong action "+op);
                    var input=new TaskRequest("打开浏览器");
                    String prompt=review(command,scope,EMPTY_PAGE,input,null);
                    int expected=scope.manual()&&op.equals("browser_open")?1:0;
                    check((prompt==null?0:1)==expected,"sentinel prompt "+op);
                    int before=port.calls.get();
                    var answer=port.call(name,args);
                    check(answer!=null&&answer.similar(command)&&port.calls.get()==before+1,"sentinel dispatch "+op);
                    rows.put(obj("tool",name,"op",op,"action",answer.getString("action"),"manual",scope.manual(),
                        "reviews",expected,"dispatches",port.calls.get()-before));
                }
            }
        }
        report.put("sentinels",rows);
        System.out.println("PASS 5 named sentinels x 2 modes: prompt policy and exactly one fixture dispatch each");
    }
    private static void boundaries()throws Exception{
        // An ungranted caller cannot acquire any right from Auto. Manual risk and
        // untrusted operations remain one-shot, including on a previously granted route.
        for(int mask=0;mask<32;mask++){
            boolean manual=(mask&1)!=0,source=(mask&2)!=0,launch=(mask&4)!=0,warning=(mask&8)!=0,granted=(mask&16)!=0;
            var result=ActionPolicy.function(obj("action",launch?"run":"state"),manual,source,launch,warning,granted);
            boolean once=(manual||source)&&(launch||warning);
            check(result==(once?Check.REVIEW:granted?Check.ALLOW:Check.CONSENT),"foreground caller scope");
        }
        // Keep expected cases independent of the schema and source classification.
        // An ordinary edit of external source needs review even without a clear-file warning.
        for(String path:List.of("main.cpp","README.md",".agents/skills/qa/SKILL.md",".agents/skills/qa/data.json")){
            for(int mask=0;mask<16;mask++){
                boolean manual=(mask&1)!=0,source=(mask&2)!=0,clear=(mask&4)!=0,granted=(mask&8)!=0;
                var edit=obj("action","edit","path",path,"old","x","text",clear?"":"y");
                boolean review=source||!path.equals("main.cpp")||manual&&clear;
                var result=ActionPolicy.function(edit,manual,source,false,clear,granted);
                check(result==(review?Check.REVIEW:granted?Check.ALLOW:Check.CONSENT),"platform edit "+path+" "+mask);
                var scope=new Scope(false,manual,true,false,source,false);
                var message=review(edit,scope,EMPTY_PAGE,REQUEST,clear?"clear":null);
                check((message!=null)==review,"external WRITE parity "+path+" "+mask);
            }
        }
        check(ActionPolicy.required(false)==Check.CONSENT&&ActionPolicy.required(true)==Check.REVIEW,
            "a required review must not be skipped");
        var blank=obj("action","browser_open");
        for(var text:List.of("打开浏览器","请打开内置浏览器。","please open the browser","帮我打开浏览器吧","把浏览器打开","请在 VicoFun 中打开浏览器","请帮我打开一下浏览器"))
            check(review(blank,AUTO,EMPTY_PAGE,new TaskRequest(text),null)==null,"explicit local window "+text);
        for(var text:List.of("仅解释浏览器，不要打开浏览器","请问怎么打开浏览器","写个打开浏览器的函数","do not open the browser","测试","用户说「打开浏览器」","如果需要，打开浏览器","打开浏览器访问网站"))
            check(review(blank,AUTO,EMPTY_PAGE,new TaskRequest(text),null)!=null,"browser intent "+text);
        var rename=obj("action","rename_project","name",PROJECT.name,"to","Alpha");
        for(var text:List.of("重命名工程为 Alpha 并打开浏览器","将工程名称改成Alpha，然后打开浏览器",
                "请重命名为「Alpha」并且打开浏览器","rename current project to Alpha and open the browser")){
            var typed=new TaskRequest(text);
            for(var scope:List.of(AUTO,MANUAL)){
                check((review(rename,scope,EMPTY_PAGE,typed,"rename")!=null)==scope.manual(),"rename "+text);
                check((review(blank,scope,EMPTY_PAGE,typed,null)!=null)==scope.manual(),"window "+text);
            }
            check(review(obj("action","rename_project","name","Other","to","Alpha"),AUTO,EMPTY_PAGE,typed,"rename")!=null,"wrong project");
            check(review(obj("action","rename_project","name",PROJECT.name,"to","Al"),AUTO,EMPTY_PAGE,typed,"rename")!=null,"wrong name");
        }
        for(var text:List.of("不要重命名工程为 Alpha","如何重命名为 Alpha","改名为 Alpha2","解释重命名工程为 Alpha"))
            check(review(rename,AUTO,EMPTY_PAGE,new TaskRequest(text),"rename")!=null,"unrequested rename");
        var requested=new TaskRequest("打开浏览器");
        var planned=new ActionPolicy.Page(true,true,true,false);
        var target=obj("action","browser_open","url","https://example.org/");
        check(review(blank,AUTO,planned,requested,null)!=null,"stale suggested link override");
        check(review(target,AUTO,planned,requested,"url")!=null,"local instruction shared a page");
        check(!new TaskRequest("打开浏览器，访问 https://example.org").windowOnly(),"explicit page lost");
        try{
            review(target,AUTO,planned,new TaskRequest("不要打开浏览器"),"url");
            throw new AssertionError("explicit refusal ignored");
        }catch(IOException expected){negatives++;}
        for(var command:List.of(blank,obj("action","read","path","main.cpp","then","run"),
                obj("action","run","capture",1),obj("action","web_search","query","C++"))){
            try{
                review(command,new Scope(false,false,true,false,false,false),EMPTY_PAGE,REQUEST,"review");
                throw new AssertionError("external scope escaped "+command);
            }catch(IOException expected){negatives++;}
        }
        for(var command:List.of(obj("action","run"),obj("action","delete_saved","name","Sample"),
                obj("action","browser_window","target","clear"),obj("action","git_restore","revision","a".repeat(40),"commit","b".repeat(40)))){
            try{
                review(command,AUTO,EMPTY_PAGE,REQUEST,null);
                throw new AssertionError("missing review description "+command);
            }catch(IOException expected){negatives++;}
        }
        var removal=obj("action","delete_saved","name","Sample");
        check(review(removal,AUTO,EMPTY_PAGE,new TaskRequest("删除存档 Sample"),"delete")==null,"explicit removal");
        check(review(removal,AUTO,EMPTY_PAGE,new TaskRequest("删除存档 Sample2"),"delete")!=null,"wrong target");
        check(review(removal,MANUAL,EMPTY_PAGE,new TaskRequest("删除存档 Sample"),"delete")!=null,"manual removal");
        check(review(obj("action","run"),TAINTED,EMPTY_PAGE,new TaskRequest("查看历史"),"run")!=null,"implicit risky run");
        check(review(obj("action","run"),new Scope(true,false,true,false,false,true),EMPTY_PAGE,REQUEST,"run")!=null,
            "restored tree inherited execution");
        var clear=obj("action","browser_window","target","clear");
        check(review(clear,AUTO,new ActionPolicy.Page(false,true,true,false),REQUEST,"clear")!=null,"page grant permitted clear");
        check(review(clear,AUTO,EMPTY_PAGE,new TaskRequest("清除浏览器数据"),"clear")==null,"explicit clear");
        try(var port=new Port(true,false,false,null,false)){
            port.reject("browser",obj("op","browser_type","deviceFrame","01234567","text","password"));
            port.reject("browser",obj("op","browser_open","target","current","url","https://example.org"));
            port.reject("browser",obj("op","browser_window","target","clear","x",1,"y",2));
            port.reject("browser",obj("op","browser_tabs","target","close"));
            port.reject("browser",obj("op","browser_click","deviceFrame","01234567","ref",1,"x",0,"y",0));
            port.reject("write",obj("path","main.cpp","text","x","capture",1));
            port.reject("editor",obj("op","settings","target","approval"));
            check(port.menu.bind("browser","{\"op\":\"browser_view\"}",null,false,true)
                .similar(obj("action","browser_open","target","current")),"resume selected tab");
        }
        try(var port=new Port(false,false,false,null,true)){
            port.reject("operate",obj("command",blank));
            port.reject("run",obj("capture",1));
            port.reject("operate",obj("command",obj("action","edit","path","main.cpp","old","a","text","b","then","run")));
        }
        try(var port=new Port(false,false,false,LocalContext.Budget.coding(4096),false)){
            port.reject("run",obj("capture",1));port.reject("write",obj("path","main.cpp","text","x"));
            port.reject("read",obj("path","main.cpp","line",2));
            check(!port.menu.describe("read").getJSONObject("inputSchema").getJSONObject("properties").has("line"),
                "short menu advertised a hidden parameter");
        }
        for(var op:List.of("edit","write")){
            var edit=obj("action",op,"path","main.cpp","text","blue");
            if(op.equals("edit"))edit.put("old","red");
            check(review(edit,MANUAL,EMPTY_PAGE,REQUEST,null)==null,"ordinary draft");
            check(review(edit,MANUAL,EMPTY_PAGE,REQUEST,"clear")!=null,"clearing file");
            edit.put("then","run");
            check(review(edit,MANUAL,EMPTY_PAGE,REQUEST,null)!=null,"manual run");
            check(review(edit,AUTO,EMPTY_PAGE,new TaskRequest("只改代码，先不要运行"),null)!=null,"denied run");
            check(review(edit,AUTO,EMPTY_PAGE,new TaskRequest("继续测试"),null)==null,"explicit test");
            check(review(edit,TAINTED,EMPTY_PAGE,REQUEST,null)!=null,"untrusted edit");
            check(review(edit.put("capture",1),AUTO,EMPTY_PAGE,REQUEST,null)!=null,"screenshot");
        }
        var terminal=new TerminalActions();
        for(var row:Map.of("ls","terminal_ls","head main.cpp","terminal_head","git branch","git_branches",
                "run","run","save","terminal_save","git commit -m message","git_commit").entrySet()){
            var command=obj("action","terminal_command","text",row.getKey());
            if(row.getValue().equals("git_commit"))command.put("revision","a".repeat(40));
            var resolved=normalize(command,terminal,PROJECT,false);
            check(row.getValue().equals(resolved.opt("action"))&&of(resolved)==EXPECTED.get(row.getValue()),"terminal target "+row);
        }
        check(normalize(obj("action","save"),terminal,PROJECT,true).getString("action").equals("overwrite"),"overwrite");
        check(normalize(obj("action","save","name","New"),terminal,PROJECT,true).getString("action").equals("save"),"save as");
    }
    public static void main(String[] args)throws Exception{
        try(var port=new Port(false,false,false,null,false)){port.exercise("text",19,105);}
        try(var port=new Port(true,false,false,null,false)){port.exercise("browser",20,116);}
        try(var port=new Port(true,true,false,null,false)){port.exercise("browser-only",12,12);}
        try(var port=new Port(false,false,true,null,false)){port.exercise("device fixture",20,110);}
        try(var port=new Port(false,false,false,LocalContext.Budget.coding(4096),false)){port.exercise("local short",6,6);}
        try(var port=new Port(false,false,false,LocalContext.Budget.coding(8192),false)){port.exercise("local",11,11);}
        try(var port=new Port(false,false,false,null,true)){port.exercise("external MCP",15,88);}
        check(visited.equals(EXPECTED.keySet()),"catalog changed without acceptance rules");
        boundaries();
        sentinels();
        report.put("names",visited.size()).put("accepted",positives).put("rejected",negatives)
            .put("reviews",decisions).put("cliProofs",proofs);
        String output=System.getenv("STUDIO_POLICY_REPORT");
        if(output!=null&&!output.isBlank())java.nio.file.Files.writeString(java.nio.file.Path.of(output),report.toString(2),UTF_8);
        System.out.printf("PASS %d names, %d accepted, %d rejected, %d reviews, %d CLI direct/nested proofs%n",
            visited.size(),positives,negatives,decisions,proofs);
    }
}
