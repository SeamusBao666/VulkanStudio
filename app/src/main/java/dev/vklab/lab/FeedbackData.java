package dev.vklab.lab;

import android.os.Build;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;

/** Main-thread, opt-in feedback preview. Never inspect storage, logs, credentials,
 * provider responses, conversation archives, attached files or other editor tabs. */
final class FeedbackData {
    private FeedbackData(){}
    private static final int SOURCE_LIMIT=24000, CONTEXT_LIMIT=4000;
    private static final String MASK="[redacted]";
    private static final Pattern CODE=Pattern.compile("CX-[A-Z]{2,12}-[0-9]{3}");
    private static final Pattern DIAGNOSTIC=Pattern.compile("\\[(CX-[A-Z]{2,12}-[0-9]{3})\\]");
    private static final Pattern MODEL=Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}");

    // Only called with the current feed's locally displayed failure, never a prompt.
    static String diagnostic(String error){
        if(error==null)return "";
        if(CODE.matcher(error).matches())return error;
        var match=DIAGNOSTIC.matcher(error);
        String last="";
        while(match.find())last=match.group(1);
        return last;
    }
    private static String model(String id){
        if(id==null||!MODEL.matcher(id).matches())return "";
        // Static public presets only. Live catalogs can contain private deployment names.
        for(ApiVendor vendor:ApiVendor.values())if(vendor.ids.contains(id))return id;
        return "";
    }
    static JSONObject state(StudioActivity a){
        var panel=a.feedbackPanel();
        var choices=panel.choices();
        var engine=panel.engine();
        String driver=choices.preview()?"CHAT":engine==null?"UNKNOWN":engine.name();
        if(a.operator.remote()||panel.externalMode())driver="UNKNOWN";
        String abi=Build.SUPPORTED_ABIS.length==0?"":Build.SUPPORTED_ABIS[0];
        if(!"x86_64".equals(abi)&&!"arm64-v8a".equals(abi))abi="unknown";
        return obj("version",BuildConfig.VERSION_NAME.split("-",2)[0],"api",Build.VERSION.SDK_INT,
            "abi",abi,"driver",driver,"model",model(choices.model().slug()),
            "code",diagnostic(panel.feedbackCode()),"busy",a.operator.active()||AiRequestService.busy());
    }

    // Redact the whole affected line. A password, URI, or a path may itself contain
    // whitespace, quotes or separators. Never retain a guessed "safe" suffix.
    private static final Pattern LABEL=Pattern.compile(
        "(?i)authorization|bearer|(?<![a-z0-9])basic|password|passwd|passphrase|credential"
        +"|(?:api|access|private|secret|signing|client|auth|session|refresh)[ _-]*+(?:key|id|secret|token)"
        +"|token|secret|(?<![a-z0-9])(?:pwd|cookie|session|account|username|login|auth|pin|key)(?![a-z])"
        +"|密码|口令|密钥|令牌|验证码|授权码|账号|帐号|密碼|權杖|驗證碼|授權碼|帳號|賬號");
    private static final Pattern SECRET=Pattern.compile(
        "(?i)(?:token|secret|pwd|apikey|key|cookie|session|account|username|login|auth|pin)[\"']?\\s*[:=]"
        +"|(?:sk-|rk-|sk_|gh[pousr]_|github_pat_|glpat-|xox[baprs]-|AIza|AKIA|ASIA|eyJ)[a-z0-9_./+=-]{5,}"
        +"|[a-z0-9_+/=-]{32,}|[0-9]{11,}");
    private static final Pattern LOCATION=Pattern.compile(
        "(?i)[a-z][a-z0-9+.-]{0,31}://|(?:file|content|data|intent|mailto|tel|sms|urn):\\S"
        +"|[a-z]:[\\\\/]|\\\\\\\\|(?:^|[^a-z0-9./])/(?![/*])[^\\s/*]"
        +"|(?:^|[^a-z0-9_.-])[a-z0-9_.~-]{1,80}[\\\\/][a-z0-9_.\\p{L}-]"
        +"|[^\\s@]@[^\\s@]|(?<![0-9])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![0-9])"
        +"|(?<![0-9a-z:])(?:(?:[0-9a-f]{1,4}:){2,7}[0-9a-f:]{1,29}|[0-9a-f]{0,4}::[0-9a-f:]{1,34}|[0-9a-f]{1,4}::)"
        +"|(?:%2f|%5c|%40|%3a%2f)");
    private static final Pattern BLOCK_START=Pattern.compile("(?i)-----BEGIN [A-Z0-9 ]+-----");
    private static final Pattern BLOCK_END=Pattern.compile("(?i)-----END [A-Z0-9 ]+-----");
    // Scan the suffix once. Repeated optional spaces and quotes in an
    // end-anchored expression can backtrack quadratically on a long line.
    private static boolean separators(String line,int start){
        for(int i=start;i<line.length();i++){
            char c=line.charAt(i);
            if(!Character.isWhitespace(c)&&":=\"'“”‘’".indexOf(c)<0)return false;
        }
        return true;
    }

    static String clean(String raw){
        if(raw==null||raw.isEmpty())return "";
        var text=new StringBuilder(raw.length());
        for(int i=0;i<raw.length();){
            int cp=raw.codePointAt(i);
            i+=Character.charCount(cp);
            if(cp=='\r'){
                if(i<raw.length()&&raw.charAt(i)=='\n')i++;
                text.append('\n');
            }else if(cp=='\n'||cp==0x2028||cp==0x2029)text.append('\n');
            else if(cp=='\t')text.append(' ');
            else if(!Character.isISOControl(cp)&&Character.getType(cp)!=Character.FORMAT
                &&Character.getType(cp)!=Character.SURROGATE)text.appendCodePoint(cp);
        }
        String[] lines=text.toString().split("\n",-1);
        boolean blocked=false,continued=false;
        for(int i=0;i<lines.length;i++){
            String line=java.text.Normalizer.normalize(lines[i],java.text.Normalizer.Form.NFKC);
            boolean block=blocked||BLOCK_START.matcher(line).find();
            blocked=block&&!BLOCK_END.matcher(line).find();
            var labels=LABEL.matcher(line);
            int last=-1;
            while(labels.find())last=labels.end();
            if(block||continued||last>=0||SECRET.matcher(line).find()||LOCATION.matcher(line).find())lines[i]=MASK;
            continued=(last>=0&&separators(line,last))||(continued&&separators(line,0));
        }
        return String.join("\n",lines);
    }

    // The reviewed project copy guards the file contents. Verify the tab and live
    // editor separately, including after returning from the document picker.
    static boolean currentSource(StudioActivity a,String path){
        if(!a.foreground()||a.controls.clicking()||path==null||!path.equals(a.activePath()))return false;
        Project p=a.current();
        if(!p.onDevice()||!Project.deviceFileName(path)||Project.skillPath(path)||Project.binaryFile(path))return false;
        String raw=p.files.get(path);
        return raw!=null&&raw.length()<=SOURCE_LIMIT&&!raw.isBlank()&&raw.indexOf(0)<0&&
            raw.contentEquals(a.deviceUi().editor.getText());
    }

    static JSONObject source(StudioActivity a){
        String path=a.activePath();
        if(!currentSource(a,path))return null;
        String ext=path.substring(path.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        String alias=switch(ext){
            case "cpp" -> Project.ENTRY.equals(path)?Project.ENTRY:"project.cpp";
            case "h","hpp","c","cc","cxx","glsl","vert","frag","comp","txt","md","json" -> "project."+ext;
            case "hh","hxx","inc","inl","tpp" -> "project.hpp";
            default -> null;
        };
        if(alias==null)return null;
        String safe=clean(a.current().files.get(path));
        return safe.isBlank()||safe.length()>SOURCE_LIMIT?null:obj("file",alias,"text",safe);
    }

    static String context(StudioActivity a){
        if(!a.foreground()||a.controls.clicking()||a.operator.remote())return null;
        var panel=a.feedbackPanel();
        if(panel.externalMode())return null;
        String raw=panel.feedbackText();
        if(raw==null||raw.isBlank()||raw.length()>SOURCE_LIMIT)return null;
        String text=clean(raw).strip();
        if(text.replace(MASK,"").isBlank())return null;
        if(text.length()<=CONTEXT_LIMIT)return text;
        int end=Character.isHighSurrogate(text.charAt(CONTEXT_LIMIT-1))?CONTEXT_LIMIT-1:CONTEXT_LIMIT;
        return text.substring(0,end);
    }
}
