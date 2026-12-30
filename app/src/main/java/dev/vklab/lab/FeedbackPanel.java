package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.text.InputFilter;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.*;
import java.util.Base64;
import java.util.function.Supplier;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.StudioUi.*;

/** Private, transient user form. Never register its content with StudioControls. */
final class FeedbackPanel {
    // A result for an earlier form must not select a destination for a later one.
    // Allocate on the main thread, outside DeviceRunner's 0x4000..0x7fff range.
    private static final int FIRST_SAVE=0x8000,END_SAVE=0xc000;
    private static int nextSave=FIRST_SAVE;
    static boolean handles(int request){return request>=FIRST_SAVE&&request<END_SAVE;}
    private static final class Export {
        final int request;
        final byte[] bytes;
        Uri destination;
        boolean writing;
        Export(byte[] bytes){
            if(nextSave==END_SAVE)nextSave=FIRST_SAVE;
            request=nextSave++;
            this.bytes=bytes;
        }
    }
    private final StudioActivity a;
    private final StudioUi ui;
    private final Runnable closed;
    private final ScrollView scroll;
    private final LinearLayout form,content;
    private final AlertDialog dialog;
    private final EditText description,steps;
    private final RadioButton idea;
    private final CheckBox state,source,context,frame;
    private final TextView status;
    private Button back,next,export;
    // One random value for this form. Byte-identical retries deduplicate without
    // coalescing unrelated users who happen to type the same description.
    private final String nonce=java.util.UUID.randomUUID().toString().replace("-","");
    private final java.util.Set<String> pending=new java.util.HashSet<>();
    private CheckBox confirm;
    private byte[] body;
    private Project origin,baseline;
    private String draftContext,sourcePath;
    private Object renderedRun,reviewedMessage;
    private int generation;
    private FeedbackClient active;
    private Supplier<FeedbackClient> clients=FeedbackClient::new;
    private volatile Export saving;
    private boolean done;

