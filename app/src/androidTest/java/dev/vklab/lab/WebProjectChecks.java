package dev.vklab.lab;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import dev.vklab.lab.web.Media;
import dev.vklab.lab.web.PublicWeb;
import java.io.*;
import java.util.*;
import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.StudioAiChecks.invalid;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Only the explicit web-live and web-search exercises contact fixed public sites.
 * No provider account, prompts, editor files, approval buttons or downloaded executables. */
final class WebProjectChecks {
    // Exercise the real consent surfaces without pressing an approval or contacting a provider.
    static void boundaries(StudioAiChecks test,StudioActivity a)throws Exception{
        var model=new AgentDriver.Model("fixture","text","",0,0,false);
        var replies=new ArrayList<String>();
        String url="https://docs.vulkan.org/guide/latest/queues.html";
        var web=new WebResearch(a,"帮我找一个用于多边形三角剖分的C++库并集成");
        String terms="C++ polygon triangulation library";
        var initial=new Project[1];
        var client=a.webClient;
        test.runOnMainSync(()->{
            initial[0]=a.current().copy();
            a.webClient=()->{throw new AssertionError("unexpected network request");};
            web.submit(Protocol.obj("action","web_fetch","url","https://docs.vulkan.org/other"),model,
                ()->true,(result,choice)->replies.add(result.optString("error")));
            web.submit(Protocol.obj("action","web_search","query","private 10.1.1.2"),model,
                ()->true,(result,choice)->replies.add(result.optString("error")));
            web.submit(Protocol.obj("action","web_search","query",terms),model,
                ()->true,(result,choice)->replies.add(result.optString("error")));
        });
        test.awaitUi(()->!a.hasWindowFocus(),"search review");
        var search=(android.app.AlertDialog)StudioAiChecks.field(web,"dialog");
        check(CaptureChecks.protectedWindow(search.getWindow())&&!CaptureChecks.protectedWindow(a.getWindow()),"search window scope");
        test.runOnMainSync(()->{
            check(a.controls.focusedWindow()==null,"exposed search review");
            var views=search.getWindow().getDecorView().getFocusables(android.view.View.FOCUS_FORWARD);
            var input=(android.widget.EditText)views.stream().filter(android.widget.EditText.class::isInstance).findFirst().orElseThrow();
            check(terms.contentEquals(input.getText())&&!input.isSaveEnabled(),"suggested public search");
            input.setText("C++ earcut");
            check("C++ earcut".contentEquals(input.getText())&&search.getButton(-3).isShown()&&search.getButton(-1).isShown(),"editable scopes");
            search.cancel();
        });
        test.awaitUi(a::hasWindowFocus,"search dismissed");
        test.runOnMainSync(()->web.submit(Protocol.obj("action","web_search","query",terms),model,
            ()->true,(result,choice)->replies.add(result.optString("error"))));
        test.runOnMainSync(()->a.libraries.choose("earcut",()->true,(ready,error)->replies.add(error)));
        test.awaitUi(()->!a.hasWindowFocus(),"source review");
        var source=(android.app.AlertDialog)StudioAiChecks.field(a.libraries,"dialog");
        check(CaptureChecks.protectedWindow(source.getWindow())&&!CaptureChecks.protectedWindow(a.getWindow()),"source window scope");
        test.runOnMainSync(()->{
            check(a.controls.focusedWindow()==null,"exposed library review");
            a.git();
            web.user(url);
            web.submit(Protocol.obj("action","web_fetch","url",url),model,
                ()->true,(result,choice)->replies.add(result.optString("error")));
            web.close();
            a.webClient=client;
            check(a.gitVisible()&&a.unchanged(initial[0])&&a.approvalMode()==Approval.MANUAL,"private Git handoff");
            check(replies.equals(List.of("url_out_of_scope","unsafe_query","denied","denied","cancelled","revoked")),replies.toString());
        });
    }
    private static SourceLibrary preset(Instrumentation test,String id)throws IOException{
        try(var in=test.getTargetContext().getAssets().open("libraries/"+id+".json")){
            return SourceLibrary.parse(new String(in.readAllBytes(),UTF_8));
        }
    }
    private static Project local(RuntimeChecks r,Project base,String id)throws Exception{
        var spec=preset(r.test,id);
        try(var in=r.test.getContext().getAssets().open(id+"-"+spec.version()+".zip")){
            var zip=LibraryArchive.read(in);
            check(spec.equals(zip.declared()),"ZIP and installed manifest differ");
            var next=spec.assemble(base,item->zip.entries().get(item.from()));
            invalid("collision",()->spec.checkTarget(next));
            invalid("modified bytes",()->spec.assemble(base,item->"changed".getBytes(UTF_8)));
            check(spec.without(next).sameContents(base),"removal changed other files");
            return next;
        }
    }
    private static Project restore(RuntimeChecks r,Project source)throws Exception{
        var restored=Project.read(GitChecks.roundTrip(r.context,source).archive());
        check(source.sameContents(restored),"Git and project ZIP must keep sources, hashes and licenses");
        return restored;
    }
    static void offline(RuntimeChecks r)throws Exception{
        var probe=new Project("LibraryProbe","cpp",Map.of("main.cpp",r.asset("libraries/main.cpp"),
            "area.c",r.asset("libraries/area.c"))).check();
        var project=restore(r,local(r,local(r,probe,"earcut"),"tinyxml2"));
        r.checkExecution(project,false,0,"<frame width='12' hole='2'/>\n");
        check(r.ui.console.getText().toString().contains("TinyXML2 11.0.0 | Earcut triangles=8 area=140 | C17 expected=140"),
            "compiled C17 and C++17 output");

        var sample=new Project("Aperture","cpp",Map.of("main.cpp",r.asset("research/main.cpp"),
            "palette.hpp",r.asset("research/palette.hpp"),"aperture.comp",r.asset("research/aperture.comp"))).check();
        var output=r.execute(restore(r,local(r,sample,"earcut")),false,0);
        check(r.ui.console.getText().toString().contains("Aperture PASS"),"Vulkan readback");
        try(var ref=r.test.getContext().getAssets().open("aperture.png")){
            Bitmap expected=BitmapFactory.decodeStream(ref);
            Bitmap actual=BitmapFactory.decodeFile(output.resolve("aperture.png").toString());
            check(expected!=null&&actual!=null&&expected.getWidth()==320&&expected.getHeight()==240&&
                actual.sameAs(expected),"GPU output must equal all 76800 reference pixels");
            expected.recycle();actual.recycle();
        }
        r.report("C17 + C++17 · area=140 · Git/ZIP · GPU 76800 pixels matched");
    }

