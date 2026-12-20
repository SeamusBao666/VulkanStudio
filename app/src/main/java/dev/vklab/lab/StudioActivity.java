package dev.vklab.lab;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.*;
import android.os.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import android.window.OnBackInvokedDispatcher;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;
import static dev.vklab.lab.Protocol.*;
import static dev.vklab.lab.StudioUi.*;

public final class StudioActivity extends Activity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private StudioUi ui;
    private DeviceRunner deviceRunner;
    private String approved="";
    private String pendingImage;
    private Project imageTarget;
    private Assistant assistant;
    private boolean foreground,dirty,changing;
    private final Map<String,Integer> positions=new HashMap<>(),scroll=new HashMap<>();
    private String tab=Project.ENTRY;
    private Project project,exporting;
    private String exportText;
    private JSONObject loggedResult;
    private String loggedProject="";
    private String standardInput="";
    private Examples examples;
    private JSONObject recent;
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false);
        ui=new StudioUi(this);
        setContentView(ui.root);
        deviceRunner=new DeviceRunner(this,ui);
        examples=new Examples(this,ui);
        assistant=new Assistant(this,ui,main);
        ui.editor.edited=()->{
            if(changing)return;
            stop();recent=null;
            dirty=true;
            ui.labelProject(project,true);
            ui.report("已修改 · "+tab,"运行时重新编译整个工程",LILAC);
            main.removeCallbacks(autosave);main.postDelayed(autosave,900);
        };
        Project draft=Project.load(this,"work.json");
        load(draft==null?Project.sample(this,"ondevice/cube","纹理立方体"):draft);
        if(draft!=null){
            Project saved=Project.load(this,draft.key());
            dirty=saved==null||!saved.id().equals(draft.id());
            ui.labelProject(project,dirty);
        }
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT,()->{
            if(ui.full)full(false);
            else if(ui.consolePage)ui.setConsolePage(false);
            else if(ui.graphics&&ui.collapsed)toggleViewport();
            else moveTaskToBack(true);
        });
        onExternalIntent(getIntent());
    }
    Project current(){
        project.files.put(tab,ui.editor.getText().toString());
        return project;
    }
    void hint(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    private final Runnable autosave=this::persist;
    private void persist(){
        main.removeCallbacks(autosave);
        store(current(),"work.json");
    }
    private boolean store(Project p,String key){
        try{p.store(this,key);return true;}
        catch(IOException e){hint(e.getMessage());return false;}
    }
    private boolean backup(){
        main.removeCallbacks(autosave);
        return store(current(),"before.json");
    }
    private void load(Project p){
        stop();deviceRunner.reset();approved="";dirty=false;recent=null;
        clearLog();
        hideKeyboard();
        ui.collapsed=false;
        project=p;
        standardInput="";
        examples.restore(p);
        positions.clear();scroll.clear();
        ui.showProject(p);
        showFile(Project.ENTRY);
        if(p.onDevice()){
            ui.report("本机编译",p.graphics()?"点运行启动 Vulkan":"点运行执行 main()",MINT);
            ui.device.setText("待编译");
            if(!p.graphics())ui.note("点「运行」执行 main()，可先点「输入」准备 stdin。",MUTED);
        }else{
            ui.device.setText("待迁移");
            ui.report("旧版源码","可查看、保存、导出或交给 AI 迁移",LILAC);
        }
    }
    void open(Project p){
        if(!backup())return;
        load(p);
        persist();
    }
    private void showFile(String name){
        changing=true;tab=name;
        ui.editor.setText(project.files.get(name));
        ui.editor.setSelection(Math.min(positions.getOrDefault(name,0),ui.editor.length()));
        ui.editor.scrollTo(0,scroll.getOrDefault(name,0));
        ui.highlight(project,name,dirty);
        changing=false;
    }
    void select(String name){
        if(!project.files.containsKey(name))return;
        if(project.onDevice()&&Project.imageFile(name)){picture(name);return;}
        if(tab.equals(name)){
            if(ui.consolePage)ui.setConsolePage(false);
            return;
        }
        current();
        positions.put(tab,Math.max(0,ui.editor.getSelectionStart()));
        scroll.put(tab,ui.editor.getScrollY());
        showFile(name);
    }
    void save(){
        Project p=current();
        if(!store(p,p.key()))return;
        dirty=false;
        ui.labelProject(p,false);
        persist();hint("已保存 · "+p.name);
    }
    void menu(String title,List<String> items,Consumer<Integer> action){
        new AlertDialog.Builder(this).setTitle(title).setItems(items.toArray(new String[0]),(d,i)->action.accept(i)).show();
    }
    private void ask(String title,String initial,Consumer<String> reply){
        EditText input=new EditText(this);
        input.setText(initial);input.selectAll();input.setSingleLine();
        new AlertDialog.Builder(this).setTitle(title).setView(input).setNegativeButton("取消",null)
            .setPositiveButton("确定",(d,i)->reply.accept(input.getText().toString().trim())).show();
    }
    void named(String stem){
        ask(stem==null?"另存为":"新建工程",stem==null?project.name+" 副本":"我的工程",name->{
            Project base=stem==null?current():Project.sample(this,stem,"Hello");
            Project p=new Project(name,base.mode,base.files);
            try{p.check();}catch(IOException e){hint(e.getMessage());return;}
            if(getFileStreamPath(p.key()).exists()){hint("已有同名工程");return;}
            if(backup()){load(p);save();}
        });
    }
    void projects(){
        hideKeyboard();
        new ProjectPanel(this,ui).show();
    }
    void newProject(){
        named("ondevice/hello");
    }
    void restoreWorkspace(){
        Project previous=Project.load(this,"before.json");
        if(previous==null)hint("尚无历史工作区");else open(previous);
    }
    void samples(){hideKeyboard();examples.show();}
    void openConsole(){
        if(ui.consolePage)return;
        hideKeyboard();
        ui.setConsolePage(true);
    }
    void toggleViewport(){
        hideKeyboard();
        ui.setCollapsed(!ui.collapsed);
    }
    void showCode(){
        if(ui.consolePage){ui.setConsolePage(false);return;}
        if(ui.ime){hideKeyboard();return;}
        ui.editor.requestFocus();
        WindowInsetsController controller=getWindow().getInsetsController();
        if(controller!=null)controller.show(WindowInsets.Type.ime());
    }
    private static native String capabilitiesJson();
    void capabilities(){
        new Thread(()->{
            String message;
            try{
                System.loadLibrary("studio");
                JSONObject r=decode(capabilitiesJson());
                message=r.optString("report",r.optString("error","无法读取设备"));
            }catch(RuntimeException|LinkageError e){message=e.toString();}
            String report=message;
            main.post(()->{
                if(!foreground||isDestroyed())return;
                new AlertDialog.Builder(this).setTitle("Vulkan 兼容性").setMessage(report)
                    .setPositiveButton("关闭",null).setNeutralButton("复制",(d,i)->assistant.copy(report,false)).show();
            });
        },"Vulkan-capabilities").start();
    }
    void example(String stem,String title,String anchor){
        if(!backup())return;
        load(Project.sample(this,stem,title));
        if(stem.equals("ondevice/fullscreen"))select(Project.FRAG);
        if(stem.equals("ondevice/input")){standardInput="15 27\n";ui.stdin.setText("输入 •");}
        persist();
        if(!anchor.isBlank())focus(anchor);
    }
    void focus(String anchor){
        if(anchor.isBlank())return;
        select(Project.ENTRY);
        int index=ui.editor.getText().toString().indexOf(anchor);
        if(index<0){hint("当前工程没有这段代码，可重新打开三角形示例");return;}
        ui.editor.reveal(index);
    }
    void input(){
        EditText text=new EditText(this);
        text.setGravity(Gravity.START|Gravity.TOP);
        text.setMinLines(3);text.setMaxLines(7);
        text.setTypeface(Typeface.MONOSPACE);
        text.setHint("例如 15 27，可分多行");
        text.setText(standardInput);
        text.setSelection(text.length());
        LinearLayout holder=ui.box(true,PANEL);ui.pad(holder,22,6,22,0);holder.addView(text);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("标准输入 · stdin")
            .setMessage("每次运行从第一行读取，读完返回 EOF。仅本次工作区有效，最多 16 KiB。")
            .setView(holder)
            .setNegativeButton("取消",null).setNeutralButton("应用",null).setPositiveButton("运行",null).create();
        dialog.setOnShowListener(ignore->{
            for(int id:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL}){
                dialog.getButton(id).setOnClickListener(v->{
                    String value=text.getText().toString();
                    if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16384){text.setError("输入超过 16 KiB");return;}
                    standardInput=value;ui.stdin.setText(value.isEmpty()?"输入":"输入 •");
                    dialog.dismiss();
                    if(id==AlertDialog.BUTTON_POSITIVE)runCurrent();
                });
            }
        });
        dialog.show();
    }
    void files(){
        var list=new ArrayList<>(project.files.keySet());
        if(project.onDevice())list.add("＋ 新建源文件");
        if(project.onDevice())list.add("＋ 导入纹理图片");
        menu("工程文件 · 长按标签可管理",list,i->{
            if(i==project.files.size())newFile();
            else if(i>project.files.size())pickImage(null);
            else select(list.get(i));
        });
    }
    void newFile(){rename(null);}
    private void rename(String orig){
        ask(orig==null?(project.onDevice()?"新建源文件、头文件或着色器":"添加 .cpp 或头文件"):"重命名",orig==null?"module.cpp":orig,name->{
            if(project.onDevice()){
                if(!Project.deviceFileName(name)||Project.imageFile(name)!=(orig!=null&&Project.imageFile(orig))){
                    hint("请输入有效的英文文件名和对应后缀");return;
                }
            }else if(!Project.validFile(name)){hint("使用英文文件名，以 .cpp 或 .hpp 等结尾");return;}
            if(project.files.containsKey(name)){hint("文件已存在");return;}
            Project next=current().copy();
            String text=orig==null?"":next.files.remove(orig);
            next.files.put(name,text);
            modify(next,Project.imageFile(name)?tab:name);
        });
    }
    void fileOptions(String name){
        if(!project.onDevice()||name.equals(Project.ENTRY)||!Project.deviceFileName(name)){
            hint("此文件由工程入口保留");return;
        }
        menu(name,List.of("重命名","删除…"),i->{
            if(i==0)rename(name);
            else new AlertDialog.Builder(this).setTitle("删除 "+name+"？").setNegativeButton("取消",null)
                .setPositiveButton("删除",(d,k)->{
                    Project next=current().copy();
                    next.files.remove(name);
                    modify(next,Project.ENTRY);
                }).show();
        });
    }
    private void modify(Project p,String name){
        try{p.check();}catch(IOException e){hint(e.getMessage());return;}
        stop();deviceRunner.reset();approved="";recent=null;project=p;dirty=true;
        clearLog();ui.showProject(p);showFile(name);persist();
        ui.report("已修改 · "+p.files.size()+" 个文件","更新相关的 #include 后重新编译",LILAC);
    }
    void options(){
        menu("Vulkan Studio · 0.6.0",List.of("查看本次诊断","Vulkan 兼容性","工程文件","查找与替换","载入纹理立方体"),i->{
            switch(i){
                case 0 -> inspect();
                case 1 -> capabilities();
                case 2 -> files();
                case 3 -> findText();
                case 4 -> example("ondevice/cube","纹理立方体","");
            }
        });
    }
    void stopButton(){stop();}
    void ai(){hideKeyboard();assistant.show(false);}
    void inspect(){
        JSONObject d=diagnostic(recent);
        if(d==null){hint("本次没有错误诊断");return;}
        String f=d.optString("file",Project.ENTRY);
        String msg=recent.optString("compilerStderr",recent.optString("stderr",""));
        if(msg.isEmpty())msg=d.optString("message","");
        new AlertDialog.Builder(this).setTitle("诊断 · "+f).setMessage(msg)
            .setPositiveButton("定位",(dialog,i)->{select(f);ui.editor.jump(d.optInt("line",1),d.optInt("column",1));})
            .setNeutralButton("AI 排错",(dialog,i)->repair()).show();
    }

    void clearLog(){
        loggedProject="";loggedResult=null;ui.consoleClear();
    }
    boolean hasLog(){return loggedResult!=null||ui.console.length()>0&&!loggedProject.isEmpty()||ui.hasError();}
    String debugText(){
        if(!hasLog())return "";
        return DebugLog.format(current(),"Clang · LLD · shaderc",loggedProject,loggedResult,ui.console.getText().toString());
    }
    void repair(){hideKeyboard();assistant.show(true);}
    void share(Project snapshot,boolean activeProject){
        hideKeyboard();
        LinearLayout panel=ui.box(true,PANEL);
        ui.pad(panel,18,12,18,16);
        AlertDialog dialog=new AlertDialog.Builder(this).setView(panel).create();
        shareRow(panel,dialog,snapshot,false);
        if(activeProject&&hasLog())shareRow(panel,dialog,snapshot,true);
        dialog.show();
        dialog.getWindow().setBackgroundDrawable(ui.round(PANEL,18));
        dialog.getWindow().setLayout(Math.min(ui.dp(420),ui.root.getWidth()-ui.dp(32)),ui.wrap);
    }
    private void shareRow(LinearLayout panel,AlertDialog dialog,Project snapshot,boolean log){
        String title=log?"调试日志":snapshot.name;
        String note=log?"包含本次诊断和控制台输入输出":"分享 .vkstudio 文件，或保存完整工程";
        TextView heading=ui.label(title,17,INK,true);
        ui.pad(heading,0,log?12:0,0,0);
        panel.addView(heading,ui.params(ui.match,log?46:34));
        panel.addView(ui.label(note,12.5f,MUTED,false),ui.params(ui.match,25));
        LinearLayout actions=ui.box(false,PANEL);
        ui.pad(actions,0,6,0,2);
        TextView send=ui.action(log?"分享日志":"分享工程",MINT,"share",v->{dialog.dismiss();sendFile(snapshot,log);});
        send.setBackground(ui.touch(0xff203c40,10));
        actions.addView(send,ui.weight(true,1));
        actions.addView(new Space(this),ui.params(10,ui.match));
        TextView save=ui.action(log?"保存 TXT":"保存 ZIP",LILAC,"save",v->{dialog.dismiss();saveFile(snapshot,log);});
        save.setBackground(ui.touch(0xff253047,10));
        actions.addView(save,ui.weight(true,1));
        panel.addView(actions,ui.params(ui.match,53));
        if(!log)panel.addView(ui.action("保存 .vkstudio 到本机",LILAC,"",v->{
            dialog.dismiss();
            try{snapshot.check();}catch(IOException e){hint(e.getMessage());return;}
            exporting=snapshot;
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,snapshot.name+".vkstudio"),4);
        }),ui.params(ui.match,43));
    }
    private void sendFile(Project p,boolean log){
        String report=log?debugText():null;
        new Thread(()->{
            try{
                String text=log?report:p.check().shareData().toString();
                String name=p.name+(log?"-log.txt":".vkstudio");
                Uri uri=ShareProvider.create(this,name,text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                main.post(()->{
                    if(!foreground||isDestroyed())return;
                    Intent send=new Intent(Intent.ACTION_SEND).setType(log?"text/plain":"application/octet-stream")
                        .putExtra(Intent.EXTRA_STREAM,uri).putExtra(Intent.EXTRA_TITLE,name)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    send.setClipData(ClipData.newRawUri(name,uri));
                    try{startActivity(Intent.createChooser(send,log?"分享日志":"分享工程"));}
                    catch(ActivityNotFoundException e){hint("未找到可接收文件的应用");}
                });
            }catch(Exception e){main.post(()->hint("无法分享 · "+e.getMessage()));}
        },"Share").start();
    }
    private void saveFile(Project p,boolean log){
        if(!log)try{p.check();}catch(IOException e){hint(e.getMessage());return;}
        exporting=p;exportText=log?debugText():null;
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(log?"text/plain":"application/zip").putExtra(Intent.EXTRA_TITLE,p.name+(log?"-log.txt":".zip")),2);
    }
    void pick(){
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
            .addCategory(Intent.CATEGORY_OPENABLE),1);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK||data==null||data.getData()==null){
            if(request==3)imageTarget=null;
            if(request==2||request==4){exporting=null;exportText=null;}return;
        }
        Uri uri=data.getData();
        if(request==1)read(uri,null);
        if(request==3&&imageTarget==project)readImage(uri);
        if((request==2||request==4)&&exporting!=null&&"content".equals(uri.getScheme())){
            Project p=exporting;String text=exportText;exporting=null;exportText=null;
            new Thread(()->{
                try{
                    byte[] b=request==4?p.shareData().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8):text==null?p.archive():text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    try(OutputStream stream=getContentResolver().openOutputStream(uri,"wt")){stream.write(b);}
                    main.post(()->hint("已保存 · "+p.name+(request==4?".vkstudio":text==null?".zip":"-log.txt")));
                }catch(Exception e){main.post(()->hint("无法保存 · "+e.getMessage()));}
            },"Export").start();
        }
    }
    @Override public void onNewIntent(Intent i){super.onNewIntent(i);onExternalIntent(i);}
    private void onExternalIntent(Intent i){
        if(i==null)return;
        try{
            if(Intent.ACTION_SEND.equals(i.getAction())){
                Uri stream=i.getParcelableExtra(Intent.EXTRA_STREAM,Uri.class);
                read(stream,i.getStringExtra(Intent.EXTRA_TEXT));
            }else if(Intent.ACTION_VIEW.equals(i.getAction()))read(i.getData(),null);
        }catch(RuntimeException e){hint("无法读取分享内容");}
    }
    void pasteProject(String text){
        if(text==null||text.isBlank()){hint("请先复制 AI 返回的工程文本");return;}
        String start=text.stripLeading();
        if(!start.startsWith("{")&&!start.startsWith("```")&&!text.contains("#include")&&!text.contains("main(")){
            hint("请只复制工程 JSON 或 C++ 代码");return;
        }
        read(null,text);
    }
    private void read(Uri uri,String text){
        if(uri==null&&text==null||uri!=null&&!"content".equals(uri.getScheme())){hint("需要授权的文件或文本");return;}
        new Thread(()->{
            try{
                byte[] data;
                if(uri==null)data=text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                else try(InputStream in=getContentResolver().openInputStream(uri)){data=in.readNBytes(Project.ARCHIVE_LIMIT+1);}
                Project p=Project.read(data);
                main.post(()->{
                    if(isDestroyed()||isFinishing())return;
                    String s=p.source();
                    new AlertDialog.Builder(this).setTitle("导入 · "+p.name)
                        .setMessage(p.files.size()+" 个文件，载入后请自行检查代码。\n"+(p.onDevice()?String.join(" · ",p.files.keySet())+"\n":"")+"\n"+s.substring(0,Math.min(1200,s.length())))
                        .setPositiveButton("仅载入",(d,i)->open(p)).setNegativeButton("取消",null).show();
                });
            }catch(Exception e){main.post(()->hint("导入失败 · "+e.getMessage()));}
        },"Import").start();
    }
    void applyCodex(Project p){
        if(!foreground||!backup())return;
        load(p);
        dirty=true;
        ui.labelProject(p,true);
        persist();
    }
    void pending(String title){
        ui.report("等待智能体 · "+title,"本机不会自行生成代码。请保持工作区在前台",MINT);
    }
    JSONObject report(){return recent==null?status():recent;}
    boolean foreground(){return foreground;}
    void full(boolean on){
        hideKeyboard();
        ui.full=on;
        ui.layout();
        WindowInsetsController c=getWindow().getInsetsController();
        if(c!=null){
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if(on)c.hide(WindowInsets.Type.systemBars());else c.show(WindowInsets.Type.systemBars());
        }
        ui.root.requestApplyInsets();
    }

    @Override protected void onResume(){
        super.onResume();
        foreground=true;
    }
    @Override protected void onPause(){
        foreground=false;approved="";deviceRunner.stop();
        assistant.onPause();
        persist();
        super.onPause();
    }
    @Override protected void onDestroy(){
        deviceRunner.reset();assistant.destroy();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
    @Override public void onConfigurationChanged(Configuration c){
        super.onConfigurationChanged(c);
        ui.layout();
        ui.root.requestApplyInsets();
    }
    private void hideKeyboard(){
        WindowInsetsController c=getWindow().getInsetsController();
        if(c!=null)c.hide(WindowInsets.Type.ime());
        ui.main.requestFocus();
    }
    boolean deviceActive(){return deviceRunner.active();}
    private void runDevice(){
        if(!foreground)return;
        if(assistant.busy()||new ChatGptAuth(this).signedIn()){
            hint("为保护授权信息，请先结束 AI 会话并退出内置 ChatGPT 账号");
            return;
        }
        Project snapshot=current().copy();
        try{snapshot.check();}catch(IOException e){hint(e.getMessage());return;}
        String revision=snapshot.id();
        if(!revision.equals(approved)){
            new AlertDialog.Builder(this).setTitle(snapshot.graphics()?"运行原生 Vulkan 工程？":"编译原生 C++ 工程？")
                .setMessage(snapshot.name+" · "+snapshot.files.size()+" 个文件\n\n"+
                    (snapshot.graphics()?"图形程序在独立进程运行，拥有本应用的文件和网络权限，能读取或修改工程。":
                    "程序将在隔离进程运行。编译器有权读取应用文件。")+
                    "只运行你已检查并信任的代码。\n\n改动代码或切到后台后需重新确认。")
                .setPositiveButton("信任并运行",(d,i)->{
                    if(!foreground||!revision.equals(current().id()))return;
                    approved=revision;runDevice();
                }).setNegativeButton("取消",null).show();
            return;
        }
        stop();clearLog();recent=null;
        loggedProject=revision;
        persist();
        deviceRunner.start(snapshot,standardInput,result->{recent=result;loggedResult=result;});
    }
    private void findText(){
        if(ui.consolePage)ui.setConsolePage(false);
        LinearLayout box=ui.box(true,PANEL);ui.pad(box,20,4,20,4);
        EditText needle=new EditText(this),replacement=new EditText(this);
        needle.setHint("查找内容");replacement.setHint("替换为");
        for(EditText field:new EditText[]{needle,replacement}){
            field.setSingleLine();
            field.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|
                               android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        }
        int from=ui.editor.getSelectionStart(),to=ui.editor.getSelectionEnd();
        if(from>=0&&to>from&&to-from<200)needle.setText(ui.editor.getText().subSequence(from,to));
        box.addView(needle);box.addView(replacement);
        AlertDialog d=new AlertDialog.Builder(this).setTitle("查找与替换 · "+tab).setView(box)
            .setNeutralButton("查找下一个",null).setPositiveButton("替换一处",null).setNegativeButton("取消",null).create();
        d.setOnShowListener(ignore->{
            for(int id:new int[]{AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_POSITIVE}){
                d.getButton(id).setOnClickListener(v->{
                    String q=needle.getText().toString(),s=ui.editor.getText().toString();
                    if(q.isEmpty()){needle.setError("请填写查找内容");return;}
                    boolean change=id==AlertDialog.BUTTON_POSITIVE;
                    int at=s.indexOf(q,change?from:to);
                    if(at<0)at=s.indexOf(q);
                    if(at<0){needle.setError("没有找到");return;}
                    d.dismiss();
                    ui.editor.requestFocus();
                    if(change){
                        String value=replacement.getText().toString();
                        ui.editor.getText().replace(at,at+q.length(),value);
                        ui.editor.setSelection(Math.min(at+value.length(),ui.editor.length()));
                    }else ui.editor.setSelection(at,at+q.length());
                    ui.editor.post(()->ui.editor.bringPointIntoView(ui.editor.getSelectionEnd()));
                });
            }
        });
        d.show();
    }
    private void picture(String name){
        byte[] b=android.util.Base64.decode(project.files.get(name),android.util.Base64.DEFAULT);
        Bitmap bmp=BitmapFactory.decodeByteArray(b,0,b.length);
        if(bmp==null){hint("无法解码图片");return;}
        ImageView view=new ImageView(this);view.setImageBitmap(bmp);
        view.setAdjustViewBounds(true);view.setMaxHeight(ui.dp(320));view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        new AlertDialog.Builder(this).setTitle(name+"  ·  "+bmp.getWidth()+" × "+bmp.getHeight())
            .setView(view).setPositiveButton("替换图片",(d,i)->pickImage(name)).setNegativeButton("关闭",null).show();
    }
    private void pickImage(String name){
        pendingImage=name;imageTarget=project;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
            .putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"image/jpeg","image/png"})
            .addCategory(Intent.CATEGORY_OPENABLE),3);
    }
    private void readImage(Uri uri){
        Project target=imageTarget;imageTarget=null;
        String original=pendingImage;pendingImage=null;
        if(!"content".equals(uri.getScheme()))return;
        new Thread(()->{
            try(InputStream in=getContentResolver().openInputStream(uri)){
                byte[] b=in.readNBytes(1048577);
                if(b.length>1048576)throw new IOException("图片超过 1 MiB");
                BitmapFactory.Options opt=new BitmapFactory.Options();opt.inJustDecodeBounds=true;
                BitmapFactory.decodeByteArray(b,0,b.length,opt);
                boolean png="image/png".equals(opt.outMimeType);
                if(!png&&!"image/jpeg".equals(opt.outMimeType))throw new IOException("请选择 PNG 或 JPEG");
                String ext=png?".png":".jpg";
                String encoded=android.util.Base64.encodeToString(b,android.util.Base64.NO_WRAP);
                main.post(()->{
                    if(isDestroyed()||target!=project)return;
                    Consumer<String> add=name->{
                        if(target!=project||!Project.imageFile(name)||!Project.deviceFileName(name)){
                            hint("请使用英文文件名");return;
                        }
                        if(!name.equals(original)&&project.files.containsKey(name)){hint("图片已存在");return;}
                        Project next=current().copy();
                        if(original!=null)next.files.remove(original);
                        next.files.put(name,encoded);
                        modify(next,tab);
                    };
                    if(original!=null&&(original.endsWith(ext)||!png&&original.endsWith(".jpeg")))add.accept(original);
                    else ask("图片文件名 · "+opt.outWidth+" × "+opt.outHeight,
                        (original==null?"texture":original.substring(0,original.lastIndexOf('.')))+ext,add);
                });
            }catch(Exception e){main.post(()->hint("导入图片失败 · "+e.getMessage()));}
        },"Import-Image").start();
    }
    void runCurrent(){
        hideKeyboard();
        Project p=current();
        if(!p.onDevice()){
            new AlertDialog.Builder(this).setTitle("迁移旧版源码")
                .setMessage("此工程依赖旧版运行环境。可将源码交给外部 AI 改写成直接调用 Vulkan 的 C++，或从示例中打开新版。原文件仍可保存和导出。")
                .setNegativeButton("取消",null).setNeutralButton("查看示例",(d,i)->samples())
                .setPositiveButton("复制迁移需求",(d,i)->assistant.brief(true,false)).show();
            return;
        }
        if(ui.graphics!=p.graphics()){
            ui.showProject(p);
            ui.highlight(p,tab,dirty);
        }
        if(ui.graphics)ui.setCollapsed(false);
        runDevice();
    }
    void stop(){deviceRunner.stop();}
    void capture(Consumer<Bitmap> sink){
        if(ui.graphics){sink.accept(deviceRunner.snapshot());return;}
        int w=ui.terminal.getWidth(),h=ui.terminal.getHeight();
        if(!ui.consolePage||w<1||h<1){sink.accept(null);return;}
        Bitmap image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        ui.terminal.draw(new Canvas(image));sink.accept(image);
    }
    private static JSONObject diagnostic(JSONObject item) {
        if(item==null)return null;
        JSONArray list=item.optJSONArray("diagnostics");
        return list==null?null:list.optJSONObject(0);
    }
    JSONObject status(){
        return obj("status","ok","name",project.name,"mode",project.mode,"foreground",foreground,
            "backend","native","running",deviceRunner.active(),"diagnostics",new JSONArray());
    }
}
