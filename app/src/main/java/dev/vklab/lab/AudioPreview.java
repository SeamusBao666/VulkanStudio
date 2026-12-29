package dev.vklab.lab;

import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.widget.*;
import java.io.*;
import java.util.Locale;
import static dev.vklab.lab.StudioUi.*;

/** One local clip per file dialog. Never pass an imported filename or URL to the player. */
final class AudioPreview implements AutoCloseable {
    private final StudioActivity a;
    private MediaPlayer player;
    private final TextView toggle, time;
    private final SeekBar seek;
    private boolean ready, playing;
    private int duration;
    private boolean pendingPlay;
    private int pendingSeek=-1;
    org.json.JSONObject status(){
        try{
            if(player!=null)return Protocol.obj("state",!ready?"loading":player.isPlaying()?"playing":"paused",
                "durationMs",ready?duration:null,"positionMs",ready?player.getCurrentPosition():null);
        }catch(IllegalStateException ignored){}
        return Protocol.obj("state","failed");
    }
    void control(String target,int ms)throws IOException{
        if(player==null)throw new IOException(a.getString(R.string.ui_audio_not_loaded));
        switch(target){
            case "play" -> {if(!ready)pendingPlay=true;else if(!playing)toggle.performClick();}
            case "pause" -> pause();
            case "seek" -> {
                if(ms<0)throw new IOException(a.getString(R.string.ui_enter_position_in_milliseconds));
                if(!ready)pendingSeek=ms;
                else{ms=Math.min(duration,ms);player.seekTo(ms);position(ms);}
            }
            default -> throw new IOException(a.getString(R.string.ui_unknown_audio_action));
        }
    }
    private final Runnable refresh=new Runnable(){
        public void run(){
            if(!playing)return;
            try{position(player.getCurrentPosition());time.postDelayed(this,150);}
            catch(IllegalStateException e){failed();}
        }
    };

    AudioPreview(StudioActivity host,StudioUi ui,LinearLayout box,String source){
        a=host;
        LinearLayout row=ui.box(false,0);
        toggle=ui.action(a.getString(R.string.ui_audio_preview),MINT,"audio",v->{
            if(!ready)return;
            if(playing){pause();return;}
            try{
                player.start();
                playing=true;label(a.getString(R.string.ui_pause));refresh.run();
            }catch(IllegalStateException e){failed();}
        });
        toggle.setEnabled(false);
        time=ui.label(a.getString(R.string.ui_loading),13,MUTED,false);
        row.addView(toggle,ui.params(90,44));row.addView(time,ui.weight(true,1));
        box.addView(row);
        seek=new SeekBar(host);seek.setEnabled(false);seek.setContentDescription(a.getString(R.string.ui_playback));
        box.addView(seek,ui.params(ui.match,40));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar bar){}
            public void onStopTrackingTouch(SeekBar bar){}
            public void onProgressChanged(SeekBar bar,int ms,boolean user){
                if(user&&ready)try{player.seekTo(ms);position(ms);}
                catch(IllegalStateException e){failed();}
            }
        });
        try{
            player=new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            player.setOnErrorListener((mp,what,extra)->{if(mp==player)failed();return true;});
            player.setOnPreparedListener(mp->{
                if(mp!=player)return;
                duration=Math.max(0,mp.getDuration());
                ready=true;toggle.setEnabled(true);
                seek.setMax(duration);seek.setEnabled(duration>0);position(0);
                if(pendingSeek>=0){int ms=Math.min(duration,pendingSeek);mp.seekTo(ms);position(ms);}
                if(pendingPlay)toggle.performClick();
            });
            player.setOnCompletionListener(mp->{
                if(mp!=player)return;
                idle();position(0);
            });
            try(FileInputStream in=ProjectStorage.openDescriptor(source)){
                player.setDataSource(in.getFD());
            }
            player.prepareAsync();
        }catch(IOException|RuntimeException e){failed();}
    }
    private void label(String name){toggle.setText(name);toggle.setContentDescription(name);}
    private static String stamp(int ms){
        return String.format(Locale.ROOT,"%d:%02d",ms/60000,ms/1000%60);
    }
    private void position(int ms){
        seek.setProgress(ms);
        time.setText(duration>0&&duration<1000?duration+" ms":stamp(ms)+" / "+stamp(duration));
    }
    private void idle(){playing=false;time.removeCallbacks(refresh);label(a.getString(R.string.ui_audio_preview));}
    void pause(){
        pendingPlay=false;
        if(playing)try{player.pause();idle();}catch(IllegalStateException e){failed();}
    }
    private void failed(){close();time.setText(a.getString(R.string.ui_cannot_decode_audio));}
    @Override public void close(){
        idle();ready=false;toggle.setEnabled(false);seek.setEnabled(false);
        MediaPlayer old=player;player=null;
        if(old!=null)old.release();
    }
}
