package dev.vklab.lab;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.widget.*;
import android.text.InputFilter;
import java.io.*;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.*;
import static dev.vklab.lab.StudioUi.*;

final class Assistant {
    private final StudioActivity a;
    private final StudioUi ui;
    private final McpSession session;
    private final LocalBridge local;
    final CodexPanel codex;
    private boolean opening,expiredNotice;
    // One in-memory decision, consumed by the first authenticated MCP peer only.
    private record McpGrant(McpRoute route,Approval mode,Project origin,Project snapshot){}
    private McpGrant pendingMcp;
    boolean mcp(){return session.route!=null;}
    private boolean valid(McpGrant grant,McpRoute route){
        return grant!=null&&session.owner==this&&grant.route()==route&&grant.mode()==a.approvalMode()
            &&grant.origin()==a.current()&&a.unchanged(grant.snapshot());
    }
    void approvalChanged(){
        if(pendingMcp!=null)close();
    }
    private String cutoff(){
        return new java.text.SimpleDateFormat("MM-dd HH:mm:ss z",Locale.getDefault()).format(new Date(local.expires()*1000));
    }
    private void showExpiry(){
        if(expiredNotice&&inForeground()){expiredNotice=false;a.hint(a.getString(R.string.ui_mcp_invitation_expired_start_again_and));}
    }
    private int epoch;
    int grantEpoch(){return epoch;}
    private boolean verified(){
        return session.owner==this&&!session.restoring&&session.project!=null&&session.project.equals(Project.key(a.projectName()));
    }
    boolean canRead(){return connected()&&inForeground()&&verified();}
    private void clearReadGrant(){
        session.project=null;
        session.requestId=session.prompt="";
    }
    // Read-only inspection stays on the approved project. Execution includes the
    // project library, but changing the target invalidates outstanding requests.
    void workspaceChanging(Project next){
        codex.workspaceChanging();
        if(session.owner!=this||session.restoring)return;
        if(pendingMcp!=null||mcp()&&!a.operator.remote()){close();return;}
        if(local.peer()==null)return;
        epoch++;
        dismissLinkDialogs();
        if(verified()){
            if(a.operator.remote()){
                if(!a.operator.applyingExternal()){
                    session.requestId=session.prompt="";
                    a.operator.externalWorkspaceChanging();
                    codex.refreshAccess();
                }
                if(a.operator.remote()){session.project=next.key();return;}
            }
            if(a.unchanged(next))return;
        }
        clearReadGrant();
        if(a.operator.remote())a.operator.interrupt(a.getString(R.string.ui_project_or_access_changed_verify_again));
        ui.indicator.removeCallbacks(resetIndicator);
        ui.indicator.setText(a.getString(R.string.ui_verify));
        codex.refreshAccess();
    }
    String traffic(){return session.traffic.summary();}
    private final Runnable resetIndicator=this::restoreIndicator;
    private void restoreIndicator(){
        if(session.owner==this&&verified()&&connected()&&!session.traffic.busy())
            ui.indicator.setText(session.route!=null?R.string.mcp_status:R.string.wifi_status);
    }
    void trafficChanged(){
        if(!connected())return;
        codex.updateTraffic();
        if(verified()){
            ui.indicator.removeCallbacks(resetIndicator);
            ui.indicator.setText(session.traffic.active());
            if(!session.traffic.busy())ui.indicator.postDelayed(resetIndicator,3500);
        }
    }
    String linkStatus(){
        boolean waiting=local.peer()==null;
        return (session.route==null?a.getString(R.string.ui_legacy_interface):session.route.title)+" · "+
            (waiting?a.getString(R.string.ui_pair_by)+cutoff():!verified()?a.getString(R.string.ui_verify):a.operator.remote()?a.getString(R.string.ui_connected_control):a.getString(R.string.ui_connected_read_only));
    }
    void paired(){
        if(session.owner!=this||session.restoring)return;
        if(!connected()){close();return;}
        if(local.peer()==null||verified())return;
        AdbInvitation.revoke(session);
        dismissTargets();
        session.secret=null;clearInvitation();
        if(mcp()){
            if(!inForeground())return;
            var grant=pendingMcp;
            pendingMcp=null;
            if(!valid(grant,session.route)||a.controls.clicking()){
                close();a.hint(a.getString(R.string.ui_mcp_start_changed));return;
            }
            if(pairing!=null){pairing.dismiss();pairing=null;}
            session.project=a.current().key();
            if(!a.operator.startExternal(StudioOperator.sendGrant(grant.mode()))){close();return;}
            ui.indicator.setText(R.string.mcp_status);codex.refreshAccess();
            return;
        }
        ui.indicator.setText(a.getString(R.string.ui_verify));codex.refreshAccess();
        if(a.foreground())pair();
    }
    private AlertDialog pairing,requestEditor,inviteTargets;
    private final Object incomingProject=new Object();
    Assistant(StudioActivity a,StudioUi ui){
        this.a=a;this.ui=ui;
        session=McpSession.attach(a,this);
        local=session.bridge;
        codex=new CodexPanel(a,ui,this);
    }
    boolean busy(){return codex.busy()||ChatGptAuth.authorizing();}
    android.view.View page(boolean repair){return codex.page(repair);}
    void continueProject(){codex.continueProject();}
    void resumePage(){
        showExpiry();
        if(session.restoring){
            session.restoring=false;
            if(connected()){
                if(!verified())clearReadGrant();
                showLink();
                if(local.peer()==null)pair();
            }
        }
        codex.onResume();
        if(session.secret==null)clearInvitation();
        if(connected()||session.secret!=null||session.wifi!=null||session.route!=null||verified()){paired();codex.refreshAccess();}
    }
    void resetPage(){exportId++;preparing=false;codex.close();}
    void logChanged(){codex.logChanged();}
    void imagePicked(int code,Intent data){codex.imagePicked(code,data);}
    boolean connected(){return local.port()!=0;}
    void agentOptions(){
        if(opening){a.hint(a.getString(R.string.ui_connecting));return;}
        if(connected()){a.ai();codex.showAccess(true);}
    }
    void paste(){
        ClipData clip=a.getSystemService(ClipboardManager.class).getPrimaryClip();
        CharSequence text=clip==null||clip.getItemCount()==0?null:clip.getItemAt(0).getText();
        a.pasteProject(text==null?null:text.toString());
    }
    private boolean preparing;
    boolean preparing(){return preparing;}
    private int exportId;

