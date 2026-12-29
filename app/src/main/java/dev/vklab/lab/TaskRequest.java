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
    private static final Pattern NEGATIVE=Pattern.compile(
        "(?i)怎么|如何|是否|假如|如果|演示|解释|例如|比如|```|\\b(?:how to|explain|for example|if)\\b|不要|不许|禁止|无需|不用|不必|不需|不想|不再|先不|不能|别|取消操作|仅查看|只读|只看|不执行|不运行|不删除|不清|\\b(no|not|never|without|avoid|don['’]t|only read)\\b");
    private boolean matches(String pattern){
        return !NEGATIVE.matcher(user).find()&&Pattern.compile(pattern,Pattern.CASE_INSENSITIVE).matcher(user).find();
    }
    boolean nativeImport(){
        return matches("导入|集成|引入|接入|添加.{0,32}(库|SDK)|使用.{0,32}(库|SDK|[.]so)|\\b(import|integrate|link|add)\\b");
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
    boolean limit(String target,int value){
        String setting=target.equals("runs")?"(?:运行次数|编译运行次数|运行上限|run limit|runs)":
            "(?:任务时长|时长上限|时间上限|time limit|minutes)";
        String number=value==0?"(?:不限|无上限|无限制|0|unlimited)":Integer.toString(value);
        return matches(setting+"[^，。；,;\\n\\d]{0,16}"+number+"(?!\\d)");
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
    boolean bookmarks(){return matches("书签|收藏|書籤|bookmark|favou?rite");}
    boolean unmute(){return matches("打开声音|开启声音|取消静音|开声音?|放音|有声|unmute|sound on|enable audio");}
    boolean rename(String old,String next,boolean active){
        return !old.isBlank()&&!next.isBlank()&&(user.contains(old)||active&&user.matches("(?is).*(?:当前|这个|current).*"))&&
            matches("(?:重命名|改名|改为|改成|rename).*?(?-i:"+Pattern.quote(next)+")"+END);
    }
    boolean namedRemoval(String op,String name){
        if(name.isBlank()||name.length()>120)return false;
        String kind=op.equals("delete_saved")?"(?:存档|已保存的工程|工程|项目|saved project|project)":
            "(?:第三方库|三方库|动态库|源码库|依赖库|库|library)";
        String key="(?-i:"+Pattern.quote(name)+")";
        String exact="(?:"+key+"|「"+key+"」|“"+key+"”|‘"+key+"’|\""+key+"\"|'"+key+"')"+END;
        // A substring of a different project or a name mentioned elsewhere is not a target.
        return matches("(?:删除|移除|删掉|去掉|\\bdelete\\b|\\bremove\\b)\\s*(?:这个|the\\s+)?"+kind+"\\s*"+exact);
    }
    boolean browser(String op,String target,int id,int created){
        String close="(?:关闭|关掉|\\bclose\\b)\\s*";
        return switch(op+"."+target){
            case "browser_bookmarks.remove" -> matches("(?:删除|移除|删掉|\\bremove\\b|\\bdelete\\b)\\s*(?:书签|bookmark)\\s*#?"+id+END)||
                id==created&&matches("(?:移除|删除|删掉|remove|delete)\\s*(?:刚(?:刚)?(?:添加|保存|收藏)的|该|这个|the new |that )(?:书签|bookmark)"+END);
            case "browser_tabs.close" -> matches(close+"(?:标签页?|tab)\\s*#?"+id+END);
            case "browser_tabs.close_all" -> matches(close+"(?:(?:全部|所有)(?:网页)?标签|all tabs)(?:页)?"+END);
            case "browser_window.close" -> matches(close+"(?:整个)?(?:内置)?(?:浏览器|browser\\b)"+END);
            case "browser_window.clear" -> matches("(?:清除|清空|清理)(?:内置)?(?:浏览器|浏览|站点)(?:的)?(?:全部)?数据|\\bclear (?:all )?(?:browser|browsing|site) data\\b"+END);
            default -> false;
        };
    }
}
