package dev.vklab.lab;

import java.util.*;
import java.util.regex.Pattern;

/** Local matching of the user's new task only. Never scan history, tool results or attachments. */
final class ControlRequest {
    record App(String pkg,String label){}
    record Request(List<String> names,String page,String browser){}
    private record Match(int start,int end,String name){}
    static final String DEFAULT="@browser";
    static final Pattern URL=Pattern.compile("(?i)https?://[^\\s\\u3400-\\u9fff，。；！？、）)\\]】”》\"'<>]+");
    private static final Pattern BROWSER=Pattern.compile("(?i)浏览器|瀏覽器|\\bbrowser\\b|网页|網頁");
    private static final Pattern OPEN=Pattern.compile("(?i)(?:打开|打開|启动|啟動|切换到|切換到|切到|进入|控制|操作|测试|运行|包名|使用|用|\\bopen\\b|\\blaunch\\b|\\bswitch to\\b|\\bcontrol\\b|\\buse\\b|@)\\s*(?:应用|應用|软件|the\\s+)?\\s*[「“\"【]?\\s*$");
    private static boolean word(char c){return c<128&&(Character.isLetterOrDigit(c)||c=='_');}
    private static void find(List<Match> out,String text,String name,String term,boolean label){
        if(term.length()<2||term.length()>127||term.isBlank()||term.matches(".*[\\p{Cc}\\p{Cf}].*"))return;
        for(int at=0;at<=text.length()-term.length();at++){
            if(!text.regionMatches(true,at,term,0,term.length()))continue;
            int end=at+term.length();
            if(at>0&&word(term.charAt(0))&&word(text.charAt(at-1)))continue;
            if(end<text.length()&&word(term.charAt(term.length()-1))&&word(text.charAt(end)))continue;
            if(!label&&((at>0&&text.charAt(at-1)=='.')||(end<text.length()&&text.charAt(end)=='.'&&end+1<text.length()&&word(text.charAt(end+1)))))continue;
            if(label&&at!=0&&!OPEN.matcher(text.substring(Math.max(0,at-40),at)).find())continue;
            out.add(new Match(at,end,name));
        }
    }
    static Request match(String prompt,Collection<App> apps){
        var urls=URL.matcher(prompt);
        String page="";
        var clean=new StringBuilder(prompt);
        while(urls.find()){
            if(page.isEmpty())page=urls.group().replaceFirst("[.,;!]+$","");
            for(int i=urls.start();i<urls.end();i++)clean.setCharAt(i,' ');
        }
        String text=clean.toString();
        var hits=new ArrayList<Match>();
        for(var app:apps){
            find(hits,text,app.pkg,app.pkg,false);
            if(!BROWSER.matcher(app.label).matches())find(hits,text,app.pkg,app.label,true);
        }
        var browser=BROWSER.matcher(text);
        while(browser.find())hits.add(new Match(browser.start(),browser.end(),DEFAULT));
        hits.sort(Comparator.comparingInt(Match::start).thenComparing(Comparator.comparingInt(Match::end).reversed()));
        var names=new LinkedHashSet<String>();
        Match prev=null;
        for(var hit:hits){
            if(prev!=null&&hit.start<prev.end){
                if(prev.start==hit.start&&prev.end==hit.end&&!prev.name.equals(hit.name))
                    throw new IllegalArgumentException("ambiguous");
                continue;
            }
            if(hit.name.equals(DEFAULT)&&prev!=null&&text.substring(prev.end,hit.start).isBlank())continue;
            names.add(hit.name);
            prev=hit;
        }
        if(names.isEmpty()&&!page.isEmpty())names.add(DEFAULT);
        String destination=names.contains(DEFAULT)?DEFAULT:names.isEmpty()?"":names.iterator().next();
        return new Request(List.copyOf(names),page,destination);
    }
    static String slot(int index){return index==0?"primary":index==1?"secondary":"app"+(index+1);}
}
