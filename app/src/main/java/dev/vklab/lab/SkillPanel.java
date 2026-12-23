package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static dev.vklab.lab.ProjectSkills.*;
import static dev.vklab.lab.StudioUi.*;

/** Only real user gestures can make a document visible to a model. These dialogs
 * deliberately stay outside StudioControls' automation registry. */
final class SkillPanel {
    private final StudioActivity a;
    private final StudioUi ui;
    private final ProjectSkills choices;
    private static final int IMPORT=71, EXPORT=72;
    private Project pending;
    private SkillBundle exporting;
    SkillPanel(StudioActivity a,StudioUi ui){this.a=a;this.ui=ui;choices=a.skills;}
    private String t(String zh,String en){return a.getResources().getBoolean(R.bool.english_ui)?en:zh;}
    private String label(Use use){
        return switch(use){
            case ATTACH -> t("附给内置 AI","Attach to built-in AI");
            case AUTO -> t("Agent 按需读取","Allow Agent discovery");
            case SHARE -> t("附给分享导入","Include in AI package");
            case EXTERNAL -> t("外置 AI 可读","Allow external AI reads");
        };
    }
    private void error(Exception e){a.hint(Objects.toString(e.getMessage(),"Skill error"));}
    private boolean live(Project base){
        if(!a.isDestroyed()&&a.current()==base&&a.foreground()&&!a.controls.clicking())return true;
        if(!a.isDestroyed())a.hint(a.getString(R.string.ui_workspace_changed_or_busy));
        return false;
    }
    private void open(String file){ui.explorer.close();a.select(file);}
    void manage(){
        if(a.controls.clicking()||!a.current().onDevice())return;
        if(a.operator.active()){a.hint(a.getString(R.string.ui_workspace_changed_or_busy));return;}
        Project p=a.current();
        var entries=items(p);
        var options=new ArrayList<>(List.of(t("＋ 新建 Skill","＋ New skill"),t("导入 SKILL.md 或 ZIP","Import SKILL.md or ZIP"),
            t("个人技能库","Personal library"),label(Use.EXTERNAL)));
        for(Item item:entries){
            var states=new ArrayList<String>();
            states.add((item.valid()?"":"⚠ ")+item.id());
            for(Use use:Use.values())if(choices.has(item.id(),use))states.add(label(use));
            options.add(String.join(" · ",states));
        }
        a.menu(t("工程文档与 Skill","Documents & skills"),options,i->{
            if(!live(p))return;
            switch(i){
                case 0 -> create();
                case 1 -> pick(null);
                case 2 -> library();
                case 3 -> choose(Use.EXTERNAL,()->{});
                default -> details(p,entries.get(i-4));
            }
        });
    }
    private void details(Project p,Item item){
        if(!item.skill()){open(item.file());return;}
        try{
            SkillBundle bundle=SkillBundle.from(p,item.id());
            var actions=new ArrayList<>(List.of(t("编辑 SKILL.md","Edit SKILL.md"),t("删除","Delete")));
            if(item.valid())actions.addAll(List.of(t("导出 ZIP","Export ZIP"),t("保存到个人库","Save to library"),
                t("复制","Duplicate"),t("重命名","Rename"),label(Use.ATTACH),label(Use.AUTO)));
            String info=(item.valid()?StudioActions.clip(item.description(),180):item.error())+
                "\n"+bundle.files().size()+t(" 个文件"," files")+" · "+bundle.size()+" B";
            a.menu(item.id()+"\n"+info,actions,index->{
                if(!live(p))return;
                switch(index){
                    case 0 -> open(item.file());
                    case 1 -> confirm(t("删除整个 Skill？","Delete entire skill?"),bundle.root(),()->{
                        if(!live(p))return;
                        Project next=p.copy();
                        SkillBundle.remove(next,item.id());
                        if(a.modify(next,Project.ENTRY))open(Project.ENTRY);
                    });
                    case 2 -> pick(bundle);
                    case 3 -> save(bundle);
                    case 4,5 -> rename(p,bundle,index==5);
                    case 6,7 -> choose(index==6?Use.ATTACH:Use.AUTO,()->{});
                }
            });
        }catch(IOException e){error(e);}
    }
    private void confirm(String title,String message,Runnable ok){
        new AlertDialog.Builder(a).setTitle(title).setMessage(message).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok,(d,i)->ok.run()).show();
    }
    void choose(Use use,Runnable done){
        if(a.controls.clicking())return;
        if(a.operator.active()){a.hint(a.getString(R.string.ui_workspace_changed_or_busy));return;}
        Project p=a.current();
        choices.recheck(p);
        var entries=items(p);
        entries.removeIf(item->!item.valid()||use==Use.AUTO&&!item.skill());
        if(entries.isEmpty()){a.hint(t("请先在工程中创建有效的 Skill 或文档","Create a valid skill or document first"));return;}
        var labels=new String[entries.size()];
        var checked=new boolean[labels.length];
        for(int i=0;i<labels.length;i++){
            Item item=entries.get(i);
            labels[i]=item.id()+(item.skill()?"\n"+StudioActions.clip(item.description(),110):"");
            checked[i]=choices.has(item.id(),use);
        }
        String note=switch(use){
            case ATTACH -> t("Agent 可按需读参考资料，对话会附带参考资料","Agent can read references. Chat includes them.");
            case SHARE -> t("包含 references 文本","Includes reference texts");
            case AUTO -> t("发送简介，按需读正文与参考资料","Send summaries. Read details on demand.");
            case EXTERNAL -> t("已授权的 MCP 和 AppFunctions 可按需读取，离开前台重选","Authorized MCP and AppFunctions can read until backgrounded.");
        };
        new AlertDialog.Builder(a).setTitle(label(use)+"\n"+note).setMultiChoiceItems(labels,checked,(d,i,on)->checked[i]=on)
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,(d,index)->{
                if(!live(p)||a.operator.active())return;
                try{
                    var updates=new LinkedHashMap<Item,Boolean>();
                    for(int i=0;i<checked.length;i++){
                        Item item=entries.get(i);
                        if(choices.has(item.id(),use)!=checked[i])updates.put(item,checked[i]);
                    }
                    choices.select(p,updates,use);
                    done.run();
                }catch(IOException e){error(e);}
            }).show();
    }
    boolean mentionsReady(String text,Use use,Runnable done){
        Project p=a.current();
        var missing=mentions(p,text);
        missing.removeIf(id->choices.has(id,use));
        if(missing.isEmpty())return true;
        confirm(label(use)+"?",String.join("\n",missing)+"\n"+t("可能包含 references 文本。确认后再点发送。","May include reference texts. Tap send again after confirming."),()->{
            if(!live(p)||a.operator.active())return;
            try{
                var updates=new LinkedHashMap<Item,Boolean>();
                for(String id:missing)updates.put(item(p,id),true);
                choices.select(p,updates,use);
                done.run();
            }catch(IOException e){error(e);}
        });
        return false;
    }
    private EditText field(String hint){
        EditText input=new EditText(a);
        input.setSingleLine();input.setHint(hint);input.setTextSize(15);
        return input;
    }
    void create(){form(a.current(),null,false);}
    private void rename(Project p,SkillBundle source,boolean move){form(p,source,move);}
    private void form(Project p,SkillBundle source,boolean move){
        var box=ui.box(true,0);
        ui.pad(box,22,8,22,0);
        EditText name=field("my-skill"),desc=field(t("用途与使用时机","What it does and when to use it"));
        box.addView(name);
        if(source==null)box.addView(desc);
        else{name.setText(source.id());name.selectAll();}
        var dialog=new AlertDialog.Builder(a).setTitle(source==null?t("新建 Skill","New skill"):t("输入新名称","New name"))
            .setView(box).setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!live(p)){dialog.dismiss();return;}
            String id=name.getText().toString().strip(),description=desc.getText().toString().strip();
            if(!Project.skillName(id)){name.setError("a-z · 0-9 · -  (1–64)");return;}
            if(source==null&&(description.isEmpty()||description.length()>1024)){desc.setError("1–1024");return;}
            try{
                SkillBundle bundle=source==null?new SkillBundle(id,Map.of(ENTRY,template(id,description)),Set.of()):source.rename(id);
                Project base=p.copy();
                if(move)SkillBundle.remove(base,source.id());
                Project next=bundle.merge(base,false);
                dialog.dismiss();apply(next,id);
            }catch(IOException e){name.setError(e.getMessage());}
        }));
        dialog.show();
    }
    private void apply(Project next,String id){
        if(a.modify(next,path(id))){choices.changed(path(id));open(path(id));a.hint(t("已保存到草稿，默认停用","Added to draft, disabled by default"));}
    }
    private void pick(SkillBundle bundle){
        pending=a.current();exporting=bundle;
        Intent intent=new Intent(bundle==null?Intent.ACTION_OPEN_DOCUMENT:Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(bundle==null?"*/*":"application/zip");
        if(bundle!=null)intent.putExtra(Intent.EXTRA_TITLE,bundle.id()+".zip");
        try{a.startActivityForResult(intent,bundle==null?IMPORT:EXPORT);}
        catch(android.content.ActivityNotFoundException e){pending=null;exporting=null;error(e);}
    }
    boolean receive(int request,Uri uri){
        if(request!=IMPORT&&request!=EXPORT)return false;
        Project p=pending;SkillBundle bundle=exporting;
        pending=null;exporting=null;
        if(uri!=null&&"content".equals(uri.getScheme())&&p!=null&&p==a.current()){
            if(request==IMPORT)read(p,()->a.getContentResolver().openInputStream(uri));
            else if(bundle!=null)work(()->{
                try(var out=a.getContentResolver().openOutputStream(uri,"wt")){bundle.write(Objects.requireNonNull(out));}
                saved();
            });
        }
        return true;
    }
    private interface Job {void run()throws IOException;}
    private interface Source {InputStream open()throws IOException;}
    private void work(Job job){
        new Thread(()->{
            try{job.run();}catch(Exception e){a.runOnUiThread(()->{if(!a.isDestroyed())error(e);});}
        },"Skill-IO").start();
    }
    private void saved(){a.runOnUiThread(()->{if(!a.isDestroyed())a.hint(t("已保存 Skill","Skill saved"));});}
    private void read(Project p,Source source){
        work(()->{
            SkillBundle bundle;
            try(var in=source.open()){bundle=SkillBundle.read(Objects.requireNonNull(in));}
            a.runOnUiThread(()->{
                if(!live(p))return;
                try{
                    boolean conflict=p.folders.contains(Project.SKILLS+bundle.id());
                    var old=SkillBundle.from(p,bundle.id());
                    var names=new TreeSet<>(old.files().keySet());names.addAll(bundle.files().keySet());
                    StringBuilder report=new StringBuilder(t("导入后停用。请检查全部内容。","Disabled after import. Review before use."));
                    for(String file:names){
                        if(report.length()>2500){report.append("\n…");break;}
                        report.append('\n').append(!old.files().containsKey(file)?"+ ":!bundle.files().containsKey(file)?"− ":
                            old.files().get(file).equals(bundle.files().get(file))?"= ":"Δ ").append(file);
                    }
                    var dialog=new AlertDialog.Builder(a).setTitle(bundle.id()).setMessage(report)
                        .setNegativeButton(android.R.string.cancel,null)
                        .setPositiveButton(conflict?t("替换整个 Skill","Replace entire skill"):t("导入","Import"),(d,i)->{
                            if(!live(p))return;
                            try{
                                Project next=bundle.merge(p,conflict);
                                apply(next,bundle.id());
                            }catch(IOException e){error(e);}
                        });
                    if(conflict)dialog.setNeutralButton(t("另存","Save as"),(d,i)->rename(p,bundle,false));
                    dialog.show();
                }catch(IOException e){error(e);}
            });
        });
    }
    private File libraryDir(){return new File(a.getNoBackupFilesDir(),"personal-skills");}
    private void save(SkillBundle bundle){
        File file=new File(libraryDir(),bundle.id()+".zip");
        Runnable write=()->work(()->{
            Path dir=Files.createDirectories(libraryDir().toPath());
            Path temp=Files.createTempFile(dir,"save-",".tmp");
            try{
                try(var out=Files.newOutputStream(temp)){bundle.write(out);}
                Files.move(temp,file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                saved();
            }finally{Files.deleteIfExists(temp);}
        });
        if(file.exists())confirm(t("替换个人库副本？","Replace personal copy?"),bundle.id(),write);
        else write.run();
    }
    private void library(){
        var files=libraryDir().listFiles((dir,s)->s.endsWith(".zip")&&Project.skillName(s.substring(0,s.length()-4)));
        if(files==null||files.length==0){a.hint(t("打开工程 Skill 可保存到个人库","Open a project skill to save a personal copy"));return;}
        Arrays.sort(files);
        Project p=a.current();
        var labels=new ArrayList<String>();for(File file:files)labels.add(file.getName());
        a.menu(t("个人技能库","Personal library"),labels,i->a.menu(labels.get(i),List.of(t("复制到工程","Copy to project"),t("删除","Delete")),op->{
            if(!live(p))return;
            if(op==0)read(p,()->new FileInputStream(files[i]));
            else confirm(t("删除个人库副本？","Delete personal copy?"),labels.get(i),()->{
                if(!files[i].delete())a.hint(t("删除失败","Delete failed"));
            });
        }));
    }
}
