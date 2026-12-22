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
    View page(boolean mcp){
        if(mcp){
            if(assistant.connected()){
                row("管理连接",assistant.linkStatus(),MINT,assistant::agentOptions);
                row("关闭连接","撤销本次授权并立即停止监听",RED,assistant::close);
            }else{
                row("安卓本机","同一台手机上的 Agent，使用回环地址",MINT,()->assistant.startMcp(false));
                row("电脑 Wi-Fi","同一局域网，需支持临时证书校验",MINT,()->assistant.startMcp(true));
                row("兼容工具","旧版 Python 适配器、本机 API 和 ADB",LILAC,assistant::agentOptions);
            }
            note("Streamable HTTP · 一次只连接一个客户端。可切换应用配对，执行时请保持 Studio 在前台或分屏。",MUTED);
        }else{
            boolean supported=a.getSystemService(android.app.appfunctions.AppFunctionManager.class)!=null;
            note(supported?"系统服务可用 · 每次调用都需你确认":"当前设备未提供 AppFunctions 服务",supported?MINT:RED);
            row("系统助手与第三方 Agent","跨应用调用需获 Android 平台授权。普通 Agent 可在 MCP 页选择安卓本机。",INK,null);
            row("工程与代码","读取状态、列出文件、分段读取源码或日志。可逐次确认替换一处代码。",INK,null);
            row("复制接口说明","包含包名、函数标识与参数，不含工程数据或连接密钥",LILAC,()->{
                if(assistant.copy(StudioFunctions.guide(),false))a.hint("已复制 AppFunctions 接口说明");
            });
            note("保持 Studio 在前台。已有 AI 任务或 MCP 连接时请先结束。",MUTED);
        }
        return body;
    }
}
