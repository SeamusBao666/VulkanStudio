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

/** Private inline terminal. The human may explicitly enter sh. Project commands never fall through to it. */
final class StudioTerminal {
    final LinearLayout root;
    final EditText input;
    final TextView submit;
    private final TextView transcript,location,clear,previous,next,prompt,mode;
    private AndroidShell shell;
    private final ScrollView scroll;
    private final StudioActivity a;
    private final StudioUi ui;
    private final List<String> history=new ArrayList<>();
    private int cursor,retainedScroll=-1; // -1 follows the prompt, otherwise keep the user's scrollback.
    private boolean started;
    private String cwd="",pending="";
    private final GitStore.Selection staged=new GitStore.Selection();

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
        mode=ui.action("sh",MINT,"",v->{if(allowed()){if(shell==null)openShell();else shell.interrupt();}});
        top.addView(mode,ui.params(54,ui.match));
        top.addView(ui.action("help",LILAC,"",v->help()),ui.params(48,ui.match));
        clear=ui.action("",LILAC,"",v->transcript.setText(""));
        top.addView(clear,ui.params(60,ui.match));
        root.addView(top,ui.params(ui.match,36));
        scroll=new ScrollView(a){
            @Override public boolean requestChildRectangleOnScreen(View child,android.graphics.Rect rect,boolean immediate){
                // A pending caret reveal can outlive a subsequent manual scroll.
                return super.requestChildRectangleOnScreen(child,rect,true);
            }
            @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
                super.onLayout(changed,l,t,r,b);
                // The transcript and the IME can both change size in this pass.
                // Restore against the measured sheet, before the frame is drawn.
                if(root.isShown())scrollTo(0,retainedScroll<0?getChildAt(0).getHeight():retainedScroll);
            }
        };
        scroll.setSmoothScrollingEnabled(false);
        transcript.setSingleLine(false);
        transcript.setEllipsize(null);
        transcript.setTextIsSelectable(true);
        transcript.setLineSpacing(ui.dp(3),1);
        transcript.setTypeface(Typeface.MONOSPACE);
        transcript.setIncludeFontPadding(false);
        transcript.setMinHeight(0);transcript.setMinimumHeight(0);
        ui.pad(transcript,12,8,12,0);
        var sheet=ui.box(true,0xff0b1019);
        sheet.addView(transcript,ui.params(ui.match,ui.wrap));
        scroll.setFillViewport(true);
        sheet.setGravity(Gravity.TOP|Gravity.START);
        scroll.addView(sheet,new ScrollView.LayoutParams(ui.match,ui.wrap));
        root.addView(scroll,ui.weight(false,1));
        var row=ui.box(false,0xff0b1019);
        ui.pad(row,8,0,4,0);
        prompt=ui.label("❯",16,MINT,true);
        prompt.setGravity(Gravity.CENTER);
        row.addView(prompt,ui.params(24,ui.match));
        input=ui.librarySearch(R.string.cli_hint);
        input.setTypeface(Typeface.MONOSPACE);
        input.setBackground(null);
        input.setHintTextColor(0xff8595ae);
        input.setTextSize(13);
        input.setMinHeight(0);input.setMinimumHeight(0);
        ui.pad(input,0,2,0,2);
        input.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        input.setSingleLine(false);
        input.setMinLines(1);
        input.setSaveEnabled(false);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4097)});
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHorizontallyScrolling(false);
        input.setMaxLines(8);
        input.setImeOptions(EditorInfo.IME_ACTION_GO|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|
            EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setOnEditorActionListener((v,id,event)->{
            if(event==null||event.getAction()==KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0)execute();
            return true;
        });
        input.setOnKeyListener((v,key,e)->{
            if(shell!=null&&e.isCtrlPressed()&&(key==KeyEvent.KEYCODE_C||key==KeyEvent.KEYCODE_D)){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&allowed()){
                    if(key==KeyEvent.KEYCODE_C)shell.interrupt();else stopShell(true);
                }
                return true;
            }
            if(key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_NUMPAD_ENTER){
                if(e.getAction()==KeyEvent.ACTION_UP&&!e.isCanceled())execute();
                return true;
            }
            if(key!=KeyEvent.KEYCODE_DPAD_UP&&key!=KeyEvent.KEYCODE_DPAD_DOWN)return false;
            if(e.getAction()==KeyEvent.ACTION_DOWN)recall(key==KeyEvent.KEYCODE_DPAD_UP?-1:1);
            return true;
        });
        var textBounds=new LinearLayout.LayoutParams(0,ui.wrap,1f);
        textBounds.gravity=Gravity.CENTER_VERTICAL;
        row.addView(input,textBounds);
        previous=ui.action("↑",LILAC,"",v->recall(-1));
        next=ui.action("↓",LILAC,"",v->recall(1));
        for(var item:List.of(previous,next)){
            item.setTextSize(19);
            top.addView(item,ui.params(32,ui.match));
        }
        submit=ui.action("",MINT,"",v->execute());
        top.addView(submit,ui.params(46,ui.match));
        row.setMinimumHeight(ui.dp(34));
        row.setGravity(Gravity.CENTER_VERTICAL);
        sheet.addView(row,ui.params(ui.match,ui.wrap));
        sheet.setOnClickListener(v->focusLine());
        prompt.setOnClickListener(v->focusLine());
        input.setOnClickListener(v->bottom());
        // Opening the page chooser dismisses the IME before hide(). Preserve a
        // scrollback position across that resize instead of jumping to the end.
        scroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->{
            if(!scroll.isInLayout()&&root.isShown())
                retainedScroll=scroll.canScrollVertically(1)?Math.max(0,y):-1;
        });
        languageChanged();
    }
    private void bottom(){
        retainedScroll=-1;
        if(root.isShown())scroll.scrollTo(0,scroll.getChildAt(0).getHeight());
    }
    private void focusLine(){
        bottom();
        input.requestFocus();
        input.post(()->{
            var controller=input.getWindowInsetsController();
            if(controller!=null&&input.isShown()&&input.hasFocus())controller.show(WindowInsets.Type.ime());
        });
    }
    void languageChanged(){
        clear.setText(R.string.ui_clear);clear.setContentDescription(clear.getText());
        submit.setText(R.string.cli_go);submit.setContentDescription(submit.getText());
        input.setHint(shell==null?R.string.cli_hint:R.string.sh_hint);
        previous.setContentDescription(a.getString(R.string.cli_prev));
        next.setContentDescription(a.getString(R.string.cli_next));
    }
    void enter(){
        root.setVisibility(View.VISIBLE);
        updateLocation();
        if(!started)print(a.getString(R.string.cli_intro)+"\n"+a.getString(R.string.sh_intro),MUTED);
        if(!started||retainedScroll<0)focusLine();
        started=true;
    }
    void hide(){
        stopShell(true);
        if(retainedScroll<0)retainedScroll=scroll.getScrollY();
        a.hideKeyboard();
        root.setVisibility(View.GONE);
        input.clearFocus();
    }
    void reset(){
        stopShell(false);
        started=false;retainedScroll=-1;
        input.setText("");transcript.setText("");location.setText("");
        pending=cwd="";cursor=0;history.clear();staged.clear();
    }
    private void recall(int delta){
        if(shell!=null)return;
        if(cursor==history.size())pending=input.getText().toString();
        cursor=Math.max(0,Math.min(history.size(),cursor+delta));
        input.setText(cursor==history.size()?pending:history.get(cursor));
        input.setSelection(input.length());input.requestFocus();
    }
    private void updateLocation(){
        location.setText(shell==null?a.getString(R.string.cli_location,a.projectName(),cwd):a.getString(R.string.sh_title));
        mode.setText(shell==null?"sh":"Ctrl+C");
        mode.setContentDescription(mode.getText());
        prompt.setText(shell==null?"❯":"$");
        input.setHint(shell==null?R.string.cli_hint:R.string.sh_hint);
        previous.setVisibility(shell==null?View.VISIBLE:View.GONE);
        next.setVisibility(shell==null?View.VISIBLE:View.GONE);
    }
    private void print(String value,int color){
        if(!ui.commandsVisible())return;
        String text=StudioActions.clip(value,32000);
        var lines=new SpannableStringBuilder(transcript.getText());
        if(lines.length()>0&&lines.charAt(lines.length()-1)!='\n')lines.append('\n');
        int start=lines.length();
        lines.append(text);
        if(shell!=null&&!text.endsWith("\n"))lines.append("\n");
        lines.setSpan(new ForegroundColorSpan(color),start,lines.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if(lines.length()>64000)lines.delete(0,lines.length()-48000);
        transcript.setText(lines);
        bottom();
    }
    void write(String text){print(text,INK);}
    void fail(int resource){print(a.getString(resource),RED);}
    private void help(){
        if(shell!=null){write(a.getString(R.string.sh_help));return;}
        write(a.getString(R.string.cli_help)+"\n"+a.getString(R.string.sh_intro));
    }
    private boolean allowed(){
        return a.foreground()&&a.hasWindowFocus()&&ui.commandsVisible()&&!a.gitVisible()&&
            !a.controls.clicking()&&!a.operator.active();
    }
    private void openShell(){
        if(!allowed()||shell!=null)return;
        input.setText("");
        print(a.getString(R.string.sh_help),MUTED);
        transcript.append("\n");
        shell=new AndroidShell(data->{
            String text=data.replaceAll("\\x1b\\[[0-?]*[ -/]*[@-~]","")
                .replaceAll("[\\x00-\\x08\\x0b-\\x1f\\x7f]","");
            if(!text.isEmpty()){
                if(transcript.length()>64000)transcript.setText(transcript.getText().subSequence(transcript.length()-48000,transcript.length()));
                transcript.append(text);
                bottom();
            }
        },ok->{
            stopShell(false);
            if(ok)print(a.getString(R.string.sh_closed),MUTED);else fail(R.string.sh_failed);
        });
        updateLocation();focusLine();
        shell.open(a,Math.max(20,(int)(scroll.getWidth()/input.getPaint().measureText("M"))),
            Math.max(3,scroll.getHeight()/input.getLineHeight()));
    }
    private void stopShell(boolean notice){
        if(shell==null)return;
        shell.close();shell=null;
        input.setText("");updateLocation();
        if(notice)print(a.getString(R.string.sh_closed),MUTED);
    }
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
    String path(String arg){return path(cwd,arg);}
    static String path(String cwd,String arg){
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
    // Suppress our command echo and recall for explicit credential arguments only.
    // Do not alter the command passed to sh or try to classify arbitrary program output.
    private static final java.util.regex.Pattern CREDENTIAL_ARGUMENT=java.util.regex.Pattern.compile(
        "(?i)(?:^|[\\s;&|])['\"]?(?:--(?:password|token|api-key|access-token|client-secret)(?:=|\\s+)|"+
        "(?:API_KEY|OPENAI_API_KEY|ANTHROPIC_API_KEY|DEEPSEEK_API_KEY|GEMINI_API_KEY|GLM_API_KEY|ZHIPUAI_API_KEY|GITHUB_TOKEN|GH_TOKEN|ACCESS_TOKEN|PASSWORD|TOKEN)="+
        "|Authorization:\\s*(?:Bearer|Basic)\\s+)\\S");
    static boolean credentialArgument(String line){return CREDENTIAL_ARGUMENT.matcher(line).find();}
    private void execute(){
        if(!allowed())return;
        retainedScroll=-1;
        String line=input.getText().toString();
        if(shell!=null){
            if(line.strip().equals("clear")){transcript.setText("");input.setText("");return;}
            if(!shell.line(line)){fail(R.string.sh_line);return;}
            input.setText("");
            print(credentialArgument(line)?"$ …":"$ "+line,MINT);
            return;
        }
        if(line.strip().equals("sh")){openShell();return;}
        if(line.isBlank())return;
        input.setText("");
        try{
            var parts=ProjectFilters.split(line);
            var args=parts.get(0);
            String cmd=args.get(0);
            if(parts.size()>1||ProjectFilters.accepts(cmd)){
                try{
                    var query=ProjectFilters.command(parts,line,0);
                    var result=new ProjectFilters(a.current(),cwd).execute(query);
                    print(credentialArgument(line)?"❯ …":"❯ "+line,MINT);
                    String text=result.getString("text").stripTrailing();
                    write((text.isEmpty()?"∅":text)+(result.has("next")?"\n…":""));
                }catch(Exception invalid){fail(R.string.cli_invalid);}
                return;
            }
            boolean git=cmd.equals("git");
            if(!git&&!(cmd.equals("stat")?args.size()==2:
                Set.of("ls","cd","cat","open").contains(cmd)?args.size()<=2:
                Set.of("help","clear","exit","pwd","status","save","build","run","stop").contains(cmd)&&args.size()==1))
                throw new IllegalArgumentException();
            // Do not echo arbitrary Git arguments, credentials or message text into scrollback.
            boolean remember=!git||Set.of("git status","git log","git branch","git diff","git help",
                "git init","git add .","git diff --staged","git log --oneline","git status -s").contains(line.strip());
            if(remember&&!credentialArgument(line)){
                if(history.size()==40)history.remove(0);
                history.add(line);
                print("❯ "+line,MINT);
            }else if(!git)print("❯ …",MINT);
            else if(args.size()>1&&Set.of("add","restore","diff","commit","switch","checkout","branch","log","status").contains(args.get(1))){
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
                case "exit" -> ui.endConsoleSession();
                case "pwd" -> write("/"+cwd);
                case "ls" -> list(p,arg.isEmpty()?cwd:path(arg));
                case "cd" -> {
                    String next=arg.isEmpty()?"":path(arg);
                    if(!next.isEmpty()&&!p.folders.contains(next)){fail(R.string.cli_path);return;}
                    cwd=next;updateLocation();write("/"+cwd);
                }
                case "stat" -> write(StudioActions.stat(p,path(arg)).toString());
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
        staged.review(status);
        return staged.paths;
    }
}
