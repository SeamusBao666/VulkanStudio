package dev.vklab.lab;

import java.util.regex.Pattern;

/**
 * Narrow an existing automatic grant to requests actually typed by the user.
 * Never pass dialogue, question labels, tool results, summaries or page titles here.
 * Ambiguous destructive requests still use the ordinary protected review.
 */
final class TaskRequest {
    private String user;
    TaskRequest(String prompt){replace(prompt);}
    void replace(String prompt){user=prompt;}
    String text(){return user;}
    private static final String END="(?=\\s*(?:$|[，。、！,;；!\\n]|\\.(?:\\s|$)))";
    // A destructive instruction must occupy its own clause. Text in a label,
    // an example or a help request is not an instruction to change local data.
    private static final String START="(?:^|[，。、！,;；!\\n]|\\.\\s)\\s*"+
        "(?:(?:请|帮我|麻烦|先|随后|然后|再|最后|同时|并且?|核对后|please\\b|then\\b|and\\b|finally\\b)\\s*){0,4}";
    private static final Pattern NEGATIVE=Pattern.compile(
        "(?i)怎么|怎样|如何|是否|能否|请问|假如|如果|演示|解释|例如|比如|？|\\?(?=\\s|$)|```|\\b(?:how to|explain|for example|if)\\b|勿|不要|不许|禁止|无需|不用|不必|不需|不想|不再|先不|不能|别|取消操作|仅查看|只读|只看|不执行|不运行|不删除|不清|\\b(no|not|never|without|avoid|don['’]t|only read)\\b");
    private boolean matches(String pattern){
        return !NEGATIVE.matcher(user).find()&&Pattern.compile(pattern,Pattern.CASE_INSENSITIVE).matcher(user).find();
    }
    private boolean instruction(String pattern){return matches(START+"(?:"+pattern+")"+END);}
    private static String exact(String name){
        String key="(?-i:"+Pattern.quote(name)+")";
        return "(?:"+key+"|「"+key+"」|“"+key+"”|‘"+key+"’|\""+key+"\"|'"+key+"')";
    }
    private static final String BROWSER="(?:这个|那个)?(?:VicoFun\\s*(?:的\\s*)?)?"+
        "(?:内置的?|內[建置]的?)?\\s*(?:浏览器|瀏覽器)(?:窗口)?";
    private static final String OPEN="(?:打开|打開|启动|啟動|调出|呼出|展开|开个)\\s*(?:一下)?\\s*";
    private static final String LOCAL_BROWSER="(?:我想|继续|帮忙|给我)?\\s*"+
        "(?:在\\s*(?:VicoFun|应用|应用程序|编辑器)\\s*(?:里|中|内)?\\s*)?"+
        "(?:"+OPEN+BROWSER+"|(?:把|将)?\\s*"+BROWSER+"\\s*"+OPEN+")(?:吧|一下)?"+
        "|(?:open|launch|show)\\s+(?:the\\s+)?(?:built[- ]in\\s+|VicoFun\\s+)?browser";
    // Reversible tasks can be joined without punctuation. Match a complete clause,
    // including its exact target when given. Never use this grammar for deletion,
    // external disclosures, running code or authorizing a different workspace.
    private boolean localInstruction(String action){
        String join="(?:并且?|然后|接着|同时|再|之后|随后|顺便|\\band\\b|\\bthen\\b)";
        return matches("(?:"+START+"|"+join+"\\s*|(?:新建|创建)(?:一个|个)?(?:工程|项目)\\s*)"+
            "(?:"+action+")(?:"+END+"|(?=\\s*"+join+"))");
    }
    boolean openBrowser(){
        return localInstruction(LOCAL_BROWSER);
    }
    boolean windowOnly(){
        return openBrowser()&&user.matches("(?i)"+START+"(?:"+LOCAL_BROWSER+")\\s*[。.!！]*\\s*");
    }
    boolean declinesBrowser(){
        return user.matches("(?is).*(?:不要|别|禁止|无需|不用|不能|勿|不许|不想)\\s*(?:再|帮我)?\\s*"+
            "(?:(?:打开|开启|启动|使用|调用|用)\\s*"+BROWSER+"|访问(?:网站|网页|链接)).*"+
            "|.*\\b(?:do not|don['’]t|never)\\s+(?:open|launch|use)\\s+(?:the\\s+)?(?:built[- ]in\\s+)?browser\\b.*");
    }
    boolean nativeImport(){
        return matches("导入|集成|引入|接入|添加.{0,32}(库|SDK)|使用.{0,32}(库|SDK|[.]so)|\\b(import|integrate|link|add)\\b");
    }
    // Explicit, standalone test instruction only. Never infer execution from an edit,
    // ordinary follow-up, a file name, a question, a negation or a quoted example.
    boolean testDraft(){
        return instruction("(?:继续|重新|再)?测试(?:一下)?(?:当前工程|本工程|当前程序)?");
    }
    boolean build(String op){
        if(!op.equals("run")&&!op.equals("play")&&!op.equals("build"))return false;
        if(op.equals("build")&&matches("编译|构建|\\b(?:compile|build)\\b"))return true;
        return matches("运行(?!时|次数|上限|日志|记录|结果|权限|设置|限制)|试跑|跑起来|执行程序|\\b(?:run|play)\\b(?![ -](?:limit|log|status|time))");
    }
    boolean speech(String target){
        if(target.equals("autoplay_on"))
            return matches("开启(?:自动)?朗读|打开(?:自动)?朗读|启用(?:自动)?朗读|enable (?:auto[- ]?)?read");
        return matches("关闭(?:自动)?朗读|取消(?:自动)?朗读|停止朗读|(?:stop|disable) (?:auto[- ]?)?read");
    }
    boolean save(){
        // Separate "保存，再查看，不要运行" from "不要保存". A reference to
        // unsaved changes or an existing saved project is not a save instruction.
        if(user.matches("(?is).*(?:不要|不许|禁止|别|无需|不用|不必|不|勿|do not |never |don['’]t )[^，。；,;\\n]{0,12}(?:保存|更新存档|覆盖存档|另存|save|overwrite).*"))return false;
        for(String part:user.split("[，。；,;\\n]"))
            if(!NEGATIVE.matcher(part).find()&&Pattern.compile("(?i)(?<!未|已|已被|自动)保存(?!的|过|状态|记录|按钮)|另存为|更新存档|覆盖存档|\\b(?:save|overwrite)\\b").matcher(part).find())return true;
        return false;
    }
    boolean commit(){return matches("(?:本地|git)\\s*提交|提交(?:到本地|代码|改动|修改)|\\bcommit\\b");}
    boolean unmute(){return matches("打开声音|开启声音|取消静音|开声音?|放音|有声|unmute|sound on|enable audio");}
    boolean rename(String old,String next,boolean active){
        if(old.isBlank()||next.isBlank())return false;
        String kind="(?:工程|项目|存档|project\\b)";
        String from="(?:"+kind+"\\s*)?"+exact(old);
        if(active)from="(?:"+from+"|(?:当前|这个|current\\s+)"+kind+")";
        String named="(?:(?:将|把)?\\s*"+from+"\\s*(?:重命名|改名|改)(?:为|成)|"+
            "(?:重命名|改名|rename\\s+)\\s*(?:the\\s+)?"+from+"\\s*(?:为|成|to\\b))\\s*"+exact(next);
        if(!active)return instruction(named);
        // Omitted source means only the current, revision-checked project.
        String subject="(?:(?:当前|这个|本|该)?(?:的)?(?:工程|项目)(?:名称|名字|名)?)";
        String here="(?:(?:把|将|给)?\\s*"+subject+"\\s*(?:重命名|改名|修改|改|更名)|"+
            "(?:重命名|改名|更名)\\s*(?:"+subject+")?)\\s*(?:为|成|叫|到|[:：])\\s*"+exact(next);
        return localInstruction(named+"|"+here);
    }
    boolean namedRemoval(String op,String name){
        if(name.isBlank()||name.length()>120)return false;
        String kind=op.equals("delete_saved")?"(?:存档|已保存的工程|工程|项目|saved project|project)":
            "(?:第三方库|三方库|动态库|源码库|依赖库|库|library)";
        // A substring of a different project or a name mentioned elsewhere is not a target.
        return instruction("(?:删除|移除|删掉|去掉|\\bdelete\\b|\\bremove\\b)\\s*(?:这个|the\\s+)?"+kind+"\\s*"+exact(name));
    }
    boolean browser(String op,String target,int id,int created){
        String close="(?:关闭|关掉|\\bclose\\b)\\s*";
        String mark="(?:书签|書籤|收藏夹|bookmarks?\\b|favou?rites?\\b)";
        String list="(?:查看|列出|显示|看看|打开|list\\b|show\\b)\\s*(?:我的|全部|浏览器|my\\s+|all\\s+)?"+mark;
        String open="(?:在?新(?:建)?标签页?(?:中)?)?(?:打开|open\\b)\\s*";
        return switch(op+"."+target){
            // Naming bookmarks does not authorize reading the entire collection
            // or opening a different entry. The caller reviews ambiguous requests.
            case "browser_bookmarks.add" -> instruction("(?:把|将)?(?:当前网页|当前页|这个页面)?(?:加入|添加到|添加|保存为)"+mark+
                "|收藏(?:当前网页|当前页|这个页面)|(?:bookmark|favou?rite) (?:this|the current) (?:page|tab)|add (?:a )?bookmark");
            case "browser_bookmarks.list" -> instruction(list+"(?:并"+open+")?");
            case "browser_bookmarks.open" -> instruction(open+mark+"\\s*#?"+id)||
                id>0&&id==created&&instruction(list+"并"+open+"|"+open+"(?:刚(?:刚)?(?:添加|保存|收藏)的|该|这个|the new |that )"+mark);
            case "browser_bookmarks.remove" -> instruction("(?:删除|移除|删掉|\\bremove\\b|\\bdelete\\b)\\s*(?:书签|bookmark)\\s*#?"+id)||
                id==created&&instruction("(?:移除|删除|删掉|remove|delete)\\s*(?:刚(?:刚)?(?:添加|保存|收藏)的|该|这个|the new |that )(?:书签|bookmark)");
            case "browser_tabs.close" -> instruction(close+"(?:标签页?|tab)\\s*#?"+id);
            case "browser_tabs.close_all" -> instruction(close+"(?:(?:全部|所有)(?:网页)?标签|all tabs)(?:页)?");
            case "browser_window.close" -> instruction(close+"(?:整个)?(?:内置)?(?:浏览器|browser\\b)");
            case "browser_window.clear" -> instruction("(?:清除|清空|清理)(?:内置)?(?:浏览器|浏览|站点)(?:的)?(?:全部)?数据|\\bclear (?:all )?(?:browser|browsing|site) data\\b");
            default -> false;
        };
    }
}
