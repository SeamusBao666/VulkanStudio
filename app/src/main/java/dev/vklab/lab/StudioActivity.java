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
    private static final List<Integer> RATES=StudioActionSchema.RATES;
    private int rate;
    private StudioUi ui;
    StudioUi deviceUi(){return ui;}
    CodexPanel feedbackPanel(){return assistant.codex;}
    private FeedbackPanel feedback;
    private GitPanel git;
    StudioControls controls;
    WebPreview.Decoder webDecoder=WebPreviewService::open;
    java.util.function.Supplier<dev.vklab.lab.web.PublicWeb> webClient=dev.vklab.lab.web.PublicWeb::new;
    final LibraryPanel libraries=new LibraryPanel(this);
    final RunFilePanel runFiles=new RunFilePanel(this);
    final ApkExportPanel apkExport=new ApkExportPanel(this);
    private DeviceRunner deviceRunner;
    private String confirmedRevision="";
    private void resetRunConfirmation(){confirmedRevision="";}
    private int foregroundEpoch,gitEpoch;
    private Assistant assistant;
    StudioOperator operator;
    final ProjectSkills skills=new ProjectSkills();
    SkillPanel skillPanel;
    private volatile boolean foreground;
    private boolean dirty,changing;
    private final Map<String,Integer> positions=new HashMap<>(),scroll=new HashMap<>();
    private String tab=Project.ENTRY;
    private Project project,savedRevision;
    private final EditorHistory history=new EditorHistory();
    private boolean replaying;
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
        RunFiles.recoverCache(this);
        AndroidShell.recoverCache(this);
        apkExport.cleanup();
        if(state!=null)packageToSave=state.getParcelable("ai-package",Uri.class);
        getWindow().setDecorFitsSystemWindows(false);
        english=getResources().getBoolean(R.bool.english_ui);
        ui=new StudioUi(this);
        git=new GitPanel(this,ui);
        controls=new StudioControls(this,ui);
        controls.protect(ui.runtimeFiles);
        controls.protect(ui.commands.root);
        controls.saveButton(ui.save);
        setContentView(ui.root);
        deviceRunner=new DeviceRunner(this,ui);
        int savedRate=getPreferences(0).getInt("fps",60);
        rate=RATES.contains(savedRate)?savedRate:60;
        ui.showRate();
        examples=new Examples(this,ui);
        skillPanel=new SkillPanel(this,ui);
        assistant=new Assistant(this,ui);
        if(getLastNonConfigurationInstance() instanceof CodexPanel.Choices choices)
            assistant.codex.restoreChoices(choices);
        operator=new StudioOperator(this,ui,assistant,deviceRunner);
        ui.editor.history=ui::editHistory;
        ui.editor.edited=(text,start,removed,added,from,to)->{
            if(changing)return;
            history.typed(project,tab,text,start,removed,added,from,to,standardInput,rate,SystemClock.uptimeMillis());
            ui.updateHistory();
            if(ui.diff.active())ui.setConsolePage(false);
            operator.manualEdit(tab);
            boolean document=Project.document(tab);
            if(!document){
                if(Build.VERSION.SDK_INT>=36)StudioFunctions.modified(tab);
                stop();recent=null;
            }
            else skills.changed(tab);
            String original=savedRevision==null?null:savedRevision.files.get(tab);
            if(original!=null&&original.contentEquals(ui.editor.getText()))changedPaths.remove(tab);
            else changedPaths.add(tab);
            refreshChanges();
            if(!document)ui.report(getString(R.string.ui_editing)+tab,getString(R.string.ui_the_next_run_rebuilds_the_project),LILAC);
            main.removeCallbacks(autosave);main.postDelayed(autosave,900);
        };
        try{ProjectRename.recover(this);}
        catch(IOException failed){hint(getString(R.string.rename_recovery));}
        Project draft=Project.load(this,"work.json");
        if(draft==null){load(examples.firstCopy());compareWith(null);}
        else loadDraft(draft);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT,()->{
            if(operator.browser.pages.back())return;
            if(deviceRunner.inXr())deviceRunner.exitXr();
            else if(ui.full)full(false);
            else if(!ui.onPage(Page.CODE))codePage();
            else if(ui.explorer.visible())ui.explorer.close();
            else if(ui.commandsVisible())ui.setConsolePage(true);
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
        // The editor watcher writes every accepted text change through to the
        // active project, including IME replacements and search/replace.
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
        if(operator!=null&&operator.keepTaskBackup()||
                Build.VERSION.SDK_INT>=36&&StudioFunctions.protectBackup(this)){
            // A reference project cannot consume the pending task draft's only
            // recovery slot. Do not silently replace a second dirty workspace.
            if(atRisk()){hint("请先保存当前工程，再切换。上一个工程仍有任务草稿。");return false;}
            main.removeCallbacks(autosave);
            return true;
        }
        if(!store(current(),"before.json"))return false;
        main.removeCallbacks(autosave);
        return true;
    }
    private void load(Project p){load(p,false);}
    private void load(Project p,boolean editing){
        // Even a reload with identical bytes starts a different workspace.
        ++readId;gitEpoch++;
        if(importDialog!=null){importDialog.dismiss();importDialog=null;}
        git.close();
        ui.endConsoleSession();
        apkExport.cancel();
        if(project!=null)assistant.workspaceChanging(p);
        operator.beforeProjectLoad();
        skills.clear();
        RunDirectory.clear(this);
        if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.workspaceChanged();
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
        if(!editing)history.open(p);
        savedRevision=p.copy();changedPaths.clear();
        openedFiles=savedRevision.files;
        standardInput="";
        ui.stdin.setText(getString(R.string.ui_input));
        examples.restore(p);
        positions.clear();scroll.clear();searchState("",false);
        ui.showProject(p,examples.preview(p));
        showFile(Project.ENTRY);
        assistant.codex.refreshSkills(p);
        if(p.onDevice()){
            ui.showIdle(p);
            if(!p.graphics())ui.note(p.spatial()?(p.vr()?getString(R.string.ui_tap_run_to_load_this_project):getString(R.string.ui_tap_run_to_start_dynamic_containers)):
                p.vr()?(ui.xrAvailable?getString(R.string.ui_tap_run_to_load_then_vr):getString(R.string.ui_no_openxr_runtime_detected_you_can)):
                getString(R.string.ui_tap_input_to_set_stdin_then),MUTED);
        }else{
            ui.device.setText(getString(R.string.ui_legacy));
            ui.report(getString(R.string.ui_legacy_source),getString(R.string.ui_view_save_export_or_migrate_with),LILAC);
        }
        operator.afterProjectLoad();
        ui.updateHistory();
    }
    void loadDraft(Project draft){
        loadDraft(draft,false);
    }
    void loadNewDraft(Project draft){
        history.forget(draft.name);
        loadDraft(draft);
    }
    private void loadDraft(Project draft,boolean editing){
        load(draft,editing);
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
        dirty=savedRevision==null||!changedPaths.isEmpty()||!savedRevision.mode.equals(project.mode)||!savedRevision.window.equals(project.window);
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
        if(controls.clicking()&&p.name.equals(project.name)){
            try{restoreBackup(p,operator.uiEditGuard());}
            catch(IOException denied){controls.reject(denied.getMessage());}
            return;
        }
        if(!backup())return;
        applyDraft(p,editorState());
    }
    void restoreBackup(Project p,EditGuard author)throws IOException{
        if(author==null||!p.name.equals(project.name))throw new IOException(getString(R.string.ui_workspace_changed_or_busy));
        var before=editorState();
        // A same-project restore replaces the whole draft. Check every changed
        // file before consuming the only backup, even if another tab is active.
        author.checkHistory(new EditorHistory.Change(before,new EditorHistory.State(p,Project.ENTRY,0,0,"",rate)));
        if(!backup())throw new IOException("无法保留原工作区");
        applyDraft(p,before);
    }
    private void applyDraft(Project p,EditorHistory.State before){
        loadDraft(p,before.project().name.equals(p.name));
        recordEdit(before);
        persist();
    }
    void restoreTaskDraft(StudioOperator.Snapshot old){
        var before=editorState();
        loadDraft(old.project().copy(),before.project().name.equals(old.project().name));
        setInput(old.input());setRate(old.fps());select(old.tab());
        recordEdit(before);
        persist();
    }
    void openSaved(Project p){
        if(controls.clicking()){
            if(operator.active()||Build.VERSION.SDK_INT<36)controls.reject("请使用 workspace(op=open,name=工程名) 打开存档");
            else StudioFunctions.openSaved(this,p);
            return;
        }
        beforeSwitch(getString(R.string.ui_open,p.name),false,true,()->{
            // Saving before reopening the same name changes the target.
            Project latest=Project.load(this,p.key());
            if(latest==null){hint(getString(R.string.ui_cannot_read_project_current_work_kept));return;}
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
        return getString(R.string.draft_notice,project.name);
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
                hint(getString(R.string.ui_project_changed_switch_canceled));return;
            }
            if(!saveFirst||save())next.run();
        };
        var dialog=StudioControls.dialog(this,StudioControls.RISK|(library?StudioControls.LIBRARY:0)).setTitle(risk?getString(R.string.ui_unsaved_project):action)
            .setMessage(risk?action+"\n\n"+draftNotice():getString(R.string.ui_restoring_this_backup_will_replace_it))
            .setNegativeButton(getString(R.string.ui_cancel),null)
            .setPositiveButton(risk?getString(R.string.ui_discard_and_continue):getString(R.string.ui_restore),(d,i)->proceed.accept(false));
        if(risk)dialog.setNeutralButton(getString(R.string.ui_save_and_continue),(d,i)->proceed.accept(true));
        dialog.show();
    }
    private void showFile(String name){
        history.boundary();
        changing=true;tab=name;
        ui.editor.sourceBudget(project.sourceBudget(name));
        ui.editor.plainText=Project.document(name)||ApkManifest.FILE.equals(name);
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
    Project savedSnapshot(){return savedRevision==null?null:savedRevision.copy();}
    void restoreTaskFile(String path){
        if(!tab.equals(path)&&project.files.containsKey(path)&&!Project.binaryFile(path)&&!Project.document(path))
            showFile(path);
    }
    boolean changedFile(String path){return changedPaths.contains(path);}
    private static boolean emptyDraft(Project p){
        return p.onDevice()&&p.window.equals(WindowSettings.DEFAULT)&&p.name.matches("(?:未命名|Untitled)(?: [0-9]+)?")&&p.folders.isEmpty()
            &&p.files.size()==1&&"".equals(p.source());
    }
    private Project blankWorkspace(){
        String base=getString(R.string.untitled),name=base;
        for(int i=2;getFileStreamPath(Project.key(name)).exists();i++)name=base+" "+i;
        return new Project(name,"cpp",Map.of(Project.ENTRY,""));
    }
    // Do not call open()/backup(): the discarded contents must not become the recovery copy.
    boolean discardDraft(){
        if(!dirty)return false;
        Project discarded=current();
        Project saved=Project.load(this,discarded.key());
        if(saved==null&&getFileStreamPath(discarded.key()).exists()){
            hint(getString(R.string.ui_cannot_read_saved_project_draft_kept));
            return false;
        }
        Project previous=Project.load(this,"before.json");
        boolean duplicate=previous!=null&&previous.name.equals(discarded.name)
            &&previous.sameContents(discarded);
        Project next=saved;
        if(saved==null&&previous!=null&&!duplicate){
            // Consume the previous workspace in the same atomic operation as restoring it.
            try{
                java.nio.file.Files.move(getFileStreamPath("before.json").toPath(),
                    getFileStreamPath("work.json").toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }catch(IOException e){
                hint(getString(R.string.ui_cannot_restore_previous_project_draft_kept));
                return false;
            }
            next=previous;
        }else{
            if(duplicate&&!deleteFile("before.json")){
                hint(getString(R.string.ui_cannot_remove_duplicate_draft_workspace_kept));
                return false;
            }
            if(next==null)next=blankWorkspace();
            if(!store(next,"work.json"))return false;
        }
        main.removeCallbacks(autosave);
        // Only invalidate after recovery succeeded. A later same-name draft
        // must not be able to redo content the user explicitly discarded.
        history.forget(discarded.name);
        if(saved!=null)load(saved);else loadDraft(next);
        hint(saved!=null?getString(R.string.ui_saved_version_restored):getString(R.string.ui_draft_discarded));
        return true;
    }
    boolean deleteSaved(String key){return deleteSaved(key,false);}
    boolean deleteSaved(String key,boolean confirmedGit){
        // Only named saves may be removed. The editor and previous workspace are separate.
        if(!key.matches("saved-[a-f0-9]{64}\\.json"))return false;
        File repo=GitStore.directory(this,key);
        if(repo.exists()){
            if(!confirmedGit||controls.clicking())return false;
            try{GitJournal.delete(this,key);}
            catch(IOException failed){return false;}
        }else if(!deleteFile(key))return false;
        history.forgetKey(key);
        ui.updateHistory();
        Tags.forgetProject(this,key);
        ProjectShortcuts.forget(this,key);
        if(project.key().equals(key)){
            compareWith(null);
            if(ui.diff.active())ui.setConsolePage(false);
        }
        return true;
    }
    // A named save advances the comparison base. Persisting work.json alone never does.
    private void saveProject(Project snapshot)throws IOException{
        snapshot.save(this);
        history.boundary();
        main.removeCallbacks(autosave);
        compareWith(snapshot);
        if(ui.diff.active())ui.setConsolePage(false);
    }
    boolean gitVisible(){return git!=null&&git.active();}
    boolean canUseProjectTools(){
        return foreground()&&!controls.clicking()&&!gitVisible()&&!ui.commandsVisible();
    }
    void gitCommand(List<String> args){
        if(!ui.commandsVisible()||!foreground||controls.clicking()||operator.active()||gitVisible())return;
        gitEpoch++;
        git.command(ui.commands,args);
    }
    void git(){
        if(gitVisible())return;
        if(ui.commandsVisible())ui.setConsolePage(true);
        // A pending download must not open a review over private Git controls.
        operator.revokeWeb();
        controls.clear();
        gitEpoch++;
        git.show();
    }
    private void saveChecked(Project snapshot)throws IOException{
        snapshot.checkSaveTarget(this,savedRevision);
        saveProject(snapshot);
        if(ui.onPage(Page.PROJECTS))projects();
    }
    void saveForGit(Project snapshot)throws IOException{
        if(!unchanged(snapshot))throw new IOException(getString(R.string.git_changed));
        saveChecked(snapshot);
    }
    interface GitUpdate { void publish()throws Exception; }
    void publishGit(Project snapshot,GitUpdate change)throws Exception{
        if(!unchanged(snapshot))throw new IOException(getString(R.string.git_changed));
        snapshot.checkSaveTarget(this,savedRevision);
        GitJournal.publish(this,snapshot,change);
        main.removeCallbacks(autosave);
        compareWith(snapshot);
        if(ui.diff.active())ui.setConsolePage(false);
        if(ui.onPage(Page.PROJECTS))projects();
    }
    // Incoming trees have already passed Project.check on the worker. Only
    // publish the branch change after both local manifests can be written.
    void applyGit(Project next,GitUpdate update)throws Exception{applyGit(next,update,null);}
    void applyGit(Project next,GitUpdate update,EditGuard author)throws Exception{
        Project old=current().copy();
        boolean replacing=next.name.equals(old.name);
        if(replacing){
            if(dirty)throw new IOException(getString(R.string.git_dirty));
            next.checkSaveTarget(this,savedRevision);
        }else if(getFileStreamPath(next.key()).exists())throw new IOException(getString(R.string.ui_project_name_already_in_use));
        if(!backup())throw new IOException(getString(R.string.git_error));
        // Mark the incoming tree before publication, so process death after HEAD cannot skip review.
        GitActions.imported(this,next);
        GitJournal.publish(this,next,update);
        if(author!=null){
            if(!modify(next,Project.ENTRY,author))throw new IOException(getString(R.string.git_error));
            compareWith(next);
        }else{
            operator.interrupt(getString(R.string.git_changed));
            load(next);
        }
    }
    // One checkpoint per accepted built-in task, before the first model request.
    // Do not turn an in-task supplement, tool callback or build into a new checkpoint.
    boolean checkpointForAgent(){
        try{
            saveChecked(current().copy());
            return true;
        }catch(IOException failure){
            hint(getString(R.string.agent_checkpoint_failed,failure.getMessage()));
            return false;
        }
    }
    boolean save(){
        if(controls.clicking()&&operator.chatting()){
            controls.reject("请使用工程保存动作。默认保留草稿，只有用户明确要求保存时才更新存档。");
            return false;
        }
        try{
            if(operator.chatting())saveChecked(current().copy());
            else saveProject(current());
            hint(getString(R.string.ui_saved)+project.name);
            return true;
        }catch(IOException e){hint(e.getMessage());return false;}
    }
    void saveForBuild(Project snapshot)throws IOException{
        if(!unchanged(snapshot))throw new IOException(getString(R.string.ui_project_changed_run_again));
        try{
            saveChecked(snapshot);
        }catch(IOException e){
            throw new IOException(getString(R.string.build_save_failed,e.getMessage()),e);
        }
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
        var dialog=ui.editDialog(title,input,input,"").setNegativeButton(getString(R.string.ui_cancel),null)
            .setPositiveButton(getString(R.string.ui_ok),null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            dialog.dismiss();
            reply.accept(input.getText().toString().trim());
        }));
        ui.showEditor(dialog);
    }
    void renameDialog(String name){
        if(controls.clicking()){controls.reject("请使用 workspace(op=rename_project,name=原名,to=新名)");return;}
        ask(getString(R.string.rename_project),name,next->{
            if(!foreground()||name.equals(next))return;
            try{renameProject(name,next,false);}
            catch(IOException ex){hint(ex.getMessage());}
        });
    }
    boolean renameProject(String name,String next,boolean agent)throws IOException{
        if(!foreground()||controls.clicking()||gitVisible()||deviceActive()||runFiles.transferring()||apkExport.building()
                ||(!agent&&operator.active()))throw new IOException(getString(R.string.ui_workspace_changed_or_busy));
        boolean active=projectName().equals(name);
        Project draft=active?current().copy():null;
        if(active)draft.checkSaveTarget(this,savedRevision);
        Project baseline=ProjectRename.rename(this,name,next,draft);
        history.forget(name);history.forget(next);
        if(active){
            main.removeCallbacks(autosave);
            ++readId;gitEpoch++;controls.clear();resetRunConfirmation();
            Project renamed=draft.renamed(next);
            assistant.workspaceChanging(renamed);
            if(Build.VERSION.SDK_INT>=36)StudioFunctions.workspaceChanged();
            operator.revokeWeb();skills.clear();RunDirectory.clear(this);deviceRunner.reset();recent=null;
            project=renamed;
            history.open(renamed);
            ui.updateHistory();
            ui.explorer.bind(renamed);
            if(baseline==null)openedFiles=renamed.copy().files;
            compareWith(baseline);
            assistant.codex.refreshSkills(renamed);
        }
        if(ui.onPage(Page.PROJECTS))projects();
        return active;
    }
    void named(String stem){
        ask(stem==null?getString(R.string.ui_save_as):getString(R.string.ui_new_project),stem==null?project.name+getString(R.string.ui_copy):getString(R.string.ui_my_projects),name->{
            Project base=stem==null?current():Project.sample(this,stem,"Hello");
            Project p=base.renamed(name);
            try{p.check();}catch(IOException e){hint(e.getMessage());return;}
            if(getFileStreamPath(p.key()).exists()){hint(getString(R.string.ui_project_name_already_in_use));return;}
            Runnable create=()->{
                if(getFileStreamPath(p.key()).exists()){hint(getString(R.string.ui_project_name_already_in_use));return;}
                if(!backup()||!store(p,p.key()))return;
                history.forget(p.name);
                load(p);persist();hint(getString(R.string.ui_saved)+p.name);
            };
            if(stem==null)create.run();else beforeSwitch(getString(R.string.ui_create,name),false,create);
        });
    }
    void configureWindow(Project target,WindowSettings settings){
        if(target!=project||project.window.equals(settings))return;
        var before=editorState();
        project.window=settings;
        recordEdit(before);
        refreshChanges();
        persist();
        if(ui.onPage(Page.PROJECTS))projects();
    }
    void projects(){
        hideKeyboard();
        ui.showPage(Page.PROJECTS,new ProjectPanel(this,ui).page());
    }
    void newProject(){
        named("ondevice/hello");
    }
    void restoreWorkspace(){
        if(controls.clicking()&&(operator.keepTaskBackup()||
                Build.VERSION.SDK_INT>=36&&StudioFunctions.keepTaskBackup(this))){
            controls.reject("请通过工程列表或 open 返回暂存工程");return;
        }
        Project previous=Project.load(this,"before.json");
        if(previous==null){hint(getString(R.string.ui_no_project_to_restore));return;}
        String label=previous.name.equals(project.name)?getString(R.string.restore_previous_version,previous.name):getString(R.string.ui_restore_previous_project,previous.name);
        beforeSwitch(label,true,true,()->open(previous));
    }
    void samples(){hideKeyboard();ui.showPage(Page.SAMPLES,examples.page());}
    void codePage(){hideKeyboard();ui.showPage(Page.CODE,null);}
    void openConsole(){
        if(ui.consolePage&&!ui.commandsVisible())return;
        hideKeyboard();
        ui.setConsolePage(true);
    }
    int ratePreference(){return rate;}
    void setRate(int fps){
        if(!RATES.contains(fps))throw new IllegalArgumentException(getString(R.string.ui_choose_0_30_60_90_or));
        history.boundary();
        rate=fps;
        ui.updateHistory();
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
            labels[i]=fps==0?getString(R.string.ui_display_refresh_limit):fps+" FPS";
        }
        LinearLayout header=ui.box(true,0);
        ui.pad(header,22,16,18,6);
        header.addView(ui.label(getString(R.string.ui_target_fps_display)+Math.round(getDisplay().getRefreshRate())+" Hz",17,INK,true));
        TextView note=ui.label(getString(R.string.ui_this_affects_the_flat_viewport_vr),12,MUTED,false);
        note.setSingleLine(false);ui.pad(note,0,6,0,0);header.addView(note);
        return StudioControls.dialog(this,StudioControls.NORMAL).setCustomTitle(header)
            .setSingleChoiceItems(labels,RATES.indexOf(rate),(dialog,index)->{
                setRate(RATES.get(index));
                dialog.dismiss();
            }).setNegativeButton(getString(R.string.ui_cancel),null).show();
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
        Project copy=examples.copy(stem,title);
        history.forget(copy.name);
        load(copy);
        compareWith(null);
    }
    void example(String stem,String title,String anchor){
        if(!backup())return;
        loadCopy(stem,title);
        if(stem.equals("ondevice/fullscreen"))select(Project.FRAG);
        if(stem.equals("ondevice/input")){standardInput="15 27\n";ui.stdin.setText(getString(R.string.ui_input_present));}
        persist();
        if(!anchor.isBlank())focus(anchor);
    }
    void focus(String anchor){
        if(anchor.isBlank())return;
        select(Project.ENTRY);
        int index=ui.editor.getText().toString().indexOf(anchor);
        if(index<0){hint(getString(R.string.ui_code_unavailable_reopen_the_triangle_example));return;}
        ui.editor.reveal(index);
    }
    void setInput(String value){
        if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16384)
            throw new IllegalArgumentException(getString(R.string.ui_input_exceeds_16_kib));
        history.boundary();
        standardInput=value;ui.stdin.setText(value.isEmpty()?getString(R.string.ui_input):getString(R.string.ui_input_present));
        ui.updateHistory();
    }
    String standardInput(){return standardInput;}
    void input(){
        EditText text=new EditText(this);
        text.setGravity(Gravity.START|Gravity.TOP);
        text.setMinLines(3);text.setMaxLines(7);
        text.setTypeface(Typeface.MONOSPACE);
        text.setHint(getString(R.string.ui_example_15_27_one_or_more));
        text.setText(standardInput);
        text.setSelection(text.length());
        AlertDialog dialog=ui.editDialog(getString(R.string.ui_standard_input_stdin),text,text,
                getString(R.string.ui_each_run_reads_from_the_beginning))
            .setNegativeButton(getString(R.string.ui_cancel),null).setNeutralButton(getString(R.string.ui_apply),null).setPositiveButton(getString(R.string.ui_run),null).create();
        dialog.setOnShowListener(ignore->{
            for(int id:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL}){
                dialog.getButton(id).setOnClickListener(v->{
                    String value=text.getText().toString();
                    if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16384){text.setError(getString(R.string.ui_input_exceeds_16_kib));return;}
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
    private EditorHistory.State editorState(){
        return new EditorHistory.State(project.copy(),tab,ui.editor.getSelectionStart(),
            ui.editor.getSelectionEnd(),standardInput,rate);
    }
    private void recordEdit(EditorHistory.State before){
        history.record(before,editorState());
        ui.updateHistory();
    }
    boolean canEditHistory(boolean forward){
        return foreground&&(operator==null||!operator.active())&&history.available(forward,standardInput,rate);
    }

    // UI, shortcuts and the authorized editor action use the same whole-draft
    // operation. Never advance a cursor on a failed or stale replacement.
    boolean editHistory(boolean forward,EditGuard author)throws IOException{
        if(!foreground||replaying||controls.clicking())return false;
        if(author==null&&(operator.active()||assistant.preparing()||AiRequestService.busy()||gitVisible()||
            Build.VERSION.SDK_INT>=36&&StudioFunctions.dispatching()))
            throw new IOException(getString(R.string.ui_workspace_changed_or_busy));
        var change=history.next(forward);
        if(change==null)return false;
        if(!change.matches(current(),standardInput,rate))
            throw new IOException(getString(R.string.ui_workspace_changed_or_busy));
        if(author!=null)author.checkHistory(change);
        var target=change.to();
        var next=target.project().copy();
        replaying=true;
        try{
            if(!modify(next,target.tab(),author))return false;
            controls.clear();
            if(Build.VERSION.SDK_INT>=36)StudioFunctions.historyChanged();
            if(change.inputChanged())setInput(target.input());
            if(change.rateChanged())setRate(target.fps());
            if(tab.equals(target.tab())){
                int length=ui.editor.length();
                ui.editor.setSelection(Math.max(0,Math.min(length,target.start())),Math.max(0,Math.min(length,target.end())));
            }
            if(author==null)for(String path:EditGuard.differences(change.from().project(),next))
                operator.manualEdit(path);
            history.moved(forward);
            return true;
        }finally{
            replaying=false;
            ui.updateHistory();
        }
    }
    boolean modify(Project p,String name){return modify(p,name,null);}
    boolean modify(Project p,String name,EditGuard author){
        if(controls.clicking()){
            Project before=current();
            if(before.files.entrySet().stream().anyMatch(e->Project.document(e.getKey())&&!e.getValue().equals(p.files.get(e.getKey()))))return false;
            if(!operator.prepareUiEdit(p))return false;
        }
        try{p.check();}catch(IOException e){hint(e.getMessage());return false;}
        var before=replaying?null:editorState();
        boolean keepEditing=operator.preserveEditor()&&p.files.containsKey(tab);
        boolean keepDiff=keepEditing&&ui.diff.active(),stacked=ui.diff.split;
        if(keepEditing){
            name=tab;
            positions.put(tab,Math.max(0,ui.editor.getSelectionStart()));
            scroll.put(tab,ui.editor.getScrollY());
        }
        boolean keep=ui.collapsed;
        if(!p.key().equals(project.key())){
            assistant.workspaceChanging(p);
            resetRunConfirmation();
            if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.workspaceChanged();
        }else if(Build.VERSION.SDK_INT>=36)StudioFunctions.modified(project,p,author);
        boolean metadataOnly=project.sameCode(p);
        skills.recheck(p);
        if(!metadataOnly){stop();deviceRunner.reset();confirmedRevision="";recent=null;}
        project=p;
        compareWith(savedRevision);
        if(metadataOnly)ui.explorer.bind(p);
        else{clearLog();ui.showProject(p,examples.preview(p));}
        if(keep&&ui.graphics)ui.setCollapsed(true);
        if(keepEditing&&p.files.get(tab).contentEquals(ui.editor.getText())){
            ui.editor.sourceBudget(project.sourceBudget(tab));
            ui.highlight(p,tab,dirty);
        }else showFile(name);
        assistant.codex.refreshSkills(p);
        if(keepDiff)showFileDiff(stacked);
        if(before!=null)recordEdit(before);
        persist();
        if(metadataOnly)return true;
        ui.device.setText(getString(R.string.ui_idle));
        ui.report(getResources().getQuantityString(R.plurals.file_count,p.files.size(),p.files.size()),getString(R.string.ui_rebuild_on_next_run),LILAC);
        return true;
    }
    void options(){
        var items=new java.util.ArrayList<>(List.of(getString(R.string.ui_vulkan_support),getString(R.string.ui_openxr_support),getString(R.string.language),getString(R.string.ui_about_app),getString(R.string.build_force_run),getString(R.string.git_title)));
        items.add(getString(R.string.browser_personal));
        items.add(getString(R.string.feedback_title));
        controlMenu(getString(R.string.app_name),items,StudioControls.NORMAL,i->{
            switch(i){
                case 0 -> capabilities(false);
                case 1 -> capabilities(true);
                case 2 -> chooseLanguage();
                case 3 -> about();
                case 4 -> runCurrent(true);
                case 5 -> {
                    if(controls.clicking())controls.reject("本地 Git 请用 git_status 等工具。本人管理身份和远端用 open_git");
                    else git();
                }
                case 7 -> {
                    // Navigation can open an empty form. No control channel may inspect or submit it.
                    if(!foreground()||feedback!=null)return;
                    feedback=new FeedbackPanel(this,()->feedback=null);
                    feedback.open();
                }
                case 6 -> {
                    if(controls.clicking())controls.reject("请用 browser_open 请求使用浏览器，当前标签需本人确认。");
                    else operator.browser.pages.openPersonal();
                }
            }
        });
    }
    private boolean english;
    String language(){
        var selected=getSystemService(android.app.LocaleManager.class).getApplicationLocales();
        return selected.isEmpty()?"system":selected.get(0).getLanguage().equals("zh")?"zh":"en";
    }
    void language(String target){
        if(!target.equals(language()))getSystemService(android.app.LocaleManager.class)
            .setApplicationLocales(android.os.LocaleList.forLanguageTags(switch(target){
                case "zh" -> "zh-Hans";
                case "en" -> "en";
                case "system" -> "";
                default -> throw new IllegalArgumentException();
            }));
    }
    private void chooseLanguage(){
        int current=List.of("system","zh","en").indexOf(language());
        var names=new String[]{getString(R.string.follow_system),"简体中文","English"};
        StudioControls.dialog(this,StudioControls.NORMAL).setTitle(R.string.language)
            .setSingleChoiceItems(names,current,(dialog,i)->{
                dialog.dismiss();
                language(List.of("system","zh","en").get(i));
            }).setNegativeButton(R.string.ui_cancel,null).show();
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
        names.addView(ui.label(getString(R.string.app_name),20,INK,true),ui.params(ui.match,28));
        names.addView(ui.label(version,13,MINT,false),ui.params(ui.match,22));
        row.addView(names,ui.weight(true,1));
        content.addView(row,ui.params(ui.match,54));
        var intro=ui.label(getString(R.string.ui_about_intro),14,MUTED,false);
        intro.setSingleLine(false);intro.setEllipsize(null);intro.setLineSpacing(ui.dp(3),1);
        ui.pad(intro,0,16,0,15);
        content.addView(intro,ui.params(ui.match,ui.wrap));
        var limits=ui.label(getString(R.string.project_capacity,Project.MAX_FILES,Project.MAX_FOLDERS,
            Project.SOURCE_LIMIT>>20,RunFiles.MAX_ENTRIES),13,MUTED,false);
        limits.setSingleLine(false);limits.setEllipsize(null);
        ui.pad(limits,0,0,0,10);
        content.addView(limits,ui.params(ui.match,ui.wrap));
        var author=ui.box(false,PANEL);
        author.addView(ui.label(getString(R.string.ui_author_github),13,LILAC,true),ui.weight(true,1));
        author.addView(ui.label("SeamusBao666",14,INK,true),ui.params(ui.wrap,40));
        content.addView(author,ui.params(ui.match,40));
        var licenses=ui.action(getString(R.string.codex_licenses),MINT,"",v->CodexLicenses.show(this));
        content.addView(licenses,ui.params(ui.match,48));
        if(BuildConfig.PLAY){
            var privacy=ui.action(getString(R.string.play_privacy),MINT,"",v->PlayPrivacy.show(this));
            content.addView(privacy,ui.params(ui.match,48));
        }
        var view=new ScrollView(this);
        view.addView(content);
        StudioControls.dialog(this,StudioControls.NORMAL).setView(view).setNegativeButton(getString(R.string.ui_close),null)
            .setPositiveButton(getString(R.string.ui_source_code),(d,i)->{
                try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/SeamusBao666/VulkanStudio")));}
                catch(ActivityNotFoundException e){hint(getString(R.string.ui_no_browser_found));}
            }).show();
    }
    void stopButton(){stop();}
    void ai(){
        if(ui.onPage(Page.AI))return;
        hideKeyboard();ui.showPage(Page.AI,assistant.page(false));
    }
    void inspect(){
        JSONObject d=diagnostic(recent);
        if(d==null){hint(getString(R.string.ui_no_errors_to_inspect));return;}
        String f=d.optString("file",Project.ENTRY);
        String msg=recent.optString("compilerStderr",recent.optString("stderr",""));
        if(msg.isEmpty())msg=d.optString("message","");
        StudioControls.dialog(this,StudioControls.NORMAL).setTitle(getString(R.string.ui_diagnostics)+f).setMessage(msg)
            .setPositiveButton(getString(R.string.ui_locate),(dialog,i)->{select(f);ui.editor.jump(d.optInt("line",1),d.optInt("column",1));})
            .setNeutralButton(getString(R.string.ui_ai_fix),(dialog,i)->repair()).show();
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
        if(snapshot.onDevice()&&snapshot.hasDocuments()){
            TextView compat=ui.action(getString(R.string.skill_compat),MINT,"",v->{
                dialog.dismiss();share(snapshot.codeOnly(),false);
            });
            compat.setBackground(ui.touch(0xff203c40,10));
            panel.addView(compat,ui.params(ui.match,44));
        }
        if(activeProject&&!operator.active()&&!ui.onPage(Page.AI)){
            TextView ai=ui.action(getString(R.string.ui_create_a_package_for_ai_with),MINT,"",v->{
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
        String note=log?getString(R.string.ui_include_diagnostics_and_console_input_and):large?
            getString(R.string.ui_use_zip_for_large_projects_to):
            getString(R.string.ui_import_directly_or_send_to_ai);
        if(!log&&snapshot.hasDocuments())
            note+="\n"+getString(R.string.skill_full_export);
        TextView heading=ui.label(log?getString(R.string.ui_debug_log):snapshot.name,17,INK,true);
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
        TextView send=ui.action(log?getString(R.string.ui_share_log):getString(R.string.ui_share)+label,MINT,"share",v->{
            dialog.dismiss();sendFile(snapshot,type);
        });
        boolean privateFiles=!log&&snapshot.hasDocuments();
        if(privateFiles)controls.protect(send);
        else controls.sensitive(send,getString(R.string.ui_open_android_sharing_to_send)+label+"？");
        send.setBackground(ui.touch(0xff203c40,10));
        actions.addView(send,ui.weight(true,1));
        actions.addView(new Space(this),ui.params(10,ui.match));
        TextView save=ui.action(getString(R.string.ui_save_prefix)+label,LILAC,"save",v->{dialog.dismiss();saveFile(snapshot,type);});
        if(privateFiles)controls.protect(save);
        else controls.sensitive(save,getString(R.string.ui_export)+label+getString(R.string.ui_outside_the_app));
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
                    try{startActivity(Intent.createChooser(send,type==ShareFormat.LOG?getString(R.string.ui_share_log):getString(R.string.ui_share_project)));}
                    catch(ActivityNotFoundException e){hint(getString(R.string.ui_no_app_can_receive_this_file));}
                });
            }catch(Exception e){main.post(()->hint(getString(R.string.ui_cannot_share)+e.getMessage()));}
        },"Share").start();
    }
    void saveFile(Project p,ShareFormat type){
        if(type!=ShareFormat.LOG)try{p.check();}catch(IOException e){hint(e.getMessage());return;}
        exporting=new Export(p,type,type==ShareFormat.LOG?debugText():null);
        try{
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(type.mime).putExtra(Intent.EXTRA_TITLE,p.name+type.title),SAVE_PROJECT);
        }catch(ActivityNotFoundException e){exporting=null;hint(getString(R.string.ui_no_file_manager_found));}
    }
    void pick(){
        try{
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE),1);
        }catch(ActivityNotFoundException e){hint(getString(R.string.ui_no_file_picker_available_share_to));}
    }
    void savePackage(Uri uri,String name,String mime){
        packageToSave=uri;
        try{
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime).putExtra(Intent.EXTRA_TITLE,name),SAVE_AI_PACKAGE);
        }catch(ActivityNotFoundException e){packageToSave=null;hint(getString(R.string.ui_no_file_manager_found));}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(FeedbackPanel.handles(request)){
            if(feedback!=null)feedback.saved(request,result==RESULT_OK?data:null);
            return;
        }
        if(apkExport.receive(request,result==RESULT_OK&&data!=null?data.getData():null))return;
        if(deviceRunner.documentResult(request,result==RESULT_OK?data:null))return;
        if(skillPanel.receive(request,result==RESULT_OK&&data!=null?data.getData():null))return;
        if(request==LibraryPicker.PICK){
            libraries.picker.receive(result==RESULT_OK&&data!=null?data.getData():null);return;
        }
        if(request==RunFilePanel.LOCATE)return;
        if(request==RunFilePanel.PICK){
            runFiles.receive(result==RESULT_OK&&data!=null?data.getData():null);return;
        }
        if(request==StudioOperator.SPEECH){operator.dictated(result,data);return;}
        if(request==SAVE_AI_PACKAGE){
            Uri src=packageToSave,dst=data==null?null:data.getData();
            packageToSave=null;
            if(result!=RESULT_OK)return;
            if(src==null||dst==null||!"content".equals(dst.getScheme())){hint(getString(R.string.ui_save_the_package_again));return;}
            new Thread(()->{
                try(InputStream in=getContentResolver().openInputStream(src);
                    OutputStream out=getContentResolver().openOutputStream(dst,"wt")){
                    in.transferTo(out);
                }catch(Exception e){main.post(()->hint(getString(R.string.ui_cannot_save_package)+e.getMessage()));return;}
                main.post(()->hint(getString(R.string.ui_package_saved_attach_it_in_your)));
            },"Save-AI-ZIP").start();
            return;
        }
        if(request==AiScreenshot.PICK||request==AiScreenshot.CAMERA){
            assistant.imagePicked(request,result==RESULT_OK?data:null);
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
            if(!"content".equals(uri.getScheme())){hint(getString(R.string.ui_file_requires_permission));return;}
            new Thread(()->{
                try{
                    try(OutputStream stream=getContentResolver().openOutputStream(uri,"wt")){
                        if(stream==null)throw new IOException(getString(R.string.ui_cannot_write_target_file));
                        item.format.writeProject(item.project,item.log,stream);
                    }
                    main.post(()->hint(getString(R.string.ui_saved)+item.project.name+item.format.title));
                }catch(Exception e){main.post(()->hint(getString(R.string.ui_cannot_save)+e.getMessage()));}
            },"Export").start();
        }
    }
    @Override public void onNewIntent(Intent i){super.onNewIntent(i);onExternalIntent(i);}
    private void onExternalIntent(Intent i){
        if(i==null)return;
        try{
            if(ProjectShortcuts.OPEN.equals(i.getAction())){
                var saved=ProjectShortcuts.resolve(this,i);
                if(saved==null){hint(getString(R.string.pin_missing));return;}
                if(ui.full)full(false);
                if(saved.key().equals(project.key()))codePage();
                else openSaved(saved);
            }else if(AiRequestService.OPEN.equals(i.getAction()) && AiRequestService.available()){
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
        }catch(RuntimeException e){hint(getString(R.string.ui_cannot_read_shared_content));}
    }
    void pasteProject(String text){
        if(text==null||text.isBlank()){hint(getString(R.string.ui_copy_a_json_patch_project_json));return;}
        read(null,text);
    }
    private void read(Uri uri,String text){
        if(uri==null&&text==null||uri!=null&&!"content".equals(uri.getScheme())){hint(getString(R.string.ui_file_or_text_requires_permission));return;}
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
                    previewImport(incoming,base,id,false,()->{});
                });
            }catch(Exception e){main.post(()->{
                if(isDestroyed()||isFinishing()||id!=readId)return;
                importDialog=StudioControls.dialog(this,StudioControls.NORMAL).setTitle(getString(R.string.ui_import_canceled_project_kept))
                    .setMessage(e.getMessage()).setPositiveButton(getString(R.string.ui_choose_file),(d,i)->pick())
                    .setNegativeButton(getString(R.string.ui_close),null).show();
                importDialog.setOnDismissListener(dialog->{if(importDialog==dialog)importDialog=null;});
            });}
        },"Import").start();
    }
    boolean unchanged(Project base){
        Project p=current();
        return p.name.equals(base.name)&&p.sameContents(base);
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
    void reviewChat(Project.Incoming incoming,boolean bound,boolean currentVersion,Runnable applied){
        if(!foreground||controls.clicking()||operator.active()||AiRequestService.busy())return;
        if(bound&&!currentVersion){hint(getString(R.string.ai_patch_stale));return;}
        if(importDialog!=null)importDialog.dismiss();
        previewImport(incoming,current().copy(),++readId,!currentVersion,applied);
    }
    private boolean validReview(Project base,int id){
        if(foreground&&!controls.clicking()&&!operator.active()&&id==readId&&unchanged(base))return true;
        hint(getString(R.string.ui_workspace_changed_import_again));return false;
    }
    private void showReview(AlertDialog.Builder builder){
        importDialog=builder.show();
        for(int which:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL}){
            var button=importDialog.getButton(which);
            if(button!=null)button.setFilterTouchesWhenObscured(true);
        }
        importDialog.setOnDismissListener(dialog->{if(importDialog==dialog)importDialog=null;});
    }
    private void previewImport(Project.Incoming incoming,Project base,int id,boolean stale,Runnable applied){
        if(!validReview(base,id))return;
        Project received=incoming.project();
        if(received==null){
            showReview(new AlertDialog.Builder(this).setTitle(R.string.ui_import_reply)
                .setMessage(incoming.message()).setPositiveButton(R.string.ui_close,null));
            return;
        }
        if(!incoming.patch()&&received.missingLocalFiles(base)){
            showReview(new AlertDialog.Builder(this).setTitle(R.string.ai_keep_local)
                .setMessage(R.string.ai_missing_local).setNegativeButton(android.R.string.cancel,null)
                .setNeutralButton(R.string.skill_original,(d,i)->reviewImport(incoming,base,id,stale,applied))
                .setPositiveButton(R.string.skill_merge,(d,i)->{
                    if(!validReview(base,id))return;
                    try{reviewImport(new Project.Incoming(received.preserveLocalFiles(base),null,incoming.message()),
                        base,id,stale,applied);}
                    catch(IOException e){hint(e.getMessage());}
                }));
            return;
        }
        reviewImport(incoming,base,id,stale,applied);
    }
    private void reviewImport(Project.Incoming incoming,Project base,int id,boolean stale,Runnable applied){
        if(!validReview(base,id))return;
        Project p=incoming.project();
        JSONArray edits=incoming.edits();
        StringBuilder report=new StringBuilder();
        if(stale)report.append(getString(R.string.ai_full_stale)).append("\n\n");
        if(!incoming.message().isBlank())report.append(excerpt(incoming.message(),480)).append("\n\n");
        if(edits!=null){
            report.append(edits.length()).append(getString(R.string.ui_edits_version_and_original_text_verified));
            for(int index=0;index<edits.length();index++){
                JSONObject edit=edits.optJSONObject(index);
                report.append("\n").append(edit.optString("path")).append('\n')
                    .append(previewEdit(edit.optString("old"),edit.optString("new"))).append('\n');
            }
        }else{
            report.append(p.files.size()).append(getString(R.string.ui_files_compared_to)).append(base.name).append(getString(R.string.ui_comparison_end));
            var missing=new ArrayList<>(base.files.keySet());
            missing.removeAll(p.files.keySet());
            if(!missing.isEmpty())report.append(getString(R.string.ui_missing_project_files)).append(missing.size()).append(getString(R.string.ui_original_files_n))
                .append(String.join("、",missing)).append('\n');
            for(var file:p.files.entrySet()){
                String path=file.getKey(),old=base.files.get(path);
                report.append('\n').append(old==null?getString(R.string.ui_added):old.equals(file.getValue())?getString(R.string.ui_same):getString(R.string.ui_modified)).append(path);
            }
            report.append("\n\nmain.cpp\n").append(excerpt(p.source(),1200));
        }
        var review=new AlertDialog.Builder(this).setTitle((edits==null?getString(R.string.ui_import):getString(R.string.ui_apply_patch))+p.name)
            .setMessage(getString(R.string.ui_a_backup_will_be_made_saved)+(atRisk()?draftNotice()+"\n":"")+"\n"+report)
            .setPositiveButton(edits==null?getString(R.string.ui_load_only):getString(R.string.ui_apply_changes),(d,i)->{
                if(importDialog!=d||!validReview(base,id))return;
                open(p);
                if(project==p)applied.run();
            }).setNegativeButton(getString(R.string.ui_cancel),null);
        if(edits==null)review.setNeutralButton(R.string.ui_save_as,(d,i)->{
            if(importDialog!=d||!validReview(base,id))return;
            ask(getString(R.string.ui_save_as),p.name+getString(R.string.ui_copy),name->{
                if(!validReview(base,id))return;
                Project copy=p.renamed(name);
                try{copy.check();}catch(IOException e){hint(e.getMessage());return;}
                if(copy.key().equals(base.key())||getFileStreamPath(copy.key()).exists()){
                    hint(getString(R.string.ui_project_name_already_in_use));return;
                }
                if(store(copy,copy.key()))hint(getString(R.string.ui_saved)+copy.name);
            });
        });
        showReview(review);
    }
    void pending(String title){
        ui.report(getString(R.string.ui_waiting_for_agent)+title,getString(R.string.ui_keep_studio_in_the_foreground_code),MINT);
    }
    JSONObject report(){return recent==null?status():recent;}
    // Status access alone never discloses console input, logs or compiler source excerpts.
    JSONObject executionStatus(){
        JSONObject live=deviceRunner.executionStatus();
        if(live!=null)return live;
        if(recent==null)return obj("phase","idle");
        return obj("phase","finished","status",recent.opt("status"),"operation",recent.opt("operation"),
            "id",recent.opt("id"),"executed",recent.optBoolean("executed"),"exitCode",recent.opt("exitCode"),
            "buildReused",recent.opt("buildReused"),"compileMs",recent.opt("compileMs"),"runMs",recent.opt("runMs"));
    }
    int gitEpoch(){return gitEpoch;}
    boolean foreground(){return foreground;}
    void full(boolean on){
        deviceRunner.manualDisplay(on);
        presentWindow(on?WindowSettings.IMMERSIVE:WindowSettings.NORMAL);
    }
    void presentWindow(int display){
        boolean on=display!=WindowSettings.NORMAL;
        ui.window=ui.window.change(WindowSettings.DISPLAY,display);
        hideKeyboard();
        if(on)ui.explorer.close();
        ui.full=on;
        operator.pageChanged();
        ui.layout();
        WindowSettings.bars(this,display==WindowSettings.IMMERSIVE);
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
        return foreground&&!gitVisible()&&!ui.commandsVisible()&&!operator.active()&&!assistant.connected()&&!assistant.busy()&&!deviceRunner.inXr();
    }
    JSONObject functionCall(JSONObject action,Project approved,Object caller,boolean library,EditGuard edits,TaskUsage usage)throws Exception{
        if(!acceptsFunction()||!unchanged(approved))throw new IOException(getString(R.string.ui_workspace_changed_or_busy));
        String op=action.getString("action");
        if(op.equals("run")||op.equals("build")){
            if(!StudioFunctions.matchesLaunch(caller,op))throw new IOException(getString(R.string.ui_run_access_was_not_granted));
            if(deviceActive())throw new IOException(getString(R.string.ai_execution_busy));
            return startForAi(action,usage);
        }
        var actions=new StudioActions(this,ui,deviceRunner,library,edits);
        // Each platform edit creates a new executor. Keep the suspended project's
        // recovery slot across successive edits of the visible reference draft.
        if(op.equals("edit")&&Build.VERSION.SDK_INT>=36&&StudioFunctions.keepTaskBackup(this))actions.backed=true;
        return actions.execute(action,caller);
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
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==AiScreenshot.CAMERA){
            assistant.codex.cameraPermission(results.length>0&&results[0]==android.content.pm.PackageManager.PERMISSION_GRANTED);
            return;
        }
        deviceRunner.permissionResult(request);
    }
    @Override protected void onResume(){
        super.onResume();
        foreground=true;
        ui.updateHistory();
        operator.browser.pages.foreground();
        deviceRunner.refreshViewport();
        deviceRunner.resumeAfterDocument();
        if(Build.VERSION.SDK_INT>=36)StudioFunctions.enter(this);
        assistant.resumePage();
        libraries.picker.resume();
        if(feedback!=null)feedback.resume();
    }
    @Override protected void onPause(){
        if(feedback!=null)feedback.pause();
        git.close();
        ui.endConsoleSession();
        skills.revoke(ProjectSkills.Use.EXTERNAL);
        foreground=false;resetRunConfirmation();foregroundEpoch++;gitEpoch++;
        ui.updateHistory();
        operator.leaveForeground();
        deviceRunner.refreshViewport();
        controls.clear();
        if(Build.VERSION.SDK_INT>=36)StudioFunctions.leave(this);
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
        if(feedback!=null)feedback.close();
        operator.browser.pages.destroy();
        git.close();
        ui.endConsoleSession();
        apkExport.cancel();
        libraries.picker.clear();
        libraries.close();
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
        boolean next=getResources().getBoolean(R.bool.english_ui);
        if(next!=english){
            english=next;
            controls.clear();
            examples=new Examples(this,ui);
            examples.restore(project);
            // Keep the editor, undo history, runner, Surface and AI connections alive.
            ui.languageChanged(project,standardInput.isEmpty(),deviceRunner);
            assistant.codex.languageChanged();
            if(ui.onPage(Page.PROJECTS))projects();
            else if(ui.onPage(Page.SAMPLES))samples();
        }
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
    void vrUnavailable(){
        if(!foreground||!hasWindowFocus())return;
        StudioControls.dialog(this,StudioControls.NORMAL).setTitle(getString(R.string.ui_experience_vr_on_a_headset))
            .setMessage(getString(R.string.ui_no_openxr_runtime_detected_edit_build))
            .setNeutralButton(getString(R.string.ui_view_openxr_support),(d,i)->capabilities(true))
            .setPositiveButton(getString(R.string.ui_got_it),null).show().getButton(AlertDialog.BUTTON_NEUTRAL).setAllCaps(false);
    }
    void runVr(){
        hideKeyboard();
        if(deviceRunner.inXr())deviceRunner.exitXr();
        else deviceRunner.enterXr();
    }
    private void runDevice(String consent,Object initiator,boolean force){
        Object requester=initiator==null&&controls.clicking()?operator.uiRunOwner():initiator;
        if(!foreground)return;
        if(assistant.busy()){
            hint(getString(R.string.ui_wait_for_sign_in_or_the));
            return;
        }
        // A global execution grant may outlive this workspace. A trust decision
        // is for the displayed revision and input only, even on identical reloads.
        int opened=readId;
        Project origin=current(),snapshot=origin.copy();
        String input=standardInput();
        try{snapshot.check();}catch(IOException e){hint(e.getMessage());return;}
        String revision=snapshot.id();
        ChatGptAuth auth=new ChatGptAuth(this);
        boolean temporaryLogin=auth.signedIn()&&!auth.temporary()&&!auth.kept();
        String key="regular:"+revision;
        // Operator invocations always receive an empty input root. Only a physical
        // click in this unregistered dialog can attach this project's private copies.
        if(requester==null&&!controls.clicking()&&RunFiles.hasInput(this,snapshot)){
            int epoch=foregroundEpoch;
            new AlertDialog.Builder(this).setTitle(getString(R.string.ui_run_with_access_to_input_copies))
                .setMessage(getString(R.string.build_save_notice)+"\n"+snapshot.name+getString(R.string.ui_projects_with_the_same_name_share)+"\n"+getString(R.string.permission_scope)+
                    (temporaryLogin?getString(R.string.ui_login_after_run):""))
                .setNegativeButton(getString(R.string.ui_cancel),null)
                .setPositiveButton(getString(R.string.ui_trust_and_read),(d,i)->{
                    if(!controls.clicking()&&foreground&&epoch==foregroundEpoch&&opened==readId&&
                            project==origin&&unchanged(snapshot)&&input.equals(standardInput())){
                        try{startSnapshot(snapshot,revision,auth,false,true,true,force);}catch(IOException e){hint(e.getMessage());}
                    }else hint(getString(R.string.ui_project_or_foreground_state_changed_run));
                }).show();
            return;
        }
        // Check the task before showing a trust prompt, and again when the user returns to it.
        if((controls.clicking()||requester!=null)&&!operator.allowUiRun(requester)){
            String why=getString(R.string.ui_run_access_was_not_granted);
            controls.reject(why);hint(why);return;
        }
        // Explicit human Run is sufficient for ordinary local code. Synthetic UI
        // input, private sessions and unreviewed incoming revisions are distinct.
        boolean review=requester!=null||GitActions.incoming(this,snapshot)&&!key.equals(confirmedRevision);
        if(consent==null&&(temporaryLogin||review)){
            int epoch=foregroundEpoch;
            String note=temporaryLogin?getString(R.string.ui_sign_in_now_lasts_for_this):
                getString(R.string.ui_changes_or_leaving_the_app_will);
            new AlertDialog.Builder(this).setTitle(snapshot.spatial()?getString(R.string.ui_run_pico_spatial_project):snapshot.vr()?getString(R.string.ui_run_project_with_vr_callbacks):snapshot.graphics()?getString(R.string.ui_run_native_vulkan_project):getString(R.string.ui_build_native_c_project))
                .setMessage(snapshot.name+" · "+snapshot.files.size()+getString(R.string.ui_files_n_n)+
                    getString(requester!=null&&operator.active()?R.string.agent_draft_build:R.string.build_save_notice)+"\n"+
                    (snapshot.spatial()?getString(R.string.ui_spatial_apps_can_open_multiple_containers):
                    snapshot.vr()?getString(R.string.ui_graphics_apps_can_access_app_files):
                    snapshot.graphics()?getString(R.string.ui_graphics_code_runs_in_a_separate):
                    getString(R.string.ui_the_program_runs_in_an_isolated))+
                    (snapshot.graphics()||snapshot.spatial()||snapshot.vr()?"\n"+getString(R.string.permission_scope)+"\n":"")+getString(R.string.ui_only_run_code_you_have_reviewed)+note)
                .setPositiveButton(getString(R.string.ui_trust_and_run),(d,i)->{
                    if(!controls.clicking()&&foreground&&epoch==foregroundEpoch&&opened==readId&&
                            project==origin&&unchanged(snapshot)&&input.equals(standardInput()))runDevice(revision,requester,force);
                    else hint(getString(R.string.ui_project_or_foreground_state_changed_run));
                }).setNegativeButton(getString(R.string.ui_cancel),null).show();
            return;
        }
        if(consent!=null&&!revision.equals(consent)){hint(getString(R.string.ui_project_changed_run_again));return;}
        try{startSnapshot(snapshot,revision,auth,false,false,requester==null&&!controls.clicking(),force);}
        catch(IOException e){hint(e.getMessage());return;}
        if(requester!=null)operator.startedUiRun(requester);
        if(requester==null&&!controls.clicking())confirmedRevision=key;
    }
    JSONObject runForOperator(JSONObject action,TaskUsage usage)throws IOException{
        if(!operator.owns(usage))throw new IOException(getString(R.string.ui_run_access_was_not_granted));
        return startForAi(action,usage);
    }
    // Both callers reached this point through their own live scope and approval checks.
    private JSONObject startForAi(JSONObject action,TaskUsage usage)throws IOException{
        if(!foreground||assistant.busy())throw new IOException(getString(R.string.ai_execution_busy));
        boolean compileOnly="build".equals(action.optString("action"));
        Project p=current().copy().check();
        if(!p.onDevice())throw new IOException(getString(R.string.ui_migrate_this_legacy_project_first));
        if(ui.graphics!=p.graphics()){
            if(ui.full&&!p.graphics())full(false);
            ui.showProject(p,examples.preview(p));ui.highlight(p,tab,dirty);
        }
        if(ui.graphics)ui.setCollapsed(false);
        startSnapshot(p,p.id(),new ChatGptAuth(this),operator.chatting(),false,false,action.optInt("rebuild")==1,compileOnly);
        usage.startedRun();
        return obj("startedBuild",true,"operation",compileOnly?"build":"run","id",deviceRunner.previewRunId());
    }
    private void startSnapshot(Project snapshot,String revision,ChatGptAuth auth,boolean keepChat,boolean authorized,boolean manual,boolean force)throws IOException{
        startSnapshot(snapshot,revision,auth,keepChat,authorized,manual,force,false);
    }
    private void startSnapshot(Project snapshot,String revision,ChatGptAuth auth,boolean keepChat,boolean authorized,boolean manual,boolean force,boolean compileOnly)throws IOException{
        if(apkExport.building())throw new IOException(getString(R.string.apk_busy));
        // Agent and authorized MCP builds, including toolbar and terminal
        // requests, must not update a reference project's named save.
        if(!manual&&operator.active()){
            if(!unchanged(snapshot))throw new IOException(getString(R.string.ui_project_changed_run_again));
            snapshot.store(this,"work.json");
            main.removeCallbacks(autosave);
        }else saveForBuild(snapshot);
        if(!auth.prepareForExecution())throw new IOException(getString(R.string.ui_cannot_protect_local_accounts_run_canceled));
        if(!ui.graphics&&!keepChat){
            if(!ui.onPage(Page.CODE))codePage();
            openConsole();
        }
        stop();clearLog();
        loggedProject=revision;
        RunDirectory.clear(this);
        deviceRunner.start(snapshot,standardInput,authorized,manual,force,compileOnly,result->{recent=result;loggedResult=result;});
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
    void runCurrent(){runCurrent(false);}
    void buildFromConsole()throws IOException{
        if(!foreground||controls.clicking()||operator.active()||deviceActive()||assistant.busy())
            throw new IOException(getString(R.string.ui_workspace_changed_or_busy));
        Project snapshot=current().copy().check();
        if(!snapshot.onDevice())throw new IOException(getString(R.string.ui_migrate_legacy_source));
        startSnapshot(snapshot,snapshot.id(),new ChatGptAuth(this),false,false,true,false,true);
    }
    private void runCurrent(boolean force){
        hideKeyboard();
        Project p=current();
        if(!p.onDevice()){
            StudioControls.dialog(this,StudioControls.NORMAL).setTitle(getString(R.string.ui_migrate_legacy_source))
                .setMessage(getString(R.string.ui_this_project_needs_an_older_runtime))
                .setNegativeButton(getString(R.string.ui_cancel),null).setNeutralButton(getString(R.string.ui_view_samples),(d,i)->samples())
                .setPositiveButton(getString(R.string.ui_copy_migration_request),(d,i)->assistant.brief(true,false)).show();
            return;
        }
        if(ui.graphics!=p.graphics()){
            if(ui.full&&!p.graphics())full(false);
            ui.showProject(p,examples.preview(p));
            ui.highlight(p,tab,dirty);
        }
        if(ui.graphics)ui.setCollapsed(false);
        runDevice(null,null,force);
    }
    void stop(){deviceRunner.stop();}
    void currentFrame(Consumer<Bitmap> sink){
        if(!ui.graphics||ui.collapsed){sink.accept(null);return;}
        deviceRunner.snapshot(1280,sink);
    }
    void capture(Consumer<Bitmap> sink){
        if(ui.graphics){deviceRunner.snapshot(0,sink);return;}
        int w=ui.terminal.getWidth(),h=ui.terminal.getHeight();
        if(!ui.consolePage||ui.commandsVisible()||w<1||h<1){sink.accept(null);return;}
        Bitmap image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        ui.terminal.draw(new Canvas(image));sink.accept(image);
    }
    private static JSONObject diagnostic(JSONObject item) {
        if(item==null)return null;
        JSONArray list=item.optJSONArray("diagnostics");
        return list==null?null:list.optJSONObject(0);
    }
    JSONObject status(){
        return obj("status","ok","name",project.name,"active",Project.document(activePath())?"":activePath(),"mode",project.mode,"foreground",foreground,
            "backend","native","running",deviceRunner.running()&&!deviceRunner.paused(),"paused",deviceRunner.paused(),
            "building",building(),"vrAvailable",ui.xrAvailable,
            "spatialAvailable",ui.spatialAvailable,"windowDefaults",project.window.json(),"projectLimits",Project.capacity(),"viewport",deviceRunner.viewport(),"taskBudget",operator.taskUsage(),"diagnostics",new JSONArray());
    }
}
