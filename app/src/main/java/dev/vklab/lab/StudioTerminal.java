package dev.vklab.lab;

import android.graphics.Typeface;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import static dev.vklab.lab.StudioUi.*;

/** Private, foreground-only project commands. Never pass input to a shell, program or log. */
final class StudioTerminal {
    final LinearLayout root;
    final EditText input;
    final TextView submit;
    private final TextView transcript,location,clear,previous,next;
    private final ScrollView scroll;
    private final StudioActivity a;
    private final StudioUi ui;
    private final List<String> history=new ArrayList<>();
    private int cursor;
    private String cwd="",pending="";
    private final Set<String> selected=new LinkedHashSet<>();
    private GitStore.Status reviewed;

    StudioTerminal(StudioActivity a,StudioUi ui){
        this.a=a;this.ui=ui;
        root=ui.box(true,0xff0b1019);
        root.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        root.setVisibility(View.GONE);
        transcript=ui.label("",13,INK,false);
        var top=ui.box(false,PANEL);
        location=ui.label("",12,MINT,true);
        location.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        ui.pad(location,12,0,4,0);
        top.addView(location,ui.weight(true,1));
        top.addView(ui.action("help",LILAC,"",v->help()),ui.params(54,ui.match));
        clear=ui.action("",LILAC,"",v->transcript.setText(""));
        top.addView(clear,ui.params(60,ui.match));
        root.addView(top,ui.params(ui.match,36));
        scroll=new ScrollView(a);
        transcript.setSingleLine(false);
        transcript.setEllipsize(null);
        transcript.setTextIsSelectable(true);
        transcript.setLineSpacing(ui.dp(3),1);
        transcript.setTypeface(Typeface.MONOSPACE);
        ui.pad(transcript,12,9,12,9);
        scroll.addView(transcript,new ScrollView.LayoutParams(ui.match,ui.wrap));
        root.addView(scroll,ui.weight(false,1));
        var row=ui.box(false,PANEL);
        ui.pad(row,5,4,4,4);
        var prompt=ui.label("❯",16,MINT,true);
        prompt.setGravity(Gravity.CENTER);
        row.addView(prompt,ui.params(24,ui.match));
        input=ui.librarySearch(R.string.cli_hint);
        input.setTypeface(Typeface.MONOSPACE);
        input.setSaveEnabled(false);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4097)});
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_GO|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|
            EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setOnEditorActionListener((v,id,event)->{
            if(event==null||event.getAction()==KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0)execute();
            return true;
        });
        input.setOnKeyListener((v,key,e)->{
            if(key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_NUMPAD_ENTER){
                if(e.getAction()==KeyEvent.ACTION_UP&&!e.isCanceled())execute();
                return true;
            }
            if(key!=KeyEvent.KEYCODE_DPAD_UP&&key!=KeyEvent.KEYCODE_DPAD_DOWN)return false;
            if(e.getAction()==KeyEvent.ACTION_DOWN)recall(key==KeyEvent.KEYCODE_DPAD_UP?-1:1);
            return true;
        });
        row.addView(input,ui.weight(true,1));
        previous=ui.action("↑",LILAC,"",v->recall(-1));
        next=ui.action("↓",LILAC,"",v->recall(1));
        for(var item:List.of(previous,next)){
            item.setTextSize(19);
            row.addView(item,ui.params(36,ui.match));
        }
        submit=ui.action("",MINT,"",v->execute());
        submit.setBackground(ui.touch(0xff153332,8));
        row.addView(submit,ui.params(52,ui.match));
        root.addView(row,ui.params(ui.match,52));
        languageChanged();
    }
    void languageChanged(){
        clear.setText(R.string.ui_clear);clear.setContentDescription(clear.getText());
        submit.setText(R.string.cli_go);submit.setContentDescription(submit.getText());
        input.setHint(R.string.cli_hint);
        previous.setContentDescription(a.getString(R.string.cli_prev));
        next.setContentDescription(a.getString(R.string.cli_next));
    }
    void enter(){
        root.setVisibility(View.VISIBLE);
        updateLocation();
        print(a.getString(R.string.cli_intro),MUTED);
        input.requestFocus();
        input.post(()->{
            var controller=input.getWindowInsetsController();
            if(controller!=null&&input.isShown()&&input.hasFocus())controller.show(WindowInsets.Type.ime());
        });
    }
    void leave(){
        a.hideKeyboard();
        root.setVisibility(View.GONE);
        input.clearFocus();input.setText("");transcript.setText("");location.setText("");
        pending=cwd="";cursor=0;history.clear();selected.clear();reviewed=null;
    }
    private void recall(int delta){
        if(cursor==history.size())pending=input.getText().toString();
        cursor=Math.max(0,Math.min(history.size(),cursor+delta));
        input.setText(cursor==history.size()?pending:history.get(cursor));
        input.setSelection(input.length());input.requestFocus();
    }
    private void updateLocation(){location.setText(a.getString(R.string.cli_location,a.projectName(),cwd));}
    private void print(String value,int color){
        if(!ui.commandsVisible())return;
        String text=StudioActions.clip(value,32000);
        var lines=new SpannableStringBuilder(transcript.getText());
        int start=lines.length();
        lines.append(text);
        if(!text.endsWith("\n"))lines.append("\n");
        lines.setSpan(new ForegroundColorSpan(color),start,lines.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if(lines.length()>64000)lines.delete(0,lines.length()-48000);
        transcript.setText(lines);
        scroll.post(()->scroll.scrollTo(0,transcript.getHeight()));
    }
    void write(String text){print(text,INK);}
    void fail(int resource){print(a.getString(resource),RED);}
    private void help(){write(a.getString(R.string.cli_help));}
    // Quotes group words. No variable expansion, redirection, chaining or shell execution.
    static List<String> words(String line){
        if(line.length()>4096)throw new IllegalArgumentException();
        var args=new ArrayList<String>();
        var word=new StringBuilder();
        char quote=0;
        boolean token=false,escape=false;
        for(int i=0;i<line.length();i++){
            char c=line.charAt(i);
            if(Character.isISOControl(c))throw new IllegalArgumentException();
            if(escape){word.append(c);escape=false;continue;}
            if(c=='\\'&&quote!='\''){escape=true;token=true;continue;}
            if(quote!=0){if(c==quote)quote=0;else word.append(c);continue;}
            if(c=='\''||c=='"'){quote=c;token=true;continue;}
            if("|&;<>$`".indexOf(c)>=0)throw new IllegalArgumentException();
            if(Character.isWhitespace(c)){
                if(token){args.add(word.toString());word.setLength(0);token=false;}
            }else{word.append(c);token=true;}
        }
        if(quote!=0||escape)throw new IllegalArgumentException();
        if(token)args.add(word.toString());
        return List.copyOf(args);
    }
    String path(String arg){
        if(arg.isEmpty()||arg.contains("\\"))throw new IllegalArgumentException();
        var parts=new ArrayList<String>();
        if(!arg.startsWith("/")&&!cwd.isEmpty())parts.addAll(List.of(cwd.split("/")));
        for(String part:arg.split("/")){
            if(part.isEmpty()||part.equals("."))continue;
            if(part.equals("..")){
                if(parts.isEmpty())throw new IllegalArgumentException();
                parts.remove(parts.size()-1);
            }else parts.add(part);
        }
        return String.join("/",parts);
    }
    private void list(Project p,String dir){
        if(!dir.isEmpty()&&!p.folders.contains(dir)){fail(R.string.cli_path);return;}
        var names=new TreeSet<String>();
        for(String folder:p.folders)if(FileExplorer.parent(folder).equals(dir))names.add(folder.substring(dir.isEmpty()?0:dir.length()+1)+"/");
        for(String file:p.files.keySet())if(FileExplorer.parent(file).equals(dir))names.add(file.substring(dir.isEmpty()?0:dir.length()+1));
        write(names.isEmpty()?"∅":String.join("\n",names));
    }
    private void execute(){
        if(!a.foreground()||!a.hasWindowFocus()||!ui.commandsVisible()||a.gitVisible()||
            a.controls.clicking()||a.operator.active())return;
        String line=input.getText().toString();
        if(line.isBlank())return;
        input.setText("");
        try{
            var args=words(line);
            String cmd=args.get(0);
            boolean git=cmd.equals("git");
            if(!git&&!(Set.of("ls","cd","cat","open").contains(cmd)?args.size()<=2:
                Set.of("help","clear","exit","pwd","status","save","build","run","stop").contains(cmd)&&args.size()==1))
                throw new IllegalArgumentException();
            // Do not echo arbitrary Git arguments, credentials or message text into scrollback.
            boolean remember=!git||Set.of("git status","git log","git branch","git diff","git help",
                "git init","git add .","git diff --staged","git log --oneline","git status -s").contains(line.strip());
            if(remember){
                if(history.size()==40)history.remove(0);
                history.add(line);
                print("❯ "+line,MINT);
            }else if(args.size()>1&&Set.of("add","restore","diff","commit","switch","checkout","branch","log","status").contains(args.get(1))){
                print("❯ git "+args.get(1)+" …",MINT);
            }
            cursor=history.size();pending="";
            if(git){
                if(args.size()==1||args.equals(List.of("git","help"))||args.equals(List.of("git","--help")))write(a.getString(R.string.cli_git_help));
                else a.gitCommand(args.subList(1,args.size()));
                return;
            }
            Project p=a.current();
            String arg=args.size()==2?args.get(1):"";
            switch(cmd){
                case "help" -> help();
                case "clear" -> transcript.setText("");
                case "exit" -> ui.setConsolePage(true);
                case "pwd" -> write("/"+cwd);
                case "ls" -> list(p,arg.isEmpty()?cwd:path(arg));
                case "cd" -> {
                    String next=arg.isEmpty()?"":path(arg);
                    if(!next.isEmpty()&&!p.folders.contains(next)){fail(R.string.cli_path);return;}
                    cwd=next;updateLocation();write("/"+cwd);
                }
                case "cat","open" -> {
                    String name=path(arg);
                    if(!p.files.containsKey(name)){fail(R.string.cli_path);return;}
                    if(cmd.equals("open")){ui.setConsolePage(false);a.select(name);}
                    else if(Project.binaryFile(name))write(ProjectStorage.size(p.files.get(name))+" B");
                    else write(p.files.get(name));
                }
                case "status" -> write(p.name+" · "+a.getResources().getQuantityString(R.plurals.file_count,p.files.size(),p.files.size())+" · "+a.activePath()+
                    (a.unsaved()?" *":"")+"\n"+ui.result.getText());
                case "save" -> {a.saveForBuild(p.copy());write(a.getString(R.string.ui_saved)+p.name);}
                case "build" -> a.buildFromConsole();
                case "run" -> {ui.setConsolePage(true);a.runCurrent();}
                case "stop" -> {a.stopButton();ui.setConsolePage(true);}
            }
        }catch(IllegalArgumentException e){fail(R.string.cli_invalid);}
        catch(IOException e){print(Objects.toString(e.getMessage(),a.getString(R.string.cli_invalid)),RED);}
    }
    Set<String> selection(GitStore.Status status){
        if(reviewed!=null&&(!reviewed.head().equals(status.head())||!reviewed.key().equals(status.key())||
                !reviewed.revision().equals(status.revision())))selected.clear();
        reviewed=status;
        return selected;
    }
}
