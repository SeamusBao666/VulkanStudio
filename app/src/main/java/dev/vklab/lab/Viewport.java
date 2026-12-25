package dev.vklab.lab;

import android.graphics.Insets;
import android.view.View;
import android.view.WindowInsets;
import org.json.JSONObject;
import android.app.Activity;

/** One main-thread sample for the graphics process and authorized state queries. */
record Viewport(int width,int height,int left,int top,int viewWidth,int viewHeight,
                int windowWidth,int windowHeight,int rotation,int densityDpi,
                boolean fullscreen,boolean ime,boolean visible,boolean focused,
                Insets safe,Insets keyboard) {
    static Viewport capture(Activity host,View root,View screen,boolean attached,boolean full,boolean foreground){
        var insets=root.getRootWindowInsets();
        int[] pos=new int[2];
        boolean visible=attached&&screen.isShown()&&screen.getWindowVisibility()==View.VISIBLE
            &&screen.getScaleX()>0&&screen.getScaleY()>0;
        if(visible)screen.getLocationInWindow(pos);
        return new Viewport(screen.getWidth(),screen.getHeight(),pos[0],pos[1],
            visible?Math.round(screen.getWidth()*screen.getScaleX()):0,
            visible?Math.round(screen.getHeight()*screen.getScaleY()):0,
            root.getWidth(),root.getHeight(),host.getDisplay().getRotation()*90,
            root.getResources().getDisplayMetrics().densityDpi,full,
            insets!=null&&insets.isVisible(WindowInsets.Type.ime()),visible,
            foreground&&root.hasWindowFocus(),
            insets==null?Insets.NONE:insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()),
            insets==null?Insets.NONE:insets.getInsets(WindowInsets.Type.ime()));
    }

    boolean sameInputSpace(Viewport other){
        return width==other.width&&height==other.height&&rotation==other.rotation&&
            left==other.left&&top==other.top&&viewWidth==other.viewWidth&&viewHeight==other.viewHeight
            &&focused==other.focused&&visible==other.visible;
    }

    // Fixed-width wire format decoded by studio_input.hpp.
    int[] packet(int generation){
        return new int[]{width,height,left,top,viewWidth,viewHeight,windowWidth,windowHeight,rotation,densityDpi,
            fullscreen?1:0,ime?1:0,visible?1:0,focused?1:0,
            safe.left,safe.top,safe.right,safe.bottom,keyboard.left,keyboard.top,keyboard.right,keyboard.bottom,generation};
    }
    private static JSONObject obj(Object... pairs){
        var data=new JSONObject();
        try{for(int i=0;i<pairs.length;i+=2)data.put((String)pairs[i],pairs[i+1]);}
        catch(org.json.JSONException e){throw new AssertionError(e);}
        return data;
    }
    private static JSONObject sides(Insets i){
        return obj("left",i.left,"top",i.top,"right",i.right,"bottom",i.bottom);
    }
    JSONObject json(int generation){
        return obj("width",width,"height",height,"left",left,"top",top,"viewWidth",viewWidth,"viewHeight",viewHeight,
            "windowWidth",windowWidth,"windowHeight",windowHeight,"rotation",rotation,"densityDpi",densityDpi,
            "fullscreen",fullscreen,"ime",ime,"visible",visible,"focused",focused,
            "safeInsets",sides(safe),"imeInsets",sides(keyboard),"generation",generation);
    }
}
