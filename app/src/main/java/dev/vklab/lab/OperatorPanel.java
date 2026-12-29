package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.speech.RecognizerIntent;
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
    private AlertDialog dialog;
    private EditText destination;
    private boolean result;

    OperatorPanel(StudioActivity a,StudioUi ui){
        this.a=a;this.ui=ui;
        strip=ui.box(false,0xff163338);
        a.controls.protect(strip);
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
        button=ui.action(a.getString(R.string.ui_stop_task_button),INK,"",v->{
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
        caption((a.operator.remote()?"":"Agent  ·  ")+s,a.getString(R.string.ui_stop_task_button));
    }
    void result(boolean ok,boolean show){
        result=show;
        if(dialog!=null)dialog.dismiss();
        spinner.setVisibility(View.GONE);
        caption((ok?a.getString(R.string.ui_completed):a.getString(R.string.ui_stopped))+a.getString(R.string.ui_view_chat),a.getString(R.string.ui_hide));
    }
    void hide(){result=false;strip.setVisibility(View.GONE);}
    private void confirmStop(){
        if(!a.operator.active())return;
        dialog=new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_stop_this_task))
            .setMessage(a.getString(R.string.ui_cancel_remaining_steps_and_keep_changes))
            .setNegativeButton(a.getString(R.string.ui_continue_task),null)
            .setPositiveButton(a.getString(R.string.ui_stop_task),(d,i)->a.operator.interrupt(a.getString(R.string.ui_task_stopped))).show();
    }
    static String scope(StudioActivity a,Approval mode){
        return a.getString(mode==Approval.MANUAL?R.string.ui_manual:R.string.ui_approval_auto_short)+" · "+switch(mode){
            case MANUAL -> a.getString(R.string.ui_edit_drafts_use_controls_and_test);
            case AUTO -> a.getString(R.string.ui_allow_editing_building_running_testing_and);
        };
    }
    private static String sharing(StudioActivity a){
        var vendor=ApiVendor.selected;
        return a.getString(R.string.ui_share_with)+(vendor==null?"ChatGPT":vendor.title)+
            a.getString(R.string.ui_as_needed_project_code_file_names)+
            a.getString(vendor==null?R.string.ui_uses_plan_allowance:R.string.ui_provider_api_charges_apply);
    }
    static String automatic(StudioActivity a,Approval.Scope scope){
        if(scope==null)return a.getString(BuildConfig.CONTROL_LAB?R.string.agent_local_help:R.string.ai_auto_no_account);
        var extra=new java.util.ArrayList<String>();
        if(scope.history())extra.add(a.getString(R.string.ui_chat_history));
        if(scope.image())extra.add(a.getString(R.string.ai_selected_images));
        if(!scope.attached().isEmpty())extra.add(a.getString(R.string.skill_manage));
        if(!scope.automatic().isEmpty())extra.add(a.getString(R.string.skill_auto));
        String selected=extra.isEmpty()?"":"\n"+a.getString(R.string.ai_included,String.join(" · ",extra));
        if(BuildConfig.CONTROL_LAB)return a.getString(R.string.agent_local_help)+"\n"+sharing(a)+selected;
        return a.getString(R.string.ai_auto_send,a.current().name,sharing(a),selected);
    }
    static final int WARNING=R.string.ui_only_authorize_trusted_tasks_graphics_and;
    static CheckBox library(StudioActivity a,LinearLayout panel){
        var library=new CheckBox(a);library.setText(a.getString(R.string.ui_allow_saved_projects_and_tag_management));library.setTextColor(INK);
        library.setFilterTouchesWhenObscured(true);panel.addView(library);return library;
    }
    void authorize(boolean remote,String prompt,Approval mode,Approval.Scope disclosure,Consumer<StudioOperator.Grant> start){
        a.hideKeyboard();
        var panel=ui.box(true,0);ui.pad(panel,22,8,22,8);
        a.controls.protect(panel);
        String data=remote?a.getString(R.string.ui_a_paired_client_can_issue_repeated):
            mode==Approval.AUTO?automatic(a,disclosure):sharing(a);
        if(remote||!BuildConfig.CONTROL_LAB)data+=a.getString(R.string.ui_task_limits_caption)+new AgentLimits(a).summary(remote)+"。";
        var intro=ui.label((prompt.isBlank()?"":StudioActions.clip(prompt,160)+"\n\n")+data+
            (!remote?a.getString(R.string.ui_agent_access_scope)+"\n"+a.getString(BuildConfig.CONTROL_LAB?R.string.agent_web_help:R.string.web_disclosure):"")+
            "\n\n"+scope(a,mode)+
            (remote?a.getString(R.string.ui_leaving_the_app_revokes_execution_but):a.getString(R.string.ui_edit_or_add_requests_at_any)),14,INK,false);
        intro.setSingleLine(false);intro.setEllipsize(null);panel.addView(intro);
        var warning=ui.label(a.getString(WARNING)+"\n"+a.getString(R.string.permission_scope),13,0xffffbb94,false);
        warning.setSingleLine(false);warning.setEllipsize(null);
        ui.pad(warning,0,12,0,8);panel.addView(warning);
        var library=library(a,panel);
        var scroll=new ScrollView(a);scroll.addView(panel);
        dialog=StudioUi.privateDialog(new AlertDialog.Builder(a).setTitle(remote?a.getString(R.string.ui_external_control_confirmation):a.getString(R.string.ui_run_in)+a.current().name+a.getString(R.string.ui_run_suffix))
            .setView(scroll).setNegativeButton(a.getString(R.string.ui_cancel),null)
            .setPositiveButton(a.getString(R.string.ui_allow_execution),(d,i)->{
                if(dialog==d&&!a.controls.clicking()&&a.foreground()&&a.approvalMode()==mode)
                    start.accept(new StudioOperator.Grant(library.isChecked(),mode==Approval.MANUAL));
            }));
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
    void dictate(EditText target){
        destination=target;
        Intent intent=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT,a.getString(R.string.ui_describe_a_task_for_vulkan_studio))
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1);
        try{a.startActivityForResult(intent,StudioOperator.SPEECH);}
        catch(RuntimeException e){destination=null;a.hint(a.getString(R.string.ui_no_speech_recognition_service_try_keyboard));}
    }
    void dictated(int result,Intent data){
        EditText target=destination;destination=null;
        if(result!=android.app.Activity.RESULT_OK||data==null||target==null||!target.isAttachedToWindow())return;
        var words=data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if(words==null||words.isEmpty()||words.get(0)==null)return;
        target.append((target.length()>0?"\n":"")+words.get(0));
        target.setSelection(target.length());
    }
    void destroy(){
        if(dialog!=null)dialog.dismiss();
        destination=null;
    }
}
