package dev.vklab.lab;

import android.content.Context;
import android.content.Intent;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;
import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.StudioAiChecks.field;

/** Same plain project in preview and as an offline APK on a phone AVD. */
final class WindowChecks {
    private static final String SOURCE="""
        #include <studio_window.hpp>
        #include <android/native_window.h>
        #include <cstdio>
        #include <unistd.h>
        using namespace studio;
        bool observe(ANativeWindow* window,bool landscape, DisplayMode mode){
            for(int i=0;i<240;i++){
                auto w=window_info();
                auto s=window_state();
                bool horizontal=w.rotation==90||w.rotation==270;
                bool bars=s.status_bar_visible||s.navigation_bar_visible;
                if(w.focused && w.visible && s.insets_known && w.width>0 && w.height>0 &&
                    ANativeWindow_getWidth(window)==w.width && ANativeWindow_getHeight(window)==w.height &&
                    w.rotation%90==0 && horizontal==landscape && (w.window_width>w.window_height)==landscape &&
                    s.requested_display==mode && bars==(mode!=DisplayMode::Immersive) &&
                    (mode==DisplayMode::Normal || (w.width>w.height)==landscape) &&
                    (mode!=DisplayMode::Immersive || w.fullscreen) &&
                    (mode!=DisplayMode::EdgeToEdge || (w.view_top==0 && w.view_height==w.window_height)) &&
                    (mode!=DisplayMode::Normal || (!w.fullscreen && w.safe_insets.top>0 && w.view_top>=w.safe_insets.top &&
                        w.view_height<w.window_height))){
                    printf("mode%d %dx%d rot%d bars%d top%d\\n",int(mode),w.width,w.height,w.rotation,bars,w.safe_insets.top);
                    fflush(stdout);
                    usleep(400000);
                    return true;
                }
                usleep(25000);
            }
            auto w=window_info();
            printf("timeout %dx%d rot%d full%d focus%d\\n",w.width,w.height,w.rotation,w.fullscreen,w.focused);
            return false;
        }
        extern "C" int studio_main(ANativeWindow* window){
            // A valid viewport packet alone does not prove that the producer reached native code.
            if(!window || ANativeWindow_getWidth(window)<=0 || ANativeWindow_getHeight(window)<=0)return 9;
            auto s=window_state();
            if(!s.can_orient || !s.can_set_display || !s.can_avoid_cutout || !s.can_keep_screen_on ||
                s.requested_orientation!=Orientation::Landscape || s.keep_screen_on || !s.avoid_cutout)return 10;
            if(!observe(window,true,DisplayMode::Immersive))return 11;
            if(set_orientation(Orientation(9))!=WindowRequest::Invalid)return 12;
            if(set_orientation(Orientation::Portrait)!=WindowRequest::Queued ||
                set_display_mode(DisplayMode::EdgeToEdge)!=WindowRequest::Queued ||
                avoid_cutout(false)!=WindowRequest::Queued || keep_screen_on(true)!=WindowRequest::Queued)return 13;
            if(!observe(window,false,DisplayMode::EdgeToEdge))return 14;
            if(!window_state().keep_screen_on||window_state().avoid_cutout)return 15;
            if(set_fullscreen(false)!=WindowRequest::Queued||!observe(window,false,DisplayMode::Normal))return 16;
            puts("window PASS");
            return 0;
        }
        """;

    static void run(StudioAiChecks test,Context ctx)throws Exception{
        check(android.os.Build.MODEL.contains("sdk_gphone"),"phone AVD");
        var found=SdkHeaders.query(ctx.getAssets(),Protocol.obj("action","sdk_search","path","studio_window.hpp","text","window_state("));
        check(found.getJSONArray("matches").length()>0,"window SDK");
        var project=new Project("Window","cpp",Map.of("main.cpp",SOURCE)).check();
        String original=project.id(),initialRevision=AiPackage.revision(project);
        check(!project.json().has("window"),"legacy settings");
        project.window=new WindowSettings(WindowSettings.LANDSCAPE,WindowSettings.IMMERSIVE,true,false);
        check(!project.id().equals(original)&&!AiPackage.matchesRevision(project,initialRevision),"revision");
        try{
            Project.from(project.json().put("window",project.window.json().put("display","unknown")));
            throw new AssertionError("unrecognized display mode");
        }catch(java.io.IOException expected){}
        var doc=new java.io.ByteArrayOutputStream();
        project.writeDocument(doc);
        var file="test-"+UUID.randomUUID()+".json";
        try{
            project.store(ctx,file);
            for(var copy:List.of(project.copy(),Project.read(project.archive()),Project.read(doc.toByteArray()),
                    Project.load(ctx,file),Project.from(project.shareData())))
                check(copy.sameCode(project)&&copy.id().equals(project.id())&&copy.source().equals(SOURCE),"window round trip");
        }finally{ctx.deleteFile(file);}
        String alias="test-"+UUID.randomUUID();
        ApkExport.createKey(alias);
        try{
            ApkChecks.export(ctx,project,"window",1,alias,null,ApkExport.ABIS);
            // Reuse the stock Vulkan program without changing any source or assets.
            var cube=Project.sample(ctx,"ondevice/cube","Window cube");
            cube.window=new WindowSettings(WindowSettings.LANDSCAPE,WindowSettings.IMMERSIVE,false,true);
            ApkChecks.export(ctx,cube,"windowcube",1,alias,null,ApkExport.ABIS);
        }finally{ApkExport.keys().deleteEntry(ApkExport.PREFIX+alias);}

        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        var console=new Project("No window","cpp",Map.of("main.cpp","""
            #include <studio_window.hpp>
            int main(){return !studio::window_state().can_orient &&
                studio::set_fullscreen(true)==studio::WindowRequest::Unavailable ? 0 : 1;}
            """));
        console.window=project.window;
        try{
            test.awaitUi(()->a.hasWindowFocus(),"foreground");
            int before=a.getRequestedOrientation();
            for(var source:List.of(project,console)){
                var result=new ArrayBlockingQueue<JSONObject>(1);
                test.runOnMainSync(()->{
                    a.codePage();
                    ui.setCollapsed(false);
                    runner.start(source,"",result::offer);
                });
                var exit=result.poll(45,TimeUnit.SECONDS);
                android.util.Log.i("WindowChecks",source.name+" "+ui.console.getText());
                check(exit!=null&&exit.optInt("exitCode",-1)==0,"window "+exit+" "+ui.console.getText());
                test.awaitUi(()->!ui.full&&a.getRequestedOrientation()==before&&!ui.root.getKeepScreenOn(),"restore");
                check(source.window.equals(new WindowSettings(WindowSettings.LANDSCAPE,WindowSettings.IMMERSIVE,true,false)),"defaults mutated");
            }
        }finally{test.runOnMainSync(()->{runner.reset();a.finish();});}
    }
}
