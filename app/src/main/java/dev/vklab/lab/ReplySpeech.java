package dev.vklab.lab;

import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.Consumer;
import static dev.vklab.lab.StudioUi.*;

/** One foreground reader shared by the built-in Agent, chat preview and history. */
final class ReplySpeech {
    static final String AUTO="ai-auto-read";
    private final StudioActivity a;
    private final StudioUi ui;
    private TextView playing;
    private Runnable release;
    private int generation;

    // Completion runs asynchronously on the main thread. Releasing also cancels initialization.
    interface Voice { Runnable play(String text,Consumer<Boolean> finished); }
    private Voice voice;

    ReplySpeech(StudioActivity a,StudioUi ui){
        this.a=a;this.ui=ui;
        voice=(text,finished)->new Reading(a,text,finished)::close;
    }
    private java.lang.ref.WeakReference<TextView> currentToggle=new java.lang.ref.WeakReference<>(null);
    boolean speaking(){return playing!=null;}
    void automatic(boolean enabled){
        a.getPreferences(0).edit().putBoolean(AUTO,enabled).apply();
        if(!enabled)stop();
        var button=currentToggle.get();
        if(button!=null)toggleIcon(button,enabled);
        a.hint(enabled?a.getString(R.string.autoplay_enabled):a.getString(R.string.autoplay_disabled));
    }
    boolean automatic(){return a.getPreferences(0).getBoolean(AUTO,false);}
    private void icon(TextView button,String name,int color,String label){
        var glyph=new StudioGlyph(name,color);
        glyph.setBounds(0,0,ui.dp(20),ui.dp(20));
        button.setCompoundDrawables(glyph,null,null,null);
        ui.pad(button,11,0,0,0);
        button.setTooltipText(label);
        button.setContentDescription(label);
    }
    private void toggleIcon(TextView button,boolean enabled){
        button.setSelected(enabled);
        icon(button,enabled?"speaker":"muted",enabled?MINT:MUTED,enabled?a.getString(R.string.autoplay_off):a.getString(R.string.autoplay_on));
    }
    TextView toggle(){
        var button=ui.action("",MUTED,"",v->{
            if(!a.controls.clicking())automatic(!automatic());
        });
        currentToggle=new java.lang.ref.WeakReference<>(button);
        toggleIcon(button,automatic());
        button.setFilterTouchesWhenObscured(true);
        a.controls.protect(button);
        return button;
    }
    void add(LinearLayout parent,String text,boolean fresh){
        // Android's selected TTS engine can use a network voice even if Studio is offline.
        if(LocalProfile.active())return;
        if(BuildConfig.PLAY)parent=PlayPrivacy.actions(a,ui,parent,text,this::stop);
        if(text.isBlank())return;
        var button=ui.action("",MUTED,"",v->{
            if(playing==v)stop();
            else play((TextView)v,text);
        });
        icon(button,"speaker",MUTED,a.getString(R.string.read_reply));
        button.setFilterTouchesWhenObscured(true);
        if(BuildConfig.PLAY)parent.addView(button,0,ui.params(48,48));
        else parent.addView(button,ui.params(42,40));
        if(fresh&&automatic())play(button,text);
    }
    private void play(TextView button,String text){
        if(!a.foreground())return;
        stop();
        int token=generation;
        playing=button;
        icon(button,"stop",MINT,a.getString(R.string.stop_reading));
        try{
            release=voice.play(text,ok->{
                if(token!=generation)return;
                stop();
                if(!ok&&a.foreground())unavailable();
            });
        }catch(RuntimeException e){stop();unavailable();}
    }
    private void unavailable(){a.hint(a.getString(R.string.no_tts));}
    void stop(){
        generation++;
        if(playing!=null)icon(playing,"speaker",MUTED,a.getString(R.string.read_reply));
        playing=null;
        if(release!=null){release.run();release=null;}
    }

    /** Keep only one chunk in the TTS engine so a long reply can be stopped immediately. */
    private static final class Reading extends UtteranceProgressListener {
        private final Handler main=new Handler(Looper.getMainLooper());
        private final String text;
        private final Consumer<Boolean> finished;
        private TextToSpeech engine;
        private int offset;
        Reading(StudioActivity a,String text,Consumer<Boolean> finished){
            this.text=text;this.finished=finished;
            engine=new TextToSpeech(a.getApplicationContext(),status->main.post(()->{
                if(engine==null)return;
                if(status!=TextToSpeech.SUCCESS||engine.setOnUtteranceProgressListener(this)!=TextToSpeech.SUCCESS)
                    finished.accept(false);
                else next();
            }));
        }
        private void next(){
            if(engine==null)return;
            if(offset==text.length()){finished.accept(true);return;}
            int start=offset;
            offset=end(text,start,TextToSpeech.getMaxSpeechInputLength());
            if(engine.speak(text.substring(start,offset),TextToSpeech.QUEUE_FLUSH,null,String.valueOf(offset))==TextToSpeech.ERROR)
                finished.accept(false);
        }
        @Override public void onStart(String id){}
        @Override public void onDone(String id){
            main.post(()->{if(String.valueOf(offset).equals(id))next();});
        }
        @Override public void onError(String id){main.post(()->{if(engine!=null)finished.accept(false);});}
        @Override public void onStop(String id,boolean interrupted){onError(id);}
        void close(){
            TextToSpeech old=engine;
            engine=null;
            old.stop();
            old.shutdown();
        }
    }
    static int end(String text,int start,int limit){
        int end=Math.min(start+limit,text.length());
        if(end==text.length())return end;
        for(int i=end;i>start+limit/2;i--)
            if("。！？.!?\n ".indexOf(text.charAt(i-1))>=0)return i;
        return Character.isHighSurrogate(text.charAt(end-1))?end-1:end;
    }
}
