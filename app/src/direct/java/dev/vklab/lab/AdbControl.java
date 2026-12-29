package dev.vklab.lab;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Typed display operations, common to the paired transport and Android instrumentation. */
final class AdbControl {
    interface Wire {
        byte[] query(String service)throws Exception;
        void perform(String service)throws Exception;
    }
    private final Wire wire;
    private final AdbPolicy policy;
    private int display=-1;
    private AdbPolicy.Window observed;
    AdbControl(Wire wire,AdbPolicy policy){this.wire=wire;this.policy=policy;}
    void launch(int id)throws Exception{
        if(id<=0||display!=-1)throw new IOException();
        display=0;
        byte[] reply=wire.query(policy.launch(id));
        try{
            if(!policy.launched(reply))throw declined("launch",R.string.device_launch_failed);
            display=id;
        }finally{Arrays.fill(reply,(byte)0);}
    }
    private IOException declined(String fallback,int reason){
        return BuildConfig.CONTROL_LAB?new DeviceControlBackend.Refusal(reason):new IOException(fallback);
    }
    private String metadata(String service)throws Exception{
        byte[] reply=wire.query(service);
        try{return new String(reply,StandardCharsets.US_ASCII).trim();}
        finally{Arrays.fill(reply,(byte)0);}
    }
    private AdbPolicy.Window verify(boolean fresh)throws Exception{
        if(display<=0)throw new IOException();
        byte[] reply=wire.query(policy.window());
        AdbPolicy.Window current;
        try{current=AdbPolicy.Window.parse(reply,display,policy);}
        finally{Arrays.fill(reply,(byte)0);}
        if(current==null)throw declined("target",R.string.device_target_failed);
        if(observed!=null&&!(fresh&&policy.ordinary()?observed.sameTask(current):observed.same(current)))
            throw declined("window",R.string.device_window_changed);
        if(!"ok".equals(metadata(policy.surface(display))))throw declined("protected",R.string.device_protected);
        if(policy.ordinary()&&current.focused&&!AdbPolicy.safeEditor(metadata(AdbPolicy.editor())))
            throw declined("private editor",R.string.device_private_editor);
        observed=current;
        return current;
    }
    android.graphics.Bitmap view(PrivateScreen screen)throws Exception{
        if(display!=screen.id())throw new IOException();
        verify(true);
        var image=screen.stable();
        verify(false);
        if(screen.id()!=display)throw new IOException();
        return image;
    }
    void send(PrivateScreen screen,DeviceControlBackend.Input action,android.graphics.Bitmap expected)throws Exception{
        if(display!=screen.id()||observed==null)throw new IOException();
        String command=AdbPolicy.command(display,action);
        // Ordinary launchers receive exactly the requested gesture. Native Studio exports
        // consume the first DOWN on focus, so only those keep the disclosed focus prelude.
        boolean needsFocus=action instanceof DeviceControlBackend.Text||action instanceof DeviceControlBackend.Key;
        if(!verify(false).focused){
            if(needsFocus)throw declined("focus",R.string.device_focus_failed);
            if(!policy.ordinary()){
                if(!expected.sameAs(screen.stable()))throw new DeviceControlBackend.Changed();
                verify(false);
                wire.perform(AdbPolicy.focusGesture(display,false));
                wire.perform(AdbPolicy.focusGesture(display,true));
                for(int i=0;i<4;i++){Thread.sleep(100);if(verify(false).focused)break;}
                needsFocus=true;
            }
        }
        if(!expected.sameAs(screen.stable()))throw new DeviceControlBackend.Changed();
        if((!verify(false).focused&&needsFocus)||screen.id()!=display)throw declined("focus",R.string.device_focus_failed);
        if(policy.platformBrowser()&&action instanceof DeviceControlBackend.Text&&
                !AdbPolicy.textEditor(metadata(policy.publicEditor())))throw declined("private editor",R.string.device_private_editor);
        wire.perform(command);
    }
}
