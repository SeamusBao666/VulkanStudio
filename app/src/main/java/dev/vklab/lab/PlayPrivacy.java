package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;

/** The policy is local. A report is a separate, user-only request with no AI session. */
final class PlayPrivacy {
    private static final String[] REASONS={"code","privacy","deception","harm","other"};
    private static final int LIMIT=1000;

    static LinearLayout actions(StudioActivity a,StudioUi ui,LinearLayout parent,String text,Runnable stopReading){
        var row=ui.box(false,StudioUi.PANEL);
        parent.addView(row,ui.params(ui.match,48));
        var flag=ui.action(a.getString(R.string.play_report),StudioUi.MUTED,"",v->{
            stopReading.run();
            report(a,text);
        });
        flag.setFilterTouchesWhenObscured(true);
        a.controls.protect(flag);
        row.addView(flag,ui.params(ui.wrap,48));
        return row;
    }

    static void show(StudioActivity a){
        String language=a.getResources().getBoolean(R.bool.english_ui)?"en":"zh";
        String contact=BuildConfig.PLAY_CONTACT.isEmpty()?a.getString(R.string.play_preview):BuildConfig.PLAY_CONTACT;
        String policy=Project.asset(a,"play/privacy-"+language+".txt").replace("{{CONTACT}}",contact);
        var dialog=StudioControls.dialog(a,StudioControls.NORMAL).setTitle(a.getString(R.string.play_privacy))
            .setMessage(policy).setNegativeButton(a.getString(R.string.ui_close),null);
        if(!BuildConfig.PLAY_ORIGIN.isEmpty()){
            dialog.setPositiveButton(a.getString(R.string.play_public_policy),(d,i)->{
                try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(BuildConfig.PLAY_ORIGIN+"/privacy/"+language)));}
                catch(android.content.ActivityNotFoundException e){a.hint(a.getString(R.string.ui_no_browser_found));}
            });
        }
        dialog.show();
    }

    static AlertDialog report(StudioActivity a,String reply){
        if(!a.foreground()||a.controls.clicking())return null;
        var form=new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad=Math.round(20*a.getResources().getDisplayMetrics().density);
        form.setPadding(pad,pad,pad,0);
        var notice=new TextView(a);
        notice.setText(R.string.play_report_notice);
        form.addView(notice);
        var reason=new Spinner(a);
        reason.setAdapter(ArrayAdapter.createFromResource(a,R.array.play_report_reasons,
            android.R.layout.simple_spinner_dropdown_item));
        form.addView(reason);
        var details=new EditText(a);
        details.setSaveEnabled(false);
        details.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        details.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        details.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        details.setHint(R.string.play_report_hint);
        details.setFilters(new InputFilter[]{new InputFilter.LengthFilter(LIMIT)});
        details.setMinLines(3);
        details.setMaxLines(7);
        form.addView(details);
        if(!reply.isBlank()){
            var insert=new Button(a);
            insert.setText(R.string.play_report_copy);
            insert.setOnClickListener(v->{
                details.append(reply);
                insert.setVisibility(View.GONE);
            });
            form.addView(insert);
        }
        var status=new TextView(a);
        form.addView(status);
        var scroll=new ScrollView(a);
        scroll.addView(form);
        // Deliberately unregistered with StudioControls. Neither the form nor submission
        // is available to a local or remote agent, including in automatic approval mode.
        var dialog=new AlertDialog.Builder(a).setTitle(R.string.play_report).setView(scroll)
            .setNegativeButton(R.string.ui_cancel,null).setPositiveButton(R.string.play_report_send,null).show();
        Button send=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        send.setFilterTouchesWhenObscured(true);
        if(BuildConfig.PLAY_ORIGIN.isEmpty()){
            status.setText(R.string.play_preview);
            send.setEnabled(false);
            return dialog;
        }
        send.setOnClickListener(v->{
            if(!a.foreground()||a.controls.clicking()||!dialog.isShowing()||!send.isEnabled())return;
            String type=REASONS[reason.getSelectedItemPosition()];
            String message=details.getText().toString().strip();
            send.setEnabled(false);
            dialog.setCancelable(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            for(int i=0;i<form.getChildCount();i++)form.getChildAt(i).setEnabled(false);
            status.setText("");
            new Thread(()->{
                String id;
                try{id=submit(type,message);}
                catch(IOException|RuntimeException failure){id=null;}
                String receipt=id;
                a.runOnUiThread(()->{
                    if(!dialog.isShowing()||a.isDestroyed()||a.isFinishing())return;
                    if(receipt!=null){
                        dialog.dismiss();
                        var result=new AlertDialog.Builder(a).setMessage(a.getString(R.string.play_report_received,receipt))
                            .setPositiveButton(R.string.ui_close,null).show();
                        ((TextView)result.findViewById(android.R.id.message)).setTextIsSelectable(true);
                    }else{
                        for(int i=0;i<form.getChildCount();i++)form.getChildAt(i).setEnabled(true);
                        dialog.setCancelable(true);
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                        send.setEnabled(true);
                        status.setText(R.string.play_report_failed);
                        scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));
                    }
                });
            },"Studio-Report").start();
        });
        return dialog;
    }

    private static String submit(String reason,String details)throws IOException{
        var connection=(HttpsURLConnection)new URL(BuildConfig.PLAY_ORIGIN+"/reports").openConnection();
        try{
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(12000);
            connection.setUseCaches(false);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type","application/json; charset=utf-8");
            byte[] bytes=Protocol.obj("reason",reason,"details",details).toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try(var out=connection.getOutputStream()){out.write(bytes);}
            if(connection.getResponseCode()!=201)throw new IOException();
            String id=connection.getHeaderField("X-Studio-Report");
            if(id==null||!id.matches("[a-f0-9]{32}"))throw new IOException();
            return id;
        }finally{connection.disconnect();}
    }
}
