package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.view.*;
import android.widget.*;
import java.util.function.Consumer;
import static dev.vklab.lab.StudioUi.*;

/** Task permissions, voice and a non-modal status strip outside the conversation. */
final class OperatorPanel {
    private final StudioActivity a;
    private final StudioUi ui;
    private final LinearLayout strip;
    private final TextView status,button;
    private final ProgressBar spinner;
    private TextToSpeech speech;
    private AlertDialog dialog;
    private EditText destination;
    private boolean result;

    OperatorPanel(StudioActivity a,StudioUi ui){
        this.a=a;this.ui=ui;
        strip=ui.box(false,0xff163338);
        ui.pad(strip,14,2,6,2);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        spinner=new ProgressBar(a,null,android.R.attr.progressBarStyleSmall);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(MINT));
        strip.addView(spinner,ui.params(19,19));
        status=ui.action("",MINT,"",v->{if(ui.full)a.full(false);a.ai();});
        status.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ui.pad(status,10,0,4,0);
        strip.addView(status,ui.weight(true,1));
        button=ui.action("终止",INK,"",v->{
            if(a.operator.active())confirmStop();
            else hide();
        });
        button.setBackground(ui.touch(0xff2e5157,11));
        strip.addView(button,ui.params(64,40));
        strip.setVisibility(View.GONE);
        ui.pageColumn.addView(strip,ui.params(ui.match,46));
    }
    void pageChanged(){
        // Fullscreen hides the page column. Keep the explicit stop control reachable.
        LinearLayout host=ui.full?ui.main:ui.pageColumn;
        if(strip.getParent()!=host){
            ((ViewGroup)strip.getParent()).removeView(strip);
            host.addView(strip,ui.params(ui.match,46));
        }
        if(ui.onPage(Page.AI))result=false;
        boolean visible=a.operator.remote()||ui.full&&a.operator.active()||
            !ui.onPage(Page.AI)&&(a.operator.active()||result);
        strip.setVisibility(visible?View.VISIBLE:View.GONE);
    }
    private void caption(String s,String action){
        status.setText(s);status.setContentDescription(s);
        button.setText(action);button.setContentDescription(action);
        pageChanged();
    }
    void progress(String s){
        result=false;
        spinner.setVisibility(View.VISIBLE);
        caption((a.operator.remote()?"":"Agent  ·  ")+s,"终止");
    }
    void result(String summary,boolean ok,boolean speak,boolean show){
        result=show;
        if(dialog!=null)dialog.dismiss();
        spinner.setVisibility(View.GONE);
        caption((ok?"已完成":"已停止")+" · 查看对话","收起");
        if(speak&&a.foreground())speak(summary);
    }
    void hide(){result=false;strip.setVisibility(View.GONE);}
    void confirmStop(){
        if(!a.operator.active())return;
        dialog=new AlertDialog.Builder(a).setTitle("终止当前任务？")
            .setMessage("将取消后续步骤，保留已完成的修改。")
            .setNegativeButton("继续执行",null)
            .setPositiveButton("确认终止",(d,i)->a.operator.interrupt("已主动终止任务")).show();
    }
    void authorize(boolean remote,String prompt,boolean manual,Consumer<StudioOperator.Grant> start){
        a.hideKeyboard();
        var panel=ui.box(true,0);ui.pad(panel,22,8,22,8);
        String data=remote?"已配对的客户端可以持续发出操作指令，并读取源码、日志和画面。":
            "将按需向 ChatGPT 发送当前工程的源码、文件名、日志和运行截图。最多 20 次模型请求，消耗套餐额度。";
        var intro=ui.label((prompt.isBlank()?"":StudioActions.clip(prompt,160)+"\n\n")+data+
            (!remote?"\nAI 可查看视口和工程图片、操作正在运行的程序。普通问答保留运行。":"")+
            "\n\n"+(remote?"本次可直接改草稿、打开示例、另存新工程和编译运行。":
                manual?"手动审批 · 修改草稿和编译运行前会分别询问。":"自动审批 · 本轮可直接改草稿、打开示例、另存新工程和编译运行。")+
            (remote?"已有存档不会被覆盖。":"覆盖、删除存档或丢弃草稿前会再次确认。")+
            (remote?"离开前台会撤回执行授权，保留配对。":"可随时编辑和补充要求。切到后台会暂停执行，回到原工程后自动继续。点「终止」结束。"),14,INK,false);
        intro.setSingleLine(false);intro.setEllipsize(null);panel.addView(intro);
        var warning=ui.label("仅授权可信任务。图形程序能读写应用文件并联网。未开启保持登录时，运行后登录仅在进程内有效。",13,0xffffbb94,false);
        warning.setSingleLine(false);warning.setEllipsize(null);
        ui.pad(warning,0,12,0,8);panel.addView(warning);
        var library=new CheckBox(a);library.setText(remote?"允许查看并打开其他本地工程":"允许访问本地存档和管理标签");library.setTextColor(INK);
        panel.addView(library);
        var speak=new CheckBox(a);speak.setText("用系统语音朗读结果");speak.setTextColor(INK);
        if(!remote)panel.addView(speak);
        var scroll=new ScrollView(a);scroll.addView(panel);
        dialog=new AlertDialog.Builder(a).setTitle(remote?"允许外部 AI 操作？":"在「"+a.current().name+"」中执行？")
            .setView(scroll).setNegativeButton("取消",null)
            .setPositiveButton("允许执行",(d,i)->start.accept(new StudioOperator.Grant(library.isChecked(),speak.isChecked(),!remote&&manual))).show();
    }
    void dictate(EditText target){
        stopSpeaking();
        destination=target;
        Intent intent=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT,"说出要让 Vulkan Studio 完成的任务")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1);
        try{a.startActivityForResult(intent,StudioOperator.SPEECH);}
        catch(RuntimeException e){destination=null;a.hint("未找到系统语音识别服务，可用键盘语音输入");}
    }
    void dictated(int result,Intent data){
        EditText target=destination;destination=null;
        if(result!=android.app.Activity.RESULT_OK||data==null||target==null||!target.isAttachedToWindow())return;
        var words=data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if(words==null||words.isEmpty()||words.get(0)==null)return;
        target.append((target.length()>0?"\n":"")+words.get(0));
        target.setSelection(target.length());
    }
    private void speak(String text){
        stopSpeaking();
        speech=new TextToSpeech(a,code->{
            if(speech==null||!a.foreground())return;
            if(code!=TextToSpeech.SUCCESS||speech.speak(StudioActions.clip(text,1800),TextToSpeech.QUEUE_FLUSH,null,"result")==TextToSpeech.ERROR)
                a.hint("系统语音不可用，请查看文字结果");
        });
    }
    void stopSpeaking(){
        if(speech!=null){speech.stop();speech.shutdown();speech=null;}
    }
    void destroy(){
        if(dialog!=null)dialog.dismiss();
        destination=null;stopSpeaking();
    }
}
