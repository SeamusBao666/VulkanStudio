package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.widget.*;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import static dev.vklab.lab.StudioUi.*;

/** Review the format and the selected content before handing it to Android. */
final class AiExchangeDialog {
    private final StudioActivity a;
    private final StudioUi ui;
    private final Assistant assistant;
    private AiScreenshot screenshot;
    private final AlertDialog dialog;
    private final LinearLayout sheet,details;
    private final TextView[] tabs=new TextView[ShareFormat.values().length];
    private AiPackage selection;
    private ShareFormat format;

    AiExchangeDialog(StudioActivity a,StudioUi ui,Assistant assistant,String title){
        this.a=a;this.ui=ui;this.assistant=assistant;
        sheet=ui.box(true,PANEL);
        ui.pad(sheet,16,8,16,16);
        ScrollView scroll=new ScrollView(a);
        scroll.addView(sheet);
        dialog=new AlertDialog.Builder(a).setView(scroll).create();
        var head=ui.box(false,0);
        head.addView(ui.label(title,18,INK,true),ui.weight(true,1));
        head.addView(ui.action(a.getString(R.string.ui_cancel),MUTED,"",v->dialog.dismiss()),ui.params(52,46));
        sheet.addView(head,ui.params(ui.match,48));
        details=ui.box(true,0);
        sheet.addView(details,ui.params(ui.match,ui.wrap));
    }
    void share(AiPackage selection,AiScreenshot screenshot,String reason,Runnable closed){
        this.selection=selection;
        this.screenshot=screenshot;
        var formats=ui.box(false,0);
        formats.setBackground(ui.round(BG,11));ui.pad(formats,3,3,3,3);
        for(var f:ShareFormat.values()){
            if(f==ShareFormat.LOG||f==ShareFormat.PHOTO&&screenshot==null)continue;
            var tab=ui.action(f.title,INK,"",v->select(f));
            tabs[f.ordinal()]=tab;
            formats.addView(tab,ui.weight(true,f==ShareFormat.STUDIO?1.4f:1f));
        }
        sheet.addView(formats,1,ui.params(ui.match,48));
        if(!reason.isEmpty()){
            var notice=ui.label(reason+a.getString(R.string.ui_save_or_share_the_full_package),13,LILAC,false);
            notice.setSingleLine(false);
            ui.pad(notice,0,8,0,0);
            sheet.addView(notice,2,ui.params(ui.match,ui.wrap));
        }
        dialog.setOnDismissListener(d->closed.run());
        select(ShareFormat.ZIP);
        show();
    }
    AlertDialog reply(){
        line(a.getString(R.string.ui_paste_a_patch_or_full_code),INK);
        line(a.getString(R.string.ui_preview_changes_before_loading),MUTED);
        buttons(a.getString(R.string.ui_paste_reply),()->{dialog.dismiss();assistant.paste();},a.getString(R.string.ui_choose_reply_file),()->{dialog.dismiss();a.pick();});
        show();
        return dialog;
    }
    private void show(){
        dialog.show();
        dialog.getWindow().setBackgroundDrawable(ui.round(PANEL,18));
        ui.fitDialog(dialog,424);
    }
    void close(){dialog.dismiss();}
    void imageChanged(){
        if(!dialog.isShowing()||screenshot==null||selection.images().equals(screenshot.selected()))return;
        selection=new AiPackage(selection.prompt(),selection.project(),selection.log(),screenshot.selected(),selection.baseRevision());
        select(format);
    }
    private void line(String text,int color){
        var label=ui.label(text,13,color,false);
        label.setSingleLine(false);label.setEllipsize(null);label.setLineSpacing(ui.dp(3),1);
        ui.pad(label,0,0,0,8);
        details.addView(label,ui.params(ui.match,ui.wrap));
    }
    private void buttons(String secondary,Runnable left,String primary,Runnable right){
        var row=ui.box(false,0);
        var alt=ui.action(secondary,LILAC,"",v->left.run());
        alt.setBackground(ui.touch(0xff253047,10));
        row.addView(alt,ui.weight(true,1));
        if(right!=null){
            row.addView(new Space(a),ui.params(10,1));
            var main=ui.action(primary,0xff0e2a26,"",v->right.run());
            main.setBackground(ui.touch(MINT,10));
            row.addView(main,ui.weight(true,1.3f));
        }
        var params=ui.params(ui.match,48);
        params.topMargin=ui.dp(6);
        details.addView(row,params);
    }
    private void select(ShareFormat f){
        format=f;
        for(var tab:tabs){
            if(tab==null)continue;
            boolean active=tab==tabs[f.ordinal()];
            tab.setSelected(active);
            tab.setTextColor(active?MINT:MUTED);
            tab.setBackground(ui.touch(active?0xff203c40:BG,8));
        }
        details.removeAllViews();
        var header=ui.box(false,0);
        header.addView(ui.label(f.file()?a.getString(R.string.ui_ai_package)+f.title:f==ShareFormat.TEXT?a.getString(R.string.ui_text):a.getString(R.string.ui_image_and_text),16,INK,true),ui.weight(true,1));
        if(f.file())header.addView(ui.action(a.getString(R.string.ui_copy_instructions),LILAC,"",v->{
            if(assistant.copy(f.caption(),false))a.hint(a.getString(R.string.ui_copied_send_to_ai_with)+f.title+a.getString(R.string.ui_send_suffix));
        }),ui.params(88,44));
        details.addView(header,ui.params(ui.match,48));
        if(!selection.images().isEmpty()&&f!=ShareFormat.TEXT){
            details.addView(AiImage.strip(a,ui,selection.images(),null),ui.params(ui.match,58));
            if(f==ShareFormat.PHOTO){
                buttons(a.getString(R.string.ui_choose_image_action),screenshot::pick,a.getString(R.string.ui_capture_frame),screenshot::capture);
                if(selection.images().size()>1)line(a.getString(R.string.ai_multi_share),LILAC);
            }
        }
        if(f==ShareFormat.STUDIO&&selection.project()==null){
            line(a.getString(R.string.ui_select_current_project_to_create_a),MUTED);
            return;
        }
        if(f.document()&&selection.project()!=null&&selection.project().needsZip()){
            line(a.getString(R.string.ui_use_zip_to_preserve_all_assets),LILAC);
            buttons(a.getString(R.string.ui_switch_to_zip),()->select(ShareFormat.ZIP),"",null);
            return;
        }
        if(f==ShareFormat.PHOTO&&selection.images().isEmpty()){
            line(a.getString(R.string.ui_capture_a_running_frame_or_choose),MUTED);
            buttons(a.getString(R.string.ui_choose_image_action),screenshot::pick,a.getString(R.string.ui_capture_frame),screenshot::capture);
            return;
        }
        var included=new ArrayList<String>();
        if(!selection.prompt().isBlank())included.add(a.getString(R.string.ui_request));
        included.add(a.getString(R.string.ui_development_and_delivery_instructions));
        if(selection.project()!=null)included.add(a.getString(R.string.ui_full_project)+selection.project().files.size()+a.getString(R.string.ui_attachment_count_end));
        if(!selection.images().isEmpty()&&f!=ShareFormat.TEXT)included.add(a.getString(R.string.ui_image)+" × "+selection.images().size());
        if(!selection.log().isEmpty())included.add(a.getString(R.string.ui_run_log));
        line(String.join("、",included),INK);
        if(selection.project()==null)line(a.getString(R.string.ui_attach_project_hint),LILAC);
        line(switch(f){
            case ZIP -> selection.project()==null?a.getString(R.string.ui_save_a_package_and_upload_it):a.getString(R.string.ui_project_in_project_with_original_models);
            case STUDIO,JSON -> selection.project()==null?a.getString(R.string.ui_for_apps_accepting_json_attachments_only):a.getString(R.string.ui_vkstudio_and_json_have_identical_contents);
            case LOG -> throw new IllegalStateException();
            case TEXT -> selection.images().isEmpty()?a.getString(R.string.ui_paste_into_chat_or_use_zip):a.getString(R.string.ui_text_only_choose_image_and_text);
            case PHOTO -> a.getString(R.string.ui_some_apps_only_accept_images_copy);
        },MUTED);
        var targets=receivers(f);
        String share=f.file()?a.getString(R.string.ui_share_package):a.getString(R.string.ui_share_button)+f.title;
        if(targets.isEmpty()){
            line(f.file()?a.getString(R.string.ui_no_receiving_app_save_the_file):a.getString(R.string.ui_no_receiving_app_copy_text_or),LILAC);
        }else if(targets.size()==1){
            String name=targets.onlyLabel();
            line(a.getString(R.string.ui_only)+name+a.getString(R.string.ui_accepts_this_format_and_may_open),LILAC);
        }else line(a.getString(R.string.ui_available_apps)+targets.size()+a.getString(R.string.ui_choose_one_next),MINT);
        buttons(f.file()?a.getString(R.string.ui_save_package):a.getString(R.string.ui_copy_text),()->{
            if(f.file()){dialog.dismiss();assistant.external(selection,f,true);}
            else if(f==ShareFormat.PHOTO)assistant.copyBrief(selection);
            else{dialog.dismiss();assistant.copyBrief(selection);}
        },share,targets.isEmpty()?null:()->{
            // A package may have been enabled, installed or removed while the sheet was open.
            if(!receivers(f).equals(targets)){select(f);a.hint(a.getString(R.string.ui_available_apps_changed_check_again));return;}
            dialog.dismiss();
            assistant.external(selection,f,false);
        });
    }

