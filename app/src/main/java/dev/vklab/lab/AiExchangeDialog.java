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
        head.addView(ui.action("取消",MUTED,"",v->dialog.dismiss()),ui.params(52,46));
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
            var notice=ui.label(reason+"。可保存或分享完整创作包。",13,LILAC,false);
            notice.setSingleLine(false);
            ui.pad(notice,0,8,0,0);
            sheet.addView(notice,2,ui.params(ui.match,ui.wrap));
        }
        // A project is independently importable. Choosing this route never sends the AI prompt.
        var project=selection.project()!=null?selection.project():a.current().copy();
        String formatsLabel=project.needsZip()?".zip":".vkstudio / .json / .zip";
        var export=ui.action("导出工程文件 · "+formatsLabel,LILAC,"",v->{
            dialog.dismiss();a.share(project,false);
        });
        var row=ui.params(ui.match,44);
        row.topMargin=ui.dp(6);
        sheet.addView(export,row);
        dialog.setOnDismissListener(d->closed.run());
        select(ShareFormat.ZIP);
        show();
    }
    AlertDialog reply(){
        line("导入工程文件（.vkstudio / .json / .zip），也可以粘贴修改片段或完整代码。",INK);
        line("导入 AI 创作包时只读取其中的工程。先预览，确认后载入。",MUTED);
        buttons("粘贴回复",()->{dialog.dismiss();assistant.paste();},"导入文件",()->{dialog.dismiss();a.pick();});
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
        if(!dialog.isShowing()||screenshot==null||selection.image()==screenshot.selected())return;
        selection=new AiPackage(selection.prompt(),selection.project(),selection.log(),screenshot.selected());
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
        header.addView(ui.label(f.file()?"AI 创作包 · "+f.title:f==ShareFormat.TEXT?"纯文本":"图片和文字",16,INK,true),ui.weight(true,1));
        if(f.file())header.addView(ui.action("复制引导语",LILAC,"",v->{
            if(assistant.copy(f.caption(),false))a.hint("已复制，请与 "+f.title+" 一起发给 AI");
        }),ui.params(88,44));
        if(f==ShareFormat.PHOTO&&selection.image()!=null){
            ImageView thumb=new ImageView(a);
            thumb.setImageBitmap(selection.image());
            thumb.setContentDescription("预览已选图片");
            thumb.setOnClickListener(v->screenshot.inspect());
            header.addView(thumb,ui.params(64,44));
        }
        details.addView(header,ui.params(ui.match,48));
        if(f==ShareFormat.STUDIO&&selection.project()==null){
            line("请先勾选「当前工程」再生成 .vkstudio。只发送需求时可选 .json 或 .zip。",MUTED);
            return;
        }
        if(f.document()&&selection.project()!=null&&selection.project().needsZip()){
            line("工程较大，请选 .zip 保留完整资源并支持导回 Studio。",LILAC);
            buttons("切换到 .zip",()->select(ShareFormat.ZIP),"",null);
            return;
        }
        if(f==ShareFormat.PHOTO&&selection.image()==null){
            line("先截取当前运行画面，或从本机选择图片。",MUTED);
            buttons("选择图片",screenshot::pick,"截取画面",screenshot::capture);
            return;
        }
        var included=new ArrayList<String>();
        if(!selection.prompt().isBlank())included.add("需求");
        included.add("开发规范与交付说明");
        if(selection.project()!=null)included.add("完整工程（"+selection.project().files.size()+" 个文件）");
        if(selection.image()!=null&&f!=ShareFormat.TEXT)included.add("图片");
        if(!selection.log().isEmpty())included.add("运行日志");
        line(String.join("、",included),INK);
        if(selection.project()==null)line("未附工程。续写请勾选「当前工程」。",LILAC);
        line(switch(f){
            case ZIP -> selection.project()==null?"可先保存创作包，再上传给 AI。":"工程在 project/ 目录中，模型和图片保留为原文件。";
            case STUDIO,JSON -> selection.project()==null?"适合只接收 JSON 附件的应用。":".vkstudio 和 .json 内容相同。若 AI 不识别 .vkstudio，请选 .json。";
            case LOG -> throw new IllegalStateException();
            case TEXT -> selection.image()==null?"可直接粘贴到对话中。内容过长时请用 .zip。":"仅发送文字，不含已选图片。要一起发，请选「图文」。";
            case PHOTO -> "部分应用只接收图片，可先复制文字再分享。";
        },MUTED);
        var targets=receivers(f);
        String share=f.file()?"分享创作包":"分享"+f.title;
        if(targets.isEmpty()){
            line(f.file()?"未找到接收应用，请保存文件或切换格式。":"未找到接收应用，请复制文字或切换格式。",LILAC);
        }else if(targets.size()==1){
            String name=targets.onlyLabel();
            line("仅「"+name+"」可接收，分享后可能直接打开。",LILAC);
        }else line("有 "+targets.size()+" 个应用可接收，下一步选择应用。",MINT);
        buttons(f.file()?"保存创作包":"复制文本",()->{
            if(f.file()){dialog.dismiss();assistant.external(selection,f,true);}
            else if(f==ShareFormat.PHOTO)assistant.copyBrief(selection);
            else{dialog.dismiss();assistant.copyBrief(selection);}
        },share,targets.isEmpty()?null:()->{
            // A package may have been enabled, installed or removed while the sheet was open.
            if(!receivers(f).equals(targets)){select(f);a.hint("可用应用已变化，请重新确认");return;}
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
        var intent=new Intent(Intent.ACTION_SEND).setType(f.mime);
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