    private static WebPreview preview(Instrumentation test,PublicWeb web,String url,String type)throws Exception{
        var media=(Media)web.read(url,true);
        check(media.url().equals(url)&&media.mime().equals(type),"public media source");
        return WebPreviewService.open(test.getTargetContext(),media,1,false);
    }
    static String live(Instrumentation test,boolean search)throws Exception{
        try(var web=new PublicWeb()){
            String guide="https://docs.vulkan.org/guide/latest/";
            if(search){
                var hits=web.search("Khronos Vulkan synchronization examples");
                var hit=hits.stream().filter(s->s.url().startsWith("https://docs.vulkan.org/")).findFirst().orElseThrow();
                var page=web.fetch(hit.url());
                check(page.status()==200&&page.text().toLowerCase(Locale.ROOT).contains("synchronization"),"search result");
                return "PASS Exa · "+hits.size()+" hits · Khronos "+page.status();
            }
            var page=web.fetch(guide+"synchronization_examples.html");
            check(page.text().contains("VK_KHR_synchronization2")&&page.text().contains("vkCmdDispatch")&&
                !page.references().isEmpty(),"documentation, code and references");
            var diagram=preview(test,web,guide+"_images/queues_cmd_draw.png","image/png");
            var image=BitmapFactory.decodeByteArray(diagram.png(),0,diagram.png().length);
            check(image.getWidth()==500&&image.getHeight()==270,"Khronos diagram");
            image.recycle();
            var pdf=preview(test,web,"https://www.w3.org/WAI/ER/tests/xhtml/testfiles/resources/pdf/dummy.pdf","application/pdf");
            check(pdf.pages()==1&&pdf.text().contains("Dummy PDF file"),"W3C page text");
            var video=preview(test,web,"https://developer.mozilla.org/shared-assets/videos/flower.mp4","video/mp4");
            var strip=BitmapFactory.decodeByteArray(video.png(),0,video.png().length);
            check(video.clip()==null&&strip.getWidth()==1248&&strip.getHeight()==416,"preview only");
            int first=0,last=0;
            for(int y=0;y<416;y++)for(int x=0;x<416;x++){
                int middle=strip.getPixel(x+416,y);
                if(strip.getPixel(x,y)!=middle)first++;
                if(strip.getPixel(x+832,y)!=middle)last++;
            }
            strip.recycle();
            check(first>10000&&last>10000,"MDN three distinct frames");
            for(String id:List.of("earcut","tinyxml2")){
                var spec=preset(test,id);
                var base=new Project("Probe","cpp",Map.of("main.cpp","int main(){}")).check();
                check(spec.without(spec.download(base,web)).sameContents(base),"source and license hashes");
            }
            return "PASS Khronos "+page.text().length()+" chars · PNG 500x270 · W3C text · MDN "+video.durationMs()+
                "ms changed pixels "+first+"/"+last+" · Earcut/TinyXML2 and licenses";
        }
    }
}
