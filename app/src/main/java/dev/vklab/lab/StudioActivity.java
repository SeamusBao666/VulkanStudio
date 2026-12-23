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
    private static final List<Integer> RATES=List.of(30,60,90,120,0);
    private int rate;
    private StudioUi ui;
    StudioControls controls;
    final RunFilePanel runFiles=new RunFilePanel(this);
    private DeviceRunner deviceRunner;
    private String confirmedRevision="";
    enum RunConfirmation {
        DEFAULT("首次或改动后确认（默认）"),
        ALWAYS("每次都确认"),
        SKIP_PROJECT("当前工程暂不确认");
        final String title;
        RunConfirmation(String title){this.title=title;}
        boolean prompt(boolean unchanged){
            return this==ALWAYS||this==DEFAULT&&!unchanged;
        }
    }
    private RunConfirmation confirmation=RunConfirmation.DEFAULT;
    private void resetRunConfirmation(){
        confirmedRevision="";
        if(confirmation==RunConfirmation.SKIP_PROJECT)confirmation=RunConfirmation.DEFAULT;
    }
    private int foregroundEpoch;
    private Assistant assistant;
    StudioOperator operator;
    private volatile boolean foreground;
    private boolean dirty,changing;
    private final Map<String,Integer> positions=new HashMap<>(),scroll=new HashMap<>();
    private String tab=Project.ENTRY;
    private Project project,savedRevision;
    private Map<String,String> openedFiles;
    private record Export(Project project,ShareFormat format,String log){}
    private Export exporting;
    private final Set<String> changedPaths=new HashSet<>();
    private static final int SAVE_PROJECT=2,SAVE_AI_PACKAGE=9;
    private Uri packageToSave;
    private int readId;
    private AlertDialog importDialog;
    private JSONObject loggedResult;
    private String loggedProject="";
    private String standardInput="";
    private Examples examples;
    private JSONObject recent;
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        if(state!=null)packageToSave=state.getParcelable("ai-package",Uri.class);
        getWindow().setDecorFitsSystemWindows(false);
        ui=new StudioUi(this);
        controls=new StudioControls(this,ui);
        controls.protect(ui.runtimeFiles);
        setContentView(ui.root);
        deviceRunner=new DeviceRunner(this,ui);
        int savedRate=getPreferences(0).getInt("fps",60);
        rate=RATES.contains(savedRate)?savedRate:60;
        ui.showRate();
        examples=new Examples(this,ui);
        assistant=new Assistant(this,ui);
        if(getLastNonConfigurationInstance() instanceof CodexPanel.Choices choices)
            assistant.codex.restoreChoices(choices);
        operator=new StudioOperator(this,ui,assistant,deviceRunner);
        ui.editor.edited=()->{
            if(changing)return;
            if(ui.diff.active())ui.setConsolePage(false);
            operator.manualEdit(tab);
            stop();recent=null;
            String original=savedRevision==null?null:savedRevision.files.get(tab);
            if(original!=null&&original.contentEquals(ui.editor.getText()))changedPaths.remove(tab);
            else changedPaths.add(tab);
            refreshChanges();
            ui.report("编辑 · "+tab,"运行时重新编译整个工程",LILAC);
            main.removeCallbacks(autosave);main.postDelayed(autosave,900);
        };
        Project draft=Project.load(this,"work.json");
        if(draft==null){load(examples.firstCopy());compareWith(null);}
        else loadDraft(draft);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT,()->{
            if(deviceRunner.inXr())deviceRunner.exitXr();
            else if(ui.full)full(false);
            else if(!ui.onPage(Page.CODE))codePage();
            else if(ui.explorer.visible())ui.explorer.close();
            else if(ui.consolePage||ui.diff.active())ui.setConsolePage(false);
            else if(ui.graphics&&ui.collapsed)toggleViewport();
            else if(operator.active())ai();
            else moveTaskToBack(true);
        });
        AiRequestService.restore(this);
        if(AiRequestService.available()||Intent.ACTION_MAIN.equals(getIntent().getAction()))ai();
        if(state==null&&(getIntent().getFlags()&Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)==0)
            onExternalIntent(getIntent());
    }
    @Override public Object onRetainNonConfigurationInstance(){
        return assistant.codex.choices();
    }
    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);
        if(packageToSave!=null)state.putParcelable("ai-package",packageToSave);
    }
    String projectName(){return project.name;}
    Project current(){
        project.files.put(tab,ui.editor.getText().toString());
        return project;
    }
    void hint(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    private final Runnable autosave=this::persist;
    void persist(){
        main.removeCallbacks(autosave);
        store(current(),"work.json");
    }
    private boolean store(Project p,String key){
        try{p.store(this,key);return true;}
        catch(IOException e){hint(e.getMessage());return false;}
    }
    boolean backup(){
        if(!store(current(),"before.json"))return false;
        main.removeCallbacks(autosave);
        return true;
    }
    private void load(Project p){
        RunDirectory.clear(this);
        if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
        stop();deviceRunner.reset();resetRunConfirmation();dirty=false;recent=null;
        if(ui.full)full(false);
        clearLog();
        boolean keepChat=operator.chatting()&&ui.onPage(Page.AI);
        if(!keepChat)hideKeyboard();
        ui.collapsed=false;
        if(!operator.chatting()){operator.forgetPreview();assistant.resetPage();}
        if(!keepChat)ui.showPage(Page.CODE,null);
        ui.explorer.reset();
        project=p;
        savedRevision=p.copy();changedPaths.clear();
        openedFiles=savedRevision.files;
        standardInput="";
        ui.stdin.setText("输入");
        examples.restore(p);
        positions.clear();scroll.clear();searchState("",false);
        ui.showProject(p,examples.preview(p));
        showFile(Project.ENTRY);
        if(p.onDevice()){
            ui.report("本机编译",p.spatial()?"点运行启动 Spatial":p.vr()?"先运行，再点 VR":p.graphics()?"点运行启动 Vulkan":"点运行执行 main()",MINT);
            ui.device.setText("待编译");
            if(!p.graphics())ui.note(p.spatial()?(p.vr()?"点「运行」加载工程。VR 回调在进入 VR 时执行。":"点「运行」启动工程。动态容器需要 PICO 空间运行时，无需点 VR。"):
                p.vr()?(ui.xrAvailable?"先点「运行」加载工程，再点「VR」打开窗口。":"此设备未发现 OpenXR 运行时，仍可编辑或分享源码。"):
                "点「运行」执行 main()，可先点「输入」准备 stdin。",MUTED);
        }else{
            ui.device.setText("待迁移");
            ui.report("旧版源码","可查看、保存、导出或交给 AI 迁移",LILAC);
        }
    }
    void loadDraft(Project draft){
        load(draft);
        Project saved=Project.load(this,draft.key());
        compareWith(saved==null&&emptyDraft(draft)?draft:saved);
    }
    // A workspace autosave is not a named save. Strings are immutable, so snapshots
    // share file contents until an edit. A keystroke only needs to compare the active file.
    private void compareWith(Project saved){
        savedRevision=saved==null?null:saved.copy();
        if(savedRevision!=null)openedFiles=savedRevision.files;
        changedPaths.clear();
        if(saved==null){
            changedPaths.addAll(project.files.keySet());
            changedPaths.addAll(project.folders);
        }else{
            for(String path:saved.files.keySet())
                if(!saved.files.get(path).equals(project.files.get(path)))changedPaths.add(path);
            for(String path:project.files.keySet())if(!saved.files.containsKey(path))changedPaths.add(path);
            for(String path:saved.folders)if(!project.folders.contains(path))changedPaths.add(path);
            for(String path:project.folders)if(!saved.folders.contains(path))changedPaths.add(path);
        }
        refreshChanges();
    }
    void showFileDiff(boolean split){
        ui.diff.open(openedFiles.get(tab),ui.editor.getText().toString(),savedRevision!=null,split);
        ui.updateFileMode();
    }
    private void refreshChanges(){
        dirty=savedRevision==null||!changedPaths.isEmpty()||!savedRevision.mode.equals(project.mode);
        ui.labelProject(project,dirty);
        ui.explorer.updateChanges();
    }
    static String mark(String label,boolean changed){return changed?"* "+label:label;}
    String fileLabel(String path,boolean full){
        boolean changed=changedPaths.contains(path);
        if(!changed&&project.folders.contains(path)){
            for(String item:changedPaths)if(item.startsWith(path+"/")){changed=true;break;}
        }
        return mark(full?path:FileExplorer.leaf(path),changed);
    }
    void open(Project p){
        if(!backup())return;
        loadDraft(p);
        persist();
    }
    void openSaved(Project p){
        beforeSwitch("打开「"+p.name+"」",false,true,()->{
            // Saving before reopening the same name changes the target.
            Project latest=Project.load(this,p.key());
            if(latest==null){hint("无法读取工程，当前内容已保留");return;}
            if(!backup())return;
            load(latest);
            persist();
        });
    }
    boolean atRisk(){
        if(!dirty)return false;
        Project draft=current();
        return savedRevision!=null||!emptyDraft(draft)&&!examples.originalCopy(draft);
    }
    String draftNotice(){
        return "「"+project.name+"」有未保存的更改。继续后会替换当前内容。仅临时保留一份备份，下次切换、导入或 AI 修改可能替换它。";
    }
    void beforeSwitch(String action,boolean always,Runnable next){
        beforeSwitch(action,always,false,next);
    }
    private void beforeSwitch(String action,boolean always,boolean library,Runnable next){
        boolean risk=atRisk();
        if(!risk&&!always){next.run();return;}
        Project original=current(),snapshot=original.copy();
        Consumer<Boolean> proceed=saveFirst->{
            if(!foreground||project!=original||!unchanged(snapshot)){
                hint("工程已变化，已取消切换");return;
            }
            if(!saveFirst||save())next.run();
        };
        var dialog=StudioControls.dialog(this,StudioControls.RISK|(library?StudioControls.LIBRARY:0)).setTitle(risk?"当前工程尚未保存":action)
            .setMessage(risk?action+"？\n\n"+draftNotice():"将载入这份备份，当前工程会成为下一份可恢复的备份。")
            .setNegativeButton("取消",null)
            .setPositiveButton(risk?"不保存，继续":"恢复",(d,i)->proceed.accept(false));
        if(risk)dialog.setNeutralButton("保存并继续",(d,i)->proceed.accept(true));
        dialog.show();
    }
    private void showFile(String name){
        changing=true;tab=name;
        ui.editor.sourceBudget(project.sourceBudget(name));
        ui.editor.setText(project.files.get(name));
        ui.editor.setSelection(Math.min(positions.getOrDefault(name,0),ui.editor.length()));
        ui.editor.scrollTo(0,scroll.getOrDefault(name,0));
        ui.highlight(project,name,dirty);
        changing=false;
    }
    void select(String name){
        if(!project.files.containsKey(name))return;
        if(!ui.onPage(Page.CODE))codePage();
        if(project.onDevice()&&Project.binaryFile(name)){ui.explorer.details(name);return;}
        if(tab.equals(name)){
            if(ui.consolePage||ui.diff.active())ui.setConsolePage(false);
            return;
        }
        current();
        positions.put(tab,Math.max(0,ui.editor.getSelectionStart()));
        scroll.put(tab,ui.editor.getScrollY());
        showFile(name);
    }
    boolean unsaved(){return dirty;}
    private static boolean emptyDraft(Project p){
        return p.onDevice()&&p.name.matches("未命名(?: [0-9]+)?")&&p.folders.isEmpty()
            &&p.files.size()==1&&"".equals(p.source());
    }
    private Project blankWorkspace(){
        String name="未命名";
        for(int i=2;getFileStreamPath(Project.key(name)).exists();i++)name="未命名 "+i;
        return new Project(name,"cpp",Map.of(Project.ENTRY,""));
    }
    // Do not call open()/backup(): the discarded contents must not become the recovery copy.
    boolean discardDraft(){
        if(!dirty)return false;
        Project discarded=current();
        Project saved=Project.load(this,discarded.key());
        if(saved==null&&getFileStreamPath(discarded.key()).exists()){
            hint("无法读取本地存档，已保留当前草稿");
            return false;
        }
        Project previous=Project.load(this,"before.json");
        boolean duplicate=previous!=null&&previous.name.equals(discarded.name)
            &&previous.mode.equals(discarded.mode)&&previous.files.equals(discarded.files)
            &&previous.folders.equals(discarded.folders);
        Project next=saved;
        if(saved==null&&previous!=null&&!duplicate){
            // Consume the previous workspace in the same atomic operation as restoring it.
            try{
                java.nio.file.Files.move(getFileStreamPath("before.json").toPath(),
                    getFileStreamPath("work.json").toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }catch(IOException e){
                hint("无法恢复上一个工程，已保留当前草稿");
                return false;
            }
            next=previous;
        }else{
            if(duplicate&&!deleteFile("before.json")){
                hint("无法清除重复草稿，已保留当前工作区");
                return false;
            }
            if(next==null)next=blankWorkspace();
            if(!store(next,"work.json"))return false;
        }
        main.removeCallbacks(autosave);
        if(saved!=null)load(saved);else loadDraft(next);
        hint(saved!=null?"已恢复保存的版本":"已丢弃草稿");
        return true;
    }
    boolean deleteSaved(String key){
        // Only named saves may be removed. The editor and previous workspace are separate.
        if(!key.matches("saved-[a-f0-9]{64}\\.json")||!deleteFile(key))return false;
        Tags.forgetProject(this,key);
        if(project.key().equals(key)){
            compareWith(null);
            if(ui.diff.active())ui.setConsolePage(false);
        }
        return true;
    }
    boolean save(){
        Project p=current();
        if(!store(p,p.key()))return false;
        compareWith(p);
        if(ui.diff.active())ui.setConsolePage(false);
        persist();hint("已保存 · "+p.name);
        return true;
    }
    void menu(String title,List<String> items,Consumer<Integer> action){
        new AlertDialog.Builder(this).setTitle(title).setItems(items.toArray(new String[0]),(d,i)->action.accept(i)).show();
    }
    void controlMenu(String title,List<String> items,Consumer<Integer> action){
        controlMenu(title,items,StudioControls.NORMAL,action);
    }
    void controlMenu(String title,List<String> items,int flags,Consumer<Integer> action){
        StudioControls.dialog(this,flags).setTitle(title).setItems(items.toArray(new String[0]),(d,i)->action.accept(i)).show();
    }
    private void ask(String title,String initial,Consumer<String> reply){
        EditText input=new EditText(this);
        input.setText(initial);input.selectAll();input.setSingleLine();
        var dialog=ui.editDialog(title,input,input,"").setNegativeButton("取消",null)
            .setPositiveButton("确定",null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            dialog.dismiss();
            reply.accept(input.getText().toString().trim());
        }));
        ui.showEditor(dialog);
    }
    void named(String stem){
        ask(stem==null?"另存为":"新建工程",stem==null?project.name+" 副本":"我的工程",name->{
            Project base=stem==null?current():Project.sample(this,stem,"Hello");
            Project p=new Project(name,base.mode,base.files,base.folders);
            try{p.check();}catch(IOException e){hint(e.getMessage());return;}
            if(getFileStreamPath(p.key()).exists()){hint("已有同名工程");return;}
            Runnable create=()->{
                if(getFileStreamPath(p.key()).exists()){hint("已有同名工程");return;}
                if(!backup()||!store(p,p.key()))return;
                load(p);persist();hint("已保存 · "+p.name);
            };
            if(stem==null)create.run();else beforeSwitch("新建「"+name+"」",false,create);
        });
    }
    void projects(){
        hideKeyboard();
        ui.showPage(Page.PROJECTS,new ProjectPanel(this,ui).page());
    }
    void newProject(){
        named("ondevice/hello");
    }
    void restoreWorkspace(){
        Project previous=Project.load(this,"before.json");
        if(previous==null){hint("尚无可恢复的工程");return;}
        String label=previous.name.equals(project.name)?"恢复「"+previous.name+"」的先前版本":"恢复上一个工程「"+previous.name+"」";
        beforeSwitch(label,true,true,()->open(previous));
    }
    void samples(){hideKeyboard();ui.showPage(Page.SAMPLES,examples.page());}
    void codePage(){hideKeyboard();ui.showPage(Page.CODE,null);}
    void openConsole(){
        if(ui.consolePage)return;
        hideKeyboard();
        ui.setConsolePage(true);
    }
    int ratePreference(){return rate;}
    void setRate(int fps){
        if(!RATES.contains(fps))throw new IllegalArgumentException("支持 0、30、60、90、120 FPS");
        rate=fps;
        getPreferences(0).edit().putInt("fps",rate).apply();
        deviceRunner.rateChanged();
    }
    int targetFps(){
        if(rate>0)return rate;
        int hz=Math.round(getDisplay().getRefreshRate());
        return hz>0?hz:60;
    }
    AlertDialog rates(){
        hideKeyboard();
        String[] labels=new String[RATES.size()];
        for(int i=0;i<labels.length;i++){
            int fps=RATES.get(i);
            labels[i]=fps==0?"跟随屏幕刷新率":fps+" FPS";
        }
        LinearLayout header=ui.box(true,0);
        ui.pad(header,22,16,18,6);
        header.addView(ui.label("平面目标帧率 · 屏幕 "+Math.round(getDisplay().getRefreshRate())+" Hz",17,INK,true));
        TextView note=ui.label("档位只影响平面视窗，VR 由运行时独立控帧。两路 FPS 按工程上报的提交次数统计，— 表示暂无数据。",12,MUTED,false);
        note.setSingleLine(false);ui.pad(note,0,6,0,0);header.addView(note);
        return StudioControls.dialog(this,StudioControls.NORMAL).setCustomTitle(header)
            .setSingleChoiceItems(labels,RATES.indexOf(rate),(dialog,index)->{
                setRate(RATES.get(index));
                dialog.dismiss();
            }).setNegativeButton("取消",null).show();
    }
    void toggleViewport(){
        hideKeyboard();
        if(!ui.collapsed&&ui.graphics&&deviceRunner.running())deviceRunner.visibilityLost();
        ui.setCollapsed(!ui.collapsed);
    }
    void showCode(){
        if(!ui.onPage(Page.CODE)){codePage();return;}
        if(ui.consolePage||ui.diff.active()){ui.setConsolePage(false);return;}
        if(ui.explorer.visible()){ui.explorer.close();return;}
        if(ui.ime){hideKeyboard();return;}
        ui.editor.requestFocus();
        WindowInsetsController controller=getWindow().getInsetsController();
        if(controller!=null)controller.show(WindowInsets.Type.ime());
    }
    private static native String capabilitiesJson();
    static JSONObject queryCapabilities(){
        try{
            System.loadLibrary("studio");
            return decode(capabilitiesJson());
        }catch(RuntimeException|LinkageError e){return obj("error",e.toString());}
    }
    void capabilities(boolean xr){
        hideKeyboard();
        new CapabilityReport(this,ui,xr).show(text->assistant.copy(text,false));
    }
    private void loadCopy(String stem,String title){
        load(examples.copy(stem,title));
        compareWith(null);
    }
    void example(String stem,String title,String anchor){
        if(!backup())return;
        loadCopy(stem,title);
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
    void setInput(String value){
        if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16384)
            throw new IllegalArgumentException("输入超过 16 KiB");
        standardInput=value;ui.stdin.setText(value.isEmpty()?"输入":"输入 •");
    }
    String standardInput(){return standardInput;}
    void input(){
        EditText text=new EditText(this);
        text.setGravity(Gravity.START|Gravity.TOP);
        text.setMinLines(3);text.setMaxLines(7);
        text.setTypeface(Typeface.MONOSPACE);
        text.setHint("例如 15 27，可分多行");
        text.setText(standardInput);
        text.setSelection(text.length());
        AlertDialog dialog=ui.editDialog("标准输入 · stdin",text,text,
                "每次运行从第一行读取，读完返回 EOF。仅本次工作区有效，最多 16 KiB。")
            .setNegativeButton("取消",null).setNeutralButton("应用",null).setPositiveButton("运行",null).create();
        dialog.setOnShowListener(ignore->{
            for(int id:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL}){
                dialog.getButton(id).setOnClickListener(v->{
                    String value=text.getText().toString();
                    if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16384){text.setError("输入超过 16 KiB");return;}
                    setInput(value);
                    dialog.dismiss();
                    if(id==AlertDialog.BUTTON_POSITIVE)runCurrent();
                });
            }
        });
        ui.showEditor(dialog);
    }
    void files(){
        codePage();
        ui.explorer.toggle();
    }
    String activePath(){return tab;}
    boolean modify(Project p,String name){
        if(controls.clicking()&&!operator.prepareUiEdit(p))return false;
        try{p.check();}catch(IOException e){hint(e.getMessage());return false;}
        boolean keepEditing=operator.preserveEditor()&&p.files.containsKey(tab);
        boolean keepDiff=keepEditing&&ui.diff.active(),stacked=ui.diff.split;
        if(keepEditing){
            name=tab;
            positions.put(tab,Math.max(0,ui.editor.getSelectionStart()));
            scroll.put(tab,ui.editor.getScrollY());
        }
        boolean keep=ui.collapsed;
        if(!p.key().equals(project.key())){resetRunConfirmation();if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();}
        stop();deviceRunner.reset();confirmedRevision="";recent=null;project=p;
        compareWith(savedRevision);
        clearLog();ui.showProject(p,examples.preview(p));
        if(keep&&ui.graphics)ui.setCollapsed(true);
        if(keepEditing&&p.files.get(tab).contentEquals(ui.editor.getText())){
            ui.editor.sourceBudget(project.sourceBudget(tab));
            ui.highlight(p,tab,dirty);
        }else showFile(name);
        if(keepDiff)showFileDiff(stacked);
        persist();
        ui.device.setText("待编译");
        ui.report(p.files.size()+" 个文件","运行时重新编译工程",LILAC);
        return true;
    }
    void options(){
        controlMenu("Vulkan Studio",List.of("运行前确认","Vulkan 兼容性","OpenXR 兼容性","关于 Vulkan Studio"),StudioControls.NORMAL,i->{
            switch(i){
                case 0 -> configureRunConfirmation();
                case 1 -> capabilities(false);
                case 2 -> capabilities(true);
                case 3 -> about();
            }
        });
    }
    void openUsage(){assistant.codex.manageUsage();}
    void about(){
        String version="";
        try{version=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}
        catch(android.content.pm.PackageManager.NameNotFoundException ignored){}
        var content=ui.box(true,PANEL);
        ui.pad(content,24,24,24,8);
        var row=ui.box(false,PANEL);
        var logo=new ImageView(this);
        logo.setImageResource(R.drawable.ic_studio);
        row.addView(logo,ui.params(48,48));
        var names=ui.box(true,PANEL);
        ui.pad(names,12,0,0,0);
        names.addView(ui.label("Vulkan Studio",20,INK,true),ui.params(ui.match,28));
        names.addView(ui.label(version,13,MINT,false),ui.params(ui.match,22));
        row.addView(names,ui.weight(true,1));
        content.addView(row,ui.params(ui.match,54));
        var intro=ui.label("在手机上编写 C++17 和 Vulkan 工程，离线编译、运行并预览画面。",14,MUTED,false);
        intro.setSingleLine(false);intro.setEllipsize(null);intro.setLineSpacing(ui.dp(3),1);
        ui.pad(intro,0,16,0,15);
        content.addView(intro,ui.params(ui.match,ui.wrap));
        var author=ui.box(false,PANEL);
        author.addView(ui.label("作者 · GitHub",13,LILAC,true),ui.weight(true,1));
        author.addView(ui.label("SeamusBao666",14,INK,true),ui.params(ui.wrap,40));
        content.addView(author,ui.params(ui.match,40));
        var view=new ScrollView(this);
        view.addView(content);
        StudioControls.dialog(this,StudioControls.NORMAL).setView(view).setNegativeButton("关闭",null)
            .setPositiveButton("查看源码 ↗",(d,i)->{
                try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/SeamusBao666/VulkanStudio")));}
                catch(ActivityNotFoundException e){hint("未找到浏览器");}
            }).show();
    }
    void stopButton(){stop();}
    void ai(){
        if(ui.onPage(Page.AI))return;
        hideKeyboard();ui.showPage(Page.AI,assistant.page(false));
    }
    void inspect(){
        JSONObject d=diagnostic(recent);
        if(d==null){hint("本次没有错误诊断");return;}
        String f=d.optString("file",Project.ENTRY);
        String msg=recent.optString("compilerStderr",recent.optString("stderr",""));
        if(msg.isEmpty())msg=d.optString("message","");
        StudioControls.dialog(this,StudioControls.NORMAL).setTitle("诊断 · "+f).setMessage(msg)
            .setPositiveButton("定位",(dialog,i)->{select(f);ui.editor.jump(d.optInt("line",1),d.optInt("column",1));})
            .setNeutralButton("AI 排错",(dialog,i)->repair()).show();
    }

    void clearLog(){
        if(deviceRunner.active())deviceRunner.clearOutput();
        else loggedProject="";
        loggedResult=null;
        recent=null;
        ui.consoleClear();
        assistant.logChanged();
    }
    void logStarted(){
        if(assistant!=null)assistant.logChanged();
    }
    boolean hasLog(){return loggedResult!=null||ui.console.length()>0&&!loggedProject.isEmpty()||ui.hasError();}
    String debugText(){
        if(!hasLog())return "";
        return DebugLog.format(current(),"Clang · LLD · shaderc",loggedProject,loggedResult,ui.console.getText().toString());
    }
    void repair(){
        if(operator.chatting()){ai();return;}
        hideKeyboard();ui.showPage(Page.AI,assistant.page(true));
    }
    void share(Project snapshot,boolean activeProject){
        hideKeyboard();
        LinearLayout panel=ui.box(true,PANEL);
        ui.pad(panel,18,12,18,16);
        ScrollView scrollView=new ScrollView(this);
        scrollView.addView(panel);
        AlertDialog dialog=StudioControls.dialog(this,activeProject?StudioControls.NORMAL:StudioControls.LIBRARY).setView(scrollView).create();
        shareRow(panel,dialog,snapshot,false);
        if(activeProject&&!operator.active()&&!ui.onPage(Page.AI)){
            TextView ai=ui.action("制作 AI 创作包，附上需求",MINT,"",v->{
                dialog.dismiss();
                ai();
                assistant.continueProject();
            });
            ai.setBackground(ui.touch(0xff203c40,10));
            panel.addView(ai,ui.params(ui.match,44));
        }
        if(activeProject&&hasLog())shareRow(panel,dialog,snapshot,true);
        dialog.show();
        dialog.getWindow().setBackgroundDrawable(ui.round(PANEL,18));
        ui.fitDialog(dialog,420);
    }
    private void shareRow(LinearLayout panel,AlertDialog dialog,Project snapshot,boolean log){
        boolean large=!log&&snapshot.needsZip();
        String note=log?"包含本次诊断和控制台输入输出":large?
            "大工程请用 .zip 保存完整源码和资源。":
            "工程文件可直接导入或发给 AI。.vkstudio 和 .json 内容相同，.zip 保留原始资源。";
        TextView heading=ui.label(log?"调试日志":snapshot.name,17,INK,true);
        ui.pad(heading,0,log?12:0,0,0);
        panel.addView(heading,ui.params(ui.match,log?46:34));
        TextView info=ui.label(note,12.5f,MUTED,false);
        info.setSingleLine(false);info.setEllipsize(null);
        ui.pad(info,0,2,0,6);
        panel.addView(info,ui.params(ui.match,ui.wrap));
        if(log)exportActions(panel,dialog,snapshot,ShareFormat.LOG);
        else for(var type:ShareFormat.values())if(type.file()&&(!large||!type.document()))
            exportActions(panel,dialog,snapshot,type);
    }
    private void exportActions(LinearLayout panel,AlertDialog dialog,Project snapshot,ShareFormat type){
        boolean log=type==ShareFormat.LOG;
        String label=log?"TXT":type.title;
        LinearLayout actions=ui.box(false,PANEL);
        ui.pad(actions,0,4,0,2);
        TextView send=ui.action(log?"分享日志":"分享 "+label,MINT,"share",v->{
            dialog.dismiss();sendFile(snapshot,type);
        });
        controls.sensitive(send,"打开系统分享，准备发送"+label+"？");
        send.setBackground(ui.touch(0xff203c40,10));
        actions.addView(send,ui.weight(true,1));
        actions.addView(new Space(this),ui.params(10,ui.match));
        TextView save=ui.action("保存 "+label,LILAC,"save",v->{dialog.dismiss();saveFile(snapshot,type);});
        controls.sensitive(save,"导出"+label+"到应用外？");
        save.setBackground(ui.touch(0xff253047,10));
        actions.addView(save,ui.weight(true,1));
        panel.addView(actions,ui.params(ui.match,52));
    }
    void sendFile(Project p,ShareFormat type){
        String report=type==ShareFormat.LOG?debugText():null;
        new Thread(()->{
            try{
                String name=p.name+type.title;
                Uri uri=ShareProvider.create(this,name,out->type.writeProject(p,report,out));
                main.post(()->{
                    if(!foreground||isDestroyed())return;
                    Intent send=ShareProvider.send(uri,name,type.mime,null);
                    try{startActivity(Intent.createChooser(send,type==ShareFormat.LOG?"分享日志":"分享工程文件"));}
                    catch(ActivityNotFoundException e){hint("未找到可接收文件的应用");}
                });
            }catch(Exception e){main.post(()->hint("无法分享 · "+e.getMessage()));}
        },"Share").start();
    }
    void saveFile(Project p,ShareFormat type){
        if(type!=ShareFormat.LOG)try{p.check();}catch(IOException e){hint(e.getMessage());return;}
        exporting=new Export(p,type,type==ShareFormat.LOG?debugText():null);
        try{
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(type.mime).putExtra(Intent.EXTRA_TITLE,p.name+type.title),SAVE_PROJECT);
        }catch(ActivityNotFoundException e){exporting=null;hint("未找到文件保存工具");}
    }
    void pick(){
        try{
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE),1);
        }catch(ActivityNotFoundException e){hint("无法选择文件，可从其他应用分享回 Vulkan Studio");}
    }
    void savePackage(Uri uri,String name,String mime){
        packageToSave=uri;
        try{
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime).putExtra(Intent.EXTRA_TITLE,name),SAVE_AI_PACKAGE);
        }catch(ActivityNotFoundException e){packageToSave=null;hint("未找到文件保存工具");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(deviceRunner.documentResult(request,result==RESULT_OK?data:null))return;
        if(request==RunFilePanel.LOCATE)return;
        if(request==RunFilePanel.PICK){
            runFiles.receive(result==RESULT_OK&&data!=null?data.getData():null);return;
        }
        if(request==StudioOperator.SPEECH){operator.dictated(result,data);return;}
        if(request==SAVE_AI_PACKAGE){
            Uri src=packageToSave,dst=data==null?null:data.getData();
            packageToSave=null;
            if(result!=RESULT_OK)return;
            if(src==null||dst==null||!"content".equals(dst.getScheme())){hint("请重新保存创作包");return;}
            new Thread(()->{
                try(InputStream in=getContentResolver().openInputStream(src);
                    OutputStream out=getContentResolver().openOutputStream(dst,"wt")){
                    in.transferTo(out);
                }catch(Exception e){main.post(()->hint("无法保存创作包 · "+e.getMessage()));return;}
                main.post(()->hint("创作包已保存，可在外部 AI 中添加附件"));
            },"Save-AI-ZIP").start();
            return;
        }
        if(request==AiScreenshot.PICK){
            assistant.imagePicked(result==RESULT_OK&&data!=null?data.getData():null);
            return;
        }
        if(request==AssetImport.PICK){
            ui.explorer.importer.receive(result==RESULT_OK?data:null);
            return;
        }
        if(result!=RESULT_OK||data==null||data.getData()==null){
            if(request==SAVE_PROJECT)exporting=null;
            return;
        }
        Uri uri=data.getData();
        if(request==1)read(uri,null);
        if(request==SAVE_PROJECT&&exporting!=null){
            Export item=exporting;exporting=null;
            if(!"content".equals(uri.getScheme())){hint("需要授权的文件");return;}
            new Thread(()->{
                try{
                    try(OutputStream stream=getContentResolver().openOutputStream(uri,"wt")){
                        if(stream==null)throw new IOException("无法写入目标文件");
                        item.format.writeProject(item.project,item.log,stream);
                    }
                    main.post(()->hint("已保存 · "+item.project.name+item.format.title));
                }catch(Exception e){main.post(()->hint("无法保存 · "+e.getMessage()));}
            },"Export").start();
        }
    }
    @Override public void onNewIntent(Intent i){super.onNewIntent(i);onExternalIntent(i);}
    private void onExternalIntent(Intent i){
        if(i==null)return;
        try{
            if(AiRequestService.OPEN.equals(i.getAction()) && AiRequestService.available()){
                if(ui.full)full(false);
                ai();
            }else if(Intent.ACTION_SEND.equals(i.getAction())){
                Uri stream=i.getParcelableExtra(Intent.EXTRA_STREAM,Uri.class);
                ClipData clip=i.getClipData();
                if(stream==null&&clip!=null&&clip.getItemCount()==1)stream=clip.getItemAt(0).getUri();
                CharSequence text=i.getCharSequenceExtra(Intent.EXTRA_TEXT);
                if(stream==null&&text==null&&clip!=null&&clip.getItemCount()==1)text=clip.getItemAt(0).getText();
                read(stream,stream==null&&text!=null?text.toString():null);
            }else if(Intent.ACTION_VIEW.equals(i.getAction()))read(i.getData(),null);
        }catch(RuntimeException e){hint("无法读取分享内容");}
    }
    void pasteProject(String text){
        if(text==null||text.isBlank()){hint("请先复制 AI 返回的片段 JSON、工程 JSON 或完整 C++ 程序");return;}
        read(null,text);
    }
    private void read(Uri uri,String text){
        if(uri==null&&text==null||uri!=null&&!"content".equals(uri.getScheme())){hint("需要授权的文件或文本");return;}
        int id=++readId;
        if(importDialog!=null)importDialog.dismiss();
        Project base=current().copy();
        new Thread(()->{
            try{
                Project.Incoming incoming;
                if(uri==null)incoming=Project.incoming(text.getBytes(java.nio.charset.StandardCharsets.UTF_8),base);
                else try(InputStream in=getContentResolver().openInputStream(uri)){incoming=Project.incoming(in,base);}
                main.post(()->{
                    if(isDestroyed()||isFinishing()||id!=readId)return;
                    previewImport(incoming,base);
                });
            }catch(Exception e){main.post(()->{
                if(isDestroyed()||isFinishing()||id!=readId)return;
                importDialog=StudioControls.dialog(this,StudioControls.NORMAL).setTitle("未导入，当前工程已保留")
                    .setMessage(e.getMessage()).setPositiveButton("选择文件",(d,i)->pick())
                    .setNegativeButton("关闭",null).show();
                importDialog.setOnDismissListener(dialog->{if(importDialog==dialog)importDialog=null;});
            });}
        },"Import").start();
    }
    boolean unchanged(Project base){
        Project p=current();
        return p.name.equals(base.name)&&p.mode.equals(base.mode)&&p.files.equals(base.files)&&p.folders.equals(base.folders);
    }
    private static String excerpt(String s,int count){
        return s.length()<=count?s:s.substring(0,count)+"…";
    }
    static String previewEdit(String before,String after){
        int start=0;
        if(Math.max(before.length(),after.length())>480){
            int common=0;
            while(common<before.length()&&common<after.length()&&before.charAt(common)==after.charAt(common))common++;
            // Keep context near the change even when the identifying prefix is very long.
            start=Math.max(0,common-80);
            if(start>0&&Character.isLowSurrogate(before.charAt(start)))start--;
        }
        String prefix=start==0?"":"…";
        return "− "+prefix+excerpt(before.substring(start),480)+"\n+ "+prefix+excerpt(after.substring(start),480);
    }
    private void previewImport(Project.Incoming incoming,Project base){
        if(!unchanged(base)){hint("工作区已更改，请重新导入");return;}
        Project p=incoming.project();
        JSONArray edits=incoming.edits();
        StringBuilder report=new StringBuilder();
        if(edits!=null){
            report.append(edits.length()).append(" 处修改 · 已核对版本及原文\n");
            for(int index=0;index<edits.length();index++){
                JSONObject edit=edits.optJSONObject(index);
                report.append("\n").append(edit.optString("path")).append('\n')
                    .append(previewEdit(edit.optString("old"),edit.optString("new"))).append('\n');
            }
        }else{
            report.append(p.files.size()).append(" 个文件 · 与当前「").append(base.name).append("」对比\n");
            var missing=new ArrayList<>(base.files.keySet());
            missing.removeAll(p.files.keySet());
            if(!missing.isEmpty())report.append("\n返回工程缺少 ").append(missing.size()).append(" 个原文件\n")
                .append(String.join("、",missing)).append('\n');
            for(var file:p.files.entrySet()){
                String path=file.getKey(),old=base.files.get(path);
                report.append('\n').append(old==null?"新增  ":old.equals(file.getValue())?"相同  ":"修改  ").append(path);
            }
            report.append("\n\nmain.cpp\n").append(excerpt(p.source(),1200));
        }
        importDialog=new AlertDialog.Builder(this).setTitle((edits==null?"导入 · ":"应用片段 · ")+p.name)
            .setMessage("确认后备份当前工程，不覆盖本地存档，不自动运行。\n"+(atRisk()?draftNotice()+"\n":"")+"\n"+report)
            .setPositiveButton(edits==null?"仅载入":"应用修改",(d,i)->{
                if(unchanged(base))open(p);else hint("工作区已更改，请重新导入");
            }).setNegativeButton("取消",null).show();
        importDialog.setOnDismissListener(dialog->{if(importDialog==dialog)importDialog=null;});
    }
    void applyCodex(Project p){
        if(!foreground||!backup())return;
        boolean keep=confirmation==RunConfirmation.SKIP_PROJECT&&project.key().equals(p.key());
        loadDraft(p);
        if(keep)confirmation=RunConfirmation.SKIP_PROJECT;
        persist();
    }
    void pending(String title){
        ui.report("等待智能体 · "+title,"本机不会自行生成代码。请保持工作区在前台",MINT);
    }
    JSONObject report(){return recent==null?status():recent;}
    boolean foreground(){return foreground;}
    void full(boolean on){
        hideKeyboard();
        if(on)ui.explorer.close();
        ui.full=on;
        operator.pageChanged();
        ui.layout();
        WindowInsetsController c=getWindow().getInsetsController();
        if(c!=null){
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if(on)c.hide(WindowInsets.Type.systemBars());else c.show(WindowInsets.Type.systemBars());
        }
        ui.root.requestApplyInsets();
    }

    Approval approvalMode(){return assistant.codex.approvalMode();}
    Object previewRun(){
        return deviceRunner.running()&&!deviceRunner.paused()&&ui.graphics?deviceRunner.runToken():null;
    }
    void previewGesture(Object owner,JSONObject action,java.util.function.BooleanSupplier valid,Consumer<Boolean> done){
        deviceRunner.gesture(owner,action,valid,done);
    }
    boolean acceptsFunction(){
        return foreground&&!operator.active()&&!assistant.connected()&&!assistant.busy()&&!deviceRunner.inXr();
    }
    JSONObject functionCall(JSONObject action,Project approved,Object caller,boolean library)throws Exception{
        if(!acceptsFunction()||!unchanged(approved))throw new IOException("工作区已变化或忙");
        if(action.optString("action").startsWith("ui_"))return controls.perform(action,caller,library);
        var actions=new StudioActions(this,ui,deviceRunner,false);
        return actions.execute(action);
    }

    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(deviceRunner!=null)deviceRunner.refreshViewport();
        if(focused&&assistant!=null)assistant.windowFocused();
    }
    @Override protected void onStart(){
        super.onStart();
        deviceRunner.editorVisible(true);
    }
    @Override protected void onResume(){
        super.onResume();
        foreground=true;
        deviceRunner.refreshViewport();
        deviceRunner.resumeAfterDocument();
        if(Build.VERSION.SDK_INT>=36)StudioFunctions.enter(this);
        assistant.resumePage();
    }
    @Override protected void onPause(){
        foreground=false;resetRunConfirmation();foregroundEpoch++;
        deviceRunner.refreshViewport();
        controls.clear();
        if(Build.VERSION.SDK_INT>=36)StudioFunctions.leave(this);
        operator.pause();
        if(!deviceRunner.running()&&!deviceRunner.inXr())deviceRunner.stop();
        assistant.onPause();
        persist();
        super.onPause();
    }
    @Override protected void onStop(){
        ui.explorer.pauseAudio();
        deviceRunner.editorVisible(false);
        deviceRunner.visibilityLost();
        super.onStop();
    }
    @Override protected void onDestroy(){
        runFiles.cancel();
        ui.diff.close();
        operator.destroy();
        ui.explorer.closeAudio();
        if(importDialog!=null)importDialog.dismiss();
        deviceRunner.exitXr();deviceRunner.reset();assistant.destroy();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
    @Override public void onConfigurationChanged(Configuration c){
        super.onConfigurationChanged(c);
        ui.layout();
        ui.root.requestApplyInsets();
    }
    void hideKeyboard(){
        WindowInsetsController c=getWindow().getInsetsController();
        if(c!=null)c.hide(WindowInsets.Type.ime());
        ui.main.requestFocus();
    }
    boolean deviceActive(){return deviceRunner.active();}
    boolean building(){return deviceRunner.active()&&!deviceRunner.running();}
    private void configureRunConfirmation(){
        int epoch=foregroundEpoch;
        Project target=project;
        var group=new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        ui.pad(group,18,8,18,4);
        var intro=ui.label("只影响手动运行。AI 操作需要单独授权。",13,MUTED,false);
        intro.setSingleLine(false);
        intro.setEllipsize(null);
        ui.pad(intro,6,0,6,10);
        group.addView(intro);
        for(var mode:RunConfirmation.values()){
            var choice=new RadioButton(this);
            choice.setId(View.generateViewId());
            choice.setTag(mode);
            choice.setTextColor(INK);
            choice.setTextSize(16);
            choice.setMinHeight(ui.dp(50));
            ui.pad(choice,8,7,4,7);
            String detail=switch(mode){
                case DEFAULT -> "切回应用后也会再次确认。";
                case ALWAYS -> "工程没有改动时也会询问。";
                case SKIP_PROJECT -> "包括后续改动。切换工程或离开前台后恢复默认。";
            };
            var text=new android.text.SpannableString(mode.title+"\n"+detail);
            int start=mode.title.length()+1;
            text.setSpan(new android.text.style.ForegroundColorSpan(MUTED),start,text.length(),0);
            text.setSpan(new android.text.style.RelativeSizeSpan(.8f),start,text.length(),0);
            choice.setText(text);
            group.addView(choice,new RadioGroup.LayoutParams(ui.match,ui.wrap));
            if(mode==confirmation)group.check(choice.getId());
        }
        var caution=ui.label("图形代码可读写应用文件并联网，请谨慎跳过确认。",13,0xffffbc93,false);
        caution.setSingleLine(false);
        caution.setEllipsize(null);
        ui.pad(caution,6,8,6,4);
        group.addView(caution);
        var scroll=new ScrollView(this);
        scroll.addView(group);
        StudioControls.dialog(this,StudioControls.RISK).setTitle("运行前确认").setView(scroll)
            .setPositiveButton("确定",(d,i)->{
                if(!foreground||epoch!=foregroundEpoch||target!=project){
                    hint("工程或前台状态已变化，请重新设置");return;
                }
                View selected=group.findViewById(group.getCheckedRadioButtonId());
                var mode=(RunConfirmation)selected.getTag();
                if(mode!=confirmation){confirmation=mode;confirmedRevision="";}
            }).setNegativeButton("取消",null).show();
    }

    void vrUnavailable(){
        if(!foreground||!hasWindowFocus())return;
        StudioControls.dialog(this,StudioControls.NORMAL).setTitle("在头显中体验 VR")
            .setMessage("此设备未检测到 OpenXR 运行时。你仍可以编辑、编译工程，或运行「星环立方体」的平面预览。\n\n想看立体画面？在支持 OpenXR 的头显上用 Vulkan Studio 打开「星环立方体」，点「运行」再点「VR」。")
            .setNeutralButton("查看 OpenXR 能力",(d,i)->capabilities(true))
            .setPositiveButton("知道了",null).show().getButton(AlertDialog.BUTTON_NEUTRAL).setAllCaps(false);
    }
    void runVr(){
        hideKeyboard();
        if(deviceRunner.inXr())deviceRunner.exitXr();
        else deviceRunner.enterXr();
    }
    private void runDevice(String consent,Object initiator){
        Object requester=initiator==null&&controls.clicking()?operator.uiRunOwner():initiator;
        if(!foreground)return;
        if(assistant.busy()){
            hint("请等 AI 请求或登录结束，或先取消请求，无需退出账号");
            return;
        }
        Project snapshot=current().copy();
        try{snapshot.check();}catch(IOException e){hint(e.getMessage());return;}
        String revision=snapshot.id();
        ChatGptAuth auth=new ChatGptAuth(this);
        boolean temporaryLogin=auth.signedIn()&&!auth.temporary()&&!auth.kept();
        String key="regular:"+revision;
        // Operator invocations always receive an empty input root. Only a physical
        // click in this unregistered dialog can attach this project's private copies.
        if(requester==null&&!controls.clicking()&&RunFiles.hasInput(this,snapshot)){
            int epoch=foregroundEpoch;
            new AlertDialog.Builder(this).setTitle("运行并读取输入副本？")
                .setMessage(snapshot.name+" · 同名工程共用输入和输出。仅允许信任的代码读取输入，避免在日志中打印隐私内容。图形、VR 和空间程序还拥有应用文件和网络权限。"+
                    (temporaryLogin?"\n运行后，本次登录只在进程内有效。":""))
                .setNegativeButton("取消",null)
                .setPositiveButton("信任并读取",(d,i)->{
                    if(foreground&&epoch==foregroundEpoch&&current().id().equals(revision)&&current().key().equals(snapshot.key())){
                        try{startSnapshot(snapshot,revision,auth,false,true,true);}catch(IOException e){hint(e.getMessage());}
                    }else hint("工程或前台状态已变化，请重新运行");
                }).show();
            return;
        }
        if(consent==null&&(temporaryLogin||controls.clicking()&&approvalMode()==Approval.MANUAL||confirmation.prompt(key.equals(confirmedRevision)))){
            int epoch=foregroundEpoch;
            String note=temporaryLogin?"运行后，本次登录只在进程内有效。可在 AI 的账号设置中开启「保持登录」。":
                confirmation==RunConfirmation.ALWAYS?"已设置为每次都确认。":"工程改动或切回应用后会再次确认。";
            StudioControls.dialog(this,StudioControls.RISK).setTitle(snapshot.spatial()?"运行 PICO Spatial 工程？":snapshot.vr()?"运行含 VR 回调的工程？":snapshot.graphics()?"运行原生 Vulkan 工程？":"编译原生 C++ 工程？")
                .setMessage(snapshot.name+" · "+snapshot.files.size()+" 个文件\n\n"+
                    (snapshot.spatial()?"空间程序可以打开多个空间容器、读写本应用文件并联网。":
                    snapshot.vr()?"图形程序能读写本应用文件并联网。点 VR 时可执行工程的回调、使用头部追踪。退出 VR 后程序继续运行。":
                    snapshot.graphics()?"图形程序在独立进程运行，拥有本应用的文件和网络权限，能读取或修改工程。":
                    "程序将在隔离进程运行。编译器有权读取应用文件。")+
                    "只运行你已检查并信任的代码。\n\n"+note)
                .setPositiveButton("信任并运行",(d,i)->{
                    if(foreground&&epoch==foregroundEpoch)runDevice(revision,requester);
                }).setNegativeButton("取消",null).show();
            return;
        }
        if(consent!=null&&!revision.equals(consent)){hint("工程已变化，请重新运行");return;}
        if((controls.clicking()||requester!=null)&&!operator.allowUiRun(requester)){
            String why=operator.runLimitMessage(requester);
            controls.reject(why);hint(why);return;
        }
        try{startSnapshot(snapshot,revision,auth,false,false,requester==null&&!controls.clicking());}
        catch(IOException e){hint(e.getMessage());return;}
        if(requester!=null)operator.startedUiRun(requester);
        confirmedRevision=key;
    }
    // Called only after the operator has checked the foreground task's explicit run grant.
    void runForOperator()throws IOException{
        if(!foreground||!operator.canRun()||assistant.busy())throw new IOException("当前任务没有运行授权");
        Project p=current().copy().check();
        if(!p.onDevice())throw new IOException("请先迁移旧版工程");
        if(ui.graphics!=p.graphics()){
            if(ui.full&&!p.graphics())full(false);
            ui.showProject(p,examples.preview(p));ui.highlight(p,tab,dirty);
        }
        if(ui.graphics)ui.setCollapsed(false);
        startSnapshot(p,p.id(),new ChatGptAuth(this),operator.chatting(),false,false);
    }
    private void startSnapshot(Project snapshot,String revision,ChatGptAuth auth,boolean keepChat,boolean authorized,boolean manual)throws IOException{
        if(!auth.prepareForExecution())throw new IOException("无法保护本机账号，已取消运行。请检查账号设置");
        if(!ui.graphics&&!keepChat){
            if(!ui.onPage(Page.CODE))codePage();
            openConsole();
        }
        stop();clearLog();
        loggedProject=revision;
        persist();
        RunDirectory.clear(this);
        deviceRunner.start(snapshot,standardInput,authorized,manual,result->{recent=result;loggedResult=result;});
    }
    private String searchQuery="";
    private boolean wholeProject;
    void searchState(String query,boolean all){
        searchQuery=query;
        wholeProject=all;
    }
    void findText(){
        if(!ui.onPage(Page.CODE))codePage();
        if(ui.consolePage||ui.diff.active())ui.setConsolePage(false);
        ui.explorer.close();
        new CodeSearch(this,ui).show(searchQuery,wholeProject);
    }
    void playback(){
        if(deviceRunner.running())deviceRunner.toggle();
        else runCurrent();
    }
    void runCurrent(){
        hideKeyboard();
        Project p=current();
        if(!p.onDevice()){
            StudioControls.dialog(this,StudioControls.NORMAL).setTitle("迁移旧版源码")
                .setMessage("此工程依赖旧版运行环境。可将源码交给外部 AI 改写成直接调用 Vulkan 的 C++，或从示例中打开新版。原文件仍可保存和导出。")
                .setNegativeButton("取消",null).setNeutralButton("查看示例",(d,i)->samples())
                .setPositiveButton("复制迁移需求",(d,i)->assistant.brief(true,false)).show();
            return;
        }
        if(ui.graphics!=p.graphics()){
            if(ui.full&&!p.graphics())full(false);
            ui.showProject(p,examples.preview(p));
            ui.highlight(p,tab,dirty);
        }
        if(ui.graphics)ui.setCollapsed(false);
        runDevice(null,null);
    }
    void stop(){deviceRunner.stop();}
    void currentFrame(Consumer<Bitmap> sink){
        if(!ui.graphics||ui.collapsed){sink.accept(null);return;}
        deviceRunner.snapshot(1280,sink);
    }
    void capture(Consumer<Bitmap> sink){
        if(ui.graphics){deviceRunner.snapshot(0,sink);return;}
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
        return obj("status","ok","name",project.name,"active",activePath(),"mode",project.mode,"foreground",foreground,
            "backend","native","running",deviceRunner.running()&&!deviceRunner.paused(),"paused",deviceRunner.paused(),
            "building",building(),"vrAvailable",ui.xrAvailable,
            "spatialAvailable",ui.spatialAvailable,"viewport",deviceRunner.viewport(),"taskBudget",operator.taskBudget(),"diagnostics",new JSONArray());
    }
}
