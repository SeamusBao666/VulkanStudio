package dev.vklab.lab;

import android.content.Context;
import android.os.SystemClock;
import java.io.IOException;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import dev.vklab.lab.ModelProvider.Stage;

/** One local transfer. The worker publishes numbers, never output text or credentials. */
final class AiTransfer implements ModelProvider.Observer {
    private final long started=SystemClock.elapsedRealtime();
    private final BooleanSupplier online;
    private final boolean local;
    private volatile Stage stage=Stage.PREPARING;
    private volatile int sent,total,chars;
    private volatile long received,lastData;
    private volatile boolean cancelled,paused,posting;

    AiTransfer(BooleanSupplier online){this(online,false);}
    AiTransfer(BooleanSupplier online,boolean local){this.online=online;this.local=local;}
    @Override public void stage(Stage value){stage=value;}
    @Override public void uploaded(int bytes,int size){total=size;sent=bytes;}
    @Override public void received(int bytes){
        received+=bytes;
        lastData=SystemClock.elapsedRealtime();
    }
    @Override public void output(int count){chars+=count;stage=Stage.OUTPUT;}
    private boolean connected(){
        try{return online.getAsBoolean();}
        catch(RuntimeException ignored){return true;} // An unavailable status check must not block the request.
    }
    synchronized void cancel(){cancelled=true;notifyAll();}

    // Pause only before authentication or between network attempts, never replay a live turn.
    synchronized boolean pause(){
        if(stage==Stage.CHECKING||stage==Stage.SAVING)return true;
        if(posting||stage!=Stage.PREPARING&&stage!=Stage.OFFLINE)return false;
        paused=true;
        return true;
    }
    synchronized void resume(){paused=false;notifyAll();}
    synchronized void prepare()throws IOException{
        awaitNetwork();
        stage=local?Stage.PREPARING:Stage.AUTH;
    }
    @Override public synchronized void beforePost()throws IOException{
        awaitNetwork();
        posting=true;
    }
    private void awaitNetwork()throws IOException{
        int delay=1000;
        while(!cancelled&&(paused||!connected())){
            if(!paused)stage=Stage.OFFLINE;
            try{wait(paused?0:delay);}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("等待网络时被中断");}
            delay=Math.min(10000,delay*2);
        }
        if(cancelled)throw new IOException("已取消");
    }

    static String size(long bytes){
        if(bytes<1024)return bytes+" B";
        return String.format(Locale.ROOT,"%.1f %s",bytes<1048576?bytes/1024d:bytes/1048576d,bytes<1048576?"KiB":"MiB");
    }
    static String duration(Context context,long millis){
        long s=Math.max(0,millis/1000);
        if(s<60)return context.getString(R.string.ai_duration_seconds,s);
        if(s<3600)return context.getString(R.string.ai_duration_minutes,s/60,s%60);
        return context.getString(R.string.ai_duration_hours,s/3600,s/60%60,s%60);
    }
    static String label(Stage step){
        return switch(step){
            case LOCAL_LOAD -> "加载本地模型";
            case LOCAL_PREFILL -> "读取上下文";
            case LOCAL_DECODE -> "本地生成中";
            case PREPARING -> "准备请求";
            case OFFLINE -> "等待联网，尚未提交";
            case AUTH -> "检查登录状态";
            case MODELS -> "查询可用模型";
            case UPLOAD -> "正在上传";
            case WAITING -> "已发送，等待响应";
            case HEADERS -> "已连接，等待回复";
            case CREATED -> "服务端已接收";
            case QUEUED -> "服务端排队中";
            case WORKING -> "服务端处理中";
            case THINKING -> "模型正在思考";
            case OUTPUT -> "正在接收回复";
            case CHECKING -> "校验完整回复";
            case SAVING -> "保存回复";
        };
    }
    record Status(String title,String detail,String note,String line){
        String description(){return title+"\n"+detail+(note.isEmpty()?"":"\n"+note);}
    }
    Status status(Context context){
        if(paused)return new Status("等待继续","尚未提交生成请求","","等待继续");
        Stage step=stage;
        long now=SystemClock.elapsedRealtime(),last=lastData;
        String title=label(step)+"  ·  "+duration(context,now-started);
        if(local)return new Status(title,"本地推理 · 不发送至云端","",""+title);
        String detail="已接收 "+size(received)+"  ·  "+(last==0?"尚未收到数据":(now-last<1000?"刚收到数据":duration(context,now-last)+"前收到数据"));
        String note="";
        if(step==Stage.UPLOAD)detail="已上传 "+size(sent)+" / "+size(total);
        else if(step==Stage.OFFLINE)detail="网络恢复后将自动发送，可随时取消";
        else if(step==Stage.PREPARING||step==Stage.MODELS||step==Stage.AUTH)detail="尚未提交生成请求";
        else if(step==Stage.WAITING)detail="已上传 "+size(sent)+"  ·  尚未收到响应头";
        if(chars>0)note="回复文本已收到 "+chars+" 个字符";
        boolean offline=total>0&&step!=Stage.CHECKING&&step!=Stage.SAVING&&!connected();
        if(offline)
            note="暂时无网络，仍在等待原连接";
        else if(last!=0&&chars==0)note="接收量含协议数据，尚无回复文字";
        long seconds=(now-started)/1000;
        String phase=offline?"断网待恢复":switch(step){
            case OFFLINE -> "等待联网";
            case UPLOAD -> "已上传 "+size(sent);
            case WAITING,HEADERS -> "等待回复";
            case OUTPUT -> "已接收 "+size(received);
            case THINKING -> "思考中";
            case WORKING -> "处理中";
            case QUEUED -> "排队中";
            case CREATED -> "请求已提交";
            default -> label(step);
        };
        if(received>0&&(offline||step!=Stage.OUTPUT))phase+=" "+size(received);
        return new Status(title,detail,note,phase+String.format(Locale.ROOT," · %d:%02d",seconds/60,seconds%60));
    }

    boolean submissionStarted(){return posting||total>0;}

    // A checkpoint records what was actually observed, not a claim that the server is still working.
    String checkpoint(){
        if(paused)return "等待继续";
        Stage step=stage;
        if(local)return label(step);
        return label(step)+" · 已接收 "+size(received)+(chars>0?" · "+chars+" 个字符":"");
    }
}