    // Preview only. Never set a default package or replace the system chooser.
    private record Receivers(Set<String> packages,String onlyLabel){
        int size(){return packages.size();}
        boolean isEmpty(){return packages.isEmpty();}
    }
    private Receivers receivers(ShareFormat f){
        var pm=a.getPackageManager();
        var result=new LinkedHashSet<String>();
        android.content.pm.ResolveInfo first=null;
        boolean multi=f==ShareFormat.PHOTO&&selection.images().size()>1;
        var intent=new Intent(multi?Intent.ACTION_SEND_MULTIPLE:Intent.ACTION_SEND).setType(f.mime);
        for(var match:pm.queryIntentActivities(intent,PackageManager.MATCH_DEFAULT_ONLY)){
            var info=match.activityInfo;
            if(!info.exported||info.packageName.equals(a.getPackageName())||
                info.permission!=null&&a.checkSelfPermission(info.permission)!=PackageManager.PERMISSION_GRANTED)continue;
            if(first==null)first=match;
            result.add(info.packageName);
        }
        String label="";
        if(result.size()==1){
            label=first.loadLabel(pm).toString().strip().lines().findFirst().orElse("");
            if(label.isBlank()||label.length()>32)label=first.activityInfo.packageName;
        }
        return new Receivers(result,label);
    }
}
