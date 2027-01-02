package dev.vklab.lab;

import android.content.Intent;
import android.os.Bundle;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** QA-only comparison. Only generated text and the bundled triangle sample ever reach a process. */
final class SearchCostChecks {
    private static final String TOKEN="vf96_literal.x";
    private static final int N=7;
    private static void check(boolean ok) { if(!ok)throw new AssertionError("search parity"); }
    private static long us(long start){return (System.nanoTime()-start)/1000;}
    private static long median(long[] a){var b=a.clone();Arrays.sort(b);return b[b.length/2];}
    private final Path rg;
    private final java.util.Timer watchdog=new java.util.Timer(true);
    private final StudioActivity a;
    private final java.lang.reflect.Method find;
    private final StudioActions actions;
    private final Bundle result;
    private SearchCostChecks(StudioActivity a,Bundle result)throws Exception{
        this.a=a;this.result=result;
        var status=RuntimeManager.installed(a,"runtime");
        check(status.trusted()&&status.enabled()&&status.code()==15&&status.uid()!=android.os.Process.myUid()
            &&RuntimeManager.installed(a,"tools").code()==0);
        var runtime=a.getPackageManager().getApplicationInfo(status.packageName(),0);
        check(runtime.uid==status.uid());
        rg=Path.of(runtime.nativeLibraryDir,"libvfrg.so").toRealPath();
        check(!Files.isWritable(rg)&&Files.isExecutable(rg)&&rg.startsWith(Path.of(runtime.nativeLibraryDir).toRealPath()));
        find=StudioActions.class.getDeclaredMethod("find",Project.class,String.class,String.class,int.class);
        find.setAccessible(true);
        actions=new StudioActions(a,null,null,false);
    }
    private Process start(Path dir,String... tail)throws Exception{
        var args=new ArrayList<String>();
        args.add(rg.toString());
        Collections.addAll(args,tail);
        var pb=new ProcessBuilder(args).directory(dir.toFile()).redirectErrorStream(true);
        pb.environment().clear();
        pb.environment().put("LD_LIBRARY_PATH",rg.getParent().toString());
        return pb.start();
    }
    private String run(Path dir,String... tail)throws Exception{
        var p=start(dir,tail);
        // Android timed wait polls in coarse intervals. Drain stdout to EOF with a separate watchdog.
        var killer=new TimerTask(){@Override public void run(){if(p.isAlive())p.destroyForcibly();}};
        watchdog.schedule(killer,4000);
        try(var stream=p.getInputStream()){
            byte[] data=stream.readNBytes(8192);
            check(data.length<8192&&p.waitFor()==0);
            return new String(data,StandardCharsets.UTF_8);
        }finally{killer.cancel();if(p.isAlive())p.destroyForcibly();}
    }
    private void compare(String kind,Project sample)throws Exception{
        var files=new LinkedHashMap<String,String>();
        for(var item:sample.files.entrySet()){
            if(Project.document(item.getKey())||Project.binaryFile(item.getKey()))continue;
            files.put(item.getKey(),item.getValue());
        }
        var last=new ArrayList<>(files.keySet()).get(files.size()-1);
        String text=files.get(last)+"\n// 🐶 "+TOKEN+"\n";
        files.put(last,text);
        var project=new Project("Synthetic","cpp",files);
        int expected=text.indexOf(TOKEN);
        var filter=Protocol.obj("action","terminal_grep","text",TOKEN);
        long[] atomic=new long[N],terminal=new long[N],editor=new long[N],staged=new long[N],nativeRun=new long[N],endToEnd=new long[N];
        int count=files.size(),bytes=files.values().stream().mapToInt(v->v.getBytes(StandardCharsets.UTF_8).length).sum();
        for(int i=0;i<N;i++){
            long t=System.nanoTime();
            var hit=((JSONObject)find.invoke(actions,project,TOKEN,"",0)).getJSONArray("matches");
            atomic[i]=us(t);
            check(hit.length()==1&&last.equals(hit.getJSONObject(0).getString("path"))&&hit.getJSONObject(0).getInt("offset")==expected);
            t=System.nanoTime();
            var grep=new ProjectFilters(project,"").execute(filter);
            terminal[i]=us(t);
            check(grep.getInt("rows")==1&&grep.getInt("exitCode")==0);
            t=System.nanoTime();
            var ui=CodeSearch.search(project,last,TOKEN,true);
            editor[i]=us(t);
            check(ui.size()==1&&ui.get(0).start()==expected&&ui.get(0).line()==hit.getJSONObject(0).getInt("line"));
            long all=System.nanoTime();
            var dir=Files.createTempDirectory(a.getCacheDir().toPath(),"rg96-");
            try{
                for(var f:files.entrySet()){
                    var path=dir.resolve(f.getKey()).normalize();
                    check(path.startsWith(dir));
                    Files.createDirectories(path.getParent());
                    Files.write(path,f.getValue().getBytes(StandardCharsets.UTF_8),StandardOpenOption.CREATE_NEW);
                }
                staged[i]=us(all);
                t=System.nanoTime();
                String output=run(dir,"--no-config","--no-ignore","--hidden","--color","never","-nHF","--",TOKEN,".");
                nativeRun[i]=us(t);
                check(output.replaceFirst("^\\./","").equals(grep.getString("text")));
            }finally{
                try(var walk=Files.walk(dir)){
                    for(var path:walk.sorted(Comparator.reverseOrder()).toList())Files.delete(path);
                }
            }
            endToEnd[i]=us(all);
        }
        result.putString(kind,"files"+count+"_bytes"+bytes+"_find"+median(atomic)+"_grep"+median(terminal)
                +"_editor"+median(editor)+"_stage"+median(staged)+"_rg"+median(nativeRun)+"_total"+median(endToEnd));
    }
    // A synthetic project and a non-secret marker next to the account store in the test UID.
    // Never read or create credentials. Both records disappear with the disposable test app.
    static void retention(StudioAiChecks test,Bundle result,boolean before)throws Exception{
        var ctx=test.getTargetContext();
        check("dev.vklab.lab.cliproof".equals(ctx.getPackageName()));
        var tools=RuntimeManager.installed(ctx,"tools");
        check(before?(tools.trusted()&&tools.code()==1):tools.code()==0);
        var uid=android.os.Process.myUid();
        var sample=new Project("QA96Preserve","cpp",Map.of(Project.ENTRY,"int main(){return 96;}")).check();
        var marker=ctx.getNoBackupFilesDir().toPath().resolve("qa96-component-retention.txt");
        var data=("uid "+uid+" project "+sample.id()).getBytes(StandardCharsets.UTF_8);
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            if(before){
                check(!Files.exists(marker)&&Project.load(ctx,sample.key())==null);
                sample.save(ctx);
                Files.write(marker,data,StandardOpenOption.CREATE_NEW);
            }
            var saved=Project.load(ctx,sample.key());
            check(saved!=null&&saved.files.equals(sample.files)&&Arrays.equals(data,Files.readAllBytes(marker)));
            result.putBoolean("projectAndPrivateMarker",true);
            result.putInt("hostUid",uid);
        }finally{test.runOnMainSync(a::finish);}
    }
    static void run(StudioAiChecks test,Bundle result)throws Exception{
        var ctx=test.getTargetContext();
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            var bench=new SearchCostChecks(a,result);
            var cache=a.getCacheDir().toPath();
            long cold=System.nanoTime();
            check(bench.run(cache,"--version").contains("ripgrep 16."));
            result.putLong("rgFirstUs",us(cold));
            bench.compare("smallUs",Project.sample(a,"ondevice/triangle","Bench").check());
            var files=new LinkedHashMap<String,String>();
            for(int i=0;i<96;i++)files.put("src/u"+i+".cpp",("// line "+i+" "+"x".repeat(86)+"\n").repeat(128));
            bench.compare("largeUs",new Project("Expanded","cpp",files));
            var blocked=bench.start(cache,"--no-config","--fixed-strings","--",TOKEN,"-");
            try{
                check(!blocked.waitFor(60,TimeUnit.MILLISECONDS));
                long cancel=System.nanoTime();
                blocked.destroyForcibly();
                check(blocked.waitFor()!=0);
                result.putLong("rgCancelUs",us(cancel));
            }finally{if(blocked.isAlive())blocked.destroyForcibly();}
            bench.watchdog.cancel();
            result.putBoolean("rgParity",true);
        }finally{test.runOnMainSync(a::finish);}
    }
}
