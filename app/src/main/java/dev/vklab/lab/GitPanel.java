package dev.vklab.lab;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.*;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import static dev.vklab.lab.StudioUi.*;
import static dev.vklab.lab.GitStore.*;

/** Only the entry point is exposed to StudioControls. History, identity, credentials
 * and the confirmation of any repository or network change are user-only. */
final class GitPanel {
    private final StudioActivity a;
    private final StudioUi ui;
    private final Set<AlertDialog> dialogs=new LinkedHashSet<>();
    private Future<?> task;
    private Project original,draft;
    private Status state;
    private int generation;
    private File pending;
    private interface Action {void run()throws Exception;}
    private interface Result<T>{void accept(T result)throws Exception;}
    private interface Query<T>{T run(GitStore repo)throws Exception;}
    GitPanel(StudioActivity a,StudioUi ui){
        this.a=a;this.ui=ui;
        GitStore.cleanup(a);
    }
    private String s(int id,Object... args){return a.getString(id,args);}
    private static String shortId(ObjectId id){return id.name().substring(0,8);}
    boolean active(){return original!=null;}
    private void discardPending(){
        File dir=pending;
        pending=null;
        if(dir!=null)WORKER.execute(()->GitStore.remove(dir));
    }
    void close(){
        generation++;
        if(task!=null){task.cancel(true);task=null;}
        for(AlertDialog d:List.copyOf(dialogs))d.dismiss();
        dialogs.clear();
        discardPending();
        draft=original=null;
        state=null;
    }
    private AlertDialog display(AlertDialog.Builder builder){
        AlertDialog dialog=builder.create();
        dialogs.add(dialog);
        dialog.setOnDismissListener(ignored->{
            if(dialogs.remove(dialog)&&dialogs.isEmpty()&&task==null)close();
        });
        dialog.show();
        Button ok=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if(ok!=null)ok.setFilterTouchesWhenObscured(true);
        return dialog;
    }
    private boolean valid(){
        if(!a.foreground()||a.isFinishing()||a.isDestroyed())return false;
        if(a.current()==original&&a.unchanged(draft))return true;
        close();
        a.hint(s(R.string.git_changed));
        return false;
    }
    private void attempt(Action action){
        if(!valid())return;
        try{action.run();}
        catch(Exception|LinkageError e){error(e);}
    }
    private void error(Throwable e){
        String message=e instanceof IOException?e.getMessage():null;
        display(new AlertDialog.Builder(a).setTitle(R.string.git_title)
            .setMessage(message==null||message.isBlank()?s(R.string.git_error):StudioActions.clip(message,500))
            .setPositiveButton(R.string.ui_close,null));
    }
    private <T> void work(boolean network,Callable<T> operation,Result<T> done){
        if(!valid()||task!=null)return;
        int ticket=generation;
        var busy=display(new AlertDialog.Builder(a).setTitle(network?R.string.git_connecting:R.string.git_working)
            .setView(new ProgressBar(a)).setNegativeButton(R.string.ui_cancel,(d,i)->close())
            .setOnCancelListener(d->close()));
        busy.setCanceledOnTouchOutside(false);
        task=WORKER.submit(()->{
            Action finish;
            try{
                T result=operation.call();
                finish=()->done.accept(result);
            }catch(Exception|LinkageError ex){finish=()->{discardPending();error(ex);};}
            Action callback=finish;
            a.runOnUiThread(()->{
                if(ticket!=generation||!busy.isShowing())return;
                task=null;
                busy.dismiss();
                attempt(callback);
            });
        });
    }
    private <T> void query(Query<T> operation,Result<T> done){
        String key=draft.key();
        work(false,()->{
            try(var repo=GitStore.open(a,key)){return operation.run(repo);}
        },done);
    }
    private void confirm(String title,String message,int button,Action yes){
        display(new AlertDialog.Builder(a).setTitle(title).setMessage(message)
            .setNegativeButton(R.string.ui_cancel,null).setPositiveButton(button,(d,i)->attempt(yes)));
    }
    void show(){
        close();
        if(!a.foreground())return;
        a.hideKeyboard();
        original=a.current();
        draft=original.copy();
        if(!GitStore.exists(a,draft.key())){
            display(new AlertDialog.Builder(a).setTitle(R.string.git_title)
                .setMessage(draft.name+"\n\n"+s(R.string.git_start))
                .setNegativeButton(R.string.ui_close,null)
                .setNeutralButton(R.string.git_clone,(d,i)->remote(Operation.CLONE))
                .setPositiveButton(R.string.git_init,(d,i)->attempt(()->{
                    a.saveForGit(draft.copy());
                    File dir=pending=GitStore.temporary(a);
                    work(false,()->{try(var repo=GitStore.create(a,dir,"main")){return repo.head();}},
                        head->{publish(draft);show();});
                })));
            return;
        }
        Project snapshot=draft.copy();
        query(repo->repo.status(snapshot),this::dashboard);
    }
    private void publish(Project p)throws IOException{
        File target=GitStore.directory(a,p.key());
        if(target.exists())throw new IOException(s(R.string.ui_project_name_already_in_use));
        Files.move(pending.toPath(),target.toPath());
        pending=null;
    }
    private TextView note(String text,int color){
        var view=ui.label(text,13,color,false);
        view.setSingleLine(false);
        ui.pad(view,12,6,12,6);
        return view;
    }
    private LinearLayout section(){
        var box=ui.box(true,PANEL);
        ui.pad(box,6,6,6,6);
        return box;
    }
    private void button(LinearLayout row,int id,Runnable action){
        var b=ui.action(s(id),LILAC,"",v->{if(valid())action.run();});
        b.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        row.addView(b,ui.weight(true,1));
    }
    private ListView list(LinearLayout header){
        ListView list=new ListView(a);
        list.setBackgroundColor(PANEL);
        list.setDivider(new android.graphics.drawable.ColorDrawable(LINE));
        list.setDividerHeight(ui.dp(1));
        if(header!=null)list.addHeaderView(header,null,false);
        return list;
    }
    private void dashboard(Status status){
        state=status;
        Head head=status.head();
        var header=section();
        var branch=ui.label(head.branch()+"    ·    "+(head.id()==null?s(R.string.git_first):shortId(head.id())),16,MINT,true);
        ui.pad(branch,12,4,12,6);
        header.addView(branch);
        var nav=ui.box(false,BG);
        button(nav,R.string.git_branch,this::branches);
        button(nav,R.string.git_history,this::history);
        button(nav,R.string.git_remote,()->{
            var options=new String[]{s(R.string.git_pull),s(R.string.git_push),s(R.string.git_clone)};
            display(new AlertDialog.Builder(a).setTitle(R.string.git_remote).setItems(options,(d,i)->
                remote(new Operation[]{Operation.PULL,Operation.PUSH,Operation.CLONE}[i])));
        });
        header.addView(nav,ui.params(ui.match,44));
        if(state.other()>0)header.addView(note(s(R.string.git_other,state.other()),MUTED));
        List<Change> changes=status.changes();
        header.addView(note(changes.isEmpty()?s(R.string.git_clean):s(R.string.git_changes,changes.size()),INK));
        var selected=new LinkedHashSet<String>();
        var list=list(header);
        var builder=new AlertDialog.Builder(a).setTitle("Git · "+draft.name)
            .setNegativeButton(R.string.ui_close,null);
        if(changes.isEmpty()){
            display(builder.setView(header));
            return;
        }
        var toggle=ui.box(false,PANEL);
        header.addView(toggle,ui.params(ui.match,40));
        var adapter=new Changes(changes,selected);
        button(toggle,R.string.git_select,()->{
            for(Change change:changes)selected.add(change.path());
            adapter.refresh();
        });
        button(toggle,R.string.git_none,()->{selected.clear();adapter.refresh();});
        list.setAdapter(adapter);
        var dialog=display(builder.setView(list).setPositiveButton(s(R.string.git_commit,0),null));
        Button commit=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        adapter.update=()->{
            commit.setEnabled(!selected.isEmpty());
            commit.setText(s(R.string.git_commit,selected.size()));
        };
        adapter.update.run();
        commit.setOnClickListener(v->attempt(()->commit(Set.copyOf(selected))));
    }
    private final class Changes extends BaseAdapter {
        final List<Change> changes;
        final Set<String> selected;
        Runnable update=()->{};
        Changes(List<Change> changes,Set<String> selected){
            this.changes=changes;this.selected=selected;
        }
        void refresh(){notifyDataSetChanged();update.run();}
        public int getCount(){return changes.size();}
        public Change getItem(int i){return changes.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View recycled,ViewGroup parent){
            Change change=getItem(i);
            String path=change.path();
            var row=ui.box(false,PANEL);
            ui.pad(row,10,0,4,0);
            if(selected!=null){
                var box=new CheckBox(a);
                box.setContentDescription(path);
                box.setChecked(selected.contains(path));
                box.setOnCheckedChangeListener((v,on)->{
                    if(on)selected.add(path);else selected.remove(path);
                    update.run();
                });
                row.addView(box,ui.params(44,48));
            }
            int color=switch(change.kind()){case "A"->MINT;case "D"->RED;default->LILAC;};
            row.addView(ui.label(change.kind(),13,color,true),ui.params(24,48));
            var file=ui.action(path,INK,"",v->{
                Project snapshot=selected==null?null:draft;
                query(repo->repo.diff(change,snapshot),diff->displayDiff(path,diff,
                    selected!=null&&change.before()!=null&&!path.equals(META)));
            });
            file.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            file.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(file,ui.weight(true,1));
            return row;
        }
    }
    private ScrollView scroll(View child){
        var scroll=new ScrollView(a);
        scroll.addView(child);
        return scroll;
    }
    private void displayDiff(String path,Diff diff,boolean canRestore){
        var box=section();
        box.addView(note(s(R.string.git_size,diff.oldBytes(),diff.newBytes()),MUTED));
        if(diff.text()==null)box.addView(note(s(R.string.git_no_preview),LILAC));
        else{
            var text=note("",INK);
            text.setTypeface(Typeface.MONOSPACE);
            text.setTextIsSelectable(true);
            var spans=new SpannableString(diff.text());
            for(int start=0;start<spans.length();){
                int end=diff.text().indexOf('\n',start);
                if(end<0)end=spans.length();
                int color=switch(spans.charAt(start)){case '+'->MINT;case '-'->RED;default->LILAC;};
                spans.setSpan(new ForegroundColorSpan(color),start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                start=end+1;
            }
            text.setText(spans);
            box.addView(text);
        }
        var dialog=new AlertDialog.Builder(a).setTitle(path).setView(scroll(box)).setNegativeButton(R.string.ui_close,null);
        if(canRestore)dialog.setPositiveButton(R.string.git_restore_file,(d,i)->{
            Head head=state.head();
            Project local=draft;
            confirm(s(R.string.git_restore_file),s(R.string.git_restore_one,path,shortId(head.id())),R.string.ui_restore,
                ()->query(repo->repo.restoreFile(local,head,path),this::restoreDraft));
        });
        display(dialog);
    }
    private void restoreDraft(Project p){
        a.operator.interrupt(s(R.string.git_changed));
        a.open(p);
    }
    private EditText field(LinearLayout box,int hint,String initial){
        EditText edit=new EditText(a);
        edit.setSingleLine();
        edit.setSaveEnabled(false);
        edit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        edit.setTextSize(15);
        edit.setText(initial);
        edit.setHint(hint);
        box.addView(edit,ui.params(ui.match,ui.wrap));
        return edit;
    }
    private void form(int title,LinearLayout box,int action,Action onSubmit,boolean secret){
        var dialog=new AlertDialog.Builder(a).setTitle(title).setView(scroll(box))
            .setPositiveButton(action,null).setNegativeButton(R.string.ui_cancel,null);
        var shown=display(dialog);
        if(secret)shown.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->attempt(()->{
            onSubmit.run();
            shown.dismiss();
        }));
    }
    private void commit(Set<String> selected){
        var box=section();
        box.addView(note(s(R.string.git_selection,selected.size(),state.head().branch()),MUTED));
        EditText message=field(box,R.string.git_message,"");
        message.setSingleLine(false);message.setMaxLines(5);
        EditText author=field(box,R.string.git_author,state.author());
        EditText email=field(box,R.string.git_email,state.email());
        email.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        form(R.string.git_save_commit,box,R.string.git_save_commit,()->{
            String subject=message.getText().toString().strip(),name=author.getText().toString().strip(),
                address=email.getText().toString().strip();
            GitStore.checkIdentity(a,subject,name,address);
            Status expected=state;
            Project snapshot=draft.copy();
            a.saveForGit(snapshot);
            query(repo->repo.commit(snapshot,expected,selected,subject,name,address),id->{
                a.hint(s(R.string.git_committed,shortId(id)));
                show();
            });
        },false);
    }
    private boolean clean(){
        if(state.canCheckout()&&!a.unsaved())return true;
        a.hint(s(R.string.git_dirty));
        return false;
    }
    private boolean committed(){
        if(state.head().id()!=null)return true;
        a.hint(s(R.string.git_first));
        return false;
    }
    private void branches(){
        if(!committed())return;
        Head head=state.head();
        query(GitStore::branches,branches->{
            List<String> labels=new ArrayList<>();
            labels.add("＋  "+s(R.string.git_new_branch));
            for(Head item:branches)labels.add((item.equals(head)?"✓  ":"    ")+item.branch()+"  ·  "+shortId(item.id()));
            display(new AlertDialog.Builder(a).setTitle(R.string.git_branch).setItems(labels.toArray(new String[0]),(d,i)->{
                if(i==0){
                    var box=section();
                    var name=field(box,R.string.git_branch,"");
                    form(R.string.git_new_branch,box,R.string.git_new_branch,()->{
                        String branch=name.getText().toString().strip();
                        checkBranch(a,branch);
                        query(repo->{repo.switchTo(head,new Head(branch,head.id()),true);return repo.head();},ignored->show());
                    },false);
                }else{
                    Head target=branches.get(i-1);
                    if(head.equals(target)||!clean())return;
                    Project local=draft;
                    Status expected=state;
                    confirm(s(R.string.git_switch),s(R.string.git_switch_prompt,target.branch()),R.string.git_switch,()->
                        query(repo->repo.checkout(local,expected,target.id()),project->apply(head,project,target)));
                }
            }));
        });
    }
    private void apply(Head from,Project p,Head target)throws Exception{
        if(!clean())return;
        a.applyGit(p,()->{
            try(var repo=GitStore.open(a,p.key())){
                if(from.branch().equals(target.branch()))repo.advance(from,target.id());
                else repo.switchTo(from,target,false);
            }
        });
    }
    private void history(){
        if(!committed())return;
        Head head=state.head();
        Project local=draft;
        Status expected=state;
        query(repo->repo.log(head.id(),100),log->{
            var date=DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT);
            String[] entries=log.stream().map(line->shortId(line.id())+"  "+line.subject()+"\n"+
                line.author()+"  ·  "+date.format(new Date(line.time()))).toArray(String[]::new);
            display(new AlertDialog.Builder(a).setTitle(R.string.git_recent).setItems(entries,(d,i)->{
                Log item=log.get(i);
                query(repo->repo.changes(item.id()),changes->
                    review(shortId(item.id())+" · "+item.subject(),changes,R.string.git_restore,()->{
                        if(!clean())return;
                        confirm(s(R.string.git_restore),s(R.string.git_restore_note,shortId(item.id())),R.string.git_restore,
                            ()->query(repo->repo.checkout(local,expected,item.id()),this::restoreDraft));
                    }));
            }));
        });
    }
    private void review(String title,List<Change> changes,int button,Action action){
        var list=list(null);
        list.setAdapter(new Changes(changes,null));
        display(new AlertDialog.Builder(a).setTitle(title).setView(list).setNegativeButton(R.string.ui_cancel,null)
            .setPositiveButton(button,(d,i)->attempt(action)));
    }

    private enum Operation {CLONE,PULL,PUSH}
    private record Incoming(ObjectId id,Project project,List<Change> changes){}
    private void remote(Operation op){
        boolean clone=op==Operation.CLONE,push=op==Operation.PUSH;
        if(!clone&&!(push?committed():clean()))return;
        int action=clone?R.string.git_clone:push?R.string.git_push:R.string.git_pull;
        var box=section();
        box.addView(note(s(clone?R.string.git_clone_note:push?R.string.git_push_note:R.string.git_pull_note),push?LILAC:MUTED));
        if(!clone)box.addView(note(state.head().branch()+"   ·   "+(state.head().id()==null?"—":shortId(state.head().id())),MINT));
        EditText url=field(box,R.string.git_url,clone?"":state.url());
        url.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        EditText branch=clone?field(box,R.string.git_branch,"main"):null;
        EditText name=clone?field(box,R.string.git_new_name,""):null;
        box.addView(note(s(R.string.git_private),MUTED));
        EditText user=field(box,R.string.git_user,"");
        EditText token=field(box,R.string.git_token,"");
        token.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        form(clone?R.string.git_clone_title:action,box,action,()->{
            String address=GitRemote.validate(a,url.getText().toString().strip());
            String username=user.getText().toString().strip(),password=token.getText().toString();
            if(username.isEmpty()!=password.isEmpty()||username.contains(":"))throw new IOException(s(R.string.git_auth));
            if(clone){
                String label=name.getText().toString().strip(),ref=branch.getText().toString().strip();
                checkBranch(a,ref);
                new Project(label,"cpp",Map.of(Project.ENTRY,"")).check();
                if(label.equals(draft.name)||a.getFileStreamPath(Project.key(label)).exists()||directory(a,Project.key(label)).exists())
                    throw new IOException(s(R.string.ui_project_name_already_in_use));
                token.setText("");
                cloneProject(label,ref,address,username,password);
            }else{
                token.setText("");
                String key=draft.key();
                Project local=draft;
                Status expected=state;
                Head head=state.head();
                if(push){
                    confirm(s(R.string.git_push),address+"\n"+head.branch()+"  ·  "+shortId(head.id())+"\n\n"+s(R.string.git_push_note),
                        R.string.git_push,()->work(true,()->{
                            try(var repo=GitStore.open(a,key)){
                                return new GitRemote(a,address,true).push(repo,head,username,password);
                            }
                        },result->{
                            a.hint(s(result==RemoteRefUpdate.Status.OK?R.string.git_pushed:R.string.git_unchanged));
                            show();
                        }));
                }else work(true,()->{
                    try(var repo=GitStore.open(a,key)){
                        repo.require(head);
                        ObjectId id=new GitRemote(a,address,false).fetch(repo,head.branch(),username,password);
                        if(id.equals(head.id()))return null;
                        repo.checkForward(head,id);
                        return new Incoming(id,repo.checkout(local,expected,id),repo.changes(head.id(),id));
                    }
                },incoming->{
                    if(incoming==null){a.hint(s(R.string.git_unchanged));show();return;}
                    review(s(R.string.git_preview)+" · "+shortId(incoming.id),incoming.changes,R.string.git_apply,
                        ()->apply(head,incoming.project,new Head(head.branch(),incoming.id)));
                });
            }
        },true);
    }
    private void cloneProject(String label,String branch,String url,String user,String token)throws IOException{
        discardPending();
        File dir=pending=GitStore.temporary(a);
        work(true,()->{
            try(var repo=GitStore.create(a,dir,branch)){
                ObjectId id=new GitRemote(a,url,false).fetch(repo,branch,user,token);
                Snapshot snapshot=repo.read(label,id);
                repo.advance(repo.head(),id);
                return snapshot;
            }
        },snapshot->{
            Project project=snapshot.project();
            String info=label+" · "+branch+"\n"+s(R.string.git_other,snapshot.other());
            if(a.atRisk())info+="\n\n"+s(R.string.git_save_first,draft.name);
            confirm(s(R.string.git_clone_title),info,R.string.git_open,()->{
                if(a.atRisk())a.saveForGit(draft.copy());
                a.applyGit(project,()->publish(project));
            });
        });
    }
}
