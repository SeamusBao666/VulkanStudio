package dev.vklab.lab;

import java.util.Arrays;

/** Fixed local services. No caller-supplied destination, display name or command. */
final class AdbPolicy {
    static final String LOOPBACK = "127.0.0.1";
    static final String LABEL = "Studio-Device";
    static final String STATE = "shell:/system/bin/getprop ro.build.version.sdk";
    static final int READY_MS=180000;
    static final String ACTIVITY="dev.vklab.lab.ProgramActivity";
    private final String pkg,component;
    private final int uid;

    static boolean packageId(String name){
        return name!=null && name.length()<=127 && name.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+");
    }

    AdbPolicy(String name,int uid){
        if(!packageId(name)||uid<10000||uid>19999)throw new IllegalArgumentException();
        this.pkg=name;
        this.uid=uid;
        component=pkg+"/"+ACTIVITY;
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
        if(action instanceof DeviceControlBackend.Text t && t.value().matches("[A-Za-z0-9]{1,32}"))
            return input(id)+"text "+t.value();
        throw new IllegalArgumentException();
    }

    String window(){
        return "exec:/system/bin/dumpsys activity "+component
            +" | /system/bin/grep -E '^TASK |^  ACTIVITY |^ +mHasWindowFocus=|^ +mResumed='";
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

        boolean same(Window other) {
            return other!=null && task==other.task && activity.equals(other.activity);
        }
    }

    String launch(int id) {
        if (id<=0) throw new IllegalArgumentException();
        return "exec:/system/bin/am start -W --user 0 --display "+id
                +" -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "+component;
    }

    // Android ActivityManagerShellCommand.runStartActivity. An old task, forwarding
    // activity, ambiguity, denied launch or timeout is not a fresh launch receipt.
    boolean launched(byte[] result) {
        if (result==null || result.length>2048) return false;
        String text=new String(result,java.nio.charset.StandardCharsets.US_ASCII).replace("\r","");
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
