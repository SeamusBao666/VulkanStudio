package dev.vklab.lab;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.File;
import java.nio.file.Files;
import java.util.Locale;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

import static dev.vklab.lab.StudioAiChecks.check;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Opt-in AVD measurements. Only instrument in-memory copies of the bundled sources. */
final class FrameChecks {
    private final Instrumentation test;
    private final StudioActivity activity;
    private final StudioUi ui;
    private final UiAutomation automation;

    FrameChecks(Instrumentation test, StudioActivity activity, StudioUi ui) {
        this.test=test;
        this.activity=activity;
        this.ui=ui;
        automation=test.getUiAutomation();
    }

    private static String insert(String src,String anchor,String code){
        int at=src.indexOf(anchor);
        check(at>=0&&at==src.lastIndexOf(anchor),"timing anchor: "+anchor);
        return src.substring(0,at)+code+"\n        "+src.substring(at);
    }

    static void timed(Project copy){
        String src=insert(copy.source().replace("\r\n","\n"),"int draw() {","""
            double fence, acquiredAt, recorded, submittedAt, presentedAt;
            double start=0, sums[6]{};
            int count=0;
            """);
        src=insert(src,"VkResult acquired =","fence=now();");
        src=insert(src,"if (acquired ==","acquiredAt=now();");
        src=insert(src,"CHECK(vkQueueSubmit(queue, 1, &submit, submitted));","recorded=now();");
        src=insert(src,"VkPresentInfoKHR present","submittedAt=now();");
        src=insert(src,"if (shown ==","presentedAt=now();");
        src=insert(src,"int result = draw();","double beforeFence=now();");
        src=insert(src,"if (changed || retries) {","if (changed || retries) start=0;");
        // All timestamps are CLOCK_MONOTONIC. These spans include driver blocking, not GPU timings.
        // Delay a single warmup frame before the measurement window. Slow rendering
        // must advance simulation, while an actual resume must skip the paused gap.
        src=insert(src,"double t = now();","""
                if (frames == 1) {
                    timespec slow{0, 130000000};
                    while (nanosleep(&slow, &slow) != 0 && errno == EINTR) {}
                }
                if (!start) {
                    start=now()+1.5;
                    count=0;
                    for (double& sum:sums) sum=0;
                }
            """);
        src=insert(src,"resumes = generation;","""
                if (frames == 1 && dt >= .1f) puts("SLOW FRAME ADVANCED");
                if (generation != resumes && dt == 0.f) puts("RESUME GAP SKIPPED");
            """);
        src=insert(src,"}\n        printf(\"elapsed=", """
                if (t>=start && count>=0) {
                    if (!count) start=t;
                    double stop=now();
                    sums[0]+=fence-beforeFence;
                    sums[1]+=acquiredAt-fence;
                    sums[2]+=recorded-acquiredAt;
                    sums[3]+=submittedAt-recorded;
                    sums[4]+=presentedAt-submittedAt;
                    sums[5]+=stop-end;
                    ++count;
                    if (stop-start>=5) {
                        printf("TIMING %dx%d %u %.9f %.9f %d",width,height,studio::target_fps(),start,stop,count);
                        for(double sum:sums) printf(" %.3f",1000*sum/count);
                        puts(" DONE");
                        count=-1;
                    }
                }
            """);
        copy.files.put(Project.ENTRY,src);
    }

    private String shell(String command)throws Exception{
        // UiAutomation splits command strings on spaces, including quoted layer names.
        var pair=automation.executeShellCommandRw("sh");
        try(var in=new ParcelFileDescriptor.AutoCloseInputStream(pair[0])){
            try(var out=new ParcelFileDescriptor.AutoCloseOutputStream(pair[1])){
                out.write((command+"\n").getBytes(UTF_8));
            }
            return new String(in.readAllBytes(),UTF_8).trim();
        }
    }

    private void await(String what,BooleanSupplier ready)throws Exception{
        boolean[] ok={false};
        for(int n=0;n<100;n++){
            test.runOnMainSync(()->ok[0]=ready.getAsBoolean());
            if(ok[0])return;
            Thread.sleep(80);
        }
        throw new AssertionError(what);
    }

    private String size(){
        return ui.canvas.getWidth()+"x"+ui.canvas.getHeight();
    }

