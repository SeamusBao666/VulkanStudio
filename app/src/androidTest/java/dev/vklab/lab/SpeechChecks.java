package dev.vklab.lab;

import android.view.View;
import android.content.Intent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import static dev.vklab.lab.StudioAiChecks.check;

/** Keep synthetic conversation tests offline, independent of device voices and audio output. */
final class SpeechChecks implements ReplySpeech.Voice {
    final List<String> spoken=new ArrayList<>();
    Consumer<Boolean> complete;
    int releases;

    SpeechChecks(CodexPanel panel)throws Exception{
        var field=ReplySpeech.class.getDeclaredField("voice");
        field.setAccessible(true);
        field.set(panel.speech,this);
    }
    public Runnable play(String text,Consumer<Boolean> finished){
        check(complete==null,"overlapping speech");
        complete=finished;
        spoken.add(text);
        return ()->{releases++;complete=null;};
    }
    static List<View> buttons(View root,boolean playing){
        var result=new ArrayList<View>();
        root.findViewsWithText(result,playing?"停止朗读":"朗读这条回复",View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        return result;
    }
    void replay(View root){
        var items=buttons(root,false);
        check(items.size()==1&&spoken.isEmpty(),"expected one silent reply");
        var item=items.get(0);
        item.performClick();
        check(buttons(root,true).contains(item)&&spoken.size()==1,"manual read with auto off");
        item.performClick();
        check(complete==null&&buttons(root,false).contains(item),"second click stops");
        item.performClick();
        complete.accept(true);
        check(complete==null&&buttons(root,false).contains(item)&&releases==2,"restore replay after completion");
        spoken.clear();
    }
    void switchReplies(View root){
        var items=buttons(root,false);
        check(items.size()>=2&&spoken.isEmpty(),"history must stay silent");
        items.get(0).performClick();
        var old=complete;
        items.get(1).performClick();
        old.accept(true);
        check(spoken.size()==2&&complete!=null&&buttons(root,true).contains(items.get(1)),
            "late completion interrupted the new reply");
        items.get(1).performClick();
        check(complete==null,"history stop");
    }
    static void chunks(){
        String text="汉".repeat(3999)+"🚀"+"文".repeat(2700)+"。"+"尾".repeat(2500);
        int first=ReplySpeech.end(text,0,4000);
        int next=ReplySpeech.end(text,first,4000);
        check(first==3999&&text.charAt(next-1)=='。'&&ReplySpeech.end(text,next,4000)==text.length(),
            "split long speech without losing code points or sentence breaks");
    }
    // Optional integration check with the emulator's own offline voice. Padding crosses
    // Android's input limit while keeping both spoken chunks short.
    static void systemVoice(StudioAiChecks test)throws Exception{
        var intent=new Intent(test.getTargetContext(),StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        var a=(StudioActivity)test.startActivitySync(intent);
        Runnable[] release={null};
        try{
            var panel=(CodexPanel)StudioAiChecks.field(StudioAiChecks.field(a,"assistant"),"codex");
            var voice=(ReplySpeech.Voice)StudioAiChecks.field(panel.speech,"voice");
            var result=new CompletableFuture<Boolean>();
            String first="Hello.";
            int limit=android.speech.tts.TextToSpeech.getMaxSpeechInputLength();
            String text=first+" ".repeat(limit-first.length())+"Goodbye.";
            test.runOnMainSync(()->release[0]=voice.play(text,result::complete));
            check(result.get(25,TimeUnit.SECONDS),"system TTS failed to play both chunks");
        }finally{
            test.runOnMainSync(()->{if(release[0]!=null)release[0].run();a.finish();});
        }
    }
}
