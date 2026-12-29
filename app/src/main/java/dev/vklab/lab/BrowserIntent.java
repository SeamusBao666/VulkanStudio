package dev.vklab.lab;

import dev.vklab.lab.web.PublicAddress;
import java.util.List;
import java.util.regex.Pattern;

/** Interpret only the user's fresh Agent message. This produces a suggestion, never a grant. */
final class BrowserIntent {
    private BrowserIntent(){}
    private static final Pattern OPEN=Pattern.compile(
        "(?i)(?:打开|打開|访问|訪問|浏览(?!器)|瀏覽(?!器)|进入|進入|逛逛|看看|看一下|去|查看|加载|載入|上网|翻到|滑到|\\b(?:open|browse|visit|navigate to|go to)\\b)");
    private static final Pattern WINDOW=Pattern.compile(
        "(?i)(?:内置(?:的)?(?:网页|浏览器)|內建(?:的)?(?:網頁|瀏覽器)|內置瀏覽器|(?:用|通过|使用|打开|开个|啟動|启动|呼出|调出)(?:一下)?(?:这个|那个)?浏览器|built[- ]in browser)");
    private static final Pattern DEMO=Pattern.compile("(?i)网页自测|網頁自測|\\bbrowser demo\\b");
    private static final Pattern OTHER=Pattern.compile(
        "(?i)(?:不要|无需|不用|禁止|别)\\s*(?:再|帮我)?\\s*(?:打开|访问|用.{0,4}浏览器)|"+
        "(?:编写|实现|开发|设计|写个|写一个|创建|做一个|帮我写).{0,22}(?:浏览器|网页|打开|网站)|"+
        "do not (?:open|browse)|don't (?:open|browse)");
    private static final Pattern DOMAIN=Pattern.compile(
        "(?i)(?<![a-z0-9_./:@%-])(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+"+
        "(?:com|cn|net|org|io|dev|edu|gov|app|me|tv|cc|co|ai|info|xyz|top|tech|us|uk|jp|de|fr|hk|tw|site|online|cloud|shop|wiki|gg|video|live|moe)"+
        "(?![a-z0-9_@:-]|\\.[a-z0-9])(?:[/?#][^\\s\\u3400-\\u9fff，。；！？、）)\\]】”》\"'<>]*)?");
    private record Site(Pattern name,String url){}
    private static Site site(String regex,String host){
        return new Site(Pattern.compile(regex,Pattern.CASE_INSENSITIVE),"https://"+host+"/");
    }
    private static final List<Site> SITES=List.of(
        site("(?<![a-z0-9_])b\\s*站|哔哩哔哩|嗶哩嗶哩|(?<![a-z0-9_])bilibili(?![a-z0-9_])","m.bilibili.com"),
        site("百度|\\bbaidu\\b","www.baidu.com"),
        site("知乎","www.zhihu.com"),site("微博","weibo.com"),
        site("维基百科|維基百科|\\bwikipedia\\b","www.wikipedia.org"),
        site("必应|必應|\\bbing\\b","www.bing.com"),
        site("谷歌|\\bgoogle\\b","www.google.com"),
        site("油管|\\byoutube\\b","www.youtube.com"));
    static boolean hasAddress(String message){
        return BrowserPolicy.URL.matcher(message).find()||DOMAIN.matcher(message).find();
    }
    private static final Pattern CURRENT=Pattern.compile(
        "(?i)(?:当前|这个|本|刚才的|我打开的|现在的)(?:浏览器的?)?(?:标签页?|网页|页面)|(?:当前|这个)浏览器|\\b(?:current|this|active) (?:tab|web ?page|browser page)\\b");
    private static final Pattern REFUSAL=Pattern.compile(
        "(?i)勿|不要|不许|禁止|不允许|无需|不用|不必|不需|不能|别|不分享|不读取|不查看|\\b(?:no|not|never|without|avoid|don['’]t)\\b");
    static boolean declinesCurrent(String message){
        for(String part:message.split("[，。；,;\\n]"))
            if(CURRENT.matcher(part).find()&&REFUSAL.matcher(part).find())return true;
        return false;
    }
    static boolean current(String message){
        return CURRENT.matcher(message).find()&&!OTHER.matcher(message).find()&&!hasAddress(message)&&!declinesCurrent(message);
    }
    static boolean explicit(String message){
        if(current(message))return true;
        return requested(message)&&(DEMO.matcher(message).find()||
            message.matches("(?is).*(?:内置(?:的)?(?:浏览器|网页)|內[建置](?:的)?(?:瀏覽器|網頁)|built[- ]in browser).*"));
    }
    static boolean demo(String message){
        // Reserve the isolated menu for the explicit local exercise, not a mention
        // of its name in a search, a quoted passage or a mixed task.
        return DEMO.matcher(message.strip().replaceFirst("[。.!！]+$","")).matches();
    }
    static boolean requested(String message){
        if(OTHER.matcher(message).find())return false;
        if(current(message)||DEMO.matcher(message).find())return true;
        boolean open=OPEN.matcher(message).find();
        if(WINDOW.matcher(message).find()&&(open||message.strip().length()<=12||message.contains("截图")||
                message.contains("首页")||message.contains("看看")||message.contains("用内置")))return true;
        if(!open)return false;
        if(hasAddress(message))return true;
        for(var site:SITES)if(site.name.matcher(message).find())return true;
        return message.matches("(?s).*(?:打开|访问|浏览|进入).{0,24}(?:网站|官网|主页|首页|网页).*");
    }
    static String layout(String message){
        String text=BrowserPolicy.URL.matcher(message).replaceAll(" ");
        boolean pc=text.matches("(?is).*(?:电脑(?:端|版|网页|网站|模式)|桌面(?:端|版|网页|网站|模式)|(?<![a-z])(?:pc|desktop)(?![a-z])).*");
        boolean phone=text.matches("(?is).*(?:手机(?:端|版|网页|网站|模式)|移动(?:端|版|网页|网站|模式)|(?<![a-z])mobile(?![a-z])).*");
        return pc==phone?"":pc?"desktop":"mobile";
    }
    static String destination(String message){return destination(message,"desktop".equals(layout(message)));}
    static String destination(String message,boolean desktop){
        var links=BrowserPolicy.URL.matcher(message);
        if(links.find()){
            String link=links.group();
            return links.find()||DOMAIN.matcher(message.replace(link," ")).find()?null:normalize(link,desktop);
        }
        if(message.contains("://")||message.contains("@"))return null;
        var domains=DOMAIN.matcher(message);
        if(domains.find()){
            String domain=domains.group();
            return domains.find()?null:normalize("https://"+domain,desktop);
        }
        if(DEMO.matcher(message).find())return BrowserWindow.DEMO;
        if(!requested(message))return null;
        String result=null;
        for(var site:SITES)if(site.name.matcher(message).find()){
            if(result!=null)return null;
            result=site.url;
        }
        return result==null?null:normalize(result,desktop);
    }
    static String normalize(String link){return normalize(link,false);}
    static String normalize(String link,boolean desktop){
        if(!link.regionMatches(true,0,"https://",0,8))return null;
        String page=PublicAddress.normalize(link.replaceFirst("[.,;!]+$",""));
        if(page==null||BrowserPolicy.sensitive(page))return null;
        // Known home aliases only. The final address, not a redirect, is reviewed before any request.
        return switch(page){
            case "https://bilibili.com/","https://www.bilibili.com/","https://m.bilibili.com/" ->
                desktop?"https://www.bilibili.com/":"https://m.bilibili.com/";
            case "https://baidu.com/" -> "https://www.baidu.com/";
            default -> page;
        };
    }
}
