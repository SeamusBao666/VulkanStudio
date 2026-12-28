package dev.vklab.lab;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.view.*;
import android.widget.*;
import java.io.*;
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
    private StudioTerminal terminal;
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
        terminal=null;
    }
    private AlertDialog display(AlertDialog.Builder builder){
        return display(builder.create());
    }
    private AlertDialog display(AlertDialog dialog){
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
    private void begin(){
        close();
        original=a.current();
        draft=original.copy();
    }
    private void completed(String message){
        if(terminal!=null){terminal.write(message);return;}
        a.hint(message);
        show();
    }
    private void initialize()throws IOException{
        File dir=pending=GitStore.temporary(a);
        work(false,()->{try(var repo=GitStore.create(a,dir,"main")){return repo.head();}},
            head->{a.publishGit(draft,()->publish(draft));completed(s(R.string.cli_initialized));});
    }
    void show(){
        if(!a.foreground())return;
        a.hideKeyboard();
        begin();
        if(!GitStore.exists(a,draft.key())){
            display(new AlertDialog.Builder(a).setTitle(R.string.git_title)
                .setMessage(draft.name+"\n\n"+s(R.string.git_start))
                .setNegativeButton(R.string.ui_close,null)
                .setNeutralButton(R.string.git_clone,(d,i)->remote(Operation.CLONE))
                .setPositiveButton(R.string.git_init,(d,i)->attempt(this::initialize)));
            return;
        }
        Project snapshot=draft.copy();
        query(repo->repo.status(snapshot),this::dashboard);
    }
    private void publish(Project p)throws IOException{
        GitStore.publish(a,p.key(),pending);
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
        header.addView(ui.action(s(R.string.git_identity),LILAC,"",v->{if(valid())identity();}),ui.params(ui.match,40));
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
        commit.setOnClickListener(v->attempt(()->commit(Set.copyOf(selected),"")));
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
        GitActions.imported(a,p);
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
        var shown=display(secret?StudioUi.privateDialog(dialog):dialog.create());
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->attempt(()->{
            onSubmit.run();
            shown.dismiss();
        }));
    }
    private void identity(){
        var box=section();
        var author=field(box,R.string.git_author,state.author());
        var email=field(box,R.string.git_email,state.email());
        form(R.string.git_identity,box,R.string.ui_save,()->{
            String name=author.getText().toString().strip(),address=email.getText().toString().strip();
            GitStore.checkAuthor(a,name,address);
            Project snapshot=draft.copy();
            query(repo->{repo.identity(name,address);return repo.status(snapshot);},this::dashboard);
        },true);
    }
    private void commit(Set<String> selected,String initial){
        var box=section();
        box.addView(note(s(R.string.git_selection,selected.size(),state.head().branch()),MUTED));
        if(terminal!=null)box.addView(note(String.join("\n",new TreeSet<>(selected)),LILAC));
        EditText message=field(box,R.string.git_message,initial);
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
            query(repo->{
                ObjectId id=repo.prepareCommit(snapshot,expected,selected,subject,name,address);
                snapshot.prepareStorage();
                return id;
            },id->{
                try(var repo=GitStore.open(a,snapshot.key())){
                    repo.require(expected.head());
                    repo.identity(name,address);
                    a.publishGit(snapshot,()->repo.advance(expected.head(),id));
                }
                completed(s(R.string.git_committed,shortId(id)));
            });
        },true);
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
                        createBranch(head,branch);
                    },false);
                }else{
                    Head target=branches.get(i-1);
                    switchBranch(head,target);
                }
            }));
        });
    }
    private void createBranch(Head head,String branch)throws IOException{
        checkBranch(a,branch);
        query(repo->{repo.switchTo(head,new Head(branch,head.id()),true);return repo.head();},
            next->completed(s(R.string.git_branch)+" · "+next.branch()));
    }
    private void switchBranch(Head head,Head target){
        if(head.equals(target)){if(terminal!=null)terminal.write(head.branch());return;}
        if(!clean())return;
        Project local=draft;
        Status expected=state;
        confirm(s(R.string.git_switch),s(R.string.git_switch_prompt,target.branch()),R.string.git_switch,()->
            query(repo->repo.checkout(local,expected,target.id()),project->apply(head,project,target)));
    }
    private void apply(Head from,Project p,Head target)throws Exception{apply(from,p,target,null);}
    private void apply(Head from,Project p,Head target,String address)throws Exception{
        if(!clean())return;
        a.applyGit(p,()->{
            try(var repo=GitStore.open(a,p.key())){
                if(from.branch().equals(target.branch()))repo.advance(from,target.id());
                else repo.switchTo(from,target,false);
            }
        });
        if(address!=null){
            try(var repo=GitStore.open(a,p.key())){new GitRemote(a,address,false).remember(repo);}
            catch(IOException warning){a.hint("已应用，未能记住远端地址");}
        }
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

    // Typed Git commands are another view of this panel. Nothing here invokes a process.
    void command(StudioTerminal console,List<String> args){
        boolean exists=GitStore.exists(a,a.current().key());
        if(args.equals(List.of("init"))&&exists){console.write(s(R.string.cli_initialized));return;}
        if(!exists&&!args.equals(List.of("init"))&&!args.equals(List.of("clone"))){
            console.fail(R.string.cli_no_repo);return;
        }
        begin();
        terminal=console;
        if(args.equals(List.of("init"))){
            confirm(s(R.string.git_init),draft.name+"\n"+s(R.string.git_start),R.string.git_init,this::initialize);
        }else if(args.equals(List.of("clone")))remote(Operation.CLONE);
        else{
            Project snapshot=draft.copy();
            query(repo->repo.status(snapshot),status->{
                state=status;
                try{dispatch(args,console.selection(status));}
                catch(IllegalArgumentException e){console.fail(R.string.cli_invalid);}
            });
        }
    }
    private Set<String> paths(List<String> args){
        if(!args.isEmpty()&&args.get(0).equals("--"))args=args.subList(1,args.size());
        if(args.isEmpty())throw new IllegalArgumentException();
        var result=new LinkedHashSet<String>();
        for(String arg:args){
            if(arg.startsWith("-"))throw new IllegalArgumentException();
            String path=terminal.path(arg);
            result.addAll(GitStore.paths(state,path));
        }
        return result;
    }
    private void dispatch(List<String> args,Set<String> selected)throws IOException{
        Head head=state.head();
        String op=args.get(0);
        List<String> rest=args.subList(1,args.size());
        if(Set.of("push","pull").contains(op)&&rest.isEmpty()){
            remote(op.equals("push")?Operation.PUSH:Operation.PULL);
        }else if(op.equals("status")&&(rest.isEmpty()||rest.equals(List.of("-s"))||rest.equals(List.of("--short")))){
            var text=new StringBuilder("## ").append(head.branch());
            if(head.id()!=null)text.append(" · ").append(shortId(head.id()));
            for(Change change:state.changes()){
                boolean staged=selected.contains(change.path());
                text.append('\n').append(staged?change.kind()+" ":change.before()==null?"??":" "+change.kind())
                    .append(' ').append(change.path());
            }
            text.append("\n").append(state.changes().isEmpty()?s(R.string.git_clean):s(R.string.cli_selected,selected.size()));
            terminal.write(text.toString());
        }else if(op.equals("add")||op.equals("restore")&&!rest.isEmpty()&&rest.get(0).equals("--staged")){
            if(op.equals("add"))selected.addAll(paths(rest));
            else selected.removeAll(paths(rest.subList(1,rest.size())));
            terminal.write(s(R.string.cli_selected,selected.size()));
        }else if(op.equals("commit")&&(rest.isEmpty()||rest.size()==2&&rest.get(0).equals("-m"))){
            if(selected.isEmpty()){terminal.fail(R.string.cli_add_first);return;}
            commit(Set.copyOf(selected),rest.isEmpty()?"":rest.get(1));
        }else if(op.equals("diff")){
            boolean staged=!rest.isEmpty()&&Set.of("--cached","--staged").contains(rest.get(0));
            var filter=staged?rest.subList(1,rest.size()):rest;
            Set<String> only=filter.isEmpty()?null:paths(filter);
            var changes=state.changes().stream().filter(c->(only==null||only.contains(c.path()))&&
                (staged?selected.contains(c.path()):!selected.contains(c.path())&&c.before()!=null)).toList();
            Project snapshot=draft;
            query(repo->{
                repo.require(head);
                var text=new StringBuilder();
                for(Change c:changes){
                    if(text.length()>=32000)break;
                    var diff=repo.diff(c,snapshot);
                    text.append(c.kind()).append("  ").append(c.path()).append('\n')
                        .append(diff.text()!=null?diff.text():s(R.string.git_size,diff.oldBytes(),diff.newBytes())).append('\n');
                }
                return text.length()==0?s(R.string.cli_no_diff):text.toString();
            },terminal::write);
        }else if(op.equals("log")&&(rest.isEmpty()||rest.equals(List.of("--oneline")))){
            if(head.id()==null){terminal.write(s(R.string.git_first));return;}
            query(repo->repo.log(head.id(),100),log->{
                var text=new StringBuilder();
                for(Log entry:log)text.append(shortId(entry.id())).append("  ").append(entry.subject()).append('\n');
                terminal.write(text.toString());
            });
        }else if(op.equals("branch")&&(rest.isEmpty()||rest.equals(List.of("--show-current")))){
            if(!rest.isEmpty()||head.id()==null){terminal.write(head.branch());return;}
            query(GitStore::branches,branches->{
                var text=new StringBuilder();
                for(Head branch:branches)text.append(head.equals(branch)?"* ":"  ").append(branch.branch()).append('\n');
                terminal.write(text.toString());
            });
        }else if((op.equals("switch")||op.equals("checkout"))&&committed()){
            if(rest.size()==2&&rest.get(0).equals(op.equals("switch")?"-c":"-b")){
                String name=rest.get(1);
                checkBranch(a,name);
                confirm(s(R.string.git_new_branch),name,R.string.git_new_branch,()->createBranch(head,name));
            }else if(rest.size()==1){
                String name=rest.get(0);
                checkBranch(a,name);
                query(GitStore::branches,branches->{
                    for(Head target:branches)if(target.branch().equals(name)){switchBranch(head,target);return;}
                    terminal.fail(R.string.git_bad_branch);
                });
            }else terminal.fail(R.string.cli_invalid);
        }else terminal.fail(R.string.cli_invalid);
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
                    Action send=()->work(true,()->{
                        try(var repo=GitStore.open(a,key)){
                            return new GitRemote(a,address,true).push(repo,head,username,password);
                        }
                    },result->completed(s(result==RemoteRefUpdate.Status.OK?R.string.git_pushed:R.string.git_unchanged)));
                    display(StudioUi.privateDialog(new AlertDialog.Builder(a).setTitle(R.string.git_push)
                        .setMessage(address+"\n"+head.branch()+"  ·  "+shortId(head.id())+"\n\n"+s(R.string.git_push_note))
                        .setNegativeButton(R.string.ui_cancel,null)
                        .setPositiveButton(R.string.git_push,(d,i)->attempt(send))));
                }else work(true,()->{
                    try(var repo=GitStore.open(a,key)){
                        repo.require(head);
                        ObjectId id=new GitRemote(a,address,false).fetch(repo,head.branch(),username,password);
                        if(id.equals(head.id()))return null;
                        repo.checkForward(head,id);
                        return new Incoming(id,repo.checkout(local,expected,id),repo.changes(head.id(),id));
                    }
                },incoming->{
                    if(incoming==null){completed(s(R.string.git_unchanged));return;}
                    review(s(R.string.git_preview)+" · "+shortId(incoming.id),incoming.changes,R.string.git_apply,
                        ()->apply(head,incoming.project,new Head(head.branch(),incoming.id),address));
                });
            }
        },true);
    }
    private void cloneProject(String label,String branch,String url,String user,String token)throws IOException{
        discardPending();
        File dir=pending=GitStore.temporary(a);
        work(true,()->{
            try(var repo=GitStore.create(a,dir,branch)){
                GitRemote remote=new GitRemote(a,url,false);
                ObjectId id=remote.fetch(repo,branch,user,token);
                remote.remember(repo); // Only the disposable clone sees this until publication.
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
