package dev.vklab.lab;

import java.util.Arrays;

/** Fixed local services. No caller-supplied destination, display name or command. */
final class AdbPolicy {
    static final String LOOPBACK = "127.0.0.1";
    static final String LABEL = "Studio-Device";
    static final String STATE = "shell:/system/bin/getprop ro.build.version.sdk";
    static final int READY_MS=180000,TASK_MS=900000;
    static final int ADB_READY_MS=BuildConfig.CONTROL_LAB?600000:READY_MS;
    static final String ACTIVITY="dev.vklab.lab.ProgramActivity";
    private final String pkg,component;
    private final int uid;
    private final boolean ordinary;
    private final String page;
    private final DeviceTarget.BrowserRoute browser;
    static boolean publicPage(String url){
        if(sensitive(url))return false;
        if(url.matches("https://[A-Za-z0-9.-]+/[A-Za-z0-9_./-]{0,512}"))return true;
        // Normalized first by PublicAddress. Limit the command alphabet independently.
        return BuildConfig.CONTROL_LAB&&url.length()<=1024&&url.matches(
            "https://[A-Za-z0-9.-]+/[A-Za-z0-9_./~-]{0,512}"+
            "(?:\\?[A-Za-z0-9_.-]{1,16}=[A-Za-z0-9_.-]{1,48}(?:&[A-Za-z0-9_.-]{1,16}=[A-Za-z0-9_.-]{1,48}){0,4})?"+
            "(?:#[A-Za-z0-9_.-]{1,120})?");
    }
    static boolean sensitive(String name){
        return name.matches("(?i).*(?:permissioncontroller|credential|packageinstaller|password|passkey|keyguard|lockscreen|systemui|authenticator|authenticat|accounts?|payment|wallet|biometric|securitycenter|sign.?in|login|firstrun|incognito|autofill|consent|verification|banking|setupwizard|checkout|grantpermissions|android[.]settings).*");
    }
    static boolean safeActivity(String name){
        return name!=null&&name.length()<=240&&name.matches("[A-Za-z_][A-Za-z0-9_.]*")&&!sensitive(name);
    }

    static boolean packageId(String name){
        return name!=null && name.length()<=127 && name.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+");
    }

    AdbPolicy(String name,int uid){this(name,uid,ACTIVITY,false,"",null);}
    AdbPolicy(DeviceTarget target){this(target.name(),target.uid(),target.launcher(),!target.export(),target.url(),target.browser());}
    private AdbPolicy(String name,int uid,String launcher,boolean ordinary,String page,DeviceTarget.BrowserRoute browser){
        if(!packageId(name)||uid<10000||uid>19999)throw new IllegalArgumentException();
        this.pkg=name;
        this.uid=uid;
        if(!safeActivity(launcher)||sensitive(name))throw new IllegalArgumentException();
        if(!page.isEmpty()&&(!ordinary||!publicPage(page)))throw new IllegalArgumentException();
        if(browser!=null&&(!BuildConfig.CONTROL_LAB||page.isEmpty()))throw new IllegalArgumentException();
        this.browser=browser;
        this.page=page;
        this.ordinary=ordinary;
        component=pkg+"/"+launcher;
    }

    // Only fixed text is shown. Never pass exception messages, host details or payloads to the UI.
    enum Issue {
        REFUSED("本机端口拒绝连接"), TLS("TLS 握手失败"), AUTH("调试授权未通过"),
        TIME("等待超时"), SDK("API 读回不匹配"), LIB("本机组件加载失败"),
        SECURITY("系统拒绝访问"), KEY("临时身份初始化失败"), IO("通信中断"), FAILED("未完成");
        final String label;
        Issue(String label) { this.label=label; }
    }

    static final class AuthFailure extends java.io.IOException {}
    static final class WrongSdk extends java.io.IOException {}

    static Issue issue(Throwable failure) {
        Issue fallback=Issue.FAILED;
        for (int n=0; failure!=null && n<8; n++,failure=failure.getCause()) {
            if (failure instanceof AuthFailure) return Issue.AUTH;
            if (failure instanceof WrongSdk) return Issue.SDK;
            if (failure instanceof java.net.SocketTimeoutException) return Issue.TIME;
            if (failure instanceof java.net.ConnectException) return Issue.REFUSED;
            if (failure instanceof javax.net.ssl.SSLException) return Issue.TLS;
            if (failure instanceof LinkageError) return Issue.LIB;
            if (failure instanceof SecurityException) return Issue.SECURITY;
            if (failure instanceof java.security.GeneralSecurityException) return Issue.KEY;
            if (failure instanceof java.io.IOException) fallback=Issue.IO;
        }
        return fallback;
    }

    static int port(CharSequence value) {
        if (value.length() < 4 || value.length() > 5 || value.charAt(0) == '0') return -1;
        int p = 0;
        for (int i=0; i<value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') return -1;
            p = p * 10 + c - '0';
        }
        return validPort(p) ? p : -1;
    }

    static boolean validPort(int p) {
        // No privileged ports, ADB client/server port or classic TCP/IP debug port.
        return p > 1023 && p <= 65535 && p != 5037 && p != 5555;
    }

