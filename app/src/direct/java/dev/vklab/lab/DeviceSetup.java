package dev.vklab.lab;

import android.app.AlertDialog;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.Arrays;

/** Intentionally outside StudioControls' actionable dialogs. Never expose secrets to the tool tree. */
final class DeviceSetup {
    private final StudioActivity a;
    private final DeviceAccess access;
    private final LinearLayout form;
    private final AlertDialog dialog;
    private final EditText name,second,url;
    private final Button browser;
    private final TextView status;
    private final Button next;
    private LocalAdb backend;

    static void open(StudioActivity a,DeviceAccess access){
        new DeviceSetup(a,access);
    }
    private DeviceSetup(StudioActivity a,DeviceAccess access){
        this.a=a;
        this.access=access;
        form=new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(40,20,40,20);
        var scroll=new ScrollView(a);
        scroll.addView(form);
        status=new TextView(a);
        status.setText(R.string.device_pair_note);
        form.addView(status);
        name=field(R.string.device_pair_package,127,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        browser=new Button(a);
        browser.setText(R.string.device_browser);
        browser.setFilterTouchesWhenObscured(true);
        browser.setOnClickListener(v->browser());
        form.addView(browser);
        url=field(R.string.device_url,600,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        second=field(R.string.device_secondary,127,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        a.controls.protect(form);
        dialog=StudioUi.privateDialog(new AlertDialog.Builder(a).setTitle(R.string.device_pair_title)
            .setView(scroll).setNegativeButton(R.string.ui_cancel,null).setPositiveButton(R.string.device_pair_check,null));
        dialog.setOnDismissListener(d->{
            if(backend!=null&&access.owns(backend))access.stop();
            for(int i=0;i<form.getChildCount();i++)if(form.getChildAt(i) instanceof EditText e)e.getText().clear();
        });
        access.monitor(dialog);
        dialog.show();
        next=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        next.setFilterTouchesWhenObscured(true);
        if(BuildConfig.CONTROL_LAB)credentials(new DeviceTarget[0]);
        else next.setOnClickListener(v->select());
    }
    private EditText field(int label,int length,int type){
        EditText edit=new EditText(a);
        edit.setHint(label);
        edit.setSingleLine();
        edit.setInputType(type);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        edit.setSaveEnabled(false);
        edit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        edit.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        edit.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        edit.setFilterTouchesWhenObscured(true);
        a.controls.protect(edit);
        form.addView(edit);
        return edit;
    }
    private boolean present(){
        return dialog.isShowing()&&a.foreground()&&!a.controls.clicking()&&!a.operator.active();
    }
    private void browser(){
        if(!present())return;
        var query=new android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse("https://example.org/"))
            .addCategory(android.content.Intent.CATEGORY_BROWSABLE);
        var resolved=query.resolveActivity(a.getPackageManager());
        if(resolved==null||"android".equals(resolved.getPackageName())){a.hint(a.getString(R.string.device_pair_invalid));return;}
        name.setText(resolved.getPackageName());
    }
    private void select(){
        if(!present())return;
        String pkg=name.getText().toString().strip();
        String other=second.getText().toString().strip(),page=url.getText().toString().strip();
        url.setEnabled(false);
        name.setEnabled(false);second.setEnabled(false);browser.setEnabled(false);
        next.setEnabled(false);
        new Thread(()->{
            try{
                var primary=DeviceTarget.choose(a,pkg).startPage(a,page);
                if(other.equals(pkg))throw new IllegalArgumentException();
                DeviceTarget[] selected=other.isEmpty()?new DeviceTarget[]{primary}:
                    new DeviceTarget[]{primary,DeviceTarget.choose(a,other)};
                a.runOnUiThread(()->{if(present())credentials(selected);});
            }catch(Exception|LinkageError invalid){
                a.runOnUiThread(()->{
                    if(!present())return;
                    status.setText(R.string.device_pair_invalid);
                    name.setEnabled(true);url.setEnabled(true);second.setEnabled(true);browser.setEnabled(true);
                    next.setEnabled(true);
                });
            }
        },"Studio-check-target").start();
    }
    private void credentials(DeviceTarget[] targets){
        var labels=new java.util.ArrayList<String>();
        for(var target:targets)labels.add((labels.isEmpty()?"primary":"secondary")+" · "+target.name()+
            " · "+a.getString(target.export()?R.string.device_export:R.string.device_launcher)+" · v"+target.version()+"\nSHA-256 "+target.signer()+(target.url().isEmpty()?"":"\n"+target.url()));
        String scope=String.join("\n\n",labels);
        status.setText((scope.isEmpty()?"":scope+"\n\n")+a.getString(R.string.device_pair_identity));
        url.setVisibility(View.GONE);second.setVisibility(View.GONE);browser.setVisibility(View.GONE);
        name.setVisibility(View.GONE);
        EditText connect=field(R.string.device_pair_connect,5,InputType.TYPE_CLASS_NUMBER);
        EditText pairing=field(R.string.device_pair_port,5,InputType.TYPE_CLASS_NUMBER);
        EditText code=field(R.string.device_pair_pin,6,InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        next.setText(R.string.device_pair_local);
        next.setEnabled(true);
        next.setOnClickListener(v->{
            if(!present())return;
            int first=AdbPolicy.port(pairing.getText()),second=AdbPolicy.port(connect.getText());
            if(first<0||second<0||first==second){a.hint(a.getString(R.string.device_pair_ports));return;}
            byte[] pin=AdbPolicy.code(code.getText());
            code.getText().clear();
            if(pin==null){a.hint(a.getString(R.string.device_pair_pin_error));return;}
            connect.getText().clear();
            pairing.getText().clear();
            next.setEnabled(false);
            status.setText(R.string.device_pair_busy);
            LocalAdb session=new LocalAdb(a,targets);
            backend=session;
            access.begin(session,scope);
            new Thread(()->{
                try{
                    session.pair(first,second,pin);
                    a.runOnUiThread(()->{
                        if(!present()||!access.owns(session)){session.close();return;}
                        backend=null;
                        dialog.dismiss();
                        access.ready(session);
                        a.hint(a.getString(R.string.device_pair_ready));
                    });
                }catch(Exception|LinkageError failure){
                    a.runOnUiThread(()->{
                        if(!access.owns(session))return;
                        access.stop();
                        a.hint(a.getString(R.string.device_pair_error,AdbPolicy.issue(failure).label));
                    });
                }finally{Arrays.fill(pin,(byte)0);}
            },"Studio-pair-local").start();
        });
    }
}
