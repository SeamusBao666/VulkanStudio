package dev.vklab.lab;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.PopupWindow;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.StudioAiChecks.field;

/** Android instrumentation only. Never drive login, cloud calls, approvals or an existing user profile. */
final class UpgradeFixture {
    private static final String APP="dev.vklab.lab.cliproof";
    private static final String PREF="vf-upgrade-fixture-v1";
    private static final String CODEX="CODEX", KOOG="KOOG", ADK="ADK";
    private final StudioAiChecks test;
    private final Context ctx;
    private final Bundle out;
    private final String phase;
    private final android.content.SharedPreferences receipt, choices;
    private final boolean seed, paired;
    private StudioActivity a;
    private CodexUiChecks menus;

    private UpgradeFixture(StudioAiChecks t,Bundle result,String mode){
        test=t;out=result;ctx=t.getTargetContext();
        phase=mode.substring("vf-upgrade-".length());
        check(List.of("seed","seed-codex","check","pair","removed","restored").contains(phase),"fixture phase");
        seed=phase.startsWith("seed");
        paired=phase.equals("pair")||phase.equals("restored");
        check(APP.equals(ctx.getPackageName())&&(APP+".test").equals(t.getContext().getPackageName())&&
              !BuildConfig.CHECK_UPDATES&&"arm64-v8a".equals(android.os.Build.SUPPORTED_ABIS[0]),"QA identity only");
        receipt=ctx.getSharedPreferences(PREF,0);
        choices=ctx.getSharedPreferences("agent_driver",0);
    }
    static void run(StudioAiChecks t,Bundle result,String mode)throws Exception{
        new UpgradeFixture(t,result,mode).exercise();
    }
    private <T>T main(Callable<T> action)throws Exception{
        var task=new FutureTask<>(action);
        test.runOnMainSync(task);return task.get(10,TimeUnit.SECONDS);
    }
    private void signedOut(){
        check(ApiVendor.selected==null&&!new ChatGptAuth(ctx).signedIn()&&
            Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(ctx,v)),
            "requires empty signed-out QA identity");
    }
    private void exercise()throws Exception{
        signedOut();
        var pm=ctx.getPackageManager();
        var pkg=pm.getPackageInfo(APP,PackageManager.GET_SIGNING_CERTIFICATES);
        check(pkg.signingInfo!=null&&pkg.signingInfo.getApkContentsSigners().length==1&&
              pm.checkSignatures(APP,APP+".test")==PackageManager.SIGNATURE_MATCH,"test signature");
        String cert=android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(
                pkg.signingInfo.getApkContentsSigners()[0].toByteArray()),android.util.Base64.NO_WRAP);
        int uid=ctx.getApplicationInfo().uid;
        long version=pkg.getLongVersionCode();
        out.putString("phase",phase);out.putLong("version",version);
        check(BuildConfig.CODEX_ISOLATED==seed,"wrong host edition");
        if(seed){
            check(receipt.getAll().isEmpty()&&!choices.contains("engine")&&
                !ctx.getFileStreamPath("work.json").exists()&&
                Arrays.stream(ctx.fileList()).noneMatch(name->name.startsWith("saved-")),"fresh installation only");
        }else{
            check(receipt.getBoolean("complete",false)&&uid==receipt.getInt("uid",-1)&&
                cert.equals(receipt.getString("signer",""))&&pkg.firstInstallTime==receipt.getLong("installed",-1L)&&
                version>receipt.getLong("version",Long.MAX_VALUE),"not an in-place signed upgrade");
            out.putBoolean("sameUidSignerFirstInstall",true);
            out.putLong("previousVersion",receipt.getLong("version",-1));
            String before=receipt.getString("last","");
            check(switch(phase){
                case "check" -> before.equals("seed")||before.equals("check");
                case "pair" -> before.equals("check")||before.equals("pair");
                case "removed" -> before.equals("pair")||before.equals("removed");
                case "restored" -> before.equals("removed")||before.equals("restored");
                default -> false;
            },"unexpected phase order");
        }
        boolean available=false;
        try{
            var runtime=pm.getApplicationInfo(APP+".runtime",0);
            check(uid!=runtime.uid&&pm.checkSignatures(APP,APP+".runtime")==PackageManager.SIGNATURE_MATCH,
                "runtime signature or UID");
            available=true;
        }catch(PackageManager.NameNotFoundException absent){}
        check(available==paired,"component installation stage");
        out.putBoolean("componentPresent",available);
        String token=seed?UUID.randomUUID().toString():receipt.getString("token","");
        check(token.matches("[a-f0-9-]{36}"),"seed token");
        String name="Upgrade"+token.substring(0,8);
        var saved=new Project(name,"cpp",Map.of(Project.ENTRY,"#include \"src/value.h\"\nint main(){return value();}\n",
            "src/value.h","int value(){return 11;}\n// saved "+token+"\n")).check();
        var draft=saved.copy();
        draft.files.put("src/value.h","int value(){return 23;}\n// unsaved "+token+"\n");
        draft.check();
        if(!seed)disk(saved,draft);
        String original=seed?(phase.equals("seed-codex")?CODEX:KOOG):receipt.getString("oldEngine","");
        check(CODEX.equals(original)||KOOG.equals(original),"old selection");
        if(!seed&&receipt.getString("last","").equals("seed"))
            check(original.equals(choices.getString("engine","")),"lost old preference before editor");
        a=(StudioActivity)test.startActivitySync(new Intent(Intent.ACTION_MAIN).setClass(ctx,StudioActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            test.awaitUi(a::foreground,"editor foreground");
            if(seed){
                main(()->{
                    a.open(saved.copy());
                    check(a.current().sameContents(saved)&&a.save()&&!a.unsaved(),"named save");
                    a.open(draft.copy());
                    a.ai();
                    return null;
                });
            }
            test.waitForIdleSync();
            menus=new CodexUiChecks(test,a,ApiVendor.OPENAI,false);
            test.awaitUi(()->!menus.panel.busy(),"editor ready");
            String expected=seed?ADK:phase.equals("removed")||phase.equals("restored")||
                "pair".equals(receipt.getString("last",""))||original.equals(CODEX)?CODEX:ADK;
            check(main(()->a.unsaved()&&a.current().name.equals(name)&&a.current().sameContents(draft)&&
                !a.operator.active()&&expected.equals(menus.panel.engine().name())),"startup draft or engine");
            out.putString("onOpen",expected);
            if(seed){
                menu(ADK,true,true,"Agent · Codex");
                check(main(()->CODEX.equals(menus.panel.engine().name())),"legacy Codex selection");
                if(KOOG.equals(original))menu(CODEX,true,true,"Agent · Koog");
            }else{
                menu(expected,paired,false,phase.equals("pair")?"Agent · Codex":null);
            }
            String after=seed?original:phase.equals("pair")?CODEX:expected;
            check(choices.edit().commit()&&after.equals(choices.getString("engine",""))&&
                  !choices.getBoolean("chat",false)&&main(()->after.equals(menus.panel.engine().name())&&
                  !a.operator.active()&&a.current().sameContents(draft)&&a.unsaved()),"choice or draft changed");
            out.putString("selection",after);
            out.putBoolean("adkOffered",true);out.putBoolean("koogOffered",seed);
            out.putBoolean("codexEnabled",seed||paired);
        }finally{test.runOnMainSync(a::finish);test.waitForIdleSync();}
        signedOut();
        disk(saved,draft);
        out.putBoolean("savedAndDirtyDraft",true);
        histories(saved.key(),token);
        signedOut();
        var write=receipt.edit().putString("last",seed?"seed":phase);
        if(seed)write.putLong("installed",pkg.firstInstallTime).putInt("uid",uid).putString("signer",cert)
            .putLong("version",version).putString("token",token).putString("oldEngine",original).putBoolean("complete",true);
        check(write.commit(),"fixture receipt");
        out.putBoolean("signedOut",true);out.putBoolean("upgradeVerified",true);
    }
    private void disk(Project saved,Project draft)throws Exception{
        var actual=Project.load(ctx,saved.key());
        var unsaved=Project.load(ctx,"work.json");
        check(actual!=null&&saved.name.equals(actual.name)&&actual.check().sameContents(saved)&&
            unsaved!=null&&draft.name.equals(unsaved.name)&&unsaved.check().sameContents(draft)&&
            !actual.sameContents(unsaved),"workspace and named save must be distinct");
    }
    private void menu(String selected,boolean canCodex,boolean canKoog,String click)throws Exception{
        test.awaitUi(()->!menus.panel.busy(),"mode available");
        menus.ui.click("modePicker");
        main(()->{
            var popup=(PopupWindow)field(field(menus.panel,"menus"),"popup");
            check(popup!=null&&popup.isShowing(),"mode menu");
            var rows=(ViewGroup)((ViewGroup)popup.getContentView()).getChildAt(0);
            int found=0;
            for(int i=0;i<rows.getChildCount();i++){
                var row=rows.getChildAt(i);
                String title=Objects.toString(row.getContentDescription(),"");
                if(!title.startsWith("Agent · "))continue;
                int bit=title.startsWith("Agent · ADK · ")?1:title.startsWith("Agent · Codex · ")?2:
                    title.startsWith("Agent · Koog · ")?4:0;
                check(bit!=0&&(found&bit)==0,"unexpected option");
                found|=bit;
                check(row.isSelected()==selected.equals(bit==1?ADK:bit==2?CODEX:KOOG),"selection indicator");
                check(row.isEnabled()==(bit==1||bit==2&&canCodex||bit==4&&canKoog),"wrong availability");
            }
            check(found==(canKoog?7:3),"missing mode");
            if(click==null)popup.dismiss();
            return null;
        });
        if(click!=null)menus.option(click);
        test.waitForIdleSync();
    }
    // Histories are shared by the engines for a given account. Only their usage labels carry
    // engine names. Write ordinary legacy turns through the real encrypted history API.
    private void histories(String scope,String token)throws Exception{
        var vendor=ApiVendor.OPENAI;
        String[] ids=new String[2],profiles=new String[2];
        for(int n=0;n<2;n++){
            try{
                vendor.configure("offline-fixture-only-"+n+"-"+token);
                profiles[n]=vendor.profile();
                check(!profiles[n].isEmpty(),"test account");
                var h=new AiHistory(ctx,vendor);
                check(h.enabled(),"history disabled");
                if(seed){
                    check(h.list().isEmpty()&&h.selected(scope).isEmpty(),"nonempty profile");
                    ids[n]=h.begin(scope);
                    for(String engine:List.of("Koog","Codex")){
                        String prefix=engine+"-QA-"+n+"-"+token;
                        h.append(ids[n],prefix+"-prompt",prefix+"-reply",null,false,
                            "Agent · "+engine+" · OpenAI · offline",null);
                    }
                    check(ctx.getSharedPreferences("ai-conversations-OPENAI-"+profiles[n],0).edit().commit()&&
                          receipt.edit().putString("id"+n,ids[n]).commit(),"persist encrypted profile selection");
                }else ids[n]=receipt.getString("id"+n,"");
                check(!ids[n].isEmpty()&&h.selected(scope).equals(ids[n])&&h.list().size()==1,"selected conversation");
                var rows=h.turns(ids[n]);
                check(rows.length()==2,"history count");
                for(int index=0;index<2;index++){
                    String engine=index==0?"Koog":"Codex";
                    String prefix=engine+"-QA-"+n+"-"+token;
                    var row=rows.getJSONObject(index);
                    var messages=new ArrayList<String>();
                    AiHistory.messages(row,(user,text)->messages.add((user?"U":"A")+text));
                    check(messages.equals(List.of("U"+prefix+"-prompt","A"+prefix+"-reply"))&&
                          row.getString("usage").equals("Agent · "+engine+" · OpenAI · offline"),"history changed");
                }
                File record=new File(ctx.getNoBackupFilesDir(),"ai-history-OPENAI-"+profiles[n]+"/"+ids[n]);
                check(record.isFile()&&!new String(Files.readAllBytes(record.toPath()),StandardCharsets.ISO_8859_1)
                    .contains(token),"expected encrypted test record");
            }finally{vendor.configure(null);}
        }
        check(!ids[0].equals(ids[1])&&!profiles[0].equals(profiles[1]),"profile collision");
        for(int n=0;n<2;n++){
            try{
                vendor.configure("offline-fixture-only-"+n+"-"+token);
                var current=new AiHistory(ctx,vendor);
                check(current.selected(scope).equals(ids[n])&&current.turns(ids[1-n]).length()==0,
                      "foreign history exposed");
            }finally{vendor.configure(null);}
        }
        out.putInt("profiles",2);out.putInt("turnsPerProfile",2);
        out.putBoolean("encryptedHistory",true);out.putBoolean("profilesIsolated",true);
    }
}