    FeedbackPanel(StudioActivity a,Runnable closed){
        this.a=a;
        this.closed=closed;
        ui=a.deviceUi();
        scroll=new ScrollView(a);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        content=ui.box(true,0);
        scroll.addView(content);
        ui.pad(content,20,6,20,10);
        status=paragraph("",14,RED);
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form=ui.box(true,0);
        var kinds=new RadioGroup(a);
        kinds.setOrientation(LinearLayout.HORIZONTAL);
        var bug=radio(kinds,R.string.feedback_bug);
        idea=radio(kinds,R.string.feedback_idea);
        bug.setChecked(true);
        form.addView(kinds);
        description=input(R.string.feedback_summary,3);
        steps=input(R.string.feedback_steps,2);
        form.addView(paragraph(a.getString(R.string.feedback_choose),15,MINT));
        state=option(R.string.feedback_state);
        source=option(R.string.feedback_source);
        context=option(R.string.feedback_context);
        frame=option(R.string.feedback_frame);
        form.addView(paragraph(a.getString(R.string.feedback_safety),13,MUTED));
        dialog=privateDialog(new AlertDialog.Builder(a).setTitle(R.string.feedback_title)
            .setView(scroll).setPositiveButton(R.string.feedback_review,null)
            .setNeutralButton(R.string.feedback_export,null).setNegativeButton(R.string.ui_cancel,null));
    }
    private TextView paragraph(String text,int size,int color){
        var view=ui.label(text,size,color,false);
        view.setSingleLine(false);view.setEllipsize(null);
        ui.pad(view,0,6,0,6);
        return view;
    }
    private RadioButton radio(RadioGroup group,int label){
        var button=new RadioButton(a);
        button.setId(View.generateViewId());
        button.setText(label);
        button.setMinHeight(ui.dp(44));
        group.addView(button,new RadioGroup.LayoutParams(0,ui.wrap,1));
        return button;
    }
    private EditText input(int hint,int lines){
        var field=new EditText(a);
        field.setHint(hint);field.setTextSize(15);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setMinLines(lines);field.setMaxLines(7);
        field.setSaveEnabled(false);
        field.setGravity(Gravity.TOP|Gravity.START);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3000)});
        form.addView(field,ui.params(ui.match,ui.wrap));
        return field;
    }
    private CheckBox option(int title){
        var box=new CheckBox(a);
        box.setText(title);box.setTextSize(14);
        box.setMinHeight(ui.dp(46));
        ui.pad(box,6,5,0,5);
        form.addView(box,ui.params(ui.match,ui.wrap));
        return box;
    }
    void open(){
        a.hideKeyboard();
        a.controls.clear();
        dialog.setOnDismissListener(ignored->{
            cancel();
            body=null;baseline=origin=null;draftContext=null;reviewedMessage=null;
            description.getText().clear();steps.getText().clear();
            content.removeAllViews();closed.run();
        });
        dialog.setOnCancelListener(ignored->cancel());
        dialog.setCanceledOnTouchOutside(false);
        ui.showPrivateEditor(dialog);
        back=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        next=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        export=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        back.setOnClickListener(v->{
            if(active!=null)pause();
            else if(body!=null&&!done)edit();
            else close();
        });
        next.setOnClickListener(v->{
            if(!manual()||active!=null||saving!=null||done)return;
            if(body==null)preview();else if(confirmed())submit();
        });
        export.setOnClickListener(v->save());
        edit();
    }
    private boolean manual(){
        return a.foreground()&&!a.isFinishing()&&!a.isDestroyed()&&dialog.isShowing()&&!a.controls.clicking();
    }
    private void reset(){
        content.removeAllViews();
        content.addView(status);
        status.setVisibility(View.GONE);
        scroll.scrollTo(0,0);
    }
    private void edit(){
        generation++;
        saving=null;
        body=null;baseline=origin=null;draftContext=null;reviewedMessage=null;confirm=null;
        dialog.setTitle(R.string.feedback_title);
        reset();content.addView(form);
        back.setText(R.string.ui_cancel);
        next.setText(R.string.feedback_review);
        next.setEnabled(true);
        export.setVisibility(View.GONE);
    }
    private void notifyUser(int message){
        status.setTextColor(message==R.string.feedback_saved?MINT:
            message==R.string.feedback_busy||message==R.string.feedback_sending||message==R.string.feedback_previewing?LILAC:RED);
        status.setText(message);status.setVisibility(View.VISIBLE);
        scroll.post(()->scroll.scrollTo(0,0));
    }
    private boolean unchanged(){
        return origin==a.current()&&(baseline==null||a.unchanged(baseline))&&
            (sourcePath==null||FeedbackData.currentSource(a,sourcePath))&&
            (renderedRun==null||renderedRun==a.previewRun())&&
            (draftContext==null||reviewedMessage==a.feedbackPanel().feedbackMessage()&&
                draftContext.equals(FeedbackData.context(a)));
    }
    private void preview(){
        a.hideKeyboard();
        var text=FeedbackData.clean(description.getText().toString()).strip();
        var how=FeedbackData.clean(steps.getText().toString()).strip();
        if(text.replace("[redacted]","").isBlank()){notifyUser(R.string.feedback_need);return;}
        if(text.length()>3000||how.length()>3000){notifyUser(R.string.feedback_long);return;}
        var report=Protocol.obj("v",1,"nonce",nonce,"kind",idea.isChecked()?"idea":"bug","description",text,"steps",how);
        origin=a.current();
        sourcePath=source.isChecked()?a.activePath():null;
        renderedRun=frame.isChecked()?a.previewRun():null;
        baseline=source.isChecked()||frame.isChecked()?origin.copy():null;
        draftContext=null;reviewedMessage=null;
        try{fill(report);}catch(org.json.JSONException e){notifyUser(R.string.feedback_invalid);}
    }
    private void fill(JSONObject report)throws org.json.JSONException{
        if(state.isChecked())report.put("state",FeedbackData.state(a));
        if(source.isChecked()){
            var file=FeedbackData.source(a);
            if(file==null){notifyUser(R.string.feedback_no_source);return;}
            report.put("source",file);
        }
        if(context.isChecked()){
            reviewedMessage=a.feedbackPanel().feedbackMessage();
            draftContext=FeedbackData.context(a);
            if(reviewedMessage==null||draftContext==null){notifyUser(R.string.feedback_no_context);return;}
            report.put("context",draftContext);
        }
        if(!frame.isChecked()){review(report,null);return;}
        var run=renderedRun;
        if(run==null){notifyUser(R.string.feedback_no_frame);return;}
        int attempt=++generation;
        next.setEnabled(false);
        reset();notifyUser(R.string.feedback_previewing);
        a.currentFrame(image->{
            if(attempt!=generation||!manual()||a.previewRun()!=run||!unchanged()){
                if(image!=null)image.recycle();
                if(attempt==generation&&dialog.isShowing()){edit();notifyUser(R.string.feedback_stale);}
                return;
            }
            if(image==null){edit();notifyUser(R.string.feedback_no_frame);return;}
            new Thread(()->{
                byte[] png=encode(image);
                a.runOnUiThread(()->{
                    if(attempt!=generation||!dialog.isShowing())return;
                    if(!manual()||!unchanged()||run!=a.previewRun()||png==null){
                        edit();notifyUser(R.string.feedback_no_frame);return;
                    }
                    review(report,png);
                });
            },"Feedback-PNG").start();
        });
    }
    private static byte[] encode(Bitmap image){
        try{
            // PixelCopy supplies pixels only. Resample and encode without file metadata.
            int w=image.getWidth(),h=image.getHeight();
            for(int edge:new int[]{768,512,320}){
                double scale=Math.min(1d,(double)edge/Math.max(w,h));
                var small=Bitmap.createScaledBitmap(image,Math.max(1,(int)(scale*w)),Math.max(1,(int)(scale*h)),true);
                try(var bytes=new ByteArrayOutputStream()){
                    if(!small.compress(Bitmap.CompressFormat.PNG,100,bytes))return null;
                    if(bytes.size()<=384*1024)return bytes.toByteArray();
                }finally{if(small!=image)small.recycle();}
            }
        }catch(IOException|RuntimeException ignored){
        }finally{image.recycle();}
        return null;
    }
    private void review(JSONObject report,byte[] png){
        String text;
        try{
            text=report.toString(2);
            if(png!=null)report.put("frame",Base64.getEncoder().encodeToString(png));
        }catch(org.json.JSONException e){edit();notifyUser(R.string.feedback_invalid);return;}
        byte[] bytes=report.toString().getBytes(UTF_8);
        if(bytes.length>FeedbackClient.MAX_BYTES){edit();notifyUser(R.string.feedback_long);return;}
        body=bytes;
        dialog.setTitle(R.string.feedback_review_title);
        reset();
        content.addView(paragraph(a.getString(R.string.feedback_notice),14,INK));
        content.addView(paragraph(a.getString(R.string.feedback_mask),13,MINT));
        Bitmap rendered=png==null?null:BitmapFactory.decodeByteArray(png,0,png.length);
        if(png!=null&&rendered==null){edit();notifyUser(R.string.feedback_no_frame);return;}
        String type=rendered==null?a.getString(R.string.feedback_text_only):
            a.getString(R.string.feedback_image,rendered.getWidth(),rendered.getHeight());
        content.addView(paragraph(a.getString(R.string.feedback_bytes,bytes.length,type),13,LILAC));
        if(rendered!=null){
            var frameView=new ImageView(a);
            frameView.setAdjustViewBounds(true);
            frameView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            frameView.setImageBitmap(rendered);
            frameView.setContentDescription(type);
            content.addView(frameView,ui.params(ui.match,ui.wrap));
        }
        // Show every text field. The encoded PNG is displayed as the actual submitted pixels.
        var view=paragraph(text,14,INK);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextDirection(View.TEXT_DIRECTION_LTR);
        view.setBackground(ui.round(BG,8));
        ui.pad(view,9,9,9,9);
        content.addView(view);
        // Keep consent separate from Preview. A double tap must never send.
        confirm=new CheckBox(a);
        confirm.setText(R.string.feedback_confirm);
        confirm.setMinHeight(ui.dp(48));
        confirm.setSaveEnabled(false);
        confirm.setOnCheckedChangeListener((button,checked)->{
            if(button==confirm&&body==bytes)actions(active!=null);
        });
        content.addView(confirm,ui.params(ui.match,ui.wrap));
        actions(false);
        if(pending.contains(FeedbackClient.digest(bytes)))notifyUser(R.string.feedback_pending);
    }
    private boolean confirmed(){
        return confirm!=null&&confirm.isChecked()&&!pending.contains(FeedbackClient.digest(body));
    }
    private void actions(boolean working){
        boolean idle=!working&&saving==null;
        back.setText(working?R.string.feedback_stop:R.string.feedback_edit);
        back.setEnabled(saving==null);
        next.setText(R.string.feedback_send);
        confirm.setEnabled(idle&&!pending.contains(FeedbackClient.digest(body)));
        next.setEnabled(idle&&confirmed());
        export.setVisibility(View.VISIBLE);
        export.setEnabled(idle);
    }
    private void submit(){
        if(!unchanged()){edit();notifyUser(R.string.feedback_stale);return;}
        var client=clients.get();
        active=client;
        actions(true);notifyUser(R.string.feedback_busy);
        // A placeholder or an unconfigured service must never receive the report.
        new Thread(()->{
            boolean ready=client.available();
            a.runOnUiThread(()->{
                if(active!=client||!dialog.isShowing())return;
                if(!manual()||!confirmed()||!unchanged()){
                    cancel();edit();notifyUser(R.string.feedback_stale);return;
                }
                if(!ready){
                    active=null;actions(false);notifyUser(R.string.feedback_unavailable);return;
                }
                byte[] approved=body;
                notifyUser(R.string.feedback_sending);
                new Thread(()->send(client,approved),"Feedback-Send").start();
            });
        },"Feedback-Check").start();
    }
    private void send(FeedbackClient client,byte[] approved){
        try{
            String id=client.send(approved);
            a.runOnUiThread(()->{
                if(active!=client||!dialog.isShowing())return;
                active=null;
                done=true;
                body=null;baseline=origin=null;draftContext=null;reviewedMessage=null;
                reset();
                status.setTextColor(MINT);
                status.setText(a.getString(R.string.feedback_success,id));
                status.setVisibility(View.VISIBLE);
                status.setTextIsSelectable(true);
                next.setVisibility(View.GONE);
                export.setVisibility(View.GONE);
                back.setText(R.string.ui_close);
            });
        }catch(IOException failure){
            int message=switch(failure.getMessage()){
                case "invalid" -> R.string.feedback_invalid;
                case "unavailable" -> R.string.feedback_rejected;
                case "pending" -> R.string.feedback_pending;
                case "limited" -> R.string.feedback_limited;
                case "cancelled" -> R.string.feedback_cancelled;
                default -> R.string.feedback_network;
            };
            a.runOnUiThread(()->{
                if(active!=client||!dialog.isShowing())return;
                if(message==R.string.feedback_pending)pending.add(FeedbackClient.digest(approved));
                active=null;actions(false);notifyUser(message);
            });
        }
    }
    private void save(){
        if(!manual()||active!=null||saving!=null||body==null)return;
        if(!unchanged()){edit();notifyUser(R.string.feedback_stale);return;}
        var job=saving=new Export(body);
        actions(false);
        try{
            a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(Intent.EXTRA_TITLE,"VicoFun-feedback.json"),job.request);
        }catch(RuntimeException unavailable){
            saving=null;actions(false);notifyUser(R.string.feedback_save_error);
        }
    }
    void saved(int request,Intent result){
        var job=saving;
        if(job==null||request!=job.request||job.destination!=null||body!=job.bytes||!dialog.isShowing())return;
        if(result==null){saving=null;actions(false);return;}
        Uri uri=result.getData();
        if(uri==null||!"content".equals(uri.getScheme())||uri.getAuthority()==null||uri.getAuthority().isEmpty()||
                (result.getFlags()&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0){
            saving=null;actions(false);notifyUser(R.string.feedback_save_error);return;
        }
        job.destination=uri;
        resume();
    }
    private boolean current(Export job){
        return saving==job&&body==job.bytes&&manual()&&unchanged();
    }
    // SAF can deliver the URI before onResume. Keep it only for this live form.
    void resume(){
        var job=saving;
        if(job==null||job.destination==null||job.writing||!a.foreground())return;
        if(!current(job)){edit();notifyUser(R.string.feedback_stale);return;}
        job.writing=true;
        new Thread(()->{
            if(saving!=job)return;
            int message=R.string.feedback_save_error;
            try(OutputStream out=a.getContentResolver().openOutputStream(job.destination,"wt")){
                if(out==null)throw new IOException();
                // Opening a document provider can block. Recheck on the UI thread before
                // releasing the reviewed bytes, even if the same project was reloaded.
                var check=new java.util.concurrent.FutureTask<>(()->current(job));
                a.runOnUiThread(check);
                if(!check.get()||saving!=job)message=R.string.feedback_stale;
                else{
                    out.write(job.bytes);out.flush();
                    message=R.string.feedback_saved;
                }
            }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            catch(IOException|RuntimeException|java.util.concurrent.ExecutionException ignored){message=R.string.feedback_save_error;}
            int resultText=message;
            a.runOnUiThread(()->{
                if(saving!=job||body!=job.bytes||!dialog.isShowing())return;
                saving=null;
                if(resultText==R.string.feedback_stale)edit();else actions(false);
                notifyUser(resultText);
            });
        },"Feedback-Export").start();
    }
    private void cancel(){
        generation++;
        saving=null;
        if(active!=null)active.cancel();
        active=null;
    }
    void pause(){
        if(confirm!=null&&!done)confirm.setChecked(false);
        if(saving!=null&&saving.writing){
            saving=null;actions(false);notifyUser(R.string.feedback_save_error);
        }else if(active!=null){
            cancel();actions(false);notifyUser(R.string.feedback_cancelled);
        }else if(body==null&&!done&&!next.isEnabled()){
            edit();notifyUser(R.string.feedback_stale);
        }
    }
    void close(){cancel();dialog.dismiss();}
}
