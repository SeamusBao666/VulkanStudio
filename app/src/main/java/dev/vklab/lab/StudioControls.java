package dev.vklab.lab;

import android.app.AlertDialog;
import android.graphics.Rect;
import android.content.DialogInterface;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioActions.clip;

/** Main-thread bridge to Studio-owned widgets. Never searches system windows, dispatches
 * global input or accepts coordinates, resource ids or model-provided button captions. */
final class StudioControls {
    static final int NORMAL=0, RISK=1, LIBRARY=2;
    private final StudioActivity a;
    private final StudioUi ui;
    private final Map<AlertDialog,Integer> dialogs=new WeakHashMap<>();
    private final Map<AlertDialog,String> titles=new WeakHashMap<>();
    private final Set<PopupWindow> menus=Collections.newSetFromMap(new WeakHashMap<>());
    void menu(PopupWindow menu){menus.add(menu);}
    private final Map<View,Integer> exclusions=new WeakHashMap<>();
    private final Map<View,String> sensitive=new WeakHashMap<>();
    private final Set<View> saveButtons=Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<View> libraryLongPress=Collections.newSetFromMap(new WeakHashMap<>());
    void saveButton(View button){saveButtons.add(button);}
    void libraryLong(View row){libraryLongPress.add(row);}
    private Object clickOwner;
    void sensitive(View v,String reason){sensitive.put(v,reason);}
    boolean clicking(){return clickOwner!=null;}
    Object clickOwner(){return clickOwner;}
    String webWarning(JSONObject c){
        String op=c.optString("action");
        if(!Set.of("ui_click","ui_long","ui_input").contains(op))return null;
        Target chosen=targets.get(c.optString("target"));
        if(chosen==null)return null; // perform rejects stale targets
        // Only fixed navigation controls. Recycled list rows, forms, save/run and
        // destructive commands retain their business review even with identical labels.
        View v=chosen.view();
        if(root==ui.root&&(v.getParent()==ui.tools||v==ui.activeTab||v==ui.consoleTab||
                v==ui.expand||v==ui.collapse||v==ui.exit))return null;
        return "已读取外部资料。允许 "+StudioActionSchema.label(op)+"「"+clip(chosen.label(),120)+"」？"+
            (op.equals("ui_input")?"\n"+c.optString("text"):"");
    }
    String warning(JSONObject c){
        Target target=targets.get(c.optString("target"));
        if(target==null)return null;
        View v=target.view();
        if(v==ui.vr||v==ui.fullVr)return "进入 VR 并执行工程的头显回调？";
        if(sensitive.containsKey(v))return sensitive.get(v);
        if(saveButtons.contains(v)&&a.getFileStreamPath(a.current().key()).exists())return a.getString(R.string.overwrite_save);
        return null;
    }
    private record Target(View view,String action,String label,int position,boolean checked,String draft){}
    private final Map<String,Target> targets=new LinkedHashMap<>();
    private Project snapshot,origin;
    private View root;
    private Object owner;
    private String generation;
    private final Map<AlertDialog,Project> dialogProjects=new WeakHashMap<>();
    private final Map<View,Object> form=new IdentityHashMap<>();
    private String tab,input;
    private int fps;
    private boolean saved;
    private String rejected;
    void reject(String reason){rejected=reason;}
    boolean owns(JSONObject c,Object caller){
        return caller.equals(owner)&&targets.containsKey(c.optString("target"));
    }

