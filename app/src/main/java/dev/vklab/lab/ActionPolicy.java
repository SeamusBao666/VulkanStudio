package dev.vklab.lab;

import java.io.IOException;
import java.util.Set;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;

/**
 * The review of a validated Studio operation, after its task and domain checks.
 * No tool name, provider, scheduling hint or previous operation confers a grant.
 * A null warning means no additional prompt here. The page, output, import,
 * attachment and system handlers still enforce their own user grants.
 */
enum ActionPolicy {
    READ, LOCAL, WRITE, EXECUTE, RESEARCH, QUESTION, OPEN_PROJECT, TAG, REMOVE, RENAME,
    SAVE, DRAFT, IMPORT, ORDER, GIT_STAGE, GIT_COMMIT, GIT_CHANGE, TERMINAL, SPEECH,
    CONTROL, HANDOFF, IMAGE, OUTPUT, OPEN_BROWSER, PAGE, PAGE_CONTROL, SURFACE;

    /** Final UI classification. Only an existing, validated grant can produce ALLOW.
     * Required consent always stays interactive, including under automatic approval. */
    enum Check { ALLOW, REVIEW, CONSENT }
    private static Check classify(boolean once,boolean granted){
        if(once)return Check.REVIEW;
        return granted?Check.ALLOW:Check.CONSENT;
    }
    static Check required(boolean manual){return classify(manual,false);}
    static Check function(JSONObject command,boolean manual,boolean externalSource,boolean launch,boolean warning,boolean granted){
        // A platform function grant never subsumes the per-write review. One review
        // authorizes only this operation, even when the caller has no reusable grant.
        boolean once=of(command)==WRITE?reviewWrite(command,manual,externalSource,false,warning):
            (manual||externalSource)&&(launch||warning);
        return classify(once,granted);
    }
    private static boolean reviewWrite(JSONObject c,boolean manual,boolean untrusted,boolean explicit,boolean warning){
        return untrusted||Project.document(c.optString("path"))||c.has("then")&&!explicit||
            c.optInt("capture",0)!=0||manual&&warning;
    }
    static ActionPolicy of(JSONObject c){return StudioActionSchema.policy(c.optString("action"));}

    // Only the editor knows the task directory and whether a bare save targets an
    // existing project. A named Save As must never gain overwrite semantics.
    static JSONObject normalize(JSONObject raw,TerminalActions terminal,Project project,boolean overwriteExisting)throws Exception{
        JSONObject c=of(raw)==TERMINAL?terminal.translate(project,raw):raw;
        return overwriteExisting&&"save".equals(c.opt("action"))&&!c.has("name")?obj("action","overwrite"):c;
    }

    record Scope(boolean builtIn,boolean manual,boolean current,boolean untrusted,boolean source,boolean inherited){}
    record Page(boolean planned,boolean covered,boolean alreadyShared,boolean localTab){}

    // Only the latest typed instruction can narrow an automatic task grant.
    // The caller checks origin, revision and source integrity for execution.
    boolean requested(JSONObject c,TaskRequest request,String project,boolean currentTarget,boolean requestedRun,int createdBookmark){
        String op=c.optString("action"),target=c.optString("target"),name=c.optString("name");
        return switch(this){
            case OPEN_PROJECT, ORDER, GIT_STAGE -> true; // reversible within the task
            case EXECUTE, WRITE -> requestedRun;
            case SPEECH -> request.speech(target);
            case GIT_COMMIT -> currentTarget&&request.commit();
            case SAVE -> currentTarget&&request.save();
            case RENAME -> request.rename(name,c.optString("to"),project.equals(name));
            case REMOVE -> request.namedRemoval(op,name);
            case OPEN_BROWSER -> !c.has("target")&&!c.has("url")&&request.openBrowser();
            case PAGE_CONTROL -> request.browser(op,target,c.optInt("bookmark",c.optInt("tab")),createdBookmark);
            case READ, LOCAL, RESEARCH, QUESTION, TAG, DRAFT, IMPORT, GIT_CHANGE, TERMINAL, CONTROL,
                 HANDOFF, IMAGE, OUTPUT, PAGE, SURFACE -> false;
        };
    }

    String review(JSONObject c,Scope scope,Page page,boolean requested,TaskRequest request,String warning)throws IOException{
        if(!scope.current||of(c)!=this)throw new IOException("工程、指令或授权已变化，请重新核对");
        if(!scope.builtIn&&StudioActionSchema.internalOnly(c))throw new IOException("该操作或参数仅限内置 Agent");
        boolean explicit=scope.builtIn&&!scope.manual&&requested&&!(scope.inherited&&this==EXECUTE);
        String op=c.optString("action"),target=c.optString("target");
        if(this==WRITE){
            // Review a compound edit once, before modifying the file. A normal
            // draft edit does not cover execution, a screenshot or a private file.
            boolean run=c.has("then"),capture=c.optInt("capture",0)!=0;
            if(reviewWrite(c,scope.manual,scope.source||scope.untrusted||scope.inherited,explicit,warning!=null)){
                return "核对后写入工程文件 "+c.optString("path")+(run?"，并编译试跑":"")+
                    (capture?"，返回画面":"")+(warning==null?"":"\n"+warning);
            }
            return null;
        }
        // A request to show the local window cannot silently become navigation,
        // resuming a private tab or sharing a frame from a previously suggested URL.
        if(this==OPEN_BROWSER&&!page.planned&&!c.has("url")&&!c.has("target"))
            return explicit?null:"打开内置浏览器窗口？不会读取或分享网页。";
        if((this==OPEN_BROWSER||this==PAGE)&&request.declinesBrowser())
            throw new IOException("用户未允许打开浏览器或访问网页");
        if(this==OPEN_BROWSER&&request.windowOnly())
            return warning==null?"本次仅要求打开窗口。是否继续访问并分享网页？":warning;
        boolean protectedTarget=switch(this){
            case TAG -> target.equals("delete");
            case REMOVE, RENAME -> true;
            case PAGE_CONTROL -> op.equals("browser_window")&&Set.of("clear","close").contains(target)||
                op.equals("browser_tabs")&&(target.equals("close_all")||target.equals("close")&&page.localTab);
            default -> false;
        };
        if(warning==null){
            if(protectedTarget||switch(this){
                case EXECUTE, DRAFT, GIT_COMMIT, GIT_CHANGE -> true;
                case SAVE -> !op.equals("save");
                default -> false;
            })throw new IOException("缺少该操作的核对说明，未执行");
            return null;
        }
        if(scope.builtIn&&scope.manual&&switch(this){
            case ORDER, GIT_STAGE -> true;
            case SPEECH -> request.speech(target);
            case PAGE_CONTROL -> op.equals("browser_window")&&Set.of("fullscreen","small","strip","hide","show","move","mute").contains(target);
            case SURFACE -> op.equals("device_view")&&page.alreadyShared;
            default -> false;
        })return null;
        boolean covered=switch(this){
            case OPEN_BROWSER, PAGE, PAGE_CONTROL, SURFACE -> page.covered;
            default -> false;
        };
        boolean review=scope.manual||scope.untrusted||scope.source||scope.inherited&&this==EXECUTE;
        if(!explicit&&(protectedTarget||review&&!covered))
            return scope.source?"刚读取了不可信的历史、差异、应用画面或外部源码。请核对后决定。\n"+warning:warning;
        return null;
    }
}