    static byte[] code(CharSequence value) {
        if (value.length() != 6) return null;
        byte[] b = new byte[6];
        for (int i=0; i<b.length; i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                Arrays.fill(b,(byte)0);
                return null;
            }
            b[i]=(byte)c;
        }
        return b;
    }

    static boolean sameSdk(String reply, int sdk) {
        return sdk >= 30 && Integer.toString(sdk).equals(reply.trim());
    }

    private static String input(int id){
        if(id<=0)throw new IllegalArgumentException();
        return "shell:/system/bin/input -d "+id+" ";
    }
    private static String point(int x,int y){
        if(x<0||x>=DeviceControlBackend.WIDTH||y<0||y>=DeviceControlBackend.HEIGHT)
            throw new IllegalArgumentException();
        return x+" "+y;
    }

    static String command(int id,DeviceControlBackend.Input action){
        if(action instanceof DeviceControlBackend.Tap t)return input(id)+"tap "+point(t.x(),t.y());
        if(action instanceof DeviceControlBackend.Swipe s && s.durationMs()>=40 && s.durationMs()<=1000)
            return input(id)+"swipe "+point(s.x(),s.y())+" "+point(s.endX(),s.endY())+" "+s.durationMs();
        if(action instanceof DeviceControlBackend.Text t && (BuildConfig.CONTROL_LAB?
            StudioActionSchema.adbLabInput(t.value()):StudioActionSchema.publicInput(t.value())))
            return input(id)+"text "+t.value().replace(" ","%s");
        if(action instanceof DeviceControlBackend.Key k)return input(id)+"keyevent "+keyCode(k.value());
        throw new IllegalArgumentException();
    }
    static int keyCode(String value){
        return switch(value){
            case "back"->4;case "enter"->66;case "tab"->61;case "delete"->67;
            case "page_up"->92;case "page_down"->93;
            case "up"->19;case "down"->20;case "left"->21;case "right"->22;
            case "line_start"->122;case "line_end"->123;case "forward"->125;
            case "select"->23;case "escape"->111;case "delete_forward"->112;
            case "space"->62;case "zoom_in"->168;case "zoom_out"->169;
            default -> throw new IllegalArgumentException();
        };
    }

    String window(){
        return "exec:/system/bin/dumpsys activity "+(ordinary?pkg:component)
            +" | /system/bin/grep -E '^TASK |^  ACTIVITY |^ +mHasWindowFocus=|^ +mResumed='";
    }

    // No view text, title, keyboard contents or application inventory is returned.
    // Filter in the device process to this non-default display and emit a single decision.
    String surface(int id) {
        if(id<=0)throw new IllegalArgumentException();
        return "exec:/system/bin/dumpsys window windows | /system/bin/awk '"
            +"/mDisplayId=/{on=($1==\"mDisplayId="+id+"\");own=0;secure=0;flags=0}"
            +" on && /mOwnerUid=/{own=($1==\"mOwnerUid="+uid+"\" && $3==\"package="+pkg+"\")}"
            +" on && /^ +fl=/{flags=1;if(/SECURE/)secure=1}"
            +" on && /isVisible=true/{if(!own||secure||!flags)bad=1;count++}"
            +" END{if(!bad&&count==1)print \"ok\"}'";
    }
    // Check the current editor type, never dump keyboard text, history or candidate state.
    static String editor(){
        return "exec:/system/bin/dumpsys input_method | /system/bin/awk '"
            +"/curEditorInfo:|mCurAttribute=/{active=1}"
            +"active && /^ +inputType=/{print $1;exit}'";
    }
    static boolean safeEditor(String result){
        String s=result.trim();
        if(!s.matches("inputType=0x[0-9A-Fa-f]{1,8}"))return false;
        int type=(int)Long.parseLong(s.substring(12),16);
        int variation=type&0xfff;
        return variation!=0x81&&variation!=0x91&&variation!=0xe1&&variation!=0x12
            &&variation!=0x21&&variation!=0xd1&&variation!=0x3;
    }
    boolean ordinary(){return ordinary;}
    boolean platformBrowser(){return browser!=null;}
    String publicEditor(){
        return "exec:/system/bin/dumpsys input_method | /system/bin/awk '"
            +"/curEditorInfo:|mCurAttribute=/{if(active)exit;active=1}"
            +"active && /^ +inputType=/{type=$1}"
            +"active && /^ +packageName=/{if($1==\"packageName="+pkg+"\")print type;exit}'";
    }
    static boolean textEditor(String result){
        if(!safeEditor(result))return false;
        int type=(int)Long.parseLong(result.trim().substring(12),16);
        return switch(type&0xfff){case 1,0x11,0x41,0x51,0xa1->true;default->false;};
    }
    private boolean own(String route){
        if(!route.startsWith(pkg+"/"))return false;
        String activity=route.substring(pkg.length()+1);
        if(activity.startsWith("."))activity=pkg+activity;
        return safeActivity(activity)&&(browser==null||browser.allows(activity));
    }
    private boolean launchReceipt(String text){
        boolean started=false,done=false,ok=false;
        for(String line:text.strip().split("\n")){
            if(line.startsWith("Activity: ")){if(!own(line.substring(10).trim()))return false;started=true;}
            if(line.startsWith("Error")||line.startsWith("Warning")||line.contains("Exception"))return false;
            if(line.equals("Status: ok"))ok=true;
            if(line.equals("Complete"))done=true;
        }
        return started&&ok&&done;
    }
    private Window resumed(byte[] data,int display){
        String[] lines=new String(data,java.nio.charset.StandardCharsets.US_ASCII).strip().split("\\r?\\n");
        Window match=null;
        int task=-1;
        for(int i=0;i<lines.length;i++){
            String s=lines[i].trim();
            if(s.startsWith("TASK ")){
                task=-1;
                var m=java.util.regex.Pattern.compile("TASK "+uid+":[^ ]+ id=([1-9][0-9]{0,8}) userId=0 displayId="+display+"(?:\\(type=VIRTUAL\\))?").matcher(s);
                if(m.matches())task=Integer.parseInt(m.group(1));
            }
            if(task<=0||!s.startsWith("ACTIVITY ")||i+2>=lines.length||
                !lines[i+1].trim().equals("mResumed=true mStopped=false mFinished=false"))continue;
            var m=java.util.regex.Pattern.compile("ACTIVITY ([^ ]+) [0-9a-f]+ pid=[1-9][0-9]* userId=0 uid="+uid+" displayId="+display+"(?:\\(type=VIRTUAL\\))?").matcher(s);
            if(!m.matches()||!own(m.group(1))||match!=null||!lines[i+2].trim().matches("mHasWindowFocus=(true|false)"))return null;
            match=new Window(task,s,lines[i+2].endsWith("=true"));
        }
        return match;
    }

    static String focusGesture(int id,boolean cancel){
        return input(id)+"motionevent "+(cancel?"CANCEL":"DOWN")+" 60 72";
    }

    static final class Window {
        private final int task;
        private final String activity;
        final boolean focused;

        private Window(int task,String activity,boolean focused) {
            this.task=task;
            this.activity=activity;
            this.focused=focused;
        }

        static Window parse(byte[] bytes,int display,AdbPolicy policy) {
            if (display<=0 || bytes.length>2048) return null;
            if(policy.ordinary)return policy.resumed(bytes,display);
            String[] lines=new String(bytes,java.nio.charset.StandardCharsets.US_ASCII).strip().split("\\r?\\n");
            if (lines.length!=4 || !lines[2].trim().equals("mResumed=true mStopped=false mFinished=false")
                    || !lines[3].trim().matches("mHasWindowFocus=(true|false)")) return null;
            String onDisplay=" displayId="+display+"(?:\\(type=VIRTUAL\\))?";
            java.util.regex.Matcher task=java.util.regex.Pattern.compile("TASK ([1-9][0-9]{3,4}):"
                    +java.util.regex.Pattern.quote(policy.pkg)+" id=([1-9][0-9]{0,8}) userId=0"+onDisplay).matcher(lines[0]);
            if (!task.matches() || !task.group(1).equals(Integer.toString(policy.uid))
                    || !lines[1].trim().matches("ACTIVITY "+java.util.regex.Pattern.quote(policy.component)
                    +" [0-9a-f]+ pid=[1-9][0-9]* userId=0 uid="+task.group(1)+onDisplay)) return null;
            return new Window(Integer.parseInt(task.group(2)),lines[1],lines[3].endsWith("=true"));
        }

        boolean sameTask(Window other){return other!=null&&task==other.task;}
        boolean same(Window other) {
            return other!=null && task==other.task && activity.equals(other.activity);
        }
    }

    String launch(int id) {
        if (id<=0) throw new IllegalArgumentException();
        if(!page.isEmpty())return "exec:/system/bin/am start -W --user 0 --display "+id
            +" -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d "+
            ((page.contains("?")||page.contains("#"))?"'"+page+"'":page)+" -p "+pkg;
        return "exec:/system/bin/am start -W --user 0 --display "+id
                +" -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "+component;
    }

    // Android ActivityManagerShellCommand.runStartActivity. An old task, forwarding
    // activity, ambiguity, denied launch or timeout is not a fresh launch receipt.
    boolean launched(byte[] result) {
        if (result==null || result.length>2048) return false;
        String text=new String(result,java.nio.charset.StandardCharsets.US_ASCII).replace("\r","");
        if(ordinary)return launchReceipt(text);
        String[] lines=text.strip().split("\n");
        int status=0, activity=0, complete=0, state=0;
        for (String line : lines) {
            if (line.equals("Status: ok")) ++status;
            else if (line.equals("Activity: "+component)) ++activity;
            else if (line.equals("Complete")) ++complete;
            else if (line.equals("LaunchState: COLD") || line.equals("LaunchState: WARM")) ++state;
            else if (line.startsWith("Starting: Intent { ") && line.contains("cmp="+component+" ")) continue;
            else if (!line.matches("(TotalTime|WaitTime): [0-9]+")) return false;
        }
        return status==1 && activity==1 && complete==1 && state==1 && lines[lines.length-1].equals("Complete");
    }

}
