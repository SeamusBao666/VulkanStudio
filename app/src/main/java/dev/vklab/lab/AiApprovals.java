package dev.vklab.lab;

import android.app.AlertDialog;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Main-thread presenter for one editor. The caller owns the scope, operation,
 * and final validation. A button response cannot authorize a different request.
 */
final class AiApprovals {
    private static final AtomicLong IDS=new AtomicLong();
    private record Request(long id,AlertDialog dialog,Runnable accept,Runnable reject){}
    private final IdentityHashMap<Object,Request> requests=new IdentityHashMap<>();
    private final StudioActivity activity;

    AiApprovals(StudioActivity activity){this.activity=activity;}

    AlertDialog pending(Object owner){
        var request=requests.get(owner);
        return request==null?null:request.dialog();
    }

    AlertDialog show(Object owner,ActionPolicy.Check check,AlertDialog.Builder builder,boolean sensitive,
                     String yes,String no,Runnable accept,Runnable reject){
        if(check!=ActionPolicy.Check.REVIEW&&check!=ActionPolicy.Check.CONSENT)
            throw new IllegalArgumentException("Approval not required");
        Objects.requireNonNull(owner);
        if(requests.containsKey(owner))throw new IllegalStateException("Approval already pending");
        var dialog=StudioUi.safeDialog(builder.setPositiveButton(yes,null).setNegativeButton(no,null),sensitive);
        long id=IDS.incrementAndGet();
        requests.put(owner,new Request(id,dialog,Objects.requireNonNull(accept),Objects.requireNonNull(reject)));
        // Dialog callbacks can outlive their window. Match the request ID even
        // when the same owner has already moved on to a new operation.
        dialog.setOnCancelListener(d->answer(owner,id,false));
        dialog.setOnDismissListener(d->answer(owner,id,false));
        try{
            dialog.show();
            var allow=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            var deny=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            allow.setFilterTouchesWhenObscured(true);
            deny.setFilterTouchesWhenObscured(true);
            allow.setOnClickListener(v->answer(owner,id,true));
            deny.setOnClickListener(v->answer(owner,id,false));
            return dialog;
        }catch(RuntimeException failure){
            dismiss(owner);
            throw failure;
        }
    }

    private void answer(Object owner,long id,boolean yes){
        var request=requests.get(owner);
        if(request==null||request.id()!=id)return;
        boolean accepted=yes&&request.dialog().isShowing()&&!activity.controls.clicking()&&
            activity.foreground()&&!activity.isFinishing()&&!activity.isDestroyed();
        dismiss(owner);
        (accepted?request.accept():request.reject()).run();
    }

    void dismiss(Object owner){
        var request=requests.remove(owner);
        if(request!=null)request.dialog().dismiss();
    }
    void cancel(Object owner){
        var request=requests.get(owner);
        if(request!=null)answer(owner,request.id(),false);
    }
    void cancelAll(){
        new IdentityHashMap<>(requests).forEach((owner,request)->answer(owner,request.id(),false));
    }
}