    StudioControls(StudioActivity a,StudioUi ui){this.a=a;this.ui=ui;}
    static AlertDialog.Builder dialog(StudioActivity a,int flags){
        return new AlertDialog.Builder(a){
            String title="";
            final Map<Integer,DialogInterface.OnClickListener> buttons=new HashMap<>();
            @Override public AlertDialog.Builder setPositiveButton(CharSequence text,DialogInterface.OnClickListener action){
                if(action!=null)buttons.put(AlertDialog.BUTTON_POSITIVE,action);
                return super.setPositiveButton(text,action);
            }
            @Override public AlertDialog.Builder setNeutralButton(CharSequence text,DialogInterface.OnClickListener action){
                if(action!=null)buttons.put(AlertDialog.BUTTON_NEUTRAL,action);
                return super.setNeutralButton(text,action);
            }
            @Override public AlertDialog.Builder setNegativeButton(CharSequence text,DialogInterface.OnClickListener action){
                if(action!=null)buttons.put(AlertDialog.BUTTON_NEGATIVE,action);
                return super.setNegativeButton(text,action);
            }
            @Override public AlertDialog.Builder setTitle(CharSequence value){
                title=value==null?"":clip(value.toString(),140);
                return super.setTitle(value);
            }
            @Override public AlertDialog create(){
                var dialog=super.create();
                a.controls.register(dialog,flags);
                // AlertController normally posts button messages. Complete the callback in
                // the same main-thread turn as the grant check and change accounting.
                if(!buttons.isEmpty())dialog.setOnShowListener(ignored->buttons.forEach((id,listener)->
                    dialog.getButton(id).setOnClickListener(v->{
                        if(!dialog.isShowing()||!a.foreground())return;
                        listener.onClick(dialog,id);
                        dialog.dismiss();
                    })));
                a.controls.titles.put(dialog,title);
                return dialog;
            }
        };
    }
    void register(AlertDialog dialog,int flags){dialogs.put(dialog,flags);dialogProjects.put(dialog,a.current());}
    void protect(View view){exclusions.put(view,NORMAL);}
    void library(View view){exclusions.putIfAbsent(view,LIBRARY);}
    void clear(){targets.clear();form.clear();tab=input=licensePage=null;origin=snapshot=null;root=null;owner=null;}

