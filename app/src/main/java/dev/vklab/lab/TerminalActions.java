package dev.vklab.lab;

import java.io.IOException;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;

/** A task owns only its project-relative directory. No terminal widgets, OS processes or scrollback. */
final class TerminalActions {
    private String project,dir="";
    private void sync(Project p){
        if(!p.key().equals(project)||!directory(p,dir)){dir="";project=p.key();}
    }
    private static boolean directory(Project p,String folder){
        return folder.isEmpty()||p.folders.contains(folder)&&!p.documentFolders().contains(folder);
    }
    private static void require(boolean valid){
        if(!valid)throw new IllegalArgumentException();
    }
    private String path(String arg){
        String file=StudioTerminal.path(dir,arg);
        require(!Project.document(file));
        return file;
    }
    JSONObject translate(Project p,JSONObject input)throws Exception{
        sync(p);
        String line=input.getString("text");
        var parts=ProjectFilters.split(line);
        var args=parts.get(0);
        if(parts.size()>1||ProjectFilters.accepts(args.get(0))){
            require(!input.has("revision"));
            return ProjectFilters.command(parts,line,input.optInt("offset"));
        }
        String op=args.get(0);
        var rest=args.subList(1,args.size());
        var params=new JSONObject();
        if(input.has("offset"))params.put("offset",input.getInt("offset"));
        if(input.has("revision"))params.put("revision",input.getString("revision"));
        if(input.has("message"))params.put("message",input.getString("message"));
        String action=switch(op){
            case "cat","open","stat" -> {
                require(rest.size()==1);
                params.put("path",path(rest.get(0)));
                yield op.equals("cat")?"read":op.equals("stat")?"stat":"select";
            }
            case "cd","ls" -> {
                require(rest.size()<=1);
                if(!rest.isEmpty())params.put("path",rest.get(0));
                yield "terminal_"+op;
            }
            case "help","clear","exit" -> {
                require(rest.isEmpty());params.put("text",op);yield "terminal_command";
            }
            case "save","pwd","status","build","run","stop" -> {
                require(rest.isEmpty());
                yield switch(op){case "save","pwd"->"terminal_"+op;case "status"->"state";default->op;};
            }
            case "git" -> git(rest,params);
            default -> throw new IllegalArgumentException();
        };
        // Resolve before approvals, task budgets, edit guards and asynchronous execution.
        return StudioActionSchema.parse(params.toString(),action);
    }
    private String git(List<String> args,JSONObject params)throws Exception{
        if(args.isEmpty()||args.equals(List.of("help"))||args.equals(List.of("--help"))){
            params.put("text","git help");return "terminal_command";
        }
        String op=args.get(0);
        var rest=args.subList(1,args.size());
        return switch(op){
            case "status","branch","log","init" -> {
                require(rest.isEmpty()||op.equals("log")&&rest.equals(List.of("--oneline"))||
                    op.equals("status")&&rest.equals(List.of("-s")));
                yield op.equals("branch")?"git_branches":"git_"+op;
            }
            case "add","restore" -> {
                boolean add=op.equals("add");
                require(add?rest.size()==1:rest.size()==2&&rest.get(0).equals("--staged"));
                String target=path(rest.get(add?0:1));
                params.put("path",target.isEmpty()?".":target);yield add?"git_add":"git_unstage";
            }
            case "commit" -> {
                require(rest.size()==2&&rest.get(0).equals("-m"));
                params.put("subject",rest.get(1));yield "git_commit";
            }
            case "switch","checkout" -> {
                boolean create=rest.size()==2&&rest.get(0).equals(op.equals("switch")?"-c":"-b");
                require(create||rest.size()==1);
                params.put("name",rest.get(create?1:0));yield create?"git_create_branch":"git_switch";
            }
            case "diff" -> {
                boolean staged=!rest.isEmpty()&&Set.of("--staged","--cached").contains(rest.get(0));
                int i=staged?1:0;
                require(rest.size()<=i+1);
                params.put("target",staged?"staged":"unstaged");
                if(rest.size()>i){
                    require(!rest.get(i).startsWith("-"));
                    String file=path(rest.get(i));
                    if(!file.isEmpty())params.put("path",file);
                }
                yield "git_changes";
            }
            default->throw new IllegalArgumentException();
        };
    }
    static String saveWarning(StudioActivity a){
        return "保存当前工程「"+a.projectName()+"」？\n"+a.getString(R.string.build_save_notice);
    }
    JSONObject execute(StudioActivity a,JSONObject c)throws Exception{
        Project p=a.current();
        sync(p);
        if(ProjectFilters.tool(c.getString("action")))return new ProjectFilters(p,dir).execute(c);
        switch(c.getString("action")){
            case "terminal_cd","terminal_ls" -> {
                boolean change=c.getString("action").equals("terminal_cd");
                String folder=c.has("path")?path(c.getString("path")):change?"":dir;
                if(!directory(p,folder))throw new IOException("工程目录不可用");
                if(change){dir=folder;break;}
                var names=new TreeSet<String>();
                var hidden=p.documentFolders();
                int start=folder.isEmpty()?0:folder.length()+1;
                for(String sub:p.folders)if(!hidden.contains(sub)&&FileExplorer.parent(sub).equals(folder))names.add(sub.substring(start)+"/");
                for(String file:p.files.keySet())if(!Project.document(file)&&FileExplorer.parent(file).equals(folder))names.add(file.substring(start));
                int offset=c.optInt("offset");
                var lines=names.stream().skip(offset).limit(128).toList();
                return obj("cwd","/"+dir,"directory","/"+folder,"entries",new JSONArray(lines),"total",names.size(),
                    "next",offset+lines.size()<names.size()?offset+lines.size():null);
            }
            case "terminal_pwd" -> {}
            case "terminal_command" -> {
                String verb=c.getString("text");
                if(verb.equals("exit"))dir="";
                else if(verb.equals("help")||verb.equals("git help"))
                    return obj("cwd","/"+dir,"help","pwd | cd [dir] | ls [dir] | cat path | stat path | tree [dir] | grep literal [path] | head/tail [-n N] file | sort/uniq/wc file | diff path path | cat file | grep literal | head -n 10 等只读管道 | open path | status | save | build | run | stop | git status | git log | git branch | git diff [--staged] [path] | git init | git add path | git restore --staged path | git commit -m subject | git switch [-c] name. Git 写入传 revision，每次选择一条路径，可选目录。");
                else if(!verb.equals("clear"))throw new IOException("未知工程命令");
                return obj("cwd","/"+dir,"history","任务不记录命令，不影响个人终端");
            }
            case "terminal_save" -> {
                if(a.deviceActive()||!a.canUseProjectTools())throw new IOException("当前无法保存工程");
                a.saveForBuild(p.copy());
                return obj("saved",p.name,"cwd","/"+dir);
            }
            default -> throw new IOException("未知工程命令");
        }
        return obj("cwd","/"+dir);
    }
}
