package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputFilter;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.IOException;
import java.util.List;
import dev.vklab.lab.ModelProvider.Model;
import dev.vklab.lab.ModelProvider.Selection;

import static dev.vklab.lab.StudioUi.*;

/** The AI tab launches a foreground task. File exchange and recovery of old replies stay manual. */
final class CodexPanel {
    private static final String USAGE="https://chatgpt.com/settings/usage";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final StudioActivity a;
    private final StudioUi ui;
    private final ChatGptAuth auth;
    private final AcpPanel acp;
    private AiHistory history;
    private TextView historyButton,newButton;
    private String replyScope="",replyRevision="";
    private boolean historyBusy;
    private AlertDialog popup;
    private final Assistant assistant;
    private LinearLayout panel,head,dock,entry,activity;
    private TextView status;
    private LinearLayout routes;
    private TextView builtinTab,speaker;
    final ReplySpeech speech;
    private boolean awaitingReply;
    private ScrollView access;
    private boolean showingMcp,showingFunctions;
    private boolean accessOpen(){return showingMcp||showingFunctions;}
    private ChatFeed feed;
    private String feedbackOwner="";
    private boolean feedbackCurrent(){
        return !LocalProfile.active()&&!external&&feed!=null&&!signingIn&&feedbackOwner.equals(accountId())&&
            (ApiVendor.selected!=null?!lockedKey(ApiVendor.selected):displayedSession==auth.sessionRevision()&&!auth.locked());
    }
    Object feedbackMessage(){return feedbackCurrent()?feed.feedbackMessage():null;}
    String feedbackText(){return feedbackCurrent()?feed.feedbackText():"";}
    String feedbackCode(){return feedbackCurrent()?feed.feedbackCode:"";}
    private TextView reconnect,modePicker,approval,externalTab,exchangeTab,policy,quickCopy,voice,attach,attachmentSummary;
    private final AiMenus menus;
    private AiMenus.Provider builtin;
    private final java.util.Map<Boolean,List<Model>> chatCatalog=new java.util.HashMap<>();
    private String planInitial="";
    private boolean automaticModel=true;
    private final java.util.Set<String> explicitModels=new java.util.HashSet<>();
    // Main-thread only, one pending directory per authenticated login. Switching tabs
    // detaches the picker. It does not cancel that login's only automatic GET.
    private final java.util.Map<String,ModelProvider> directoryRequests=new java.util.HashMap<>();
    private ModelProvider listingAccount;
    private ModelScope waitingPicker;
    private String queried="";
    private boolean directoryFailed;
    private String taskModel="";
    private final java.util.Map<String,Selection> modelsByAccount=new java.util.HashMap<>();
    private final java.util.Map<String,String> titlesByAccount=new java.util.HashMap<>();
    private final java.util.Map<String,String> promptsByAccount=new java.util.HashMap<>();
    private long displayedSession;
    private void rememberModel(String key){
        modelsByAccount.put(key,selection);
        titlesByAccount.put(key,modelTitle);
        if(automaticModel)explicitModels.remove(key);else explicitModels.add(key);
    }
    private String accountId(){
        if(LocalProfile.active())return "LOCAL/"+LocalModel.SHA;
        var vendor=ApiVendor.selected;
        return vendor==null?"ChatGPT/"+auth.sessionRevision():vendor.name()+vendor.profile();
    }
    private boolean configured(){
        if(LocalProfile.active())return LocalModel.ready(a);
        return ApiVendor.selected==null?auth.planGranted()&&auth.signedIn():ApiVendor.selected.ready();
    }
    private boolean usingPlan(){
        return !LocalProfile.active()&&send!=null&&!external&&!signingIn&&ApiVendor.selected==null&&auth.planSession()==displayedSession;
    }
    boolean planBackground(){
        return !LocalProfile.active()&&ApiVendor.selected==null&&displayedSession==auth.planSession()
            &&Boolean.TRUE.equals(auth.backgroundChoice());
    }
    private boolean canRevokeBackground(){
        return usingPlan()&&planBackground()&&(a.operator.chatting()||AiRequestService.request()!=null);
    }
    private boolean needsProvider(){return !LocalProfile.active()&&ApiVendor.selected==null&&!BuildConfig.CHATGPT_PLAN;}
    private String settingsLabel(){
        return needsProvider()?a.getString(R.string.ui_choose_built_in_ai):builtin.name()+a.getString(R.string.ui_settings);
    }
    private boolean localSafe(){
        return LocalProfile.active()&&a.foreground()&&!a.controls.clicking()&&!busy()&&!a.operator.active()
            &&!assistant.connected()&&!assistant.preparing()&&panel!=null;
    }
    private long picking=-1;
    private AlertDialog transferDialog;
    private void localSettings(){
        if(!localSafe())return;
        a.hideKeyboard();
        if(LocalModel.transferring()){showTransfer();return;}
        if(LocalModel.busy()){a.hint(a.getString(R.string.local_busy));return;}
        boolean ready=LocalModel.ready(a),partial=LocalModel.hasFile(a);
        var labels=new java.util.ArrayList<String>();
        var actions=new java.util.ArrayList<Runnable>();
        if(ready){
            labels.add(a.getString(R.string.local_window)+" · "+LocalModel.window(a)+" → "+(LocalModel.window(a)==4096?8192:4096));
            actions.add(()->{LocalModel.toggle(a);clearAccountAccess();controls();});
            labels.add(a.getString(R.string.local_history)+(history.enabled()?"  ✓":""));
            actions.add(()->{
                history.enabled(!history.enabled());
                if(history.enabled()&&feed!=null&&feed.empty())loadHistory();
                if(send!=null)attachmentsChanged();
                localSettings();
            });
        }else if(LocalModel.file(a).isFile()){
            labels.add(a.getString(R.string.local_verify));
            actions.add(()->localAction(done->LocalModel.verify(a.getApplicationContext(),done)));
        }else{
            if(!BuildConfig.LOCAL_OFFLINE_TEST){
                labels.add(a.getString(R.string.local_download));
                actions.add(()->localConfirm(R.string.local_download_notice,R.string.local_download_start,
                    ()->localAction(done->LocalModel.download(a.getApplicationContext(),done))));
            }
            labels.add(a.getString(R.string.local_import));
            actions.add(()->localConfirm(R.string.local_import_note,R.string.local_import_start,this::pickLocal));
            if(BuildConfig.LOCAL_LAB){
                labels.add("导入已传入文件");
                actions.add(()->localImport(null,false));
            }
        }
        if(partial){
            labels.add(a.getString(R.string.local_delete_model));
            actions.add(()->localConfirm(R.string.local_delete_info,R.string.local_delete,()->localImport(null,true)));
        }
        labels.add(a.getString(R.string.local_licenses));
        actions.add(this::localLicenses);
        long profile=LocalProfile.epoch();
        popup=StudioUi.safeDialog(new AlertDialog.Builder(a)
            .setTitle("Qwen3.5-4B · Q4_K_M\n"+a.getString(R.string.local_model_sub))
            .setItems(labels.toArray(new String[0]),(d,index)->{
                if(!localSafe()||LocalModel.busy()||profile!=LocalProfile.epoch())return;
                actions.get(index).run();
            }).setNegativeButton(R.string.ui_close,null),false);
        popup.show();
        popup.getListView().setFilterTouchesWhenObscured(true);
    }
    private void localLicenses(){
        try(var input=a.getAssets().open("LocalLlama-NOTICES.txt")){
            var text=new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            popup=StudioUi.safeDialog(new AlertDialog.Builder(a).setTitle(R.string.local_licenses)
                .setMessage(text).setPositiveButton(R.string.ui_close,null),false);
            popup.show();
        }catch(java.io.IOException missing){a.hint(a.getString(R.string.codex_notices_error));}
    }
    private void localConfirm(int message,int positive,Runnable action){
        long profile=LocalProfile.epoch();
        popup=StudioUi.safeDialog(new AlertDialog.Builder(a).setTitle("Qwen3.5-4B · Q4_K_M")
            .setMessage(message).setNegativeButton(R.string.ui_cancel,null)
            .setPositiveButton(positive,(d,i)->{
                if(localSafe()&&!LocalModel.busy()&&profile==LocalProfile.epoch())action.run();
            }),false);
        popup.show();
        popup.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
    private void pickLocal(){
        picking=LocalProfile.epoch();
        try{
            a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),LocalModel.PICK);
        }catch(android.content.ActivityNotFoundException unavailable){
            picking=-1;a.hint(a.getString(R.string.local_import_error));
        }
    }
    void localPicked(Uri uri){
        long request=picking;picking=-1;
        if(uri!=null&&request==LocalProfile.epoch()&&localSafe())localImport(uri,false);
    }
    private void localImport(Uri uri,boolean remove){
        localAction(done->LocalModel.install(a.getApplicationContext(),uri,remove,done));
    }
    private void localAction(java.util.function.Consumer<java.util.function.Consumer<String>> start){
        if(!localSafe()||LocalModel.busy())return;
        clearAccountAccess();
        var owner=new java.lang.ref.WeakReference<>(this);
        var handler=main;
        start.accept(status->handler.post(()->{
            var panel=owner.get();
            if(panel!=null)panel.localDone(status);
        }));
        controls();
        if(LocalModel.transferring())showTransfer();
    }
    private void localDone(String status){
        if(transferDialog!=null){transferDialog.dismiss();transferDialog=null;}
        if(a.isDestroyed()||panel==null||!LocalProfile.active())return;
        if(a.foreground())a.hint(status);
        controls();
        if(LocalModel.ready(a)){AiRequestService.restore(a);refreshRequest();}
    }
    private void showTransfer(){
        if(transferDialog!=null&&transferDialog.isShowing())return;
        var dialog=StudioUi.safeDialog(new AlertDialog.Builder(a)
            .setTitle("Qwen3.5-4B · Q4_K_M").setMessage(LocalModel.progress())
            .setNegativeButton(R.string.ui_cancel,null).setPositiveButton(R.string.local_dismiss,null),false);
        popup=transferDialog=dialog;
        dialog.show();
        var cancel=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        cancel.setFilterTouchesWhenObscured(true);
        cancel.setOnClickListener(v->{
            if(localSafe()&&dialog==transferDialog&&LocalModel.cancel())cancel.setEnabled(false);
        });
        main.post(new Runnable(){
            @Override public void run(){
                if(a.isDestroyed()||!dialog.isShowing()||dialog!=transferDialog)return;
                if(!LocalModel.busy()){dialog.dismiss();controls();return;}
                dialog.setMessage(LocalModel.progress());
                cancel.setEnabled(LocalModel.transferring());
                main.postDelayed(this,300);
            }
        });
    }
    private void providers(){
        if(acp.selected){acp.show();return;}
        if(a.controls.clicking()||!a.foreground()||busy()||assistant.preparing()||a.operator.chatting())return;
        if(external||accessOpen())mode(false,previewOnly);
        a.hideKeyboard();
        if(LocalModel.transferring()){localSettings();return;}
        menus.providers(builtinTab,auth,this::selectProvider,
            !BuildConfig.CHATGPT_PLAN&&auth.signedIn()?this::clearPreviousLogin:null,()->selectProvider(null,true));
    }
    private void bind(ApiVendor vendor){
        maskApiKey();
        if(feed!=null)feed.clearFeedback();
        detachDirectory();
        ApiVendor.selected=vendor;
        if(vendor==null){
            long session=auth.sessionRevision();
            if(displayedSession!=session)clearPlanCatalog();
            displayedSession=session;
        }
        history=new AiHistory(a,vendor);
        var plan=auth; // An in-flight Chat keeps the application auth handle, not this Activity.
        if(LocalProfile.active()){
            var context=a.getApplicationContext();
            builtin=new AiMenus.Provider(a.getString(R.string.local_model_title),observer->new LocalLlama(context,observer),this::localSettings);
            selection=new Selection(LocalModel.ID,"");
            modelTitle="Qwen3.5-4B";
            return;
        }
        builtin=vendor==null?new AiMenus.Provider("ChatGPT",observer->new ChatGptProvider(plan,observer),this::gptSettings):
            new AiMenus.Provider(vendor==ApiVendor.OPENAI?"OpenAI API":vendor.title,observer->new ApiProvider(vendor,observer),this::apiSettings);
    }
    private void selectProvider(ApiVendor vendor){selectProvider(vendor,false);}
    private void selectProvider(ApiVendor vendor,boolean local){
        if(local?(!BuildConfig.LOCAL_4B||vendor!=null):(vendor==null&&!BuildConfig.CHATGPT_PLAN))return;
        if(LocalModel.transferring())return;
        if(a.controls.clicking()||!a.foreground()||busy()||a.operator.active()||AiRequestService.available())return;
        resetChangedSession();
        if(vendor==ApiVendor.selected&&local==LocalProfile.active()){mode(false,previewOnly);return;}
        if(draft!=null){
            popup=new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_leave_this_preview))
                .setMessage(a.getString(R.string.ui_switching_closes_the_unapplied_preview_attachments))
                .setNegativeButton(a.getString(R.string.ui_cancel),null).setPositiveButton(a.getString(R.string.ui_switch),(d,i)->{
                    if(a.foreground()){draft=null;selectProvider(vendor,local);}
                }).show();return;
        }
        rememberModel(accountId());
        var draftText=send==null?"":input.getText().toString();
        boolean first=needsProvider();
        if(send!=null&&!first)promptsByAccount.put(accountId(),draftText);
        LocalProfile.select(a,local);
        bind(vendor);resetAccount(promptsByAccount.getOrDefault(accountId(),first?draftText:""),false);
        initialDirectory();
    }
    private void clearAccountAccess(){
        automaticScope=null;
        a.operator.browser.pages.forgetContinuation();
        a.skills.clear();
        if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
    }
    private void resetAccount(String text,boolean firstSetup){
        clearAccountAccess();
        a.operator.forgetPreview();
        String key=accountId();
        selection=LocalProfile.active()?new Selection(LocalModel.ID,""):modelsByAccount.getOrDefault(key,Selection.AUTO);
        modelTitle=LocalProfile.active()?LocalModel.ID:titlesByAccount.getOrDefault(key,"");
        automaticModel=!explicitModels.contains(key);
        lastModel=lastSummary=replyScope=replyRevision="";draft=null;
        showWelcome=false;external=false;leaveAccess();
        compose(false,false);input.setText(text);input.setSelection(input.length());
        AiRequestService.restore(a);refreshRequest();
    }
    private final ApiKeyStorage apiKeys;
    private boolean lockedKey(ApiVendor vendor){
        return vendor!=null&&!vendor.ready()&&ApiKeyStorage.saved(a,vendor);
    }
    private void unlockKey(ApiVendor vendor){
        if(a.controls.clicking()||!a.foreground()||busy()||vendor!=ApiVendor.selected||!lockedKey(vendor))return;
        if(!readyForRequest(a.getString(R.string.api_unlock,vendor.title),()->unlockKey(vendor)))return;
        String prompt=input==null?"":input.getText().toString();
        apiKeys.update(vendor,null,true,()->a.foreground()&&!a.isDestroyed()&&!a.controls.clicking()&&
                ApiVendor.selected==vendor&&!a.operator.active()&&!assistant.connected()&&!a.deviceActive()&&!AiRequestService.busy(),error->{
            if(error!=null){a.hint(error);return;}
            rebindKey(vendor,"",prompt);
            message(a.getString(R.string.ui_unlocked),MINT);
        });
    }
    private CheckBox keyVisibility;
    private void maskApiKey(){if(keyVisibility!=null)keyVisibility.setChecked(false);}
    private TextView officialLink(ApiVendor vendor,int label,String page){
        var link=ui.action(a.getString(label)+" ↗",LILAC,"",v->{
            if(a.controls.clicking()||!a.foreground()||a.operator.active()||assistant.connected()||
                    busy()||vendor!=ApiVendor.selected||!v.isShown()||!v.hasWindowFocus())return;
            maskApiKey();
            try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(page)).addCategory(Intent.CATEGORY_BROWSABLE));}
            catch(RuntimeException unavailable){a.hint(page);}
        });
        a.controls.protect(link);
        link.setFilterTouchesWhenObscured(true);
        link.setMinHeight(ui.dp(48));
        return link;
    }

    private void apiSettings(){
        var vendor=ApiVendor.selected;
        if(vendor==null||a.controls.clicking()||!a.foreground()||busy()||a.operator.active()||AiRequestService.available())return;
        if(!readyForRequest(a.getString(R.string.ui_set_api_key),this::apiSettings))return;
        if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
        var box=ui.box(true,0);ui.pad(box,22,8,22,6);
        boolean ready=vendor.ready(),locked=lockedKey(vendor),configured=ready||locked;
        long generation=vendor.generation();
        var info=ui.label(vendor.host+" · "+a.getString(locked?R.string.api_locked:ready?R.string.ui_signed_in:R.string.ui_not_configured),
            14,ready?MINT:MUTED,false);
        info.setSingleLine(false);info.setEllipsize(null);box.addView(info);
        var quota=ui.action(a.getString(BuildConfig.PLAY?R.string.ui_usage:R.string.api_local_usage)+"  ▾",MINT,"",v->{
            if(a.controls.clicking()||!a.foreground()||vendor!=ApiVendor.selected)return;
            manageUsage();
        });
        quota.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);quota.setFilterTouchesWhenObscured(true);

        // Never populate an editable buffer (or its IME) with a saved credential.
        EditText secret=new EditText(a){
            @Override public boolean onTextContextMenuItem(int id){
                return (id==android.R.id.paste||id==android.R.id.pasteAsPlainText)
                    &&super.onTextContextMenuItem(id);
            }
            @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(info);
                info.setText(null);info.setPassword(true);
            }
            @Override public void sendAccessibilityEventUnchecked(android.view.accessibility.AccessibilityEvent event){}
        };
        secret.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        secret.setFilterTouchesWhenObscured(true);a.controls.protect(secret);
        secret.setHint("API Key");secret.setSingleLine();
        secret.setContentDescription(vendor.title+" API Key");
        secret.setSaveEnabled(false);secret.setLongClickable(true);
        secret.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        secret.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        secret.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        secret.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        secret.setFilters(new InputFilter[]{new InputFilter.LengthFilter(513)});
        var field=new FrameLayout(a);
        field.addView(secret,new FrameLayout.LayoutParams(-1,ui.dp(56)));
        box.addView(field,ui.params(-1,ui.wrap));
        if(configured){
            secret.setKeyListener(null);secret.setFocusable(false);secret.setClickable(false);
            secret.setLongClickable(false);secret.setCursorVisible(false);
            secret.setText("••••••••••••");
            secret.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        }
        var visibilityRow=ui.box(false,0);
        box.addView(visibilityRow,ui.params(-1,48));
        var show=new CheckBox(a);show.setText(R.string.api_show_key);
        show.setFilterTouchesWhenObscured(true);show.setSaveEnabled(false);
        a.controls.protect(show);visibilityRow.addView(show,ui.weight(true,1f));
        if(locked)visibilityRow.setVisibility(View.GONE);
        if(ready){
            var copy=ui.action(a.getString(R.string.api_copy_key),MINT,"",v->{
                if(!a.foreground()||a.controls.clicking()||!v.isShown()||!v.hasWindowFocus()||
                    a.operator.active()||a.deviceActive()||assistant.connected()||busy()||
                    vendor!=ApiVendor.selected||vendor.generation()!=generation||!vendor.ready())return;
                try{
                    var clip=android.content.ClipData.newPlainText("API Key",vendor.credential());
                    var meta=new android.os.PersistableBundle();
                    meta.putBoolean("android.content.extra.IS_SENSITIVE",true);
                    clip.getDescription().setExtras(meta);
                    a.getSystemService(android.content.ClipboardManager.class).setPrimaryClip(clip);
                    if(android.os.Build.VERSION.SDK_INT<33)a.hint(a.getString(R.string.api_copied));
                }catch(IOException|RuntimeException unavailable){a.hint(a.getString(R.string.api_copy_failed));}
            });
            a.controls.protect(copy);copy.setFilterTouchesWhenObscured(true);
            visibilityRow.addView(copy,ui.params(ui.wrap,-1));
        }
        // A read-only drawing has no selectable text, clipboard action or accessibility text.
        class KeyPreview extends View {
            private final android.text.TextPaint paint=new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private android.text.StaticLayout lines;
            KeyPreview(){
                super(a);
                paint.setTypeface(Typeface.MONOSPACE);paint.setTextSize(info.getTextSize());paint.setColor(INK);
                setTag(R.string.api_show_key);setVisibility(GONE);setSaveEnabled(false);
                setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
                setImportantForContentCapture(IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
            }
            private boolean allowed(){
                return show.isChecked()&&show.isShown()&&show.hasWindowFocus()&&a.foreground()&&!a.controls.clicking()
                    &&vendor==ApiVendor.selected&&vendor.generation()==generation&&!busy()&&!a.operator.active()
                    &&!assistant.connected()&&!a.deviceActive();
            }
            CharSequence value(){
                if(!allowed())return "";
                if(!configured)return secret.getText();
                try{return vendor.ready()?vendor.credential():"";}catch(IOException unavailable){return "";}
            }
            void refresh(){
                lines=null;
                setVisibility(show.isChecked()?VISIBLE:GONE);
                secret.setTextColor(show.isChecked()?android.graphics.Color.TRANSPARENT:INK);
                secret.setCursorVisible(!configured&&!show.isChecked());
                requestLayout();invalidate();
            }
            @Override protected void onMeasure(int width,int height){
                int w=MeasureSpec.getSize(width);
                CharSequence value=value();
                int widthPx=Math.max(1,w-getPaddingLeft()-getPaddingRight());
                lines=value.length()==0?null:android.text.StaticLayout.Builder.obtain(value,0,value.length(),paint,widthPx).build();
                setMeasuredDimension(w,lines==null?0:Math.max(ui.dp(56),lines.getHeight()+getPaddingTop()+getPaddingBottom()));
            }
            @Override protected void onDraw(android.graphics.Canvas canvas){
                if(lines==null||!allowed())return;
                canvas.save();canvas.translate(getPaddingLeft(),(getHeight()-lines.getHeight())/2f);
                lines.draw(canvas);canvas.restore();
            }
            @Override public void onWindowFocusChanged(boolean focused){
                super.onWindowFocusChanged(focused);
                if(!focused)show.setChecked(false);
            }
        }
        var preview=new KeyPreview();
        ui.pad(preview,5,8,5,8);
        a.controls.protect(preview);field.addView(preview,new FrameLayout.LayoutParams(-1,ui.wrap));
        if(ready&&!BuildConfig.PLAY){
            var links=ui.box(false,0);
            links.addView(officialLink(vendor,R.string.api_manage_key,vendor.keyPage()),ui.weight(true,1));
            links.addView(officialLink(vendor,R.string.api_check_usage,vendor.usagePage()),ui.weight(true,1));
            box.addView(links,ui.params(-1,48));
        }else if(!configured||!BuildConfig.PLAY){
            box.addView(officialLink(vendor,R.string.api_get_key,vendor.keyPage()),ui.params(-1,48));
        }
        box.addView(quota,ui.params(-1,44));
        if(ready){
            var remember=new CheckBox(a);
            remember.setText(R.string.ui_remember_chats);remember.setChecked(history.enabled());
            remember.setFilterTouchesWhenObscured(true);a.controls.protect(remember);
            remember.setOnClickListener(v->{
                if(a.controls.clicking()||!a.foreground()||vendor!=ApiVendor.selected||generation!=vendor.generation())return;
                history.enabled(remember.isChecked());
                if(remember.isChecked()&&feed!=null&&feed.empty())loadHistory();
                if(send!=null)attachmentsChanged();
            });
            box.addView(remember,ui.params(-1,48));
        }
        String pricing=vendor==ApiVendor.GLM?a.getString(R.string.ui_glm_key_notice,vendor.ids.get(1)):
            a.getString(R.string.ui_api_pricing);
        var notice=ui.label(pricing+a.getString(R.string.ui_personal_key_notice)+
            (vendor==ApiVendor.OPENAI?a.getString(R.string.ui_nopenai_api_usage_is_billed_separately):"")+
            a.getString(R.string.ui_history_encryption_notice),13,MUTED,false);
        notice.setSingleLine(false);notice.setEllipsize(null);box.addView(notice);
        var scrollBox=new ScrollView(a);scrollBox.addView(box);
        var builder=new AlertDialog.Builder(a).setTitle(builtin.name()+a.getString(R.string.ui_settings)).setView(scrollBox)
            .setNegativeButton(ready?R.string.ui_close:R.string.ui_cancel,null);
        if(!ready)builder.setPositiveButton(locked?R.string.ui_unlock:R.string.api_login,null);
        if(configured)builder.setNeutralButton(R.string.ui_remove_key,null);
        var dialog=StudioUi.safeDialog(builder,false);popup=dialog;
        show.setOnCheckedChangeListener((button,visible)->{
            if(visible&&!preview.allowed())show.setChecked(false);
            if(show.isChecked()&&(configured||secret.length()>0))StudioUi.capturePrivate(dialog,true);
            preview.refresh();
            if(!show.isChecked()&&(configured||secret.length()==0))StudioUi.capturePrivate(dialog,false);
        });
        // Android may show the last character of a password briefly. Shield before the
        // first edit and until this editable draft is empty. Saved keys use fixed dots.
        if(!configured){
            StudioUi.privateWhileEditing(dialog,secret);
            secret.addTextChangedListener(new android.text.TextWatcher(){
                public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                public void onTextChanged(CharSequence s,int start,int before,int count){}
                public void afterTextChanged(android.text.Editable value){if(show.isChecked())preview.refresh();}
            });
        }
        if(vendor==ApiVendor.OPENAI&&BuildConfig.CHATGPT_PLAN){
            var chat=ui.action(a.getString(R.string.ai_use_chatgpt),LILAC,"",v->{
                if(!a.foreground()||vendor!=ApiVendor.selected)return;
                if(!configured&&secret.length()!=0){secret.setError(a.getString(R.string.ui_save_or_clear_the_entered_key));return;}
                dialog.dismiss();selectProvider(null);
            });
            chat.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);chat.setTextSize(15);
            box.addView(chat,ui.params(-1,48));
        }
        maskApiKey();keyVisibility=show;
        dialog.setOnDismissListener(ignored->{
            show.setChecked(false);
            if(keyVisibility==show)keyVisibility=null;
            secret.getText().clear();
        });
        dialog.setOnShowListener(ignored->{
            for(int id:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL}){
                var button=dialog.getButton(id);if(button==null||button.getVisibility()!=View.VISIBLE)continue;
                a.controls.protect(button);
                button.setFilterTouchesWhenObscured(true);
                button.setOnClickListener(v->{
                    if(a.controls.clicking()||!a.foreground()||a.deviceActive()||busy()||a.operator.active()||assistant.connected()
                            ||AiRequestService.available()||vendor!=ApiVendor.selected||vendor.generation()!=generation||!dialog.isShowing())return;
                    show.setChecked(false);
                    boolean remove=id==AlertDialog.BUTTON_NEUTRAL;
                    if(locked&&!remove){dialog.dismiss();unlockKey(vendor);return;}
                    if(remove!=configured)return;
                    String value=remove?null:secret.getText().toString().strip();
                    if(!remove&&!value.matches("[!-~]{12,512}")){secret.setError(a.getString(R.string.api_invalid));return;}
                    String before=vendor.profile();
                    apiKeys.update(vendor,value,!remove,()->!a.controls.clicking()&&a.foreground()&&
                            !a.deviceActive()&&!a.operator.active()&&!assistant.connected()&&!AiRequestService.available()&&
                            vendor==ApiVendor.selected&&generation==vendor.generation()&&dialog.isShowing()&&!a.isDestroyed(),error->{
                        if(error!=null){if(configured)a.hint(error);else secret.setError(error);return;}
                        dialog.dismiss();
                        keyChanged(vendor,before);
                    });
                });
            }
        });
        dialog.show();
    }
    private void keyChanged(ApiVendor vendor,String before){
        boolean login=vendor.ready();
        rebindKey(vendor,before,login&&send!=null?input.getText().toString():"");
        message(a.getString(login?R.string.api_saved:R.string.ui_key_removed_from_memory),MUTED);
    }
    private void rebindKey(ApiVendor vendor,String before,String prompt){
        String oldId=vendor.name()+before;
        promptsByAccount.remove(oldId);
        if(ApiVendor.selected!=vendor)return;
        cancelDirectory();
        history=new AiHistory(a,vendor);
        if(!before.isEmpty()){
            rememberModel(oldId);
        }else{
            modelsByAccount.remove(oldId);
            titlesByAccount.remove(oldId);
            explicitModels.remove(oldId);
        }
        resetAccount(prompt,vendor.ready());
        initialDirectory();
    }
    // Preserve live choices across configuration changes. Never restore grants from disk or an Intent.
    record Choices(Approval approval,Selection model,String title,boolean preview,boolean automatic){
        Choices(Approval approval,Selection model,String title,boolean preview){
            this(approval,model,title,preview,model.slug().isEmpty());
        }
    }
    Choices choices(){return new Choices(policyMode,selection,modelTitle,previewOnly,automaticModel);}
    void restoreChoices(Choices choices){
        policyMode=choices.approval();
        selection=choices.model();
        automaticModel=choices.automatic();
        modelTitle=choices.title();
        previewOnly=choices.preview();
    }
    private Approval policyMode;
    private Object workspace=new Object();
    private Approval.Scope automaticScope;
    void workspaceChanging(){
        if(feed!=null)feed.clearFeedback();
        if(screenshot!=null)screenshot.clear();
        workspace=new Object();
        automaticScope=null;
    }
    Approval.Scope sendScope(){
        var vendor=ApiVendor.selected;
        long session=LocalProfile.active()?LocalProfile.epoch():vendor==null?auth.planSession():0;
        if(session<0||vendor!=null&&!vendor.ready())return null;
        return new Approval.Scope(workspace,a.current().key(),accountId(),session,history.enabled(),
            screenshot!=null&&!screenshot.selected().isEmpty(),a.skills.names(ProjectSkills.Use.ATTACH),
            a.skills.names(ProjectSkills.Use.AUTO));
    }
    void confirmed(Approval.Scope scope){
        if(policyMode==Approval.AUTO&&!policyMode.covers(automaticScope,scope))automaticScope=scope;
    }
    boolean manualApproval(){return policyMode==Approval.MANUAL;}
    Approval approvalMode(){return policyMode;}
    void chooseApproval(){
        if(a.controls.clicking())return;
        a.hideKeyboard();
        var scope=sendScope();
        int epoch=assistant.grantEpoch();
        menus.approval(policyMode,OperatorPanel.automatic(a,scope),mode->{
            if(a.controls.clicking()||!a.foreground())return;
            if(mode==Approval.AUTO&&(epoch!=assistant.grantEpoch()||!java.util.Objects.equals(scope,sendScope()))){
                a.hint(a.getString(R.string.ui_project_or_access_changed_verify_again));return;
            }
            // Save only the human's choice. Task scope and execution grants stay in memory.
            a.getSharedPreferences("agent_driver",0).edit().putString("approval",mode.name()).apply();
            automaticScope=mode==Approval.AUTO?scope:null;
            if(mode==policyMode)return;
            policyMode=mode;
            assistant.approvalChanged();
            a.resetRunConfirmation();
            a.operator.browser.pages.forgetContinuation();
            a.controls.clear();
            if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
            a.operator.interrupt(a.getString(R.string.ui_approval_mode_changed_authorize_execution_again));
            updateTabs();
            a.hint(a.getString(R.string.ui_switched_to)+mode.title);
        });
    }
    private AiScreenshot screenshot;
    private boolean external,previewOnly;
    private AiExchangeDialog sharing;
    private TextView account,progress,send,cancel;
    private final java.util.Map<String,String> latestUsage=new java.util.HashMap<>();
    void recordUsage(String value){latestUsage.put(accountId(),value);}
    private LinearLayout body,footer,options;
    private ScrollView scroll;
    private EditText input;
    private TextView skillShare;
    private CheckBox code,log,picture;
    private TextView modelPicker;
    private AgentDriver.Engine engine;
    AgentDriver.Engine engine(){return engine;}
    private boolean modeLocked(){
        return !a.foreground()||busy()||assistant.preparing()||a.operator.active()||external||accessOpen();
    }
    private boolean apiCodex(AgentDriver.Engine target){
        var vendor=ApiVendor.selected;
        return BuildConfig.CLI_RUNTIME&&target==AgentDriver.Engine.CODEX&&
            vendor!=null&&target.supports(vendor.name());
    }
    private String defaultModel(){
        var vendor=ApiVendor.selected;
        return vendor==null?planInitial:vendor.initial(false);
    }
    private final AgentCompatibility compatibility=new AgentCompatibility();
    private int codexIssue(Selection model,boolean image,boolean custom){
        var vendor=ApiVendor.selected;
        var entry=custom?vendor.custom(model.slug()):vendor.entry(model.slug());
        if(entry==null)return custom?R.string.ui_custom_model_invalid:R.string.engine_codex_model;
        if(Boolean.FALSE.equals(entry.tools()))return R.string.ui_custom_model_tools;
        // Picker rows are cached. Selection and dispatch still verify the current signed runtime.
        int why=CodexDriver.unavailable(a,AgentDriver.Engine.CODEX,vendor,model,custom);
        if(why!=0)return why;
        if(image&&!Boolean.TRUE.equals(entry.image()))return entry.image()==null?
            R.string.ui_custom_model_images:R.string.model_no_images;
        return 0;
    }
    private String codexTitle(String id,String title){
        var vendor=ApiVendor.selected;
        return vendor!=null&&vendor!=ApiVendor.GLM&&!id.isEmpty()&&(vendor.manualOnly(id)||!previewOnly&&apiCodex(engine)&&vendor.codexTrial(id))?
            id+" · "+a.getString(R.string.model_trial):title;
    }
    // The mode menu reads the current account table. It never proposes or saves a different model.
    private int modeIssue(AgentDriver.Engine target){
        var vendor=ApiVendor.selected;
        long login=vendor==null?displayedSession:vendor.generation();
        var row=compatibility.matches(vendor,login)?compatibility.get(target,selection.slug()):null;
        int why=row!=null&&(row.issue()!=0||selection.effort().isEmpty())?row.issue():
            CodexDriver.unavailable(a,target,ApiVendor.selected,selection);
        // The picker selects an engine. Component installation belongs to the first send.
        if(BuildConfig.DSH_STANDALONE&&why==R.string.runtime_missing)
            return CodexDriver.unavailable(target,vendor,selection);
        return why;
    }
    private void modes(View anchor){
        if(modeLocked())return;
        a.hideKeyboard();
        var vendor=ApiVendor.selected;
        updateCompatibility();
        var model=selection;
        var profile=accountId();
        long generation=vendor==null?displayedSession:vendor.generation();
        var previous=engine;
        var space=workspace;
        boolean chat=previewOnly,image=picture!=null&&picture.isChecked();
        java.util.function.BooleanSupplier current=()->!modeLocked()&&anchor==modePicker&&space==workspace&&
            chat==previewOnly&&previous==engine&&vendor==ApiVendor.selected&&profile.equals(accountId())&&
            generation==(vendor==null?auth.sessionRevision():vendor.generation())&&
            model.equals(selection)&&image==(picture!=null&&picture.isChecked());
        java.util.function.Consumer<AgentDriver.Engine> choose=next->{
            if(!current.getAsBoolean())return;
            if(next==AgentDriver.Engine.DSH&&(a.controls.clicking()||!BuildConfig.CLI_RUNTIME))return;
            if(next==AgentDriver.Engine.ANTIGRAVITY){
                if(a.controls.clicking()||send==null||draft!=null)return;
                acp.select();
                automaticScope=null;
                mode(false,false);
                controls();
                acp.show();
                return;
            }
            boolean toChat=next==null;
            // As before, a controlled click may change the idle driver within Agent,
            // never transition between tool-free Chat and an Agent.
            if(a.controls.clicking()&&chat!=toChat){a.controls.reject(a.getString(R.string.ui_mode));return;}
            boolean same=!acp.selected&&chat==toChat&&(chat||next==engine);
            if(!same&&draft!=null){a.hint(a.getString(R.string.ui_resolve_the_ai_preview_first));return;}
            int why=toChat?0:modeIssue(next);
            if(why!=0){a.hint(a.getString(why));return;}
            if(acp.selected){
                if(a.controls.clicking())return;
                acp.deselect();
            }
            var choice=a.getSharedPreferences("agent_driver",0).edit().putBoolean("chat",toChat);
            if(!toChat)choice.putString("engine",next.name());
            choice.apply();
            if(next==AgentDriver.Engine.DSH&&!BuildConfig.DSH_STANDALONE)DshSetup.show(a);
            if(same)return;
            if(!toChat)engine=next;
            automaticScope=null;
            mode(false,toChat);
            updateShortcuts();
        };
        menus.modes(anchor,chat,acp.selected?AgentDriver.Engine.ANTIGRAVITY:engine,this::modeIssue,()->choose.accept(null),choose);
    }
    private Selection selection=Selection.AUTO;
    private String modelTitle="";
    private int attempt;
    private boolean signingIn,showWelcome;
    private ChatGptAuth.Phase phase;
    private long phaseStarted;
    private final Runnable loginTick=this::loginStatus;
    private Project draft;
    private AiRequestService.Transcript draftThread;
    private String lastModel="",lastSummary="";
    private final Runnable tick=this::elapsed;

    CodexPanel(StudioActivity a,StudioUi ui,Assistant assistant){
        this.assistant=assistant;
        this.a=a;
        this.ui=ui;
        speech=new ReplySpeech(a,ui);
        auth=new ChatGptAuth(a);
        acp=new AcpPanel(a,ui,this::controls);
        menus=new AiMenus(a,ui);
        // Only a missing selection takes the default. A saved unavailable or
        // newer driver must never silently start a different upstream loop.
        var preferences=a.getSharedPreferences("agent_driver",0).getAll();
        policyMode=Approval.preference(preferences.get("approval"));
        previewOnly=Boolean.TRUE.equals(preferences.get("chat"));
        Object saved=preferences.get("engine");
        if(saved==null||"KOOG".equals(saved)){
            engine=AgentDriver.Engine.ADK;
            if("KOOG".equals(saved))a.getSharedPreferences("agent_driver",0).edit().putString("engine","ADK").apply();
        }
        else for(var candidate:AgentCompatibility.engines())if(candidate.name().equals(saved))engine=candidate;
        apiKeys=new ApiKeyStorage(a);
        LocalProfile.restore(a);
        bind(ApiVendor.selected);
    }

    boolean busy(){return apiKeys.busy()||signingIn||historyBusy||AiRequestService.busy()||ChatGptAuth.authorizing();}
    boolean externalMode(){return external;}
    void continueProject(){
        if(busy()||AiRequestService.available()){a.hint(a.getString(R.string.ui_finish_the_built_in_ai_request));return;}
        if(draft!=null||send==null){a.hint(a.getString(R.string.ui_resolve_the_ai_preview_first));return;}
        mode(true);
        if(code!=null)code.setChecked(true);
    }
    void preparing(boolean active){
        if(send==null)return;
        if(active)message(a.getString(R.string.ui_preparing_attachments),MINT);
        else progress.setVisibility(View.GONE);
        controls();
    }

    View page(boolean repair){
        if(panel==null){
            // Loading a project replaces the views and draft, not the editor's AI mode.
            external=false;
            if(AiRequestService.available())previewOnly=true;
            panel=ui.box(true,PANEL);
            panel.setClickable(true);
            ui.pad(panel,15,6,15,9);
            routes=ui.box(false,BG);
            routes.setBackground(ui.round(BG,12));ui.pad(routes,2,2,2,2);
            builtinTab=ui.action(a.getString(R.string.ui_built_in),MUTED,"",v->providers());
            builtinTab.setContentDescription(a.getString(R.string.ui_built_in_ai));
            externalTab=ui.action(a.getString(R.string.ui_external),MUTED,"",v->{
                if(busy()||assistant.preparing()||a.operator.chatting())return;
                a.hideKeyboard();
                menus.external(v,showingMcp?0:showingFunctions?1:-1,index->showAccess(index==0));
            });
            externalTab.setContentDescription(a.getString(R.string.ui_external_ai));
            exchangeTab=ui.action(a.getString(R.string.ui_share_and_import),MUTED,"",v->mode(true));
            approval=ui.action("",INK,"",v->chooseApproval());
            a.controls.protect(approval);
            approval.setFilterTouchesWhenObscured(true);
            var general=ui.action(a.getString(R.string.ai_general),LILAC,"",v->{
                if(a.foreground()&&!a.controls.clicking())a.generalSettings();
            });
            a.controls.protect(general);
            general.setFilterTouchesWhenObscured(true);
            routes.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                boolean compact=r-l<ui.dp(340);
                var title=a.getString(compact?R.string.ai_general_short:R.string.ai_general);
                if(!title.contentEquals(general.getText()))general.setText(title);
            });
            for(var tab:List.of(builtinTab,externalTab,exchangeTab,general,approval)){
                tab.setHorizontallyScrolling(false);
                tab.setMaxLines(1);
                tab.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
                routes.addView(tab,ui.weight(true,tab==approval?1.22f:1f));
            }
            speaker=speech.toggle();
            routes.addView(speaker,ui.params(42,ui.match));
            panel.addView(routes,ui.params(ui.match,40));
            access=new ScrollView(a);
            access.setVisibility(View.GONE);
            panel.addView(access,ui.weight(false,1));
            scroll=new ScrollView(a);
            // One listener per scroller, including after new conversations and preview replies.
            scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                if(feed!=null&&b-t!=ob-ot)feed.resized();
            });
            body=ui.box(true,PANEL);scroll.addView(body);
            panel.addView(scroll,ui.weight(false,1));
            dock=ui.box(true,PANEL);
            panel.addView(dock,ui.params(ui.match,ui.wrap));
            head=ui.box(false,PANEL);
            modePicker=ui.action("",MINT,"",this::modes);
            modelPicker=ui.action("",INK,"",v->models());
            modelPicker.setSingleLine(true);
            if(a.getResources().getConfiguration().screenWidthDp<360)
                modelPicker.setTypeface(android.graphics.Typeface.create("sans-serif-condensed",android.graphics.Typeface.BOLD));
            modelPicker.setIncludeFontPadding(false);
            modelPicker.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            for(TextView item:List.of(modePicker,modelPicker)){
                item.setHorizontallyScrolling(false);
                item.setAutoSizeTextTypeUniformWithConfiguration(item==modelPicker?10:11,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
                head.addView(item,ui.weight(true,item==modelPicker?1.25f:1f));
            }
            account=icon(settingsLabel(),"gear",INK,v->{if(acp.selected)acp.show();else builtin.settings().run();});
            head.addView(account,ui.params(42,42));
            // Keep navigation and model controls available. A project grant must never
            // expose account UI, connection permissions, private prompts or chat history.
            for(View privateView:List.of(access,account,modelPicker,builtinTab,scroll,dock))a.controls.protect(privateView);
            reconnect=ui.action(a.getString(R.string.component_reconnect),MINT,a.getString(R.string.component_reconnect),
                v->{String kind=failedComponent();if(kind!=null)a.components.reconnect(kind);});
            reconnect.setVisibility(View.GONE);
            reconnect.setFilterTouchesWhenObscured(true);
            a.controls.protect(reconnect);
            panel.addView(reconnect,ui.params(ui.match,ui.wrap));
            panel.addView(head,ui.params(ui.match,42));
            entry=ui.box(true,0);
            a.controls.protect(entry);
            entry.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(entry,ui.params(ui.match,ui.wrap));
            footer=ui.box(false,0);
            entry.addView(footer,ui.params(ui.match,46));
            panel.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob)->{
                if(view!=panel)return;
                boolean shortWindow=b-t<ui.dp(300);
                fitComposer();
                ui.pad(panel,11,shortWindow?0:6,11,shortWindow?0:8);
            });
            compose(repair,repair&&a.hasLog());
        }else if(repair&&!busy()){
            leaveAccess();external=false;
            if(send==null||draft!=null){draft=null;compose(true,true);}
            else{
                code.setChecked(true);
                log.setChecked(a.hasLog());
                if(input.getText().toString().isBlank())input.setText(a.getString(R.string.ui_fix_the_first_error_and_keep));
                controls();
            }
        }else if(send!=null)controls();
        refreshRequest();
        panel.post(()->{welcome();refreshRequest();initialDirectory();});
        return panel;
    }
    private void fitComposer(){
        boolean compact=ui.ime&&panel.getHeight()<ui.dp(300);
        boolean working=a.operator.chatting();
        routes.setVisibility(compact&&!accessOpen()?View.GONE:View.VISIBLE);
        head.setVisibility(accessOpen()||external||compact&&(panel.getHeight()<ui.dp(173)||working)?View.GONE:View.VISIBLE);
        if(input==null)return;
        if(external&&send!=null){
            if(input.getParent()!=body){
                entry.removeView(input);
                entry.setOrientation(LinearLayout.VERTICAL);
                footer.setLayoutParams(ui.params(ui.match,46));
                scroll.setFillViewport(true);
                input.setMaxLines(Integer.MAX_VALUE);
                input.setVerticalScrollBarEnabled(true);
                var size=ui.weight(false,1);
                size.topMargin=ui.dp(6);
                int index=body.indexOfChild(quickCopy)+1;
                screenshot.placePreview(body,index);
                body.addView(input,index+1,size);
            }
            return;
        }
        if(input.getParent()==body){
            body.removeView(input);
            screenshot.placePreview(dock,-1);
            scroll.setFillViewport(false);
            input.setVerticalScrollBarEnabled(false);
            entry.addView(input,0,ui.params(ui.match,ui.wrap));
        }
        if(input.getParent()!=entry)return;
        int lines=compact?1:panel.getHeight()<ui.dp(360)?2:4;
        if(input.getMaxLines()!=lines)input.setMaxLines(lines);
        // Change the layout in place so resizing for the keyboard keeps focus and selection.
        int buttons=progressActive()?(panel.getWidth()>=ui.dp(500)?350:252):
            draft!=null?260:attach.getVisibility()==View.VISIBLE?230:190;
        boolean inline=ui.wide&&panel.getHeight()<ui.dp(360)&&panel.getWidth()>=ui.dp(buttons+150);
        int orientation=inline?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL;
        if(entry.getOrientation()!=orientation){
            entry.setOrientation(orientation);
            input.setLayoutParams(inline?new LinearLayout.LayoutParams(0,ui.wrap,1):ui.params(ui.match,ui.wrap));
        }
        int width=inline?buttons:ui.match;
        if(footer.getLayoutParams().width!=(inline?ui.dp(width):ui.match))
            footer.setLayoutParams(ui.params(width,46));
    }
    private void resetComposer(){
        speech.stop();
        scroll.setFillViewport(false);
        if(input!=null)entry.removeView(input);
        feed=null;
        scroll.setOnScrollChangeListener(null);
        dock.removeAllViews();
        footer.removeAllViews();
        entry.setOrientation(LinearLayout.VERTICAL);
        footer.setLayoutParams(ui.params(ui.match,46));
    }
    void imagePicked(int code,Intent data){if(screenshot!=null)screenshot.picked(code,data);}
    void cameraPermission(boolean granted){if(screenshot!=null)screenshot.cameraPermission(granted);}
    void onResume(){
        AiRequestService.backgroundChanged(a);
        acp.onResume();
        if(!acp.selected&&engine==AgentDriver.Engine.DSH&&!previewOnly)DshSetup.resume(a);
        if(panel!=null){controls();loginStatus();refreshRequest();panel.post(this::welcome);initialDirectory();}
    }
    void showAccess(boolean mcp){
        if(busy()||assistant.preparing()||a.operator.chatting())return;
        speech.stop();
        a.hideKeyboard();menus.dismiss();
        showingMcp=mcp;showingFunctions=!mcp;
        access.setVisibility(View.VISIBLE);
        scroll.setVisibility(View.GONE);dock.setVisibility(View.GONE);entry.setVisibility(View.GONE);
        refreshAccess();fitComposer();
    }
    private AgentAccess accessPage;
    void updateTraffic(){
        if(accessOpen()&&accessPage!=null)accessPage.updateTraffic();
    }
    void refreshAccess(){
        if(panel==null||!accessOpen())return;
        access.removeAllViews();
        accessPage=new AgentAccess(a,ui,assistant);
        access.addView(accessPage.page(showingMcp));
        access.scrollTo(0,0);
        updateTabs();
    }
    private void leaveAccess(){
        if(!accessOpen())return;
        accessPage=null;
        showingMcp=showingFunctions=false;
        access.setVisibility(View.GONE);access.removeAllViews();
        scroll.setVisibility(View.VISIBLE);dock.setVisibility(View.VISIBLE);entry.setVisibility(View.VISIBLE);
        updateTabs();fitComposer();
    }
    void languageChanged(){
        if(panel==null)return;
        builtinTab.setText(R.string.ui_built_in);
        builtinTab.setContentDescription(a.getString(R.string.ui_built_in_ai));
        externalTab.setText(R.string.ui_external);
        externalTab.setContentDescription(a.getString(R.string.ui_external_ai));
        exchangeTab.setText(R.string.ui_share_and_import);
        exchangeTab.setContentDescription(exchangeTab.getText());
        var general=(TextView)routes.getChildAt(3);
        general.setText(routes.getWidth()<ui.dp(340)?R.string.ai_general_short:R.string.ai_general);
        general.setContentDescription(general.getText());
        if(feed!=null)feed.languageChanged();
        updateTabs();
        if(send!=null)controls();
        if(accessOpen())refreshAccess();
    }
    private void updateTabs(){
        activate(builtinTab,!accessOpen()&&!external);
        speaker.setVisibility(!accessOpen()&&!external&&!LocalProfile.active()?View.VISIBLE:View.GONE);
        activate(externalTab,accessOpen());
        activate(exchangeTab,external&&!accessOpen());
        approval.setText(manualApproval()?R.string.ai_approval_manual:R.string.ai_approval_auto);
        approval.setContentDescription(a.getString(R.string.ui_approval)+(manualApproval()?a.getString(R.string.ui_manual):a.getString(R.string.ui_approval_auto_short)));
        approval.setTextColor(manualApproval()?INK:0xffffc481);
    }
    private void mode(boolean useExternal){mode(useExternal,previewOnly);}
    private void mode(boolean useExternal,boolean preview){
        if(busy()||assistant.preparing()||a.operator.chatting())return;
        leaveAccess();
        if(external==useExternal&&previewOnly==preview)return;
        if(acp.selected&&(useExternal||preview))acp.deselect();
        speech.stop();
        previewOnly=preview;
        a.hideKeyboard();
        external=useExternal;
        if(send==null||draft!=null){draft=null;compose(false,false);}
        else{progress.setVisibility(View.GONE);controls();}
    }
    private void activate(TextView tab,boolean on){
        tab.setSelected(on);tab.setTextColor(on?MINT:MUTED);
        tab.setBackground(ui.touch(on?0xff203c40:BG,7));
        tab.setEnabled(!busy());
    }
    private TextView icon(String label,String name,int color,View.OnClickListener click){
        var t=ui.action(label,color,"",click);
        symbol(t,name,color);t.setTooltipText(label);return t;
    }
    private void symbol(TextView t,String name,int color){
        var glyph=new StudioGlyph(name,color);int size=ui.dp(20);
        glyph.setBounds(0,0,size,size);t.setText("");
        t.setCompoundDrawables(glyph,null,null,null);
        t.setPadding((ui.dp(42)-size)/2,0,0,0);
    }
    void resolvedPlanModel(String id,boolean image){
        if(!usingPlan()||previewOnly||!selection.slug().isEmpty()||id.isBlank())return;
        taskModel=id;
        if(modelPicker!=null)updateModelLabel();
    }
    private String defaultLabel(){
        if(a.operator.chatting()&&!taskModel.isEmpty())return taskModel;
        if(!canList())return a.getString(R.string.model_login);
        return a.getString(listingAccount!=null?R.string.model_fetching:directoryFailed?
            R.string.ui_cannot_refresh_model_list:R.string.ui_choose_model);
    }
    private String failedComponent(){
        if(!BuildConfig.DSH_STANDALONE||previewOnly||external||acp.selected||
            engine!=AgentDriver.Engine.CODEX&&engine!=AgentDriver.Engine.DSH)return null;
        String kind=engine==AgentDriver.Engine.DSH?"dsh":"runtime";
        return RuntimeGate.failed(a,kind)?kind:null;
    }
    void refreshConnection(){if(send!=null)controls();}
    private void updateShortcuts(){
        boolean locked=busy()||a.operator.active();
        int why=previewOnly||acp.selected?0:modeIssue(engine);
        String agent="Agent · "+(engine==null?a.getString(R.string.engine_unavailable):engine.title);
        if(acp.selected)agent="Agent · Antigravity";
        String note=previewOnly?"":a.getString(AiMenus.engineNote(acp.selected?AgentDriver.Engine.ANTIGRAVITY:engine,why));
        modePicker.setText(previewOnly?a.getString(R.string.ui_chat):agent+(why==0?" ▾":" !"));
        modePicker.setTextColor(why==0?MINT:RED);
        modePicker.setContentDescription(previewOnly?a.getString(R.string.ui_chat_mode):agent+" · "+note);
        modePicker.setTooltipText(modePicker.getContentDescription());
        reconnect.setVisibility(!locked&&!a.components.probing()&&failedComponent()!=null?View.VISIBLE:View.GONE);
        modePicker.setEnabled(!locked&&!a.components.probing()&&!assistant.preparing());
        modePicker.setAlpha(modePicker.isEnabled()?1:.65f);
        account.setEnabled(!locked||canRevokeBackground());account.setAlpha(account.isEnabled()?1:.65f);
        // The result viewer has no active request composer or cancellation control.
        modelPicker.setEnabled(send!=null&&!locked&&(acp.selected||LocalProfile.active()||canList()));
        modelPicker.setAlpha(modelPicker.isEnabled()?1:.62f);
        updateModelLabel();
        account.setContentDescription(acp.selected?"Antigravity · ACP":settingsLabel());account.setTooltipText(account.getContentDescription());
    }
    private void updateModelLabel(){
        var vendor=ApiVendor.selected;
        var id=selection.slug();
        boolean visible=!id.isEmpty()&&(canList()&&
            (vendor==null?chatCatalog.getOrDefault(false,List.of()).stream().anyMatch(m->id.equals(m.slug())):
                vendor.listed(id)||vendor.manualOnly(id)));
        String title=visible?codexTitle(selection.slug(),selection.slug()):defaultLabel();
        String model=!visible||selection.effort().isEmpty()?a.getString(R.string.ai_model,title):
            a.getString(R.string.ai_selected_model,title,level(a,selection.effort()));
        if(LocalProfile.active())model=LocalModel.transferring()?a.getString(R.string.local_progress):configured()?
            a.getString(R.string.local_model_ready,LocalModel.window(a)):a.getString(R.string.local_model_setup);
        if(acp.selected)model=acp.label();
        modelPicker.setText(model);
        modelPicker.setContentDescription(model);
        modelPicker.setTooltipText(modelPicker.getContentDescription());
    }
    private void gptSettings(){
        if(LocalProfile.active()){localSettings();return;}
        if(panel==null||a.controls.clicking()||!a.foreground()||ApiVendor.selected!=null)return;
        boolean working=busy()||a.operator.chatting();
        if(working&&!canRevokeBackground())return;
        if(needsProvider()){providers();return;}
        a.hideKeyboard();
        menus.gpt(auth,history,working,()->{
            if(auth.signedIn())accounts();else signIn();
        },this::manageUsage,()->selectProvider(ApiVendor.OPENAI),on->{
            history.enabled(on);
            if(on&&feed!=null&&feed.empty())loadHistory();
            if(send!=null)attachmentsChanged();
        });
    }
    private TextView paragraph(String text,float size,int color){
        TextView t=ui.label(text,size,color,false);
        t.setSingleLine(false);
        t.setEllipsize(null);
        t.setLineSpacing(ui.dp(3),1);
        ui.pad(t,0,4,0,6);
        body.addView(t,ui.params(ui.match,ui.wrap));
        return t;
    }

    private TextView button(String title,boolean primary,Runnable action){
        TextView t=ui.action(title,primary?0xff0e2a26:LILAC,"",v->action.run());
        if(primary)t.setBackground(ui.touch(MINT,10));
        if(send==null&&draft!=null){
            t.setHorizontallyScrolling(false);
            t.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        footer.addView(t,ui.weight(true,primary?1.25f:1));
        return t;
    }

    private CheckBox option(LinearLayout row,String title,boolean selected){
        CheckBox c=new CheckBox(a);
        c.setText(title);
        c.setChecked(selected);
        c.setTextColor(INK);
        c.setTextSize(13);
        row.addView(c,ui.weight(true,1));
        return c;
    }

    private void attachments(){
        if(send==null||external||busy()||a.controls.clicking())return;
        boolean adding=a.operator.chatting();
        if(adding&&!a.operator.canSee()){a.hint(a.getString(R.string.ai_images_no_vision));return;}
        a.hideKeyboard();
        var box=ui.box(true,0);
        ui.pad(box,20,4,20,0);
        var note=ui.label(adding?a.getString(R.string.ai_images_only):previewOnly?a.getString(R.string.ui_only_selected_attachments_are_sent_apply):
            a.getString(R.string.ui_attachments_go_with_the_first_request),13,MUTED,false);
        note.setSingleLine(false);note.setEllipsize(null);box.addView(note);
        if(!adding)for(var source:List.of(code,log)){
            var choice=new CheckBox(a);
            choice.setText(source==log&&!log.isEnabled()?a.getString(R.string.ui_run_log_empty):source.getText());
            choice.setEnabled(source.isEnabled());
            choice.setChecked(source.isChecked());
            choice.setOnCheckedChangeListener((v,on)->source.setChecked(on));
            box.addView(choice,ui.params(ui.match,48));
        }
        if(!adding&&log.isEnabled())box.addView(ui.label(a.getString(R.string.ui_logs_can_contain_input_and_source),12,MUTED,false));
        var card=new ScrollView(a);card.addView(box);
        var dialog=new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_attachments)).setView(card).setPositiveButton(a.getString(R.string.ui_done),null).create();
        var target=screenshot;
        var actions=new java.util.LinkedHashMap<String,Runnable>();
        if(!adding)actions.put(a.getString(R.string.skill_manage),()->a.skillPanel.choose(ProjectSkills.Use.ATTACH,this::attachmentsChanged));
        if(!adding&&!previewOnly)actions.put(a.getString(R.string.skill_auto),()->a.skillPanel.choose(ProjectSkills.Use.AUTO,this::attachmentsChanged));
        if(external||!LocalProfile.active()){
            actions.put(a.getString(R.string.ui_capture_viewport),target::capture);
            actions.put(a.getString(R.string.ui_choose_image),target::pick);
            actions.put(a.getString(R.string.ai_camera),target::camera);
        }
        if(picture.isChecked())actions.put(a.getString(R.string.ui_remove_image),target::clear);
        actions.forEach((label,action)->{
            var item=ui.action(label,LILAC,"",v->{
                dialog.dismiss();
                if(!a.controls.clicking()&&a.foreground()&&target==screenshot&&!busy()&&adding==a.operator.chatting())action.run();
            });
            item.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            box.addView(item,ui.params(ui.match,48));
        });
        popup=dialog;
        dialog.show();
    }

    private boolean backgroundHint;
    private void showTransfer(AiTransfer.Status transfer){
        if(backgroundHint!=AiRequestService.backgroundReady())attachmentsChanged();
        progress.setVisibility(View.GONE);
        status.setMaxLines(1);
        status.setText(transfer.line());
        status.setContentDescription(transfer.description());
        status.setTooltipText(transfer.description());
    }

    private void compose(boolean includeCode,boolean includeLog){
        compose(includeCode,includeLog,null);
    }
    void refreshSkills(Project p){
        if(!(input instanceof MultiAutoCompleteTextView mentions))return;
        mentions.dismissDropDown();
        mentions.setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_dropdown_item_1line,ProjectSkills.completions(p)));
        if(skillShare!=null)skillShare.setVisibility(p.hasDocuments()?View.VISIBLE:View.GONE);
    }
    private void compose(boolean includeCode,boolean includeLog,org.json.JSONArray selectedRows){
        if(draft==null)draftThread=null;
        if(screenshot!=null){send=null;screenshot.clear();screenshot=null;}
        body.removeAllViews();
        resetComposer();
        scroll.scrollTo(0,0);
        {
            var mentions=new MultiAutoCompleteTextView(a);
            input=mentions;
            mentions.setThreshold(1);
            mentions.setTokenizer(new MultiAutoCompleteTextView.Tokenizer(){
                public int findTokenStart(CharSequence text,int cursor){
                    int start=cursor;
                    while(start>0&&idPart(text.charAt(start-1)))start--;
                    return start>0&&text.charAt(start-1)=='$'?start-1:cursor;
                }
                public int findTokenEnd(CharSequence text,int cursor){
                    while(cursor<text.length()&&idPart(text.charAt(cursor)))cursor++;
                    return cursor;
                }
                private boolean idPart(char c){return c>='a'&&c<='z'||c>='0'&&c<='9'||c=='-';}
                public CharSequence terminateToken(CharSequence token){return token+" ";}
            });
        }
        input.setTextSize(15);
        input.setTextColor(INK);
        input.setHintTextColor(MUTED);
        input.setHint(a.getString(R.string.ui_for_example_open_the_triangle_sample));
        input.setContentDescription(a.getString(R.string.ui_enter_request));
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setMinLines(1);
        input.setMaxLines(4);
        input.setGravity(Gravity.START|Gravity.TOP);
        ui.pad(input,9,11,9,8);
        activity=ui.box(false,0);
        ui.pad(activity,6,0,0,0);
        activity.setGravity(Gravity.CENTER_VERTICAL);
        var spinner=new ProgressBar(a,null,android.R.attr.progressBarStyleSmall);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(MINT));
        activity.addView(spinner,ui.params(16,16));
        status=ui.label("",13,MINT,false);
        status.setSingleLine(false);
        status.setMaxLines(2);
        status.setAutoSizeTextTypeUniformWithConfiguration(11,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        ui.pad(status,6,0,0,0);
        activity.addView(status,ui.weight(true,1));
        options=ui.box(false,PANEL);
        boolean logs=draft==null&&a.hasLog();
        code=option(options,draft==null?a.getString(R.string.ui_current_code):a.getString(R.string.ui_preview_code),includeCode);
        picture=option(options,a.getString(R.string.ui_screenshot),false);
        picture.setTooltipText(a.getString(R.string.ui_select_to_capture_this_frame_clear));
        log=option(options,a.getString(R.string.ui_run_log),logs&&includeLog);
        log.setEnabled(logs);
        if(!logs)log.setAlpha(.45f);
        if(logs&&includeLog&&includeCode){
            input.setText(a.getString(R.string.ui_use_the_log_to_fix_errors));
            input.setSelection(input.length());
        }
        skillShare=ui.action("Skills",MINT,"",v->a.skillPanel.choose(ProjectSkills.Use.SHARE,this::attachmentsChanged));
        a.controls.protect(skillShare);
        options.addView(skillShare,ui.params(60,48));
        refreshSkills(a.current());
        body.addView(options,ui.params(ui.match,48));
        screenshot=new AiScreenshot(a,ui,picture,dock,this::attachmentsChanged);
        entry.addView(input,0,ui.params(ui.match,ui.wrap));

        policy=paragraph("",12,MUTED);
        quickCopy=ui.action(a.getString(R.string.ui_copy_text),LILAC,"",v->{
            var selection=externalSelection();
            if(selection!=null)assistant.copyBrief(selection);
        });
        quickCopy.setBackground(ui.touch(0xff253047,10));
        body.addView(quickCopy,ui.params(ui.match,42));
        log.setOnCheckedChangeListener((v,on)->attachmentsChanged());
        code.setOnCheckedChangeListener((v,on)->attachmentsChanged());
        progress=paragraph("",13,MINT);
        progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        progress.setVisibility(View.GONE);
        feed=new ChatFeed(a,ui,scroll,input,speech);
        feedbackOwner=accountId();
        body.addView(feed.view,ui.params(ui.match,ui.wrap));
        if(selectedRows==null)loadHistory();
        else feed.history(selectedRows);
        cancel=button(a.getString(R.string.ui_import_reply),false,()->{
            if(a.controls.clicking())return;
            if(a.operator.chatting())a.operator.interrupt(a.getString(R.string.ui_task_stopped));
            else if(external)importReply();
            else if(draft!=null)showResult(lastSummary,draft,lastModel,false);
        });
        send=button(a.getString(R.string.ui_send),true,this::primaryAction);
        a.controls.protect(send);
        send.setFilterTouchesWhenObscured(true);
        voice=icon(a.getString(R.string.ui_voice),"mic",INK,v->a.operator.dictate(input));
        footer.addView(voice,footer.indexOfChild(send),ui.params(42,44));
        attach=icon(a.getString(R.string.ui_add_attachment),"plus",INK,v->attachments());
        footer.addView(attach,0,ui.params(42,44));
        a.controls.protect(attach);
        a.controls.protect(cancel);
        a.controls.protect(picture);
        attachmentSummary=ui.label("",12,MINT,false);
        attachmentSummary.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        footer.addView(attachmentSummary,1,ui.weight(true,1));
        footer.addView(activity,footer.indexOfChild(voice),ui.weight(true,1));
        conversationControls();
        input.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence text,int start,int count,int after){}
            public void onTextChanged(CharSequence text,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable text){
                if(send!=null&&input.getText()==text&&a.operator.chatting())updatePrimary();
            }
        });
        controls();
    }
    private void loadHistory(){
        if(needsProvider())return;
        String id=history.selected(a.current().key());
        if(feed==null||id.isEmpty()||!history.enabled()||!configured()||!LocalProfile.active()&&ApiVendor.selected==null&&auth.locked())return;
        ChatFeed target=feed;
        String owner=accountId();
        AiHistory source=history;
        AiRequestService.DISK.execute(()->{
            try{
                var rows=source.turns(id);
                main.post(()->{
                    if(feed!=target||source!=history||!owner.equals(accountId())||!source.enabled()||!id.equals(source.selected(a.current().key())))return;
                    target.history(rows);
                    target.display(external,previewOnly);
                });
            }catch(Exception ignored){
                main.post(()->{if(feed==target&&owner.equals(accountId()))message(a.getString(R.string.ui_cannot_read_this_chat_retry_or),RED);});
            }
        });
    }
    // Memory only. Never restore across workspaces/accounts or attach a photo on retry.
    private record Retry(Object workspace,String account,String prompt,boolean images){}
    private Retry retry;
    void started(String prompt,List<AiImage> images){
        retry=new Retry(workspace,accountId(),prompt,!images.isEmpty());
        external=previewOnly=false;
        taskModel=ApiVendor.selected==null||!selection.slug().isEmpty()?"":defaultModel();
        if(send==null)compose(false,false);
        progress.setVisibility(View.GONE);
        feed.user(prompt);
        images.forEach(image->feed.image(null,image,true));
        controls();
    }
    void question(String text,List<String> choices){
        feed.question(text,choices);
        controls();
    }
    void image(String id,AiImage image,boolean sent){if(feed!=null)feed.image(id,image,sent);}
    void supplement(String prompt,boolean answer,List<AiImage> images){
        if(!answer&&engine()==AgentDriver.Engine.CODEX)
            retry=new Retry(workspace,accountId(),prompt,!images.isEmpty());
        feed.user(prompt);
        images.forEach(image->feed.image(null,image,true));
        if(answer)controls();
        else feed.step(a.getString(R.string.ui_added_for_the_next_step));
    }
    void step(String label){feed.step(label);}
    void dshStatus(DshDriver driver){feed.dshStatus(driver);}
    void tool(String id,String label,AgentDriver.Phase phase){feed.tool(id,label,phase);}
    void describe(String id,ToolSummary summary){if(feed!=null)feed.describe(id,summary);}
    void reply(String value){feed.reply(value);}
    void partial(String value){feed.partial(value);}
    void running(String label){
        status.setText(label);
    }
    // The catalog rejected these images before the first model request.
    // Never restore a sent photo or replace an edited draft.
    void unsupportedImages(List<AiImage> images){
        if(retry==null||!retry.images||workspace!=retry.workspace||!retry.account.equals(accountId())
            ||!a.foreground()||external||previewOnly||input==null||input.length()!=0||screenshot==null
            ||!screenshot.selected().isEmpty()||screenshot.preparing()||sendScope()==null)return;
        screenshot.restoreSelection(images);
        retry=new Retry(workspace,accountId(),retry.prompt,false);
    }
    void finished(String summary,boolean ok,String stats,boolean quota,boolean interrupted,TaskChanges changes,String replyText){
        taskModel="";
        controls();
        feed.finish(summary,ok,replyText);
        feed.receipt(stats,quota,interrupted&&history.enabled(),changes);
        var failed=retry;
        retry=null;
        if(!ok&&!interrupted&&failed!=null&&workspace==failed.workspace&&failed.account.equals(accountId())
            &&input!=null&&input.length()==0&&!external&&!previewOnly){
            input.setText(failed.prompt);
            input.setSelection(input.length());
            feed.step(a.getString(failed.images?R.string.agent_retry_images:R.string.agent_retry_text));
        }
    }

    private void attachmentsChanged(){
        if(send==null||screenshot==null)return;
        boolean hasImage=!screenshot.selected().isEmpty();
        if(modelPicker!=null&&selection.slug().isEmpty()&&!a.operator.chatting()&&!LocalProfile.active())updateModelLabel();
        if(a.operator.chatting())updatePrimary();
        String info;
        if(external){
            info=a.getString(R.string.ui_packages_include_development_and_delivery_instructions);
            if(code.isChecked()){
                Project p=a.current().codeOnly();
                info+=a.getString(R.string.ui_full_project_attached)+p.files.size()+a.getString(R.string.ui_attached_files_end)+
                    (AiPackage.preferZip(p)?a.getString(R.string.ui_zip_recommended):"");
            }else info+=a.getString(R.string.ui_no_project_attached_select_current_project);
            quickCopy.setText(hasImage?a.getString(R.string.ui_copy_text_only_no_images):a.getString(R.string.ui_copy_text));
            quickCopy.setContentDescription(quickCopy.getText());
            if(sharing!=null)sharing.imageChanged();
        }
        else info=needsProvider()||history.enabled()?"":a.getString(R.string.ui_history_disabled_enable_it_in)+builtin.name()+a.getString(R.string.ui_settings_suffix);
        if(external&&!a.skills.names(ProjectSkills.Use.SHARE).isEmpty())
            info+=" · "+a.getString(R.string.skill_share)+" "+String.join(", ",a.skills.names(ProjectSkills.Use.SHARE));
        if(external&&log.isChecked())info+=a.getString(R.string.ui_logs_may_contain_input_and_code);
        var active=AiRequestService.request();
        options.setVisibility(external?View.VISIBLE:View.GONE);
        var selected=new java.util.ArrayList<String>();
        if(code.isChecked())selected.add(draft==null?a.getString(R.string.ui_code):a.getString(R.string.ui_preview_code));
        if(log.isChecked())selected.add(a.getString(R.string.ui_log));
        if(hasImage)selected.add(a.getString(R.string.ui_image)+" × "+screenshot.selected().size());
        if(!external){
            selected.addAll(a.skills.names(ProjectSkills.Use.ATTACH));
            if(!previewOnly)for(String id:a.skills.names(ProjectSkills.Use.AUTO))selected.add("$"+id);
        }
        String summary=String.join(" · ",selected);
        symbol(attach,"plus",selected.isEmpty()?INK:MINT);
        attach.setContentDescription(selected.isEmpty()?a.getString(R.string.ui_add_attachment):a.getString(R.string.ui_attachments_title)+summary);
        attach.setTooltipText(attach.getContentDescription());
        boolean directAgent=!previewOnly&&!external;
        String access=directAgent?a.getString(R.string.agent_local_scope):"";
        attachmentSummary.setText(summary.isEmpty()?access:directAgent?summary+" · "+access:summary);
        boolean show=!external&&!progressActive()&&(directAgent||!selected.isEmpty());
        attachmentSummary.setVisibility(show?View.VISIBLE:View.GONE);
        if(show)activity.setVisibility(View.GONE);
        else if(!external&&!progressActive())activity.setVisibility(View.INVISIBLE);
        if(active!=null){
            backgroundHint=AiRequestService.backgroundReady();
            var included=new java.util.ArrayList<String>();
            if(active.selectedSkills().length()>0)included.add("Skill × "+active.selectedSkills().length());
            if(active.code())included.add(a.getString(R.string.ui_project_code));
            if(!active.images().isEmpty())included.add(a.getString(R.string.ui_image)+" × "+active.images().size());
            if(!active.log().isBlank())included.add(a.getString(R.string.ui_run_log));
            info=(active.scope().equals(a.current().key())?"":a.getString(R.string.ui_waiting_for_a_reply_for_another))+
                (included.isEmpty()?a.getString(R.string.ui_no_attachments):a.getString(R.string.ui_attached)+String.join("、",included))+
                (active.conversation().isEmpty()?a.getString(R.string.ui_history_off):"")+
                a.getString(backgroundHint?R.string.ui_background_request_hint:R.string.ai_foreground_only);
        }
        if(acp.selected)info="Antigravity · 原厂会话，仅本次连接。工程操作使用编辑器审批。";
        policy.setText(info);
        policy.setVisibility(info.isEmpty()||a.operator.chatting()?View.GONE:View.VISIBLE);
    }

    private boolean progressActive(){
        return a.operator.chatting()||signingIn||AiRequestService.busy();
    }
    private enum Action { SHARE, CANCEL_LOGIN, CANCEL, STOP, FOLLOW_UP, ACCOUNT, SEND }
    private Action primary(){
        if(external)return Action.SHARE;
        if(a.operator.chatting())return input.getText().toString().isBlank()&&screenshot.selected().isEmpty()
            ?Action.STOP:Action.FOLLOW_UP;
        if(signingIn)return Action.CANCEL_LOGIN;
        if(AiRequestService.busy())return Action.CANCEL;
        return acp.selected||configured()?Action.SEND:Action.ACCOUNT;
    }
    private void updatePrimary(){
        Action action=primary();
        if(a.operator.chatting())cancel.setVisibility(action==Action.FOLLOW_UP?View.VISIBLE:View.GONE);
        boolean stop=action==Action.STOP||action==Action.CANCEL||action==Action.CANCEL_LOGIN;
        boolean enabled=!historyBusy&&!AiRequestService.saving()&&
            (!AiRequestService.busy()||AiRequestService.request()!=null)&&
            !(external&&assistant.preparing())&&(!busy()||stop);
        String label=switch(action){
            case CANCEL_LOGIN -> a.getString(R.string.ui_cancel_sign_in);
            case CANCEL -> a.getString(R.string.ui_cancel);
            case STOP -> a.getString(R.string.ui_stop);
            case FOLLOW_UP -> a.getString(R.string.ui_add_request);
            case SHARE -> a.getString(R.string.ui_share_with_ai);
            case ACCOUNT -> LocalProfile.active()?a.getString(R.string.local_model_setup):needsProvider()?settingsLabel():lockedKey(ApiVendor.selected)?a.getString(R.string.api_unlock,ApiVendor.selected.title):ApiVendor.selected!=null?a.getString(R.string.ui_set_up)+builtin.name():auth.locked()&&auth.cleanupPending()?a.getString(R.string.ui_clear_local_login):auth.locked()?a.getString(R.string.ui_unlock_chatgpt):auth.signedIn()?a.getString(R.string.ui_reauthorize):a.getString(R.string.ui_sign_in_to_chatgpt);
            case SEND -> a.getString(R.string.ui_send);
        };
        send.setEnabled(enabled);send.setAlpha(enabled?1:.4f);
        if(label.contentEquals(send.getContentDescription())&&send.getTag()==action)return;
        send.setTag(action);
        if(external){
            send.setCompoundDrawables(null,null,null,null);ui.pad(send,0,0,0,0);
            send.setText(R.string.ai_share);send.setBackground(ui.touch(MINT,10));
        }else{
            symbol(send,stop?"stop":"send",stop?INK:0xff0e2a26);
            send.setBackground(ui.touch(stop?0xffa23949:MINT,24));
        }
        send.setContentDescription(label);send.setTooltipText(label);
    }
    private void primaryAction(){
        if(a.controls.clicking())return;
        // A request can finish between rendering the stop icon and the tap. Never resubmit it.
        Action action=primary();
        if(send.getTag()!=action){controls();refreshRequest();return;}
        switch(action){
            case STOP -> a.operator.interrupt(a.getString(R.string.ui_task_stopped));
            case FOLLOW_UP, SHARE, SEND -> submit();
            case ACCOUNT -> {
                if(LocalProfile.active())localSettings();
                else if(needsProvider())providers();
                else if(lockedKey(ApiVendor.selected))unlockKey(ApiVendor.selected);
                else if(ApiVendor.selected!=null)apiSettings();else if(auth.locked())verifyLogin();else signIn();
            }
            case CANCEL_LOGIN -> {
                cancelLogin();controls();message(a.getString(R.string.ui_sign_in_canceled_no_longer_waiting),MUTED);
            }
            case CANCEL -> {
                if(AiRequestService.request()!=null&&!AiRequestService.saving()){
                    awaitingReply=false;AiRequestService.cancel();main.removeCallbacks(tick);
                    controls();message(a.getString(R.string.ui_canceled_project_unchanged),MUTED);
                }else refreshRequest();
            }
        }
    }
    void logChanged(){
        if(send==null)return;
        boolean available=draft==null&&a.hasLog();
        if(!available)log.setChecked(false);
        log.setEnabled(available&&!busy());
        log.setAlpha(available?1:.45f);
    }
    private android.graphics.drawable.Drawable entryOutline(){
        var outline=(android.graphics.drawable.GradientDrawable)ui.round(BG,17);
        outline.setStroke(ui.dp(1),0xff354359);
        return outline;
    }
    private boolean resetChangedSession(){
        if(LocalProfile.active()||ApiVendor.selected!=null||signingIn||panel==null||displayedSession==auth.sessionRevision())return false;
        String old="ChatGPT/"+displayedSession;
        displayedSession=auth.sessionRevision();
        AiRequestService.planChanged();
        modelsByAccount.remove(old);
        titlesByAccount.remove(old);
        explicitModels.remove(old);
        promptsByAccount.remove(old);
        latestUsage.remove(old);
        clearPlanCatalog();
        retry=null;
        awaitingReply=false;
        // Do this synchronously even when a history deletion finishes off-screen.
        resetAccount("",false);
        return true;
    }
    private void controls(){
        if(resetChangedSession()||send==null)return;
        boolean busy=busy(),working=a.operator.chatting();
        // The invisible status area is also the flexible space between idle shortcuts and voice.
        boolean active=progressActive();
        activity.setVisibility(external?View.GONE:active?View.VISIBLE:View.INVISIBLE);
        if(!active)status.setText("");
        feed.display(external,previewOnly);
        if(!AiRequestService.busy()){
            status.setMaxLines(2);
            status.setContentDescription(null);
            status.setTooltipText(null);
        }
        boolean allowed=acp.selected||configured();
        updateTabs();
        updateShortcuts();
        entry.setBackground(external?null:entryOutline());
        ui.pad(entry,external?0:5,0,external?0:5,external?0:5);
        input.setBackground(external?ui.round(BG,11):null);
        footer.setBackgroundColor(0);
        send.setLayoutParams(external?ui.weight(true,1.25f):ui.params(42,42));
        cancel.setLayoutParams(external?ui.weight(true,1):ui.params(76,42));
        if(working){builtinTab.setEnabled(false);externalTab.setEnabled(false);exchangeTab.setEnabled(false);}
        quickCopy.setVisibility(external?View.VISIBLE:View.GONE);
        voice.setEnabled(!busy&&!assistant.preparing());
        voice.setVisibility(external?View.GONE:View.VISIBLE);
        attach.setVisibility(!external&&(!active||working)?View.VISIBLE:View.GONE);
        attach.setEnabled(!busy);
        quickCopy.setEnabled(!busy&&!assistant.preparing());
        code.setText(external?a.getString(R.string.ui_current_project):draft==null?a.getString(R.string.ui_current_code):a.getString(R.string.ui_preview_code));
        if(signingIn)loginStatus();
        updateConversationControls();
        cancel.setVisibility(external||!busy&&!working&&draft!=null?View.VISIBLE:View.GONE);
        fitComposer();
        externalTab.setEnabled(!busy&&!working);
        exchangeTab.setEnabled(!busy&&!working&&!assistant.preparing());
        input.setEnabled(!busy);
        input.setHint(external?a.getString(R.string.ui_add_details_optional):a.operator.waiting()?a.getString(R.string.ui_reply_or_choose_an_option_above):
            working?a.getString(R.string.ui_ask_a_follow_up_or_add):!allowed?(LocalProfile.active()?a.getString(R.string.local_model_hint):needsProvider()?a.getString(R.string.ai_choose_api):lockedKey(ApiVendor.selected)?a.getString(R.string.api_unlock,ApiVendor.selected.title):ApiVendor.selected!=null?a.getString(R.string.ui_tap_send_to_set_up)+ApiVendor.selected.title+" API Key…":auth.locked()?a.getString(R.string.ui_tap_the_arrow_to_unlock_chatgpt):a.getString(R.string.ui_enter_a_request_and_tap_send)):previewOnly?a.getString(R.string.ui_ask_a_question_or_describe_a):a.getString(R.string.ui_describe_a_task_or_ask_a));
        code.setEnabled(!busy);screenshot.enabled(!busy&&(external||acp.selected||!LocalProfile.active()));
        logChanged();
        cancel.setText(working?a.getString(R.string.ui_stop):external?a.getString(R.string.ui_import_reply):a.getString(R.string.ui_back_to_preview));
        cancel.setContentDescription(cancel.getText());
        cancel.setEnabled(!busy);
        if(external&&assistant.preparing()){
            builtinTab.setEnabled(false);account.setEnabled(false);
            cancel.setEnabled(false);
            input.setEnabled(false);code.setEnabled(false);log.setEnabled(false);screenshot.enabled(false);
        }
        updatePrimary();
        attachmentsChanged();
    }

    private void message(String text,int color){
        progress.setVisibility(View.VISIBLE);
        progress.setTextColor(color);
        progress.setText(text);
        if(color==RED)scroll.post(()->{
            if(scroll==null||progress==null||body==null)return;
            if(body.indexOfChild(progress)==0)scroll.scrollTo(0,0);
            else scroll.fullScroll(View.FOCUS_DOWN);
        });
    }

    private void showStage(int label,long since){
        var duration=AiTransfer.duration(a,SystemClock.elapsedRealtime()-since);
        status.setText(a.getString(R.string.ai_stage_elapsed,a.getString(label),duration));
    }

    private void loginStatus(){
        main.removeCallbacks(loginTick);
        if(!signingIn||panel==null)return;
        int label=switch(phase){
            case PREPARE -> R.string.ai_login_prepare;
            case BROWSER -> R.string.ai_login_browser;
            case EXCHANGE -> R.string.ai_login_exchange;
            case VERIFY -> R.string.ai_login_verify;
        };
        showStage(label,phaseStarted);
        if(!a.foreground())return;
        main.postDelayed(loginTick,1000);
    }

    private void signIn(){
        if(a.controls.clicking()||busy()||!a.foreground())return;
        if(!BuildConfig.CHATGPT_PLAN){message(a.getString(R.string.plan_not_available),RED);return;}
        if(assistant.connected()){message(a.getString(R.string.ui_tap_disconnect_on_the_mcp_page),RED);return;}
        if(a.deviceActive()){
            popup=new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_stop_and_sign_in))
                .setMessage(a.getString(R.string.ui_stop_the_native_program_to_protect))
                .setNegativeButton(a.getString(R.string.ui_cancel),null)
                .setPositiveButton(a.getString(R.string.ui_stop_and_login_button),(d,i)->{a.stopButton();signIn();}).show();
            return;
        }
        resetChangedSession();
        if(!canSignIn())return;
        if(auth.signedIn())disclose(true);
        else disk(auth::registrationIndexUnreadable,damaged->{
            if(!canSignIn()||auth.signedIn())return;
            if(damaged){
                accountDialog(new AlertDialog.Builder(a).setTitle(R.string.ui_chatgpt_account)
                    .setMessage(R.string.plan_reset_notice).setNegativeButton(R.string.ui_cancel,null)
                    .setPositiveButton(R.string.plan_forget,(d,i)->{
                        if(canSignIn()&&!auth.signedIn())disk(auth::clearUnreadableRegistrations,ok->
                            a.hint(a.getString(ok?R.string.plan_forgot:R.string.plan_no_change)));
                    }));
            }else disclose(false);
        });
    }

    private boolean canSignIn(){
        return !LocalProfile.active()&&BuildConfig.CHATGPT_PLAN&&ApiVendor.selected==null&&!auth.locked()&&!a.controls.clicking()&&
            panel!=null&&panel.isShown()&&!external&&a.foreground()&&!a.isFinishing()&&!a.isDestroyed()&&
            !busy()&&!assistant.preparing()&&!assistant.connected()&&!a.deviceActive()&&!a.operator.active()&&!AiRequestService.available();
    }
    private void accountDialog(AlertDialog.Builder builder){accountDialog(builder,false);}
    private void accountDialog(AlertDialog.Builder builder,boolean identified){
        var dialog=StudioUi.safeDialog(builder,identified);
        popup=dialog;
        dialog.show();
        for(int which:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL}){
            var button=dialog.getButton(which);
            if(button!=null)button.setFilterTouchesWhenObscured(true);
        }
        if(dialog.getListView()!=null)dialog.getListView().setFilterTouchesWhenObscured(true);
    }
    private void disclose(boolean active){
        if(!canSignIn()||auth.signedIn()!=active)return;
        accountDialog(new AlertDialog.Builder(a).setTitle(R.string.ui_chatgpt_account)
            .setMessage(R.string.plan_disclosure)
            .setNegativeButton(R.string.ui_cancel,null)
            .setPositiveButton(R.string.plan_continue,(d,i)->{
                if(canSignIn()&&auth.signedIn()==active)beginSignIn(active);
            }));
    }
    private void clearPlanCatalog(){
        chatCatalog.clear();
        planInitial="";
        cancelDirectory();
    }
    private void beginSignIn(boolean active){
        clearPlanCatalog();
        selection=Selection.AUTO;
        modelTitle="";
        a.hideKeyboard();
        int id=++attempt;
        signingIn=true;
        phase=ChatGptAuth.Phase.PREPARE;
        phaseStarted=SystemClock.elapsedRealtime();
        progress.setVisibility(View.GONE);
        controls();
        java.util.function.Consumer<ChatGptAuth.Phase> update=next->{
            if(id!=attempt||panel==null||!signingIn)return;
            phase=next;
            phaseStarted=SystemClock.elapsedRealtime();
            controls();
        };
        java.util.function.Consumer<String> complete=error->{
            if(id!=attempt||panel==null)return;
            // Authorization may finish while the browser still has focus.
            // Keep a signed-out draft only on an initial grant. Never carry a
            // previous session's input or selected attachments into another.
            if(!active&&auth.signedIn()){
                displayedSession=auth.sessionRevision();
                feedbackOwner=accountId();
            }
            if(error==null){
                AiRequestService.planChanged();
                clearAccountAccess();
            }
            signingIn=false;
            main.removeCallbacks(loginTick);
            controls();
            if(error!=null)message(error,RED);
            else if(auth.signedIn()&&auth.planGranted()){
                loadHistory();
                AiRequestService.restore(a);
                refreshRequest();
                initialDirectory();
                showWelcome=true;
                welcome();
            }else message(a.getString(R.string.ui_allow_access_to_your_chatgpt_plan),RED);
        };
        auth.signIn(a,update,complete);
    }

    private void welcome(){
        if(LocalProfile.active()||ApiVendor.selected!=null||!showWelcome||!a.foreground()||panel==null||!panel.isShown())return;
        showWelcome=false;
        long session=displayedSession;
        if(LocalProfile.active()||session<0||session!=auth.planSession())return;
        Runnable protect=()->{
            if(panel==null||!a.foreground()||!panel.isShown()||a.controls.clicking()||a.operator.active()
                ||ApiVendor.selected!=null||session!=auth.planSession()||auth.kept())return;
            verifyLogin();
        };
        // The one-time plan notice is informational. Dismissing it never grants background access.
        var prefs=a.getSharedPreferences("studio_settings",0);
        if(prefs.getBoolean("plan_welcome_seen",false)||auth.backgroundChoice()!=null){
            prefs.edit().putBoolean("plan_welcome_seen",true).apply();
            protect.run();
            return;
        }
        accountDialog(new AlertDialog.Builder(a).setTitle(R.string.ui_using_your_chatgpt_plan)
            .setMessage(BuildConfig.PLAY?R.string.play_usage_notice:R.string.ui_eligible_requests_use_your_chatgpt_plan)
            .setPositiveButton(R.string.ui_got_it,null));
        prefs.edit().putBoolean("plan_welcome_seen",true).apply();
        popup.setOnDismissListener(d->main.post(protect));
    }

    // A new or previously declined plan must not inherit permission from a checked app default.
    long backgroundSession(){
        return !LocalProfile.active()&&ApiVendor.selected==null&&!external&&!signingIn
            &&displayedSession>=0&&auth.planSession()==displayedSession?displayedSession:-1;
    }
    boolean changePlanBackground(long session,boolean enabled){
        if(session<0||session!=backgroundSession()||!a.foreground()||a.controls.clicking())return false;
        return auth.setBackground(session,enabled);
    }

    void manageUsage(){
        if(BuildConfig.PLAY){
            new AlertDialog.Builder(a).setTitle(R.string.ui_usage).setMessage(R.string.play_usage_notice)
                .setPositiveButton(R.string.ui_close,null).show();
            return;
        }
        if(ApiVendor.selected!=null){
            String usage=latestUsage.getOrDefault(accountId(),a.getString(R.string.ai_usage_missing));
            StudioUi.safeDialog(new AlertDialog.Builder(a).setTitle(builtin.name()+" · "+a.getString(R.string.ui_usage))
                .setMessage(a.getString(R.string.agent_last_usage)+"\n"+usage+"\n\n"+
                    a.getString(R.string.ui_only_returned_token_usage_is_shown)+builtin.name()+a.getString(R.string.ui_console_suffix))
                .setPositiveButton(R.string.ui_close,null),false).show();
            return;
        }
        if(LocalProfile.active()){localSettings();return;}
        if(needsProvider()){a.hint(a.getString(R.string.ai_choose_api));return;}
        try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(USAGE)));}
        catch(RuntimeException e){a.hint(a.getString(R.string.ui_cannot_open_browser_check_usage_in));}
    }

    static String level(android.content.Context a,String effort){
        return switch(effort){
            case "" -> a.getString(R.string.ui_default);
            case "none" -> a.getString(R.string.ui_off);
            case "minimal" -> a.getString(R.string.ui_minimal);
            case "low" -> a.getString(R.string.ui_low);
            case "medium" -> a.getString(R.string.ui_medium);
            case "high" -> a.getString(R.string.ui_high);
            case "max" -> a.getString(R.string.ui_max);
            case "xhigh" -> a.getString(R.string.ui_extra_high);
            default -> effort;
        };
    }

    private ModelProvider.Factory provider(){
        return builtin.factory();
    }
    // A provider can be selected again, or the same key re-entered, while a dialog is stale.
    private final class ModelScope {
        final ApiVendor vendor=ApiVendor.selected;
        final AiMenus.Provider binding=builtin;
        final long generation=vendor==null?displayedSession:vendor.generation();
        final View composer=send;
        final AgentDriver.Engine driver=engine;
        final boolean chat=previewOnly,image=picture.isChecked(),cli=!chat&&apiCodex(driver);
        List<Model> models(){
            return vendor==null&&image?chatCatalog.getOrDefault(true,List.of()):fullDirectory();
        }
        int issue(String id){
            if(chat)return vendor!=null&&vendor.rejectsChat(id,false)?R.string.engine_model_protocol:0;
            var route=compatibility.get(driver,id);
            if(route==null&&driver==AgentDriver.Engine.DSH)return R.string.dsh_model;
            return route==null?R.string.ai_agent_unavailable:route.issue();
        }
        boolean current(){
            return !modeLocked()&&!a.controls.clicking()&&panel!=null&&panel.isShown()&&send==composer&&
                vendor==ApiVendor.selected&&binding==builtin&&driver==engine&&chat==previewOnly&&image==picture.isChecked()&&
                (vendor==null?usingPlan()&&generation==displayedSession:generation==vendor.generation());
        }
        boolean current(android.content.DialogInterface dialog){
            return popup==dialog&&popup.isShowing()&&current();
        }
    }
    private boolean canList(){
        return !LocalProfile.active()&&configured()&&!signingIn&&
            (ApiVendor.selected!=null||displayedSession==auth.planSession()&&displayedSession>=0);
    }
    private void detachDirectory(){
        listingAccount=null;waitingPicker=null;
        queried="";directoryFailed=false;
    }
    private void cancelDirectory(){
        if(listingAccount!=null&&directoryRequests.remove(queried,listingAccount))listingAccount.close();
        detachDirectory();
    }
    private String directoryTicket(){
        var vendor=ApiVendor.selected;
        return accountId()+"/"+(vendor==null?displayedSession:vendor.generation());
    }
    private void pinModel(Selection chosen,boolean automatic){
        selection=chosen;modelTitle=chosen.slug();automaticModel=automatic;
        if(canList()){
            rememberModel(accountId());
            ModelPreference.write(a,ApiVendor.selected,auth,chosen,automatic);
        }
    }
    private List<Model> fullDirectory(){
        var vendor=ApiVendor.selected;
        return vendor==null?chatCatalog.getOrDefault(false,List.of()):vendor.directory();
    }
    private void updateCompatibility(){
        compatibility.update(a,ApiVendor.selected,fullDirectory());
    }
    private void initializeChoice(){
        if(!canList()||!selection.slug().isEmpty()||a.operator.chatting()||AiRequestService.busy())return;
        var available=fullDirectory();
        if(available.isEmpty())return;
        var saved=ModelPreference.read(a,ApiVendor.selected,auth,available);
        if(saved!=null){
            if(!saved.choice().slug().isEmpty())pinModel(saved.choice(),saved.automatic());
            return;
        }
        String id=defaultModel();
        if(!id.isEmpty()&&available.stream().anyMatch(model->model.slug().equals(id)))pinModel(new Selection(id,""),true);
    }
    private void initialDirectory(){
        if(acp.selected||send==null||!canList()||a.deviceActive()||assistant.connected()||external||a.controls.clicking())return;
        var vendor=ApiVendor.selected;
        var ticket=directoryTicket();
        if(ticket.equals(queried))return;
        cancelDirectory();
        queried=ticket;
        listingAccount=directoryRequests.get(ticket);
        if(listingAccount!=null){updateModelLabel();return;}
        if(vendor!=null&&(vendor==ApiVendor.GLM||vendor.cached()||vendor.attempted())){
            directoryFailed=vendor!=ApiVendor.GLM&&!vendor.cached();
            updateCompatibility();initializeChoice();updateShortcuts();return;
        }
        if(vendor==null&&ChatGptProvider.queried(displayedSession)){
            restorePlan();updateCompatibility();initializeChoice();updateShortcuts();return;
        }
        fetchModels(null);
    }
    private void restorePlan(){
        var data=ChatGptProvider.directory(displayedSession);
        directoryFailed=data==null;
        chatCatalog.clear();planInitial="";
        if(data!=null){
            chatCatalog.put(false,data.text());chatCatalog.put(true,data.image());planInitial=data.initial();
        }
    }
    private void models(){models(false);}
    private void models(boolean refresh){
        if(acp.selected){acp.show();return;}
        if(LocalProfile.active()){localSettings();return;}
        if(send==null||modeLocked()||a.controls.clicking()||!canList())return;
        var scope=new ModelScope();
        var vendor=scope.vendor;
        if(vendor==ApiVendor.GLM){
            chooseModel(scope.models(),scope.image,a.getString(R.string.ui_preset));return;
        }
        if(listingAccount!=null){waitingPicker=scope;return;}
        if(!refresh){showModels(scope);return;}
        if(!readyForRequest(a.getString(R.string.ui_query_models),()->{if(scope.current())models(refresh);}))return;
        fetchModels(scope);
    }
    private void showModels(ModelScope scope){
        var available=scope.models();
        String reason=directoryFailed?a.getString(R.string.ui_cannot_refresh_model_list):
            available.isEmpty()?a.getString(R.string.model_empty):"";
        chooseModel(available,scope.image,reason);
    }
    private void fetchModels(ModelScope picker){
        var vendor=ApiVendor.selected;
        long generation=vendor==null?displayedSession:vendor.generation();
        var ai=provider().open(new ModelProvider.Observer(){});
        if(vendor!=null)vendor.markAttempt(generation);
        String ticket=directoryTicket();
        queried=ticket;
        directoryRequests.put(ticket,ai);
        waitingPicker=picker;listingAccount=ai;
        if(modelPicker!=null)updateModelLabel();
        new Thread(()->{
            boolean ok=false;
            try{
                ai.models(false);ok=true;
            }catch(Exception unavailable){/* No fallback to a bundled or previous account list. */}
            finally{ai.close();}
            final boolean success=ok;
            main.post(()->{
                if(!directoryRequests.remove(ticket,ai))return;
                // Keep the last complete directory for this login on refresh failure. Clearing it
                // would let a manual ID shed restrictions. Re-login already clears the directory.
                if(listingAccount!=ai)return;
                var waiting=waitingPicker;
                listingAccount=null;waitingPicker=null;
                if(panel==null||!canList()||vendor!=ApiVendor.selected||
                        generation!=(vendor==null?displayedSession:vendor.generation()))return;
                directoryFailed=!success;
                if(vendor==null)restorePlan();
                updateCompatibility();
                if(success)initializeChoice();
                if(modelPicker!=null)updateShortcuts();
                if(waiting!=null&&waiting.current())showModels(waiting);
            });
        },"Studio-Models").start();
    }

    private ListAdapter modelRows(String[] labels,int[] issues){
        return new ArrayAdapter<String>(a,android.R.layout.simple_list_item_single_choice,labels){
            @Override public boolean areAllItemsEnabled(){return false;}
            @Override public boolean isEnabled(int i){return issues[i]==0;}
            @Override public View getView(int i,View old,ViewGroup parent){
                var row=(TextView)super.getView(i,old,parent);
                row.setEnabled(isEnabled(i));
                row.setTextColor(isEnabled(i)?INK:MUTED);
                row.setSingleLine(false);row.setEllipsize(null);row.setTextSize(15);
                ui.pad(row,20,12,16,12);
                row.setLayoutParams(new AbsListView.LayoutParams(ui.match,ui.wrap));
                return row;
            }
        };
    }
    private void chooseModel(List<Model> available,boolean image,String source){
        var scope=new ModelScope();
        var vendor=scope.vendor;
        boolean cli=scope.cli;
        updateCompatibility();
        String autoId=defaultModel();
        boolean automatic=!autoId.isEmpty()&&(vendor==null||vendor.listed(autoId))&&available.stream().anyMatch(m->m.slug().equals(autoId)&&
            scope.issue(m.slug())==0);
        int offset=automatic?1:0;
        int custom=vendor==null||!vendor.ready()||!scope.chat&&scope.driver==AgentDriver.Engine.DSH&&vendor!=ApiVendor.GLM?-1:available.size()+offset;
        String[] labels=new String[available.size()+offset+(custom<0?0:1)];
        int[] issues=new int[labels.length];
        if(custom>=0)labels[custom]=a.getString(R.string.ui_custom_model);
        if(automatic)labels[0]=a.getString(R.string.ui_auto_prefix)+autoId;
        int checked=automaticModel&&selection.slug().equals(autoId)&&automatic?0:-1;
        for(int i=0;i<available.size();i++){
            Model m=available.get(i);
            int row=i+offset;
            var route=scope.chat?null:compatibility.get(engine,m.slug());
            int why=scope.issue(m.slug());
            issues[row]=why;
            if(scope.chat&&why!=0||why==R.string.dsh_model||why==R.string.dsh_plan||why==R.string.dsh_other_account||why==R.string.engine_codex_account||why==R.string.engine_codex_claude||
                    why==R.string.runtime_missing||why==R.string.engine_codex_flash_catalog)
                labels[row]=m.slug()+" · "+a.getString(why);
            else if(why!=0)labels[row]=m.slug()+" · "+a.getString(R.string.model_agent_unsupported)+"\n"+a.getString(why);
            else{
                boolean trial=route!=null&&route.trial()||vendor!=null&&vendor.manualOnly(m.slug());
                labels[row]=trial&&(vendor!=ApiVendor.GLM||!scope.chat&&scope.driver==AgentDriver.Engine.DSH)?m.slug()+" · "+a.getString(R.string.model_trial):m.title();
                if(image&&route!=null&&!Boolean.TRUE.equals(route.image()))
                    labels[row]+="\n"+a.getString(route.image()==null?R.string.ui_custom_model_images:R.string.model_no_images);
            }
            if(checked<0&&m.slug().equals(selection.slug()))checked=row;
        }
        String title=vendor==ApiVendor.GLM?a.getString(R.string.ui_glm_models):
            a.getString(R.string.ui_choose_model)+(source.isEmpty()?"":" · "+source);
        var dialog=new AlertDialog.Builder(a).setTitle(title)
            .setNegativeButton(a.getString(R.string.ui_cancel),null);
        if(configured()&&vendor!=ApiVendor.GLM)dialog.setNeutralButton(R.string.ai_refresh_models,(d,i)->{
            if(scope.current(d))models(true);
        });
        boolean plan=usingPlan();
        if(plan){
            long session=displayedSession;
            dialog.setPositiveButton(R.string.plan_active_usage,(d,i)->{
                if(!a.controls.clicking()&&a.foreground()&&usingPlan()&&session==displayedSession)manageUsage();
            });
        }
        if(labels.length==0)dialog.setMessage(image?a.getString(R.string.ui_no_model_supports_this_mode_and):a.getString(R.string.ui_no_compatible_model_switch_modes));
        else{
            if(checked<0&&!selection.slug().isEmpty())a.hint(a.getString(R.string.ui_selection_unavailable_choose_another_model));
            android.content.DialogInterface.OnClickListener select=(d,index)->{
                if(!scope.current(d)){d.dismiss();return;}
                if(issues[index]!=0)return;
                d.dismiss();
                if(index==custom){
                    if(vendor.ready())customModel(scope);
                    else apiSettings();
                }
                else if(automatic&&index==0){
                    if(!autoId.equals(defaultModel())||cli&&codexIssue(new Selection(autoId,""),false,false)!=0){
                        a.hint(a.getString(R.string.ui_selection_unavailable_choose_another_model));return;
                    }
                    pinModel(new Selection(autoId,""),true);
                    controls();
                }else{
                    var chosen=available.get(index-offset);
                    chooseEffort(scope,chosen,false);
                }
            };
            dialog.setSingleChoiceItems(modelRows(labels,issues),checked,select);
        }
        accountDialog(dialog);
        if(plan){
            var usage=popup.getButton(AlertDialog.BUTTON_POSITIVE);
            usage.setFilterTouchesWhenObscured(true);
            a.controls.protect(usage);
        }
    }

    private void customModel(ModelScope scope){
        var id=new EditText(a);
        id.setHint(R.string.ui_model_id);
        id.setSingleLine(true);
        id.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        id.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        id.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        id.setSaveEnabled(false);id.setFilterTouchesWhenObscured(true);
        a.controls.protect(id);
        var box=ui.box(true,0);ui.pad(box,22,4,22,0);
        box.addView(id,ui.params(-1,ui.wrap));
        accountDialog(new AlertDialog.Builder(a).setTitle(R.string.ui_custom_model)
            .setMessage(a.getString(R.string.ui_custom_model_notice,scope.vendor.title)+
                (scope.cli&&scope.vendor!=ApiVendor.GLM?"\n\n"+a.getString(R.string.model_trial_notice):"")).setView(box)
            .setNegativeButton(R.string.ui_cancel,null).setPositiveButton(R.string.ui_ok,null));
        var dialog=popup;
        var ok=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        a.controls.protect(ok);
        ok.setOnClickListener(v->{
            if(!scope.current(dialog)){dialog.dismiss();return;}
            var entry=scope.vendor.custom(id.getText().toString().strip());
            if(entry==null){id.setError(a.getString(R.string.ui_custom_model_invalid));return;}
            if(!scope.cli&&scope.vendor.rejectsChat(entry.model().slug(),!scope.chat)){
                id.setError(a.getString(R.string.engine_model_protocol));return;
            }
            if(!entry.usable(scope.image,!scope.chat)){
                id.setError(a.getString(scope.image&&!Boolean.TRUE.equals(entry.image())?
                    R.string.ui_custom_model_images:R.string.ui_custom_model_tools));
                return;
            }
            if(!scope.chat){
                int reason=CodexDriver.unavailable(a,scope.driver,scope.vendor,new Selection(entry.model().slug(),""),true);
                if(reason!=0){id.setError(a.getString(reason));return;}
            }
            dialog.dismiss();
            chooseEffort(scope,entry.model(),true);
        });
    }

    private void chooseEffort(ModelScope scope,Model model,boolean custom){
        boolean dsh=!scope.chat&&scope.driver==AgentDriver.Engine.DSH;
        var efforts=dsh?model.efforts().stream().filter(e->scope.vendor!=null&&DshRoute.valueOf(scope.vendor.name()).effort(e)!=null).toList():scope.cli?
            model.efforts().stream().filter(e->scope.vendor.codexAllowed(model.slug(),e,custom)).toList():model.efforts();
        if(efforts.isEmpty()){
            setModel(scope,model,"",custom);
            return;
        }
        String[] labels=new String[efforts.size()+1];
        String initial=model.defaultEffort();
        if(dsh&&scope.vendor!=ApiVendor.DEEPSEEK)initial="";
        else if(dsh&&initial.isEmpty())initial="high";
        labels[0]=a.getString(R.string.ui_provider_default)+(efforts.contains(initial)?" · "+level(a,initial):"");
        int checked=0;
        for(int i=0;i<efforts.size();i++){
            String value=efforts.get(i);
            labels[i+1]=level(a,value)+"  ("+value+")";
            if(model.slug().equals(selection.slug())&&value.equals(selection.effort()))checked=i+1;
        }
        accountDialog(new AlertDialog.Builder(a).setTitle(codexTitle(model.slug(),model.title())+
            a.getString(R.string.ui_reasoning_effort_nhigher_levels_usually_take))
            .setSingleChoiceItems(labels,checked,(d,index)->{
                if(!scope.current(d)){d.dismiss();return;}
                d.dismiss();
                setModel(scope,model,index==0?"":efforts.get(index-1),custom);
            }).setNegativeButton(R.string.ui_cancel,null));
    }

    private void setModel(ModelScope scope,Model model,String effort,boolean custom){
        if(!scope.current())return;
        var chosen=new Selection(model.slug(),effort);
        int reason=scope.cli?codexIssue(chosen,false,custom):0;
        if(reason!=0){a.hint(a.getString(reason));return;}
        if(custom&&!scope.vendor.rememberCustom(model.slug())){
            a.hint(a.getString(R.string.ui_custom_model_invalid));return;
        }
        if(custom)updateCompatibility();
        pinModel(chosen,false);
        controls();
    }

    private void verifyLogin(){
        if(!BuildConfig.CHATGPT_PLAN||busy()||!a.foreground())return;
        if(auth.cleanupPending()){accounts();return;}
        if(!readyForRequest(a.getString(R.string.ui_verify_sign_in),this::verifyLogin))return;
        boolean locked=auth.locked();
        auth.authenticate(a,ok->{
            if(panel==null)return;
            if(ok&&locked){
                // This unlock has its own directory generation but the same unsent draft.
                clearPlanCatalog();
                displayedSession=auth.sessionRevision();
                feedbackOwner=accountId();
            }
            if(send==null)compose(false,false);
            controls();
            if(ok){
                if(locked){loadHistory();initialDirectory();}
                message(locked?a.getString(R.string.ui_unlocked):a.getString(R.string.ui_stay_signed_in_enabled_use_device),MINT);
                AiRequestService.restore(a);
                refreshRequest();
            }else message(locked?a.getString(R.string.ui_locked_retry_or_clear_the_local):
                a.getString(R.string.ui_set_a_secure_screen_lock_and),RED);
        });
    }

    private boolean canClearPreviousLogin(){
        return !BuildConfig.CHATGPT_PLAN&&!a.controls.clicking()&&a.foreground()&&!busy()&&
            !a.operator.active()&&!AiRequestService.available()&&auth.signedIn();
    }
    private void clearPreviousLogin(){
        if(!canClearPreviousLogin())return;
        accountDialog(new AlertDialog.Builder(a).setTitle(R.string.ui_chatgpt_account)
            .setMessage(a.getString(R.string.ai_clear_previous_plan)+a.getString(R.string.ui_sign_out_notice))
            .setNegativeButton(R.string.ui_cancel,null)
            .setPositiveButton(R.string.ui_clear_local_login,(d,i)->{
                if(!canClearPreviousLogin())return;
                signOut();
            }));
    }
    private void signOut(){
        var previous=AiHistory.forSignOut(a);
        disk(()->{
            boolean removed=auth.signOut();
            if(previous.identified())previous.clear();
            return removed;
        },removed->{
            resetChangedSession();
            a.hint(a.getString(!removed?R.string.plan_remove_failed:previous.identified()?
                R.string.ui_signed_out:R.string.plan_owner_unknown));
        });
    }
    private void accounts(){
        if(a.controls.clicking()||!auth.signedIn())return;
        String state=auth.locked()?a.getString(R.string.ui_locked_clearing_local_data_does_not):
            auth.kept()?a.getString(R.string.ui_stay_signed_in_enabled_authenticate_after):
            a.getString(R.string.ui_stay_signed_in_keeps_encrypted_login);
        if(!a.foreground()||busy()||a.operator.active()||AiRequestService.available())return;
        String identity=auth.locked()?"":auth.label();
        var dialog=new AlertDialog.Builder(a).setTitle(identity.isEmpty()?a.getString(R.string.ui_chatgpt_account):identity)
            .setMessage(state+a.getString(R.string.ui_sign_out_notice))
            .setPositiveButton(auth.locked()?a.getString(R.string.ui_clear_local_login):a.getString(R.string.ui_sign_out),(d,i)->{
                if(a.controls.clicking()||!a.foreground()||ApiVendor.selected!=null||busy()||
                        a.operator.active()||AiRequestService.available())return;
                signOut();
            }).setNegativeButton(a.getString(R.string.ui_back),null);
        if(!auth.cleanupPending()&&(!auth.kept()||auth.locked()))dialog.setNeutralButton(auth.locked()?a.getString(R.string.ui_unlock):a.getString(R.string.ui_stay_signed_in),(d,i)->verifyLogin());
        accountDialog(dialog,!identity.isEmpty());
    }

    private void cancelLogin(){
        if(!signingIn)return;
        ++attempt;
        signingIn=false;
        main.removeCallbacks(loginTick);
        auth.cancel();
    }

    private boolean readyForRequest(String purpose,Runnable proceed){
        if(assistant.connected()){message(a.getString(R.string.ui_tap_disconnect_on_the_mcp_page),RED);return false;}
        if(!a.deviceActive())return true;
        popup=new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_stop_program_and)+purpose+"？")
            .setMessage(a.getString(R.string.ui_to_protect_your_account_using)+builtin.name()+a.getString(R.string.ui_requires_stopping_the_program_selected_screenshots))
            .setNegativeButton(a.getString(R.string.ui_cancel),null)
            .setPositiveButton(a.getString(R.string.ui_stop_and)+purpose,(d,i)->{
                if(panel==null||!panel.isShown()||!a.foreground())return;
                a.stopButton();
                proceed.run();
            }).show();
        return false;
    }

    private AiPackage externalSelection(){
        if(!external||busy()||assistant.preparing()||!a.foreground()||sharing!=null)return null;
        if(screenshot.preparing()){a.hint(a.getString(R.string.ui_preparing_screenshot));return null;}
        String prompt=input.getText().toString();
        if(!a.skillPanel.mentionsReady(prompt,ProjectSkills.Use.SHARE,this::attachmentsChanged))return null;
        try{return a.skills.share(a.current(),code.isChecked(),prompt,log.isChecked()?a.debugText():"",screenshot.selected());}
        catch(java.io.IOException e){a.hint(e.getMessage());return null;}
    }
    private void importReply(){
        if(!external||busy()||assistant.preparing()||!a.foreground())return;
        a.hideKeyboard();
        popup=new AiExchangeDialog(a,ui,assistant,a.getString(R.string.ui_import_ai_reply)).reply();
    }
    void share(AiPackage selection,String reason){
        a.hideKeyboard();
        if(sharing!=null)sharing.close();
        var sheet=new AiExchangeDialog(a,ui,assistant,a.getString(R.string.ui_share_with_external_ai));
        sharing=sheet;
        sheet.share(selection,external&&ui.onPage(Page.AI)?screenshot:null,reason,()->{
            if(sharing==sheet)sharing=null;
        });
    }
    // Only a person can change the scope of a request. Before starting either Agent, offer
    // a separate text path when its known input constraints exclude the selected pictures.
    private boolean reviewImages(String prompt,Selection requested){
        var vendor=ApiVendor.selected;
        if(vendor==null||LocalProfile.active()||screenshot.selected().isEmpty())return false;
        var scope=new ModelScope();
        String id=requested.slug();
        var entry=vendor.entry(id);
        if(entry==null||!entry.usable(false,true)||Boolean.TRUE.equals(entry.image()))return false;
        if(scope.cli&&codexIssue(requested,false,false)!=0)return false;
        var selectionBefore=selection;
        var pictures=screenshot.selected();
        var project=a.current().copy();
        var grant=sendScope();
        int epoch=assistant.grantEpoch();
        boolean includeCode=code.isChecked(),includeLog=log.isChecked();
        var dialog=new AlertDialog.Builder(a).setTitle(id)
            .setMessage(a.getString(entry.image()==null?R.string.ui_custom_model_images:R.string.model_no_images)
                +"\n\n"+a.getString(R.string.model_without_images))
            .setNegativeButton(R.string.ui_cancel,null)
            .setNeutralButton(R.string.ui_choose_model,(d,i)->{
                if(scope.current(d))models();
            });
        dialog.setPositiveButton(R.string.model_send_without_images,(d,i)->{
            if(!scope.current(d)||!selectionBefore.equals(selection)||pictures!=screenshot.selected()||
                !prompt.equals(input.getText().toString().strip())||!requested.equals(selection)||
                !a.unchanged(project)||grant==null||!grant.equals(sendScope())||epoch!=assistant.grantEpoch()||
                includeCode!=code.isChecked()||includeLog!=log.isChecked()||!entry.equals(vendor.entry(id))){
                a.hint(a.getString(R.string.ui_project_or_access_changed_verify_again));return;
            }
            String note=a.getString(R.string.model_omitted_images_note);
            String limited=prompt+"\n\n"+note;
            input.setText(limited);
            if(!limited.contentEquals(input.getText())){input.setText(prompt);return;}
            screenshot.clear();
            submit();
        });
        accountDialog(dialog);
        a.controls.protect(popup.getButton(AlertDialog.BUTTON_POSITIVE));
        return true;
    }

    private void submit(){
        if(a.controls.clicking()||!a.foreground())return;
        if(a.components.probing()){a.hint(a.getString(R.string.component_connecting));return;}
        if(external){
            var selection=externalSelection();
            if(selection!=null)share(selection,"");
            return;
        }
        if(busy()||!a.foreground())return;
        if(!acp.selected&&LocalProfile.active()&&!screenshot.selected().isEmpty()){a.hint(a.getString(R.string.local_unsupported));return;}
        if(screenshot.preparing()){a.hint(a.getString(R.string.ui_preparing_screenshot));return;}
        String prompt=input.getText().toString().strip();
        if(prompt.isEmpty()){input.requestFocus();a.hint(a.getString(R.string.ui_enter_a_request_first));return;}
        if(a.operator.chatting()){
            if(acp.selected){if(a.operator.add(prompt,screenshot.selected())){input.setText("");screenshot.clear();}return;}
            addToTask(prompt);
            return;
        }
        if(acp.selected){
            if(!acp.current()){acp.show();return;}
            if(!screenshot.selected().isEmpty()&&!acp.acceptsImages()){a.hint(a.getString(R.string.ai_images_no_vision));return;}
            if(a.operator.requestAcp(acp.task(),prompt,screenshot.selected(),code.isChecked(),log.isChecked())){
                input.setText("");code.setChecked(false);log.setChecked(false);screenshot.clear();
            }
            return;
        }
        if(!configured()){controls();return;}
        if(!LocalProfile.active()){
            if(!canList()){controls();return;}
            if(listingAccount!=null){a.hint(a.getString(R.string.model_fetching));return;}
            var id=selection.slug();
            if(id.isEmpty()||fullDirectory().stream().noneMatch(model->model.slug().equals(id))){
                a.hint(a.getString(R.string.model_missing));models();return;
            }
            updateCompatibility();
            var scope=new ModelScope();
            int why=scope.issue(id);
            if(why!=0){
                if(why==R.string.runtime_missing&&ComponentManager.enabled()){a.components.required("runtime",why);return;}
                a.hint(a.getString(why));
                if(why!=R.string.runtime_missing)chooseModel(scope.models(),scope.image,a.getString(why));
                return;
            }
        }
        if(assistant.connected()){message(a.getString(R.string.ui_disconnect_external_ai_first),RED);return;}
        if(!a.skillPanel.mentionsReady(prompt,ProjectSkills.Use.ATTACH,this::attachmentsChanged))return;
        if(previewOnly){submitPreview(prompt);return;}
        var resolved=selection;
        if(reviewImages(prompt,resolved))return;
        if(apiCodex(engine)){
            var scope=new ModelScope();
            int why=codexIssue(resolved,scope.image,false);
            if(why!=0){
                if(why==R.string.runtime_missing){a.components.required("runtime",why);return;}
                chooseModel(scope.models(),scope.image,a.getString(why));
                return;
            }
        }
        a.operator.request(prompt,provider(),resolved,screenshot.selected(),code.isChecked(),log.isChecked(),()->{
            input.setText("");code.setChecked(false);log.setChecked(false);screenshot.clear();
        });
    }

    private void addToTask(String prompt){
        var task=a.operator.conversation();
        var images=screenshot.selected();
        var scope=sendScope();
        if(scope==null||task==null)return;
        Runnable add=()->{
            if(a.controls.clicking()||!a.foreground()||a.operator.conversation()!=task||
                    !scope.equals(sendScope())||!images.equals(screenshot.selected()))return;
            if(a.operator.add(prompt,images)){
                input.setText("");
                screenshot.clear();
            }
        };
        if(images.isEmpty()||a.operator.selectedImagesAllowed()||policyMode.covers(automaticScope,scope)){add.run();return;}
        if(!a.operator.canSee()){a.hint(a.getString(R.string.ai_images_no_vision));return;}
        // The task was authorized without personal images. Allow this expansion
        // only for this session, never silently change the saved approval scope.
        var dialog=StudioUi.safeDialog(new AlertDialog.Builder(a).setMessage(a.getString(R.string.ai_images_more,images.size(),builtin.name()))
            .setNegativeButton(R.string.ui_cancel,null).setPositiveButton(R.string.ui_send,(d,i)->add.run()),false);
        popup=dialog;
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    private void submitPreview(String prompt){
        if(!readyForRequest(a.getString(R.string.ui_send),this::submit))return;
        boolean includeCode=code.isChecked();
        if(draft!=null&&(!replyScope.equals(a.current().key())||draftThread==null||draftThread.workspace()!=workspace)){
            message(a.getString(R.string.ui_workspace_changed_or_busy),RED);return;
        }
        Project p=includeCode?(draft==null?a.current():draft).copy():null;
        String logs=log.isChecked()?a.debugText():"";
        if(LocalProfile.active())logs=LocalContext.excerpt(logs);
        Project current=a.current();
        // A follow-up on a preview still describes the snapshot that produced it.
        // Editing the workspace in the meantime must not remove the replacement warning.
        String revision=draft!=null?replyRevision:current.id();
        String state=includeCode&&draft==null?a.status().toString():"";
        org.json.JSONArray selected;
        try{selected=a.skills.attached(current,ProjectSkills.Use.ATTACH,true,Project.SOURCE_LIMIT);}
        catch(java.io.IOException e){a.hint(e.getMessage());return;}
        var request=new AiRequestService.Request(prompt,p,state,logs,screenshot.selected(),provider(),selection,
            modelTitle,current.key(),revision,history.begin(current.key()),selected,workspace,draft,
            draft!=null&&draftThread.bound());
        a.hideKeyboard();
        if(!AiRequestService.send(a,request)){
            message(a.getString(R.string.ui_cannot_start_background_transfer_try_again),RED);
            return;
        }
        speech.stop();
        controls();
        refreshRequest();
    }

    // The page observes work. Closing it never owns the lifetime of a submitted turn.
    private void refreshRequest(){
        main.removeCallbacks(tick);
        if(panel==null||!AiRequestService.available())return;
        if(AiRequestService.available()){
            external=false;previewOnly=true;
            var request=AiRequestService.request();
            if(request!=null&&send!=null&&request.scope().equals(a.current().key())){
                // A turn can still be in flight when the editor returns to the foreground.
                if(a.foreground())awaitingReply=true;
                if(!input.getText().toString().equals(request.prompt()))input.setText(request.prompt());
                selection=request.choice();
                modelTitle=request.modelTitle();
            }
            if(send!=null)controls();
        }
        elapsed();
    }

    private void elapsed(){
        main.removeCallbacks(tick);
        if(!a.foreground()||panel==null||send==null)return;
        if(!AiRequestService.busy()){
            if(!ui.onPage(Page.AI))return;
            var reply=AiRequestService.take(history);
            if(reply==null)return;
            // Only a new foreground turn can auto-play. Recovered and reopened replies stay silent.
            boolean fresh=awaitingReply;
            awaitingReply=false;
            previewOnly=!reply.agent();
            controls();
            if(reply.error()!=null){
                // Put recovery details above the draft, where the IME cannot hide them.
                a.hideKeyboard();
                body.removeView(progress);
                body.addView(progress,0,ui.params(ui.match,ui.wrap));
                if(!reply.message().isEmpty()&&reply.scope().equals(a.current().key())&&input.length()==0)
                    input.setText(reply.message());
                failed(reply.error());
            }else{
                replyScope=reply.scope();
                replyRevision=reply.revision();
                draftThread=reply.transcript();
                showResult(reply.message(),reply.project(),reply.model(),fresh);
            }
            return;
        }
        var status=AiRequestService.status();
        if(status==null)this.status.setText(a.getString(R.string.ui_reading_last_reply));
        else showTransfer(status);
        main.postDelayed(tick,1000);
    }

    private void failed(Exception e){
        String text=e instanceof ModelProvider.Failure failure?failure.display(a::getString):e.getMessage();
        if(!(e instanceof IOException)||text==null||text.isBlank())text=a.getString(R.string.ui_request_failed_check_your_connection_and);
        if(ApiVendor.selected==null&&e instanceof ModelProvider.Failure f&&f.reason==ModelProvider.Reason.QUOTA){
            message(text,RED);
            if(panel==null||!panel.isShown()||!a.foreground())return;
            popup=new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_chatgpt_usage_limit))
                .setMessage(a.getString(R.string.ui_check_your_plan_or_app_limits))
                .setPositiveButton(a.getString(R.string.ui_manage_usage),(d,i)->manageUsage()).setNegativeButton(a.getString(R.string.ui_close),null).show();
        }else if(e instanceof java.net.SocketTimeoutException)message(a.getString(R.string.ui_request_timed_out_retry_later),RED);
        else if(e instanceof java.net.UnknownHostException)message(a.getString(R.string.ui_cannot_connect_to_openai_check_your),RED);
        else message(text,RED);
    }

    private void conversationControls(){
        if(historyButton==null){
            historyButton=icon(a.getString(R.string.ui_chat_history),"history",LILAC,v->historyList());
            newButton=icon(a.getString(R.string.ui_new_chat),"compose",MINT,v->{
                if(needsProvider())providers();else beginConversation("",null);
            });
            a.controls.protect(historyButton);a.controls.protect(newButton);
            head.addView(historyButton,head.indexOfChild(account),ui.params(42,42));
            head.addView(newButton,head.indexOfChild(account),ui.params(42,42));
        }
        updateConversationControls();
    }

    private void updateConversationControls(){
        boolean visible=!external&&(send==null||!progressActive());
        for(var item:List.of(historyButton,newButton)){
            item.setVisibility(visible?View.VISIBLE:View.GONE);
            item.setEnabled(!busy());
            item.setAlpha(busy()?.5f:1);
        }
        if(send==null)updateShortcuts();
    }

    private void beginConversation(String id,org.json.JSONArray rows){
        if(busy())return;
        if(!id.isEmpty()&&id.equals(history.selected(a.current().key()))&&history.enabled()&&send!=null&&draft==null){
            // Keep unsent input and live turns, which can already be in the saved transcript.
            if(feed.empty())feed.history(rows);
            feed.display(external,previewOnly);
            feed.reveal();
            return;
        }
        a.operator.forgetPreview();
        a.operator.browser.pages.forgetContinuation();
        history.select(a.current().key(),id);
        if(!id.isEmpty())history.enabled(true);
        draft=null;
        lastSummary=lastModel="";
        compose(false,false,rows);
        message(id.isEmpty()?a.getString(R.string.ui_starting_without_previous_messages):a.getString(R.string.ui_switched_chats_recent_messages_will_be),MINT);
    }

    private <T> void disk(java.util.concurrent.Callable<T> work,java.util.function.Consumer<T> done){
        if(historyBusy)return;
        historyBusy=true;
        View original=panel;
        if(send!=null)controls();else updateConversationControls();
        AiRequestService.DISK.execute(()->{
            T value=null;
            try{value=work.call();}catch(Exception ignored){}
            T result=value;
            main.post(()->{
                historyBusy=false;
                if(panel==null||a.isDestroyed())return;
                if(send!=null)controls();else updateConversationControls();
                if(panel!=original||!a.foreground()||!panel.isShown())return;
                if(result==null)a.hint(a.getString(R.string.ui_cannot_update_local_chats_retry));
                else done.accept(result);
            });
        });
    }

    private void historyList(){
        if(needsProvider()){providers();return;}
        if(ApiVendor.selected!=null&&!configured()){apiSettings();return;}
        if(busy())return;
        speech.stop();
        a.hideKeyboard();
        disk(history::list,items->{
            var dialog=new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_chat_history))
                .setNegativeButton(a.getString(R.string.ui_close),null)
                .setNeutralButton(a.getString(R.string.ui_clear_history),(d,i)->confirmDelete(null));
            if(items.isEmpty())dialog.setMessage(history.enabled()?a.getString(R.string.ui_no_completed_chats):a.getString(R.string.ui_enable_history_in)+builtin.name()+a.getString(R.string.ui_settings_under_remember_chats));
            else{
                String selected=history.selected(a.current().key());
                String[] labels=items.stream().map(e->(selected.equals(e.id())?a.getString(R.string.ui_current):"")+
                    e.title()+"\n"+android.text.format.DateFormat.format("yyyy-MM-dd HH:mm",e.time())+
                    "   ·   "+e.count()+a.getString(R.string.ui_turns)).toArray(String[]::new);
                dialog.setAdapter(new ArrayAdapter<String>(a,android.R.layout.simple_list_item_1,labels){
                    @Override public View getView(int i,View old,ViewGroup parent){
                        TextView label=(TextView)super.getView(i,old,parent);
                        label.setSingleLine(false);label.setEllipsize(null);label.setTextSize(15);
                        label.setTextColor(selected.equals(items.get(i).id())?MINT:INK);
                        ui.pad(label,22,12,22,12);
                        label.setLayoutParams(new AbsListView.LayoutParams(ui.match,ui.wrap));
                        return label;
                    }
                },(d,i)->historyDetail(items.get(i)));
            }
            popup=dialog.show();
        });
    }

    private void historyDetail(AiHistory.Entry entry){
        if(entry.count()==0){confirmDelete(entry.id());return;}
        disk(()->history.turns(entry.id()),rows->{
            ScrollView view=new ScrollView(a);
            var transcript=new ChatFeed(a,ui,view,null,speech);
            ui.pad(transcript.view,18,10,18,6);
            view.addView(transcript.view);
            transcript.history(rows);
            popup=new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_history)+entry.count()+a.getString(R.string.ui_turns)).setView(view)
                .setOnDismissListener(d->speech.stop())
                .setNegativeButton(a.getString(R.string.ui_back),(d,i)->historyList())
                .setNeutralButton(a.getString(R.string.ui_delete),(d,i)->confirmDelete(entry.id()))
                .setPositiveButton(history.enabled()?a.getString(R.string.ui_continue_chat):a.getString(R.string.ui_enable_history_and_continue),(d,i)->beginConversation(entry.id(),rows)).show();
        });
    }

    private void confirmDelete(String id){
        popup=new AlertDialog.Builder(a).setTitle(id==null?a.getString(R.string.ui_clear_all_history):a.getString(R.string.ui_delete_chat))
            .setMessage((id==null?a.getString(R.string.ui_remove_all_local_chats_and_current):a.getString(R.string.ui_remove_this_chat_from_this_device))+
                a.getString(R.string.ui_this_cannot_be_undone_projects_and))
            .setNegativeButton(a.getString(R.string.ui_cancel),null).setPositiveButton(id==null?a.getString(R.string.ui_clear_all):a.getString(R.string.ui_confirm_delete),
                (d,i)->clearConversations(id)).show();
    }

    private void clearConversations(String id){
        boolean reset=id==null||id.equals(history.selected(a.current().key()));
        disk(()->{
            if(id==null)history.clear();else history.delete(id);
            return true;
        },ok->{
            if(reset){
                a.operator.forgetPreview();
                a.operator.browser.pages.forgetContinuation();
                draft=null;
                lastSummary=lastModel="";
                compose(false,false);
            }
            a.hint(id==null?a.getString(R.string.ui_local_history_cleared):a.getString(R.string.ui_chat_deleted));
        });
    }

    private void applyPreview(Project p){
        if(draft!=p||draftThread==null||a.controls.clicking())return;
        Project current=a.current();
        boolean matches=draftThread.workspace()==workspace&&replyScope.equals(current.key())&&replyRevision.equals(current.id());
        String id=matches?history.selected(replyScope):"";
        var proposal=new Project.Incoming(p,draftThread.edits(),lastSummary);
        a.reviewChat(proposal,draftThread.bound(),matches,()->{
            if(!id.isEmpty()&&history.enabled())history.select(p.key(),id);
        });
    }

    private void inspectFile(View button,String name,String value){
        if(a.controls.clicking()||!a.foreground()||!button.isEnabled())return;
        Project shown=draft;
        button.setEnabled(false);
        AiRequestService.DISK.execute(()->{
            try{
                var bitmap=ProjectStorage.thumbnail(value,ProjectStorage.bounds(name,value),AiImage.EDGE);
                AiImage image;
                try{image=AiImage.freeze(name,bitmap);}finally{bitmap.recycle();}
                main.post(()->{
                    button.setEnabled(true);
                    if(shown==draft&&button.isAttachedToWindow())image.inspect(a);
                });
            }catch(Exception e){main.post(()->{
                button.setEnabled(true);
                if(shown==draft&&button.isAttachedToWindow())a.hint(a.getString(R.string.ui_binary_asset_studio)+name);
            });}
        });
    }
    private void filePreview(LinearLayout files,String name,String source){
        TextView file=ui.label(name,13,MINT,true);
        ui.pad(file,10,0,10,0);
        files.addView(file,ui.params(ui.match,38));
        TextView content=ui.label("",12,INK,false);
        if(Project.binaryFile(name)){
            content.setText(Project.sharedLibrary(name)?"Android .so · "+name.split("/")[3]:a.getString(R.string.ui_binary_asset_studio)+Project.assetSymbol(name));
            ui.pad(content,10,0,10,4);files.addView(content,ui.params(ui.match,34));
            if(Project.imageFile(name))files.addView(ui.action(a.getString(R.string.ai_picture_local),LILAC,"",
                v->inspectFile(v,name,source)),ui.params(ui.match,44));
            return;
        }
        content.setSingleLine(false);
        content.setEllipsize(null);
        content.setTypeface(Typeface.MONOSPACE);
        content.setTextIsSelectable(true);
        ui.pad(content,10,0,10,11);
        files.addView(content,ui.params(ui.match,ui.wrap));
        // Avoid laying out an entire native source file when opening the preview.
        TextView more=ui.action(a.getString(R.string.ui_show_source),LILAC,"",null);
        Runnable reveal=()->{
            int end=Math.min(content.length()+8192,source.length());
            if(end<source.length()&&Character.isLowSurrogate(source.charAt(end)))end--;
            content.setText(source.substring(0,end));
            more.setVisibility(end==source.length()?View.GONE:View.VISIBLE);
        };
        more.setOnClickListener(v->reveal.run());
        files.addView(more,ui.params(ui.match,44));
        reveal.run();
    }

    private void showResult(String summary,Project p,String model,boolean fresh){
        lastSummary=summary;
        lastModel=model;
        draft=p;
        send=null;
        if(screenshot!=null){screenshot.clear();screenshot=null;}
        body.removeAllViews();
        resetComposer();
        scroll.scrollTo(0,0);
        conversationControls();
        entry.setBackground(null);ui.pad(entry,0,0,0,0);
        updateShortcuts();fitComposer();
        boolean sameProject=replyScope.equals(a.current().key());
        if(sameProject&&draftThread!=null){
            feed=new ChatFeed(a,ui,scroll,null,speech);
            feedbackOwner=accountId();
            body.addView(feed.view,ui.params(ui.match,ui.wrap));
            feed.beforeAnswer(draftThread);
        }
        if(!model.isBlank())paragraph(model,12,MUTED);
        if(!sameProject)paragraph(a.getString(R.string.ui_this_reply_is_for_another_project),13,LILAC);
        TextView answer=paragraph(summary.isBlank()?(p==null?a.getString(R.string.ui_no_text_reply):a.getString(R.string.ui_project_generated_review_the_source)):summary,15,INK);
        answer.setTextIsSelectable(true);
        answer.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){
            public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob){
                v.removeOnLayoutChangeListener(this);
                v.post(()->{if(v.getParent()==body&&scroll!=null)scroll.scrollTo(0,Math.max(0,v.getTop()-ui.dp(34)));});
            }
        });
        speech.add(body,summary,fresh&&sameProject);
        if(p!=null){
            paragraph(p.name+"  ·  "+a.getResources().getQuantityString(R.plurals.file_count,p.files.size(),p.files.size()),14,MINT);
            LinearLayout files=ui.box(true,BG);
            files.setVisibility(View.GONE);
            TextView preview=ui.action(a.getString(R.string.ui_show_source_action),LILAC,"",null);
            preview.setOnClickListener(v->{
                boolean open=files.getVisibility()!=View.VISIBLE;
                if(open&&files.getChildCount()==0)
                    p.files.forEach((name,source)->filePreview(files,name,source));
                files.setVisibility(open?View.VISIBLE:View.GONE);
                preview.setText(open?a.getString(R.string.ui_hide_source):a.getString(R.string.ui_show_source_action));
                preview.setContentDescription(preview.getText());
            });
            LinearLayout actions=ui.box(false,PANEL);
            actions.addView(preview,ui.weight(true,1.35f));
            if(sameProject&&draftThread!=null&&draftThread.workspace()==workspace)actions.addView(ui.action(a.getString(R.string.ui_keep_editing),LILAC,"",v->compose(true,false)),ui.weight(true,1));
            else actions.addView(ui.action(a.getString(R.string.ui_ask_about_project),LILAC,"",v->currentQuestion()),ui.weight(true,1));
            body.addView(actions,ui.params(ui.match,44));
            body.addView(files,ui.params(ui.match,ui.wrap));
            button(a.getString(R.string.ui_discard),false,()->{
                currentQuestion();
                a.hint(a.getString(R.string.ui_preview_discarded_project_unchanged));
            });
            button(a.getString(R.string.ui_apply_to_editor),true,()->applyPreview(p));
        }else{
            button(sameProject?a.getString(R.string.ui_ask_more):a.getString(R.string.ui_ask_about_project),true,this::currentQuestion);
        }
    }

    private void currentQuestion(){
        draft=null;
        lastSummary=lastModel=replyScope=replyRevision="";
        compose(false,false);
    }

    void onPause(){
        maskApiKey();
        speech.stop();awaitingReply=false;main.removeCallbacks(tick);main.removeCallbacks(loginTick);menus.dismiss();
        // Keep the login's single directory request alive across transient system overlays.
        AiRequestService.paused();
    }
    void disconnectAcp(){acp.close();}
    void close(){
        // A project reload rebuilds the page, but keeps the editor-owned connection.
        acp.resetPage();
        maskApiKey();
        speech.stop();awaitingReply=false;
        menus.dismiss();
        promptsByAccount.clear();
        draft=null;
        draftThread=null;
        lastSummary=lastModel="";
        showWelcome=false;
        panel=null;feed=null;
        apiKeys.cancel();cancelLogin();auth.cancelUnlock();cancelDirectory();
        for(var pending:directoryRequests.values())pending.close();
        directoryRequests.clear();
        if(popup!=null){popup.dismiss();popup=null;}
        send=null;
        if(screenshot!=null){screenshot.clear();screenshot=null;}
        if(sharing!=null){sharing.close();sharing=null;}
        accessPage=null;
        showingMcp=showingFunctions=false;
        access=null;routes=null;builtinTab=speaker=null;
        policy=reconnect=modePicker=approval=externalTab=exchangeTab=quickCopy=voice=attach=attachmentSummary=skillShare=null;
        historyButton=newButton=null;
        account=progress=send=cancel=null;
        body=head=dock=entry=activity=footer=options=null;
        input=null;
        modelPicker=null;
        picture=log=code=null;
        scroll=null;
    }
}
