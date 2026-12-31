"""Offline SIWC checks. Uses SDK org.json, synthetic keys, and an in-memory JWKS only."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

JAVA = Path(__file__).resolve().parents[1] / "app/src/main/java/dev/vklab/lab"
HARNESS = r'''
package dev.vklab.lab;
import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static java.nio.charset.StandardCharsets.*;
import static dev.vklab.lab.Protocol.obj;

final class AuthTest {
    static final String CLIENT="oaiapp_synthetic", ISS="https://auth.openai.com", DIRECT="chatgpt.tokens.use.direct";
    static JSONObject keys;
    static KeyPair pair;
    static int revocations,renewals;
    static Path duringLogout;
    static ChatGptAuth signingOut;
    static String posted;
    static Object call(String method,Object... args)throws Exception{
        for(var m:ChatGptAuth.class.getDeclaredMethods())if(m.getName().equals(method)&&m.getParameterCount()==args.length){
            m.setAccessible(true);
            try{return m.invoke(null,args);}
            catch(InvocationTargetException ex){throw (Exception)ex.getCause();}
        }
        throw new AssertionError(method);
    }
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    interface Attempt {void run()throws Exception;}
    static void rejected(Attempt attempt)throws Exception{
        try{attempt.run();throw new AssertionError("unexpected acceptance");}
        catch(IOException|IllegalArgumentException expected){}
    }
    static String encode(byte[] b){return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
    static String jwt(JSONObject claims)throws Exception{
        String head=encode(obj("kid","test","alg","RS256").toString().getBytes(UTF_8));
        String signed=head+"."+encode(claims.toString().getBytes(UTF_8));
        var sign=Signature.getInstance("SHA256withRSA");
        sign.initSign(pair.getPrivate());sign.update(signed.getBytes(US_ASCII));
        return signed+"."+encode(sign.sign());
    }
    static Object callback(String query)throws Exception{
        String host="127.0.0.1:4567";
        String request="GET /auth/callback?"+query+" HTTP/1.1\r\nHost: "+host+"\r\n\r\n";
        return call("parse",new ByteArrayInputStream(request.getBytes(US_ASCII)),host,"s",Long.MAX_VALUE);
    }
    static void field(String name,Object value)throws Exception{
        var f=ChatGptAuth.class.getDeclaredField(name);
        f.setAccessible(true);f.set(null,value);
    }
    static void recovery(Path dir)throws Exception{
        Files.createDirectory(dir);
        var context=new android.content.Context(dir.toFile());
        var auth=new ChatGptAuth(context);
        Path index=dir.resolve("chatgpt.registrations");
        check(!auth.registrationIndexUnreadable()&&!auth.clearUnreadableRegistrations());
        Files.write(index,new byte[]{3,0,1});
        check(!auth.clearUnreadableRegistrations()&&auth.registrationIndexUnreadable());
        Files.write(index,new byte[]{3,0,2});
        check(!auth.clearUnreadableRegistrations()&&Files.exists(index));
        check(auth.registrationIndexUnreadable());
        field("flags",5);
        check(!auth.clearUnreadableRegistrations()&&Files.exists(index));
        field("flags",0);
        check(auth.registrationIndexUnreadable());
        var candidate=new byte[48];candidate[0]=3;
        // The JDK has no AndroidKeyStore provider. Temporary provider failure is not proof of corruption.
        Path staged=dir.resolve("chatgpt.registrations.new");
        Files.write(staged,candidate);
        check(!auth.clearUnreadableRegistrations()&&!auth.registrationIndexUnreadable()&&Files.exists(index));
        Files.write(staged,new byte[]{3});
        check(auth.registrationIndexUnreadable()&&auth.clearUnreadableRegistrations());
        check(!Files.exists(index)&&!Files.exists(staged));
        // Synthetic memory-only account. Refresh and revoke without reading
        // an Android credential, opening a socket or using an actual account.
        var login=obj("client",CLIENT,"subject","session-A","label","fixture",
            "scope","offline_access "+DIRECT,"expires",1,"access","synthetic","refresh","old");
        field("memoryRecord",login.toString());field("flags",3);
        check(auth.label().isEmpty());
        login.put("displayEmail","se***@example.com");
        field("masked",null);field("memoryRecord",login.toString());
        check(auth.label().equals("se***@example.com"));
        field("flags",5);check(auth.label().isEmpty());field("flags",3);
        String owner=auth.historyOwner();
        long epoch=auth.planSession();
        check(auth.accessToken().equals("updated")&&renewals==1&&auth.planSession()==epoch);
        check(auth.accessToken().equals("updated")&&renewals==1&&auth.ownerForRemoval().equals(owner));
        check(auth.label().equals("se***@example.com"));
        signingOut=auth;
        duringLogout=Files.write(dir.resolve("chatgpt.session"),new byte[]{1,3});
        check(auth.signOut()&&!auth.signedIn()&&!auth.cleanupPending()&&!Files.exists(duringLogout));
        check(revocations==3&&posted.equals("client_id="+CLIENT+"&token=rotated&token_type_hint=refresh_token"));
        check(auth.sessionRevision()!=epoch&&auth.ownerForRemoval().isEmpty()&&auth.label().isEmpty());
        duringLogout=null;
        field("memoryRecord",login.toString());field("flags",3);
        rejected(auth::accessToken);
        check(!auth.signedIn()&&renewals==2);
        login.remove("refresh");
        field("memoryRecord",login.toString());field("flags",3);
        rejected(auth::accessToken);
        check(!auth.signedIn()&&renewals==2);
        for(String suffix:List.of("",".bak",".new")){
            for(String name:List.of("",".bak",".new"))Files.write(dir.resolve("chatgpt.session"+name),new byte[]{2,3});
            field("flags",5);field("memoryRecord","{}");
            android.util.AtomicFile.retain="chatgpt.session"+suffix;
            check(!auth.deleteAccount()&&auth.cleanupPending()&&auth.locked()&&!auth.planGranted()&&!auth.temporary());
            field("flags",-1);field("clearFailed",false);
            var restarted=new ChatGptAuth(context);
            check(restarted.cleanupPending()&&restarted.locked()&&!restarted.prepareForExecution());
            rejected(restarted::historyOwner);
            rejected(restarted::accessToken);
            android.util.AtomicFile.retain=null;
            check(restarted.deleteAccount()&&!restarted.cleanupPending()&&!restarted.signedIn());
        }
        try(var paths=Files.list(dir)){check(paths.findAny().isEmpty());}
    }
    public static void main(String[] args)throws Exception{
        URL.setURLStreamHandlerFactory(protocol->{
            if(!protocol.equals("https")&&!protocol.equals("http"))return null;
            return new URLStreamHandler(){
                protected URLConnection openConnection(URL url){
                    boolean revoke=url.toString().equals(ISS+"/api/accounts/oauth/revoke");
                    boolean renew=url.toString().equals(ISS+"/api/accounts/oauth/token");
                    check(renew||revoke||url.toString().equals(ISS+"/.well-known/jwks.json"));
                    return new HttpsURLConnection(url){
                        final ByteArrayOutputStream body=new ByteArrayOutputStream();
                        public void connect(){}
                        public void disconnect(){}
                        public boolean usingProxy(){return false;}
                        public String getCipherSuite(){throw new AssertionError();}
                        public java.security.cert.Certificate[] getLocalCertificates(){throw new AssertionError();}
                        public java.security.cert.Certificate[] getServerCertificates(){throw new AssertionError();}
                        public OutputStream getOutputStream(){check(revoke||renew);return body;}
                        public int getResponseCode(){
                            check(!getInstanceFollowRedirects());
                            if(renew){
                                check("POST".equals(getRequestMethod()));
                                check(body.toString(UTF_8).equals("grant_type=refresh_token&client_id="+CLIENT+
                                    "&refresh_token=old&resource=https%3A%2F%2Fapi.openai.com%2Fv1"));
                                return ++renewals==1?200:400;
                            }
                            if(!revoke)return 200;
                            if(duringLogout!=null)check(signingOut.cleanupPending()&&signingOut.planSession()<0&&
                                Files.exists(duringLogout)&&Files.exists(Path.of(duringLogout+".clearing")));
                            check("POST".equals(getRequestMethod()));
                            posted=body.toString(UTF_8);
                            return ++revocations==1?503:200;
                        }
                        public InputStream getInputStream(){
                            var response=renew?obj("token_type","Bearer","access_token","updated",
                                "refresh_token","rotated","expires_in",3600):keys;
                            return new ByteArrayInputStream(response.toString().getBytes(UTF_8));
                        }
                        public InputStream getErrorStream(){
                            check(renew);return new ByteArrayInputStream(obj("error","invalid_grant").toString().getBytes(UTF_8));
                        }
                    };
                }
            };
        });
        var index=new ChatGptOAuth(obj(),obj());
        check(index.host.startsWith("urn:uuid:")&&index.labels().isEmpty());
        check(!index.preferred().has("client"));
        var first=index.remember(CLIENT,"same");
        String label=first.getString("label");
        index.remember("oaiapp_two","same");
        rejected(()->index.remember(CLIENT,"other"));
        rejected(()->index.remember("dynamic_agent_client","other"));
        var again=new ChatGptOAuth(new JSONObject(index.index().toString()),obj());
        check(again.labels().equals(index.labels())&&again.host.equals(index.host)&&!label.contains("same"));
        check(!ChatGptOAuth.owner(first).equals(ChatGptOAuth.owner(again.remember("oaiapp_two","same"))));
        check(again.select(label).getString("client").equals(CLIENT)&&again.labels().size()==2);
        check(again.preferred().getString("client").equals("oaiapp_two"));
        var legacyIndex=new JSONObject(index.index().toString());
        legacyIndex.remove("preferred");
        var recent=new ChatGptOAuth(legacyIndex,obj());
        recent.remember("pending_client","");
        check(recent.preferred().getString("client").equals("oaiapp_two"));
        var active=obj("access","not-a-token","label",label,"client",CLIENT,"subject","same",
            "displayEmail","se***@example.com","host",index.host);
        var migrated=new ChatGptOAuth(legacyIndex,active);
        check(migrated.changed&&migrated.labels().size()==3&&migrated.preferred().getString("client").equals(CLIENT));
        var restored=new ChatGptOAuth(new JSONObject(migrated.index().toString()),obj());
        check(restored.preferred().getString("subject").equals("same")&&restored.preferred().getString("client").equals(CLIENT));
        check(restored.host.equals(index.host)&&!restored.index().toString().contains("@")
            &&!restored.index().toString().contains("not-a-token"));
        rejected(()->new ChatGptOAuth(legacyIndex,new JSONObject(active.toString()).put("subject","another")));
        check(!again.select(null).has("client")&&again.forget(label)&&again.labels().size()==1);
        rejected(()->again.select(label));
        var previous=obj("host",index.host,"client",CLIENT,"subject","same","refresh","not-a-token",
            "access","not-a-token","id","not-a-token","email","not-a-token");
        var old=new ChatGptOAuth(obj(),previous);
        check(!old.index().toString().contains("not-a-token")&&old.host.equals(index.host));
        check(ChatGptOAuth.owner(previous).equals(ChatGptOAuth.owner(old.remember(CLIENT,"same"))));
        check(callback("state=s&code=c")!=null&&callback("state=s&error=access_denied")!=null);
        for(String q:List.of("state=z&code=c","state=s&code=a&code=b","state=s&iss=invalid&code=c",
                "state=s&error=access_denied&code=c","state=s","state=s&code="))check(callback(q)==null);
        var state=obj("client",CLIENT);
        var response=obj("token_type","Bearer","access_token","synthetic","expires_in",3600,
            "scope","openid offline_access "+DIRECT,"refresh_token","replacement");
        call("update",state,response,false);check((boolean)call("granted",state));
        response.remove("scope");response.put("refresh_token","next");call("update",state,response,true);
        check(state.getString("refresh").equals("next")&&(boolean)call("granted",state));
        response.put("scope","openid "+DIRECT+".other");call("update",state,response,true);
        check(!(boolean)call("granted",state));
        response.put("client_id","other");rejected(()->call("update",state,response,true));
        response.remove("client_id");response.remove("refresh_token");
        rejected(()->call("update",state,response,true));
        var job=Class.forName("dev.vklab.lab.ChatGptAuth$Revocation");
        var create=job.getDeclaredConstructor(JSONObject.class);create.setAccessible(true);
        var revoke=create.newInstance(state);
        var rotate=job.getDeclaredMethod("rotate",JSONObject.class);rotate.setAccessible(true);
        rotate.invoke(revoke,obj("client_id",CLIENT,"refresh_token","rotated+test"));
        rotate.invoke(revoke,obj("client_id","another","refresh_token","ignored"));
        check((boolean)call("revokeSession",revoke)&&revocations==2&&posted.equals(
            "client_id="+CLIENT+"&token=rotated%2Btest&token_type_hint=refresh_token"));
        var generator=KeyPairGenerator.getInstance("RSA");generator.initialize(2048);pair=generator.generateKeyPair();
        var pub=(RSAPublicKey)pair.getPublic();
        var key=obj("kid","test","kty","RSA","use","sig","alg","RS256",
            "n",encode(pub.getModulus().toByteArray()),"e",encode(pub.getPublicExponent().toByteArray()));
        keys=obj("keys",new JSONArray().put(key));
        long now=System.currentTimeMillis()/1000;
        var claims=obj("iss",ISS,"sub","same","aud",CLIENT,"nonce","random","iat",now,"exp",now+3600);
        String signed=jwt(claims);
        check(((JSONObject)call("verify",signed,CLIENT,"random",null)).getString("sub").equals("same"));
        var emailClaims=new JSONObject(claims.toString()).put("email","second@example.com").put("email_verified",true);
        var identity=(JSONObject)call("verify",jwt(emailClaims),CLIENT,"random",null);
        check(call("maskedEmail",identity).equals("se***@example.com"));
        check(call("maskedEmail",identity.put("email_verified",false)).equals(""));
        check(call("maskedEmail",obj("email","a@example.com")).equals("***@example.com"));
        for(String bad:List.of("opaque-subject","@example.com","se@bad@site.com","he"+(char)10+"@example.com","a@bad..com"))
            check(call("maskedEmail",obj("email",bad)).equals(""));
        check(call("mask",obj("label","ChatGPT fixture","displayEmail","second@example.com","subject","same")).equals(""));
        rejected(()->call("verify",signed,CLIENT,"wrong",null));
        rejected(()->call("verify",signed,"other","random",null));
        for(String field:List.of("iss","sub","exp","iat","nonce","aud")){
            var changed=new JSONObject(claims.toString());
            changed.put(field,field.equals("exp")?now-1:field.equals("iat")?now+900:"");
            rejected(()->call("verify",jwt(changed),CLIENT,"random",null));
        }
        claims.put("aud",new JSONArray().put(CLIENT).put("other"));
        rejected(()->call("verify",jwt(claims),CLIENT,"random",null));
        claims.put("azp",CLIENT);call("verify",jwt(claims),CLIENT,"random",null);
        key.put("key_ops",new JSONArray().put("encrypt"));
        rejected(()->call("verify",signed,CLIENT,"random",null));
        key.put("key_ops",new JSONArray().put("verify"));
        pair=generator.generateKeyPair();
        rejected(()->call("verify",jwt(claims),CLIENT,"random",null));
        recovery(Path.of(args[0]));
        System.out.println("PASS offline SIWC single active registration, preferred login, masked email, migration, identity, loopback, scopes, rotation, invalid grant, revocation order and retry, signed ID tokens, index recovery and failed local clear");
    }
}
'''


def main():
    sdk = Path(os.getenv("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"])
    java = Path(os.environ["JAVA_HOME"]) / "bin" if os.getenv("JAVA_HOME") else Path(shutil.which("javac")).parent
    sources = sorted((sdk / "sources").glob("android-*/org/json"))
    if not sources:
        raise SystemExit("Install Android SDK Sources for this offline JDK test.")
    platform = sdk / "platforms/android-36/android.jar"
    units = [JAVA / (name + ".java") for name in ("ChatGptAuth", "ChatGptOAuth", "Protocol", "SessionLock")]
    with tempfile.TemporaryDirectory(prefix="vicofun-auth-") as td:
        work = Path(td)
        for source in sources[-1].glob("*.java"):
            text = re.sub(r"^import (?:static )?(?:dalvik|libcore|android)\..*?;\s*", "",
                          source.read_text(encoding="utf8"), flags=re.M)
            text = re.sub(r"@SystemApi\(client\s*=\s*MODULE_LIBRARIES\)", "", text)
            text = re.sub(r"@(?:Nullable|NonNull|UnsupportedAppUsage|libcore\.api\.CorePlatformApi)\b", "", text)
            (work / source.name).write_text(text, encoding="utf8")
        names = sorted(set(re.findall(r"R\.string\.(\w+)", "\n".join(p.read_text(encoding="utf8") for p in units))))
        stubs = {
            "BuildConfig": "package dev.vklab.lab; class BuildConfig {static final boolean CHATGPT_PLAN=true;}",
            "R": "package dev.vklab.lab; class R {static class string {static int " + ",".join(names) + ";}}",
            "Looper": "package android.os; public class Looper {public static Looper getMainLooper(){return null;}}",
            "Context": """package android.content; import java.io.File;
                public class Context {
                    final File dir;
                    final SharedPreferences prefs=new SharedPreferences();
                    public Context(File dir){this.dir=dir;}
                    public Context getApplicationContext(){return this;}
                    public File getNoBackupFilesDir(){return dir;}
                    public SharedPreferences getSharedPreferences(String key,int mode){return prefs;}
                    public String getString(int id){throw new AssertionError();}
                    public <T>T getSystemService(Class<T> type){throw new AssertionError();}
                    public java.util.concurrent.Executor getMainExecutor(){throw new AssertionError();}
                }""",
            "SharedPreferences": """package android.content; public class SharedPreferences{
                boolean pending;
                public boolean getBoolean(String key,boolean other){return pending;}
                public SharedPreferences edit(){return this;}
                public SharedPreferences putBoolean(String key,boolean value){pending=value;return this;}
                public SharedPreferences remove(String key){pending=false;return this;}
                public boolean commit(){return true;}
            }""",
            "AtomicFile": """package android.util; import java.io.*;
                public class AtomicFile {
                    public static String retain;
                    final File path;
                    public AtomicFile(File path){this.path=path;}
                    public File getBaseFile(){return path;}
                    public void delete(){for(String suffix:new String[]{"",".bak",".new"}){
                        File f=new File(path+suffix);if(!f.getName().equals(retain))f.delete();
                    }}
                    public FileInputStream openRead()throws IOException{
                        if(new File(path+".clearing").exists())throw new AssertionError("restored after failed clear");
                        return new FileInputStream(path);
                    }
                    public byte[] readFully()throws IOException{try(var in=openRead()){return in.readAllBytes();}}
                    public FileOutputStream startWrite(){throw new AssertionError();}
                    public void finishWrite(FileOutputStream out){throw new AssertionError();}
                    public void failWrite(FileOutputStream out){throw new AssertionError();}
                }""",
            "Handler": """package android.os; public class Handler {public Handler(Looper l){}
                public boolean post(Runnable f){throw new AssertionError();}
                public boolean postDelayed(Runnable f,long d){throw new AssertionError();}
                public void removeCallbacks(Runnable f){throw new AssertionError();}}""",
            "SystemClock": """package android.os; public class SystemClock {
                public static long elapsedRealtime(){return 0;}
                public static void sleep(long n){if(n<=0)throw new AssertionError();}}""",
            "AuthTest": HARNESS,
        }
        for name, text in stubs.items():
            (work / (name + ".java")).write_text(text, encoding="utf8")
        subprocess.run([java / "javac", "-encoding", "UTF-8", "--release", "17", "-cp", platform,
                        "-d", work, *units, *work.glob("*.java")], check=True, timeout=30)
        subprocess.run([java / "java", "-cp", str(work) + os.pathsep + str(platform), "dev.vklab.lab.AuthTest",
                        work / "synthetic-store"],
                       check=True, timeout=20)


if __name__ == "__main__":
    main()