    void brief(boolean includeSource,boolean includeLog){
        copyBrief(new AiPackage("",includeSource?a.current().copy():null,includeLog?a.debugText():"",List.of()));
    }
    void copyBrief(AiPackage selection){
        a.hideKeyboard();
        String text;
        try{text=selection.copyText();}
        catch(IOException e){a.hint(e.getMessage());return;}
        if(text==null)offerPackage(selection,a.getString(R.string.ui_too_long_to_copy_nothing_truncated));
        else if(copy(text,true))a.hint(selection.images().isEmpty()?a.getString(R.string.ui_copied_paste_into_your_ai_app):a.getString(R.string.ui_text_copied_without_images));
        else offerPackage(selection,a.getString(R.string.ui_cannot_copy_all_content));
    }
    static Intent textIntent(String text){
        return new Intent(Intent.ACTION_SEND).setType(ShareFormat.TEXT.mime).putExtra(Intent.EXTRA_TEXT,text);
    }
    private void choose(Intent send,ShareFormat format,AiPackage selection){
        Intent chooser=Intent.createChooser(send,format.file()?a.getString(R.string.ui_share_ai_package)+format.title:a.getString(R.string.ui_share_button)+format.title);
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,new ComponentName[]{a.getComponentName()});
        try{a.startActivity(chooser);}
        catch(RuntimeException e){
            if(format.file())a.hint(a.getString(R.string.ui_cannot_open_share_sheet_save_the));
            else offerPackage(selection,a.getString(R.string.ui_share_error)+format.title);
        }
    }
    void external(AiPackage selection,ShareFormat format,boolean save){
        if(preparing){a.hint(a.getString(R.string.ui_packaging));return;}
        if(!a.foreground()||save&&!format.file())return;
        a.hideKeyboard();
        boolean photo=format==ShareFormat.PHOTO;
        if(photo&&selection.images().isEmpty()){a.hint(a.getString(R.string.ui_add_an_image_first));return;}
        String caption;
        try{caption=format.file()?format.caption():selection.copyText(photo);}
        catch(IOException e){a.hint(e.getMessage());return;}
        if(caption==null){offerPackage(selection,a.getString(R.string.ui_too_long_to_send_nothing_truncated));return;}
        if(format==ShareFormat.TEXT){choose(textIntent(caption),format,selection);return;}
        preparing=true;
        int id=++exportId;
        boolean onAi=ui.onPage(Page.AI);
        String name=photo?"VicoFun.png":selection.filename(format);
        if(onAi)codex.preparing(true);
        new Thread(()->{
            try{
                var uris=new ArrayList<android.net.Uri>();
                if(photo){
                    for(var image:selection.images()){
                        String file=selection.images().size()==1?name:"VicoFun-"+(uris.size()+1)+".png";
                        uris.add(ShareProvider.create(a,file,image.png));
                    }
                }else uris.add(ShareProvider.create(a,name,out->format.writePackage(selection,out)));
                a.runOnUiThread(()->{
                    if(id!=exportId)return;
                    preparing=false;
                    if(onAi)codex.preparing(false);
                    if(!a.foreground()||a.isDestroyed()||onAi&&(!ui.onPage(Page.AI)||!codex.externalMode()))return;
                    if(save)a.savePackage(uris.get(0),name,format.mime);
                    else choose(ShareProvider.send(uris,name,format.mime,caption),format,selection);
                });
            }catch(Exception e){
                a.runOnUiThread(()->{
                    if(id!=exportId)return;
                    preparing=false;
                    if(onAi)codex.preparing(false);
                    if(!a.isDestroyed())a.hint(a.getString(R.string.ui_cannot_create_attachment)+e.getMessage());
                });
            }
        },"Share-AI").start();
    }
    private void offerPackage(AiPackage selection,String reason){
        codex.share(selection,reason);
    }
    boolean hasRequest(){return !session.prompt.isEmpty();}
    void clearRequest(){
        if(!canRead())return;
        session.requestId=session.prompt="";
        codex.refreshAccess();a.hint(a.getString(R.string.ui_request_cleared));
    }
    void changeExecution(boolean revoke){
        if(a.controls.clicking()||!canRead()||revoke!=a.operator.remote()||mcp()&&!revoke)return;
        if(revoke)a.operator.interrupt(a.getString(R.string.ui_execution_revoked));
        else a.operator.requestExternal();
        codex.refreshAccess();
    }
    void compose(){
        if(!canRead()||requestEditor!=null)return;
        EditText input=new EditText(a);input.setMinLines(3);input.setMaxLines(6);
        input.setTextSize(15);input.setHint(a.getString(R.string.ui_for_example_create_a_game_where));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3000)});input.setText(session.prompt);
        requestEditor=ui.editDialog(a.getString(R.string.ui_write_request),input,input,a.getString(R.string.ui_disconnecting_clears_the_request))
            .setNegativeButton(a.getString(R.string.ui_cancel),null)
            .setPositiveButton(a.getString(R.string.ui_send_to_connected_agent),(d,i)->{
                if(requestEditor!=d||!canRead()){a.hint(a.getString(R.string.ui_connection_unavailable_request_not_sent));return;}
                String s=input.getText().toString().trim();
                if(s.isEmpty()){a.hint(a.getString(R.string.ui_enter_remote_request));return;}
                session.requestId=UUID.randomUUID().toString();session.prompt=s;
                codex.refreshAccess();
                a.pending("C++17");
            }).create();
        requestEditor.setOnDismissListener(d->{if(d==requestEditor)requestEditor=null;});
        ui.showPrivateEditor(requestEditor);
    }
    private JSONObject project(){Project p=a.current().codeOnly();return p.needsZip()?p.context(true):p.shareData();}
    private JSONObject request(){
        return obj("requestId",session.requestId,"prompt",session.prompt,"mode","cpp","projectName",a.current().name,
            "language","C++17","api",SharePrompt.DIRECT,"state",a.status());
    }
    // A random marker lets us remove only our own invitation. Never read the user's clipboard text.
    private static final String CLIP_ID="dev.vklab.lab.invitation";
    private ClipData sensitiveClip(String value,String marker){
        var data=ClipData.newPlainText(a.getString(R.string.app_name),value);
        var extras=new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true);
        if(marker!=null)extras.putString(CLIP_ID,marker);
        data.getDescription().setExtras(extras);
        return data;
    }
    private boolean copyInvitation(String text){
        String marker=UUID.randomUUID().toString();
        try{
            a.getSystemService(ClipboardManager.class).setPrimaryClip(sensitiveClip(text,marker));
            session.copiedId=marker;
            return true;
        }catch(RuntimeException e){a.hint(a.getString(R.string.ui_cannot_copy_connection_details));return false;}
    }
    void windowFocused(){if(session.secret==null)clearInvitation();}
    private void clearInvitation(){
        if(session.copiedId==null||!a.foreground())return;
        try{
            var manager=a.getSystemService(ClipboardManager.class);
            var description=manager.getPrimaryClipDescription();
            if(description==null)return; // Clipboard access can be deferred until the window has focus.
            var extras=description.getExtras();
            if(extras!=null&&session.copiedId.equals(extras.getString(CLIP_ID)))manager.clearPrimaryClip();
            session.copiedId=null;
        }catch(RuntimeException ignored){}
    }
    private void dismissTargets(){
        if(inviteTargets!=null){inviteTargets.dismiss();inviteTargets=null;}
    }
    Intent directedInvitation(ComponentName target,String data){
        var send=textIntent(data).setComponent(Objects.requireNonNull(target));
        send.setClipData(sensitiveClip(data,null));
        return send;
    }
    // The Android sharesheet may preview EXTRA_TEXT even with a sensitive ClipData.
    // Resolve an empty intent first. Only the chosen receiver ever gets the invitation.
    private void shareInvitation(){
        if(!inForeground()||a.controls.clicking()||inviteTargets!=null||pairing==null||
                !pairing.isShowing()||!pairing.getWindow().getDecorView().hasWindowFocus())return;
        var owner=pairing;
        int opened=epoch;
        var pm=a.getPackageManager();
        var probe=new Intent(Intent.ACTION_SEND).setType(ShareFormat.TEXT.mime);
        var targets=new ArrayList<ComponentName>();
        var labels=new ArrayList<String>();
        for(var match:pm.queryIntentActivities(probe,PackageManager.MATCH_DEFAULT_ONLY)){
            var info=match.activityInfo;
            if(info==null||!info.exported||info.packageName.equals(a.getPackageName())||info.packageName.equals("android")||
                info.permission!=null&&a.checkSelfPermission(info.permission)!=PackageManager.PERMISSION_GRANTED)continue;
            var component=new ComponentName(info.packageName,info.name);
            if(targets.contains(component))continue;
            targets.add(component);
            String label=match.loadLabel(pm).toString().replaceAll("[\\p{Cc}\\p{Cf}]","").strip();
            labels.add(label.isEmpty()||label.length()>40?info.packageName:label+"\n"+info.packageName);
        }
        if(targets.isEmpty()){a.hint(a.getString(R.string.ui_cannot_open_android_sharing));return;}
        var chooser=StudioUi.safeDialog(new AlertDialog.Builder(a)
            .setTitle(R.string.ui_one_time_credential_share_only_with)
            .setItems(labels.toArray(new String[0]),(d,i)->{
                if(inviteTargets!=d||pairing!=owner||opened!=epoch||!inForeground()||!owner.isShowing()||
                    a.controls.clicking()||!inviteTargets.getListView().hasWindowFocus())return;
                String data=invitation();
                if(data==null)return;
                try{a.startActivity(directedInvitation(targets.get(i),data));}
                catch(RuntimeException unavailable){a.hint(a.getString(R.string.ui_cannot_open_android_sharing));}
            }).setNegativeButton(R.string.ui_cancel,null),false);
        inviteTargets=chooser;
        chooser.setOnDismissListener(d->{if(inviteTargets==d)inviteTargets=null;});
        chooser.show();
        chooser.getListView().setFilterTouchesWhenObscured(true);
    }
    boolean copy(String s,boolean sensitive){
        if(s==null||s.length()>AiPackage.COPY_LIMIT){a.hint(a.getString(R.string.ui_too_long_use_share_to_send));return false;}
        ClipData clip=sensitive?sensitiveClip(s,null):ClipData.newPlainText(a.getString(R.string.app_name),s);
        try{a.getSystemService(ClipboardManager.class).setPrimaryClip(clip);return true;}
        catch(RuntimeException e){a.hint(a.getString(R.string.ui_clipboard_unavailable_use_share_to_send));return false;}
    }
    void startMcp(McpRoute target){
        if(a.controls.clicking()||!inForeground()||session.owner!=this||opening||connected()||
                a.operator.active()||busy()||pairing!=null&&pairing.isShowing())return;
        int opened=epoch;
        var grant=new McpGrant(target,a.approvalMode(),a.current(),a.current().copy());
        String detail=a.getString(R.string.ui_pairing_control_notice,grant.snapshot().name)+"\n\n"+
            OperatorPanel.scope(a,grant.mode())+"\n"+a.getString(R.string.ui_mcp_warning)+"\n"+
            a.getString(R.string.permission_scope)+"\n\n"+target.guide+a.getString(R.string.ui_pairing_expiry_notice)+
            a.getString(R.string.ui_background_access_notice);
        var dialog=StudioUi.safeDialog(new AlertDialog.Builder(a).setTitle(target.title)
            .setMessage(detail).setNegativeButton(R.string.ui_cancel,null).setPositiveButton(R.string.ui_start_mcp,null),false);
        pairing=dialog;
        dialog.setOnDismissListener(d->{if(pairing==d)pairing=null;});
        dialog.show();
        var allow=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        allow.setFilterTouchesWhenObscured(true);
        allow.setOnClickListener(v->{
            if(a.controls.clicking()||pairing!=dialog||!dialog.isShowing()||!v.hasWindowFocus()||
                    !inForeground()||opening||connected()||a.operator.active()||busy())return;
            dialog.dismiss();
            if(opened!=epoch||!valid(grant,target)){a.hint(a.getString(R.string.ui_mcp_start_changed));return;}
            pendingMcp=grant;
            start(target.lan,target);
        });
    }
    private void start(boolean lan,McpRoute target){
        if(a.controls.clicking()||!inForeground()||opening||connected()||a.operator.active()||busy())return;
        if(target!=null&&(target.lan!=lan||!valid(pendingMcp,target)))return;
        if(session.wifi!=null||session.secret!=null||session.route!=null){close();return;}
        if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
        if(!lan){launch(null,target);return;}
        opening=true;
        int started=epoch;
        WifiLink.prepare(a.getApplicationContext(),link->{
            opening=false;
            if(started!=epoch||!inForeground()||a.operator.active()||busy()||target!=null&&!valid(pendingMcp,target)){
                pendingMcp=null;
                if(link!=null)link.close();
                return;
            }
            if(link==null){pendingMcp=null;a.hint(a.getString(R.string.ui_connect_to_wi_fi_with_a));return;}
            launch(link,target);
        });
    }
    private void launch(WifiLink link,McpRoute target){
        epoch++;
        try{
            session.start(link,target);
            showLink();
            pair();
        }catch(Exception e){close();a.hint(a.getString(R.string.ui_cannot_start_session_check_network_and));}
    }
    private void showLink(){
        ui.debug(true);
        if(verified())ui.indicator.setText(session.route!=null?R.string.mcp_status:R.string.wifi_status);
        else ui.indicator.setText(local.peer()==null?a.getString(R.string.ui_pairing):a.getString(R.string.ui_verify));
        ui.indicator.setOnClickListener(v->agentOptions());
        codex.refreshAccess();
    }
    private String endpoint(){
        return (session.wifi==null?"http://127.0.0.1":"https://"+session.wifi.address.getHostAddress())+":"+local.port()+(session.route!=null?"/mcp":"/v1/");
    }
    String adbInvitation(){
        return session.route==McpRoute.ADB&&a.foreground()?invitation():null;
    }
    private String invitation(){
        if(!inForeground()||!connected()||session.secret==null||local.peer()!=null||mcp()&&!valid(pendingMcp,session.route))return null;
        if(session.route!=null)return obj("route",session.route.id,"transport","streamable-http","url",endpoint()+"/"+local.pairId(),
            "expires",local.expires(),"sha256",session.wifi==null?null:session.wifi.fingerprint,"certificateDer",session.wifi==null?null:session.wifi.certificateDer,
            "guide",a.getString(R.string.ui_pair_by)+cutoff()+"。"+session.route.instructions(local.port())).toString().replace("\\/","/");
        return "VKS1 "+obj("mode",session.wifi==null?"loopback-pair":"wifi-tls","host",session.wifi==null?"127.0.0.1":session.wifi.address.getHostAddress(),
            "port",local.port(),"expires",local.expires(),"key",session.secret,"sha256",session.wifi==null?"":session.wifi.fingerprint,
            "guide",session.wifi==null?a.getString(R.string.ui_this_device_or_adb_only_run):
            a.getString(R.string.ui_on_the_same_wi_fi_run));
    }
    void pair(){
        if(!a.foreground()||!connected())return;
        if(pairing!=null)pairing.dismiss();
        boolean lan=session.wifi!=null;
        String peer=local.peer();
        boolean confirm=peer!=null&&!verified();
        if(confirm&&mcp()){paired();return;}
        String endpoint=endpoint();
        String details=peer==null?(session.route!=null?session.route.guide:
            a.getString(R.string.ui_legacy_vks1_invitation_verify_six_digits)):mcp()?linkStatus():(a.getString(R.string.ui_client_address_and_code_n)+peer+"\n\n"+
            (confirm?a.getString(R.string.ui_match_the_six_digits_on_the):a.getString(R.string.ui_verified)+(a.operator.remote()?a.getString(R.string.ui_allow_execution):a.getString(R.string.ui_read_only))));
        var panel=ui.box(true,0);
        ui.pad(panel,24,12,24,4);
        var url=ui.label(session.route==null?endpoint:a.getString(R.string.ui_listening)+endpoint.substring(0,endpoint.length()-4),14,MINT,true);
        url.setSingleLine(false);
        panel.addView(url);
        var detail=ui.label(details,15,INK,false);
        detail.setSingleLine(false);detail.setEllipsize(null);
        ui.pad(detail,0,12,0,12);panel.addView(detail);
        var time=ui.label(peer==null?a.getString(R.string.ui_pair_by)+cutoff()+a.getString(R.string.ui_single_use_nincludes_address_and_credential):
            a.getString(mcp()?a.operator.remote()?R.string.ui_mcp_executing:R.string.ui_mcp_stopped:
                R.string.ui_backgrounding_pauses_project_access_but_keeps),13,MUTED,false);
        time.setSingleLine(false);
        ui.pad(time,0,0,0,16);panel.addView(time);
        if(peer==null){
            var share=ui.action(a.getString(R.string.ui_share_connection),BG,"share",v->shareInvitation());
            share.setFilterTouchesWhenObscured(true);
            share.setBackground(ui.touch(MINT,12));
            panel.addView(share,ui.params(-1,48));
            var copy=ui.action(a.getString(R.string.ui_copy_connection),MINT,"",v->{
                String data=invitation();
                if(data!=null&&copyInvitation(data))a.hint(a.getString(R.string.ui_invitation_copied_paste_into_a_trusted));
            });
            copy.setFilterTouchesWhenObscured(true);
            panel.addView(copy,ui.params(-1,46));
        }
        var scroll=new ScrollView(a);scroll.addView(panel);
        AlertDialog.Builder dialog=new AlertDialog.Builder(a).setTitle(session.route!=null?session.route.title:lan?a.getString(R.string.ui_legacy_wi_fi):a.getString(R.string.ui_legacy_local_adb))
            .setView(scroll).setNeutralButton(a.getString(R.string.ui_disconnect),(d,i)->close()).setNegativeButton(a.getString(R.string.ui_hide),null);
        if(confirm&&!mcp())dialog.setPositiveButton(a.getString(R.string.ui_allow_reading),(d,i)->{
            if(!a.controls.clicking()&&pairing==d&&inForeground()&&connected()&&peer.equals(local.peer())){
                clearInvitation();
                session.project=a.current().key();ui.indicator.setText(session.route!=null?R.string.mcp_status:R.string.wifi_status);codex.refreshAccess();a.hint(a.getString(R.string.ui_read_access_granted_authorize_control_separately));
            }
        });
        pairing=StudioUi.safeDialog(dialog,lan||!mcp());
        pairing.setOnDismissListener(d->{
            if(pairing==d){dismissTargets();pairing=null;}
        });
        pairing.show();
        if(confirm)pairing.getWindow().getDecorView().post(this::windowFocused);
    }
    void onPause(){
        dismissTargets();
        codex.onPause();epoch++;
        if(!connected()&&pairing!=null){pairing.dismiss();pairing=null;}
        a.operator.revokeWeb();
        a.approvals.dismiss(incomingProject);
        if(a.operator.remote())a.operator.interrupt(session.waitMessage());
    }
    void destroy(){
        codex.disconnectAcp();
        resetPage();
        if(a.isFinishing()||!connected()||pendingMcp!=null){close();return;}
        // Only the transport survives an Android UI recreation, never a View or a write grant.
        session.owner=null;
        dismissLinkDialogs();
    }
    private void dismissLinkDialogs(){
        dismissTargets();
        if(pairing!=null){pairing.dismiss();pairing=null;}
        a.approvals.dismiss(incomingProject);
        if(requestEditor!=null){requestEditor.dismiss();requestEditor=null;}
    }
    void close(){
        pendingMcp=null;
        a.skills.revoke(ProjectSkills.Use.EXTERNAL);
        epoch++;
        if(a.operator!=null&&a.operator.remote())a.operator.interrupt(a.getString(R.string.ui_connection_closed));
        dismissLinkDialogs();
        if(session.owner!=this)return;
        expiredNotice|=local.expired();
        ui.indicator.removeCallbacks(resetIndicator);
        session.stop();showExpiry();
        clearInvitation();
        ui.indicator.setOnClickListener(null);ui.debug(false);codex.refreshAccess();
    }
    boolean inForeground(){return a.foreground()&&!a.isFinishing()&&!a.isDestroyed();}
    boolean executing(){return a.operator.remote();}
    boolean needsState(){return a.operator.needsExternalState();}
    void control(String op,JSONObject body,LocalBridge.Reply reply){
        if(!reply.active()){reply.error(a.getString(R.string.ui_session_revoked));return;}
        if(!inForeground()){reply.error(session.waitMessage());return;}
        if(!canRead()){reply.error(a.getString(mcp()?R.string.ui_mcp_start_changed:R.string.ui_verify_the_client_and_allow_reading));return;}
        if(a.operator.needsExternalState()&&!op.equals("operate")&&!op.equals("status")&&!op.equals("request")){
            reply.error(StudioOperator.CHECK_PROJECT);return;
        }
        if(session.wifi!=null&&op.equals("import")){reply.error(a.getString(R.string.ui_authorize_control_and_edit_using_operate));return;}
        if(!a.operator.remote()&&(op.equals("stop")||mcp()&&op.equals("import"))){
            reply.error(a.getString(mcp()?R.string.ui_mcp_stopped:R.string.ui_read_only_connection_grant_control_first));return;
        }
        switch(op){
            case "operate" -> a.operator.external(body.optString("command"),reply);
            case "status" -> reply.json(a.status());
            case "request" -> reply.json(request());
            case "diagnostics" -> reply.json(a.report());
            case "project" -> reply.json(project());
            case "skills" -> {
                try{
                    JSONObject query=StudioActions.parse(body.getString("command"));
                    int offset=query.optInt("offset");
                    String action=query.getString("action");
                    JSONObject result=switch(action){
                        case "skill_list" -> a.skills.catalog(a.current(),true,offset);
                        case "skill_read" -> a.skills.read(a.current(),true,query.getString("name"),query.optString("path"),offset);
                        default -> null;
                    };
                    if(result==null){reply.error("只允许读取 Skill");return;}
                    reply.summary(new ToolSummary(ToolSummary.label(query),ToolSummary.outcome(action,result)));
                    reply.json(result);
                }catch(Exception denied){reply.error("请在工程 Skills 中选择允许外置 AI 读取的内容，并核对参数");}
            }
            case "screenshot" -> {
                int started=epoch;
                a.capture(b->{
                    if(!canRead()||started!=epoch||!reply.active()){
                        if(b!=null)b.recycle();
                        reply.error(a.getString(R.string.ui_return_to_the_app_before_taking));
                    }else if(b==null)reply.error(a.getString(R.string.ui_no_frame_yet));else reply.png(b);
                });
            }
            case "stop" -> {
                a.operator.cancelSdkReads("已停止 SDK 查询");
                a.approvals.cancel(incomingProject);
                a.stopButton();reply.json(a.status());
            }
            case "import" -> {
                if(a.operator.active()){reply.error(a.getString(R.string.ui_use_operate_during_external_control));return;}
                try{
                    Project incoming=Project.from(body);
                    if(!incoming.onDevice()){reply.error(a.getString(R.string.ui_c_projects_only));return;}
                    if(a.approvals.pending(incomingProject)!=null){reply.error(a.getString(R.string.ui_resolve_the_previous_import_first));return;}
                    Project approved=a.current().copy();
                    int issued=epoch;
                    var builder=new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_load)+incoming.name+"？")
                        .setMessage(String.join(" · ",incoming.files.keySet())+"\n\n"+(a.atRisk()?a.draftNotice()+"\n":"")+a.getString(R.string.ui_review_source_before_running_manually));
                    // The local bridge's initial import is outside an operate grant.
                    // Always require the person, never run the imported code.
                    a.approvals.show(incomingProject,ActionPolicy.required(false),builder,true,
                        a.getString(R.string.ui_load_only),a.getString(R.string.ui_cancel),()->{
                            if(!a.controls.clicking()&&issued==epoch&&!a.operator.active()&&canRead()&&a.unchanged(approved))a.open(incoming);
                            else a.hint(a.getString(R.string.ui_project_changed_not_loaded));
                        },()->{});
                    reply.json(obj("status","pending","message",a.getString(R.string.ui_waiting_for_manual_import_and_run)));
                }catch(IOException e){reply.error(e.getMessage());}
            }
            default -> reply.error(a.getString(R.string.ui_unknown_operation));
        }
    }
}