    private record Surface(View view,int flags,String title){}
    View focusedWindow(){
        Surface current=surface(true);
        return current==null?null:current.view();
    }
    // When one dialog replaces another Android may temporarily report no focused window.
    // Only defer enumeration. The normal grant and protected-window checks still apply.
    void afterWindowChange(Runnable list){
        long end=android.os.SystemClock.uptimeMillis()+800;
        var main=new android.os.Handler(android.os.Looper.getMainLooper());
        new Runnable(){
            public void run(){
                if(a.foreground()&&focusedWindow()==null&&android.os.SystemClock.uptimeMillis()<end)
                    main.postDelayed(this,32);
                else list.run();
            }
        }.run();
    }
    private Surface surface(boolean library){
        if(!a.foreground()||a.isFinishing()||a.isDestroyed()||a.gitVisible()||ui.commandsVisible()&&!ui.taskTerminal())return null;
        for(PopupWindow menu:menus){
            View content=menu.getContentView();
            if(menu.isShowing()&&content!=null&&content.hasWindowFocus())return new Surface(content,NORMAL,"菜单");
        }
        for(var entry:dialogs.entrySet()){
            AlertDialog dialog=entry.getKey();
            if(!dialog.isShowing())continue;
            var decor=dialog.getWindow().peekDecorView();
            if(decor!=null&&decor.hasWindowFocus()){
                if(dialogProjects.get(dialog)!=a.current()||!library&&(entry.getValue()&LIBRARY)!=0)return null;
                return new Surface(decor,entry.getValue(),titles.getOrDefault(dialog,""));
            }
        }
        // Unknown dialogs include connection, login, permission and operator consent.
        return a.hasWindowFocus()&&ui.root.hasWindowFocus()?new Surface(ui.root,NORMAL,ui.currentPage().name()):null;
    }
    private boolean blocked(View v,boolean library){
        if(v==ui.activeTab&&Project.document(a.activePath()))return true;
        if(v==ui.undo||v==ui.redo||v==ui.indicator||v==ui.editor||v==ui.console)return true;
        if(exclusions.containsKey(v)&&(!library||exclusions.get(v)!=LIBRARY))return true;
        if(v instanceof TextView field){
            if(field.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod)return true;
            int type=field.getInputType();
            int variation=type&android.text.InputType.TYPE_MASK_VARIATION;
            return switch(type&android.text.InputType.TYPE_MASK_CLASS){
                case android.text.InputType.TYPE_CLASS_TEXT -> variation==android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    ||variation==android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    ||variation==android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
                case android.text.InputType.TYPE_CLASS_NUMBER -> variation==android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD;
                default -> false;
            };
        }
        return false;
    }
    // A list row can be recycled or moved below a private container after enumeration.
    private boolean exposed(View v,View surface,boolean library){
        for(View node=v;node!=null;node=node.getParent() instanceof View parent?parent:null){
            if(blocked(node,library))return false;
            if(node==surface)return true;
        }
        return false;
    }
    private String label(View v,boolean library){
        CharSequence text=v.getContentDescription();
        if(text==null||text.length()==0)text=v.getTooltipText();
        if(text==null||text.length()==0){
            if(v instanceof EditText edit)text=edit.getHint();
            else if(v instanceof TextView t)text=t.getText();
            else if(v instanceof ViewGroup group){
                for(int i=0;i<group.getChildCount();i++){
                    View child=group.getChildAt(i);
                    if(child instanceof EditText||!child.isShown()||blocked(child,library))continue;
                    String name=label(child,library);
                    if(!name.isEmpty())return name;
                }
            }
        }
        return text==null?"":clip(text.toString().strip(),100);
    }
    private static boolean shown(View v){
        return v.isAttachedToWindow()&&v.isShown()&&v.isEnabled()&&v.getAlpha()>0&&v.getGlobalVisibleRect(new Rect());
    }
    private static int position(View v){
        return v.getParent() instanceof AbsListView list&&list.getOnItemClickListener()!=null?
            list.getPositionForView(v):-1;
    }
    private static boolean checked(View v){return v instanceof Checkable c&&c.isChecked();}
    private void add(View v,String op,String name){
        if(skip>0){skip--;return;}
        if(targets.size()>=80){remaining++;return;}
        targets.put(generation+"-"+targets.size(),new Target(v,op,name,position(v),checked(v),v instanceof EditText edit?edit.getText().toString():null));
    }
    private int skip,remaining;
    private String licensePage;
    private void collect(View v,boolean library){
        if(!shown(v)||blocked(v,library))return;
        // Only the signed APK reader's bounded page. Never read arbitrary dialog text or search input.
        if(v instanceof CodexLicenses.Page page){licensePage=page.getText().toString();return;}
        if(v instanceof EditText edit){
            form.put(v,edit.getText().toString());
            add(v,"ui_input",label(v,library));
            return;
        }
        if(v.canScrollVertically(-1)||v.canScrollVertically(1)||v.canScrollHorizontally(1)||v.canScrollHorizontally(-1))
            if(v instanceof ScrollView||v instanceof HorizontalScrollView||v instanceof AbsListView)add(v,"ui_scroll","滚动");
        if(v instanceof Checkable)form.put(v,checked(v));
        boolean click=v.hasOnClickListeners()||position(v)>=0||v instanceof CompoundButton;
        if(click||v.hasOnLongClickListeners()){
            String name=label(v,library);
            if(!name.isEmpty()){
                if(click)add(v,"ui_click",name);
                if(v.hasOnLongClickListeners()&&(library||!libraryLongPress.contains(v)))add(v,"ui_long",name);
            }
        }
        if(v instanceof ViewGroup group)
            for(int i=0;i<group.getChildCount();i++)collect(group.getChildAt(i),library);
    }
    String describe(JSONObject command){
        Target target=targets.get(command.optString("target"));
        return target==null?"已失效的控件":target.label();
    }
    JSONObject perform(JSONObject command,Object caller,boolean library)throws IOException{
        if(caller==null||clicking())throw stale();
        String op=command.optString("action");
        Surface screen=surface(library);
        boolean available=screen!=null&&(a.approvalMode()!=Approval.MANUAL||(screen.flags()&RISK)==0);
        if(op.equals("ui_list")){
            clear();
            if(!available)
                return obj("userRequired",true,"controls",new JSONArray());
            owner=caller;root=screen.view();origin=a.current();snapshot=origin.copy();generation=UUID.randomUUID().toString();
            tab=a.activePath();input=a.standardInput();fps=a.ratePreference();
            saved=a.getFileStreamPath(origin.key()).exists();
            skip=command.optInt("offset");remaining=0;
            collect(root,library);
            var items=new JSONArray();
            targets.forEach((id,t)->items.put(obj("target",id,"action",t.action(),"label",t.label(),
                "checked",t.view() instanceof Checkable?t.checked():null)));
            int offset=command.optInt("offset");
            return obj("dialog",root!=ui.root,"title",screen.title(),"risk",(screen.flags()&RISK)!=0,"controls",items,
                "licensePage",licensePage,
                "offset",offset,"remaining",remaining,"next",remaining==0?null:offset+items.length());
        }
        Target item=targets.get(command.optString("target"));
        boolean valid=caller.equals(owner)&&item!=null&&item.action().equals(op)&&available&&screen.view()==root
            &&exposed(item.view(),root,library)&&(!op.equals("ui_long")||library||!libraryLongPress.contains(item.view()))
            &&a.current()==origin&&a.unchanged(snapshot)&&tab.equals(a.activePath())
            &&input.equals(a.standardInput())&&fps==a.ratePreference()&&saved==a.getFileStreamPath(origin.key()).exists()
            &&form.entrySet().stream().allMatch(e->exposed(e.getKey(),root,library)&&e.getValue().equals(e.getKey() instanceof EditText edit?
                    edit.getText().toString():checked(e.getKey())));
        clear();
        if(!valid)throw stale();
        View v=item.view();
        if(!shown(v)||!v.hasWindowFocus()||v.getRootView()!=screen.view().getRootView()
            ||position(v)!=item.position()||checked(v)!=item.checked()||(!op.equals("ui_scroll")&&!label(v,library).equals(item.label())))throw stale();
        // Listeners and text watchers must see the same origin for every kind of synthetic input.
        rejected=null;clickOwner=caller;
        try{dispatch(op,item,command,v);}
        finally{clickOwner=null;}
        if(rejected!=null)throw new IOException(rejected);
        return obj("performed",op,"label",item.label(),"dispatched",true,"next","ui_list",
            "checked",v instanceof Checkable?checked(v):null,
            "inputApplied",v instanceof EditText field?command.optString("text").contentEquals(field.getText()):null);
    }
    private void dispatch(String op,Target item,JSONObject command,View v)throws IOException{
        switch(op){
            case "ui_click" -> {
                if(item.position()>=0){
                    AbsListView list=(AbsListView)v.getParent();
                    if(!list.getAdapter().isEnabled(item.position())||
                        !list.performItemClick(v,item.position(),list.getItemIdAtPosition(item.position())))throw stale();
                }else{
                    // CompoundButton toggles before View.performClick(), which may return
                    // false when there is no separate OnClickListener.
                    if(!v.performClick()&&!(v instanceof CompoundButton))throw stale();
                }
            }
            case "ui_long" -> {if(!v.performLongClick())throw stale();}
            case "ui_input" -> {
                String value=command.optString("text");
                StudioActionSchema.checkLength(op,"text",value);
                var edit=(EditText)v;
                if(!item.draft().contentEquals(edit.getText()))throw stale();
                edit.setText(value);edit.setSelection(edit.length());
            }
            case "ui_scroll" -> {
                int direction=command.optInt("value");
                if(direction!=1&&direction!=-1)throw new IOException("滚动方向为 1 或 -1");
                int distance=direction*v.getHeight()*3/4;
                if(v instanceof AbsListView list)list.scrollListBy(distance);
                else if(v instanceof HorizontalScrollView)v.scrollBy(direction*v.getWidth()*3/4,0);
                else v.scrollBy(0,distance);
            }
            default -> throw stale();
        }
    }
    private static IOException stale(){return new IOException("界面或授权已变化，请重新 ui_list");}
}