    private void sample(String id, boolean full)throws Exception{
        if(full)test.runOnMainSync(()->activity.full(true));
        Thread.sleep(900);
        String[] extent={""};
        test.runOnMainSync(()->extent[0]=size());
        String prefix="TIMING "+extent[0]+" 60 ";
        String layers=shell("dumpsys SurfaceFlinger --list");
        String layer=layers.lines().map(s->s.replaceFirst("^RequestedLayerState\\{","").split(" parentId=")[0])
            .filter(s->s.matches("\\[BBQ\\] Studio Vulkan#[0-9]+#[0-9]+")).reduce((a,b)->{
            throw new AssertionError("ambiguous Studio layers");
        }).orElseThrow(()->new AssertionError("no Vulkan layer "+layers.lines().filter(s->s.contains("Studio Vulkan")).toList()));
        TreeSet<Long> stamps=new TreeSet<>();
        String[] line={""};
        int polls=0;
        do {
            Thread.sleep(750);
            String data=shell("dumpsys SurfaceFlinger --latency '"+layer+"'");
            for(String row:data.split("\n")){
                String[] cols=row.trim().split("\\s+");
                if(cols.length!=3)continue;
                long present=Long.parseLong(cols[1]);
                if(present>0&&present<Long.MAX_VALUE)stamps.add(present);
            }
            test.runOnMainSync(()->{
                check(activity.deviceActive()&&size().equals(extent[0]),"viewport changed while sampling");
                line[0]=ui.console.getText().toString().lines()
                    .filter(s->s.startsWith(prefix)&&s.endsWith(" DONE")).findFirst().orElse("");
            });
        }while(line[0].isEmpty()&&++polls<16);
        check(!line[0].isEmpty(),"missing "+prefix);
        test.runOnMainSync(()->check(ui.console.getText().toString().contains("SLOW FRAME ADVANCED"),
            "simulation did not advance during slow frame"));
        String[] cols=line[0].split(" ");
        double start=Double.parseDouble(cols[3]),stop=Double.parseDouble(cols[4]);
        int frames=Integer.parseInt(cols[5]);
        var shown=stamps.subSet(Math.round(start*1e9),true,Math.round(stop*1e9),false);
        check(shown.size()>1,"missing layer timestamps "+layer+" "+stamps.size()+" "+line[0]);
        String name=id+(full?"-full":"-preview");
        Files.write(new File(activity.getCacheDir(),name+".txt").toPath(),(layer+"\n"+line[0]+"\n"+shown+"\n").getBytes(UTF_8));
        Bundle b=new Bundle();
        b.putString("frames",String.format(Locale.ROOT,
            "%s %s %.3fs project=%d (%.1f/s) layer=%d (%.1f/s) ms fence=%s acquire=%s record=%s submit=%s present=%s pace=%s",
            name,extent[0],stop-start,frames,frames/(stop-start),shown.size(),shown.size()/(stop-start),
            cols[6],cols[7],cols[8],cols[9],cols[10],cols[11]));
        test.sendStatus(5,b);
    }

    void measure(String id)throws Exception{
        try{
            sample(id,false);
            sample(id,true);
            if(id.equals("cube"))lifecycle();
        }finally{
            test.runOnMainSync(()->activity.full(false));
        }
    }

    private void rotate(int rotation,boolean landscape)throws Exception{
        int[] after={0};
        test.runOnMainSync(()->{
            String log=ui.console.getText().toString();
            // Home can restore portrait before setRotation(0). The first resumed
            // frame may already have presented the new portrait swapchain.
            after[0]=landscape?log.length():log.lastIndexOf("RESUME GAP SKIPPED");
        });
        check(after[0]>=0,"resume marker before portrait");
        check(automation.setRotation(rotation),"rotate");
        String target=landscape?"landscape":"portrait";
        try{
            await("no new swapchain in "+target,()->ui.wide==landscape&&activity.deviceActive()
                &&ui.console.getText().toString().lastIndexOf("size="+size()+" presented")>=after[0]);
        }finally{
            Bundle status=new Bundle();
            test.runOnMainSync(()->{
                String log=ui.console.getText().toString();
                status.putString("rotation",target+" canvas="+size()+" wide="+ui.wide+" full="+ui.full+
                    " active="+activity.deviceActive()+" "+ui.device.getText()+"\n"+
                    log.substring(Math.max(0,log.length()-800)));
            });
            test.sendStatus(5,status);
        }
    }

    private void lifecycle()throws Exception{
        try{
            rotate(UiAutomation.ROTATION_FREEZE_90,true);
            test.runOnMainSync(()->activity.full(false));
            await("landscape preview",()->!ui.full&&ui.body.getOrientation()==android.widget.LinearLayout.HORIZONTAL
                &&ui.canvas.getWidth()>0&&ui.canvas.getWidth()<ui.workspace.getWidth()
                &&ui.canvas.getHeight()==ui.workspace.getHeight()
                &&ui.console.getText().toString().contains("size="+size()+" presented"));
            shell("input keyevent KEYCODE_HOME");
            await("Home pause",()->!activity.foreground()&&activity.deviceActive()
                &&ui.device.getText().toString().contains("已暂停"));
            test.runOnMainSync(()->activity.startActivity(new Intent(activity,StudioActivity.class)));
            await("manual resume required",()->activity.foreground()&&activity.deviceActive()
                &&ui.device.getText().toString().contains("已暂停"));
            test.runOnMainSync(activity::playback);
            await("resume",()->ui.device.getText().toString().contains("运行中"));
            await("skip paused gap",()->ui.console.getText().toString().contains("RESUME GAP SKIPPED"));
            rotate(UiAutomation.ROTATION_FREEZE_0,false);
            Bundle b=new Bundle();
            b.putString("lifecycle","PASS · slow frame advances, rotate full, landscape preview, Home, paused, resume skips gap, portrait present");
            test.sendStatus(5,b);
        }finally{
            automation.setRotation(UiAutomation.ROTATION_FREEZE_0);
        }
    }
}
