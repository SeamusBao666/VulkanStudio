package dev.vklab.lab;

import android.view.*;
import android.widget.*;
import static dev.vklab.lab.StudioUi.*;

/** Two independent entry points, no account or manual exchange required. */
final class AgentAccess {
    private final StudioActivity a;
    private final StudioUi ui;
    private final Assistant assistant;
    private final LinearLayout body;

    AgentAccess(StudioActivity a,StudioUi ui,Assistant assistant){
        this.a=a;this.ui=ui;this.assistant=assistant;
        body=ui.box(true,PANEL);ui.pad(body,0,12,0,8);
    }
    private void note(String text,int color){
        TextView label=ui.label(text,13,color,false);
        label.setSingleLine(false);label.setEllipsize(null);
        ui.pad(label,6,4,6,8);body.addView(label);
    }
    private void row(String title,String detail,int color,Runnable action){
        var card=ui.box(true,BG);
        ui.pad(card,15,11,14,12);
        card.setBackground(action==null?ui.round(BG,13):ui.touch(BG,13));
        var text=ui.label(title,16,color,true);
        card.addView(text);
        var sub=ui.label(detail,13,MUTED,false);
        sub.setSingleLine(false);sub.setEllipsize(null);ui.pad(sub,0,4,0,0);
        card.addView(sub);
        if(action!=null){
            card.setContentDescription(title);card.setOnClickListener(v->action.run());
        }
        var size=ui.params(-1,-2);size.bottomMargin=ui.dp(9);
        body.addView(card,size);
    }
    private void button(LinearLayout line,String label,int color,int bg,boolean enabled,Runnable click){
        var action=ui.action(label,color,"",v->click.run());
        action.setTextSize(14);action.setEnabled(enabled);action.setAlpha(enabled?1f:.45f);
        action.setBackground(ui.touch(bg,11));
        var slot=ui.weight(true,1);if(line.getChildCount()>0)slot.setMarginStart(ui.dp(8));
        line.addView(action,slot);
    }
    private LinearLayout actions(){
        var row=ui.box(false,PANEL);
        var slot=ui.params(-1,46);slot.bottomMargin=ui.dp(8);body.addView(row,slot);
        return row;
    }
    private TextView recent;
    private boolean functions;
    void updateTraffic(){
        if(recent!=null)recent.setText(functions?a.operator.functionTraffic.summary():assistant.traffic());
    }
    private void activity(boolean functions){
        this.functions=functions;
        var activity=ui.box(true,BG);
        activity.setBackground(ui.round(BG,12));ui.pad(activity,12,8,12,8);
        activity.addView(ui.label(a.getString(R.string.ui_recent_requests),13,LILAC,true));
        recent=ui.label("",13,INK,false);
        recent.setSingleLine(false);recent.setMinLines(4);recent.setMaxLines(12);recent.setLineSpacing(ui.dp(3),1);
        recent.setGravity(Gravity.TOP|Gravity.START);
        activity.addView(recent);
        var slot=ui.params(-1,-2);slot.bottomMargin=ui.dp(8);body.addView(activity,slot);
        updateTraffic();
    }
    private void connection(){
        boolean read=assistant.canRead(),running=a.operator.remote();
        note(assistant.linkStatus(),MINT);
        activity(false);
        if(!assistant.mcp()){
            var access=actions();
            button(access,running?a.getString(R.string.ui_revoke_execution):a.getString(R.string.ui_allow_external_ai_control),running?0xffffcc91:0xff0e2a26,
                running?0xff483629:MINT,read,()->assistant.changeExecution(running));
        }
        var request=actions();
        button(request,a.getString(R.string.ui_write_request),INK,0xff2b4056,read,assistant::compose);
        button(request,a.getString(R.string.ui_clear_request),INK,0xff2b4056,read&&assistant.hasRequest(),assistant::clearRequest);
        var link=actions();
        button(link,a.getString(R.string.ui_connection),LILAC,0xff262d42,true,assistant::pair);
        button(link,a.getString(R.string.ui_disconnect),RED,0xff422933,true,assistant::close);
        int notice=!read?R.string.ui_open_connection_to_copy_or_share:!assistant.mcp()?
            R.string.ui_backgrounding_keeps_the_connection_but_suspends:running?R.string.ui_mcp_executing:R.string.ui_mcp_stopped;
        note(a.getString(notice),MUTED);
    }
    View page(boolean mcp){
        if(mcp){
            if(assistant.connected()){
                connection();
            }else{
                for(var route:McpRoute.values())
                    row(route.title,route.subtitle,MINT,()->assistant.startMcp(route));
            }
            if(!assistant.connected())note(
                a.getString(R.string.ui_pair_within_10_minutes_connections_have),MUTED);
        }else{
            boolean supported=android.os.Build.VERSION.SDK_INT>=36&&a.getSystemService(android.app.appfunctions.AppFunctionManager.class)!=null;
            note(supported?a.getString(R.string.ui_service_available_you_choose_access):a.getString(R.string.ui_appfunctions_unavailable),supported?MINT:RED);
            if(supported)activity(true);
            row(a.getString(R.string.ui_system_assistants_and_third_party_agents),a.getString(R.string.ui_android_authorization_is_required_for_cross),INK,null);
            row(a.getString(R.string.ui_projects_and_code),a.getString(R.string.ui_read_status_files_source_and_logs),INK,null);
            if(supported)row(a.getString(R.string.ui_copy_api_guide),a.getString(R.string.ui_package_name_function_ids_and_parameters),LILAC,()->{
                if(assistant.copy(StudioFunctions.guide(a.getPackageName()),false))a.hint(a.getString(R.string.ui_appfunctions_guide_copied));
            });
            note(a.getString(R.string.ui_keep_studio_in_the_foreground_end),MUTED);
        }
        return body;
    }
}
