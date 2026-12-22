package dev.vklab.lab;

/** All four routes use the same authenticated Streamable HTTP endpoint. */
enum McpRoute {
    LOCAL("android-local", "手机内其他 Agent", "同一部手机上的 MCP 客户端", false,
        "在这部手机的 MCP 客户端导入邀请。地址仅在本机可用。"),
    PC("lan-pc", "局域网连电脑", "电脑和手机在同一子网，免 USB", true,
        "在同一子网的电脑上导入邀请。连接前须校验临时证书指纹。"),
    ADB("adb", "ADB 连接", "电脑已获 ADB 授权，无需同一局域网", false,
        "在已授权电脑上选择 ADB 连接，自动获取邀请并转发端口。也可分享给支持 ADB 的客户端。"),
    PHONE("lan-phone", "局域网连另一部手机", "让同一子网的另一部手机控制本机", true,
        "分享给同一子网内另一部手机上的 MCP 客户端。连接前须校验临时证书指纹。");

    final String id,title,subtitle,guide;
    final boolean lan;
    McpRoute(String id,String title,String subtitle,boolean lan,String guide){
        this.id=id;this.title=title;this.subtitle=subtitle;this.lan=lan;this.guide=guide;
    }

    String instructions(int port){
        String setup=this==ADB?"只需已有的 adb 与 MCP 客户端，无需局域网。确认 adb devices 只有目标手机在线，执行 adb forward tcp:0 tcp:"+port+
            "，将 url 的端口替换为输出的电脑端口，路径保持不变。多设备时先用 -s 指定手机。断开后用 adb forward --remove tcp:<电脑端口> 清理。":
            lan?"使用 url，信任范围仅限本次 certificateDer，校验 sha256（Base64URL）。":"直接使用 url，无需转发。";
        return guide+setup+"用 Streamable HTTP 连接，无需账号或 Bearer。initialize 一次，保存返回的 Mcp-Session-Id，发送 notifications/initialized，"+
            "用同一会话保持 GET 事件流（Accept: text/event-stream），调用 pairing 核对六位码。在手机选择允许读取并操作或仅读取，以 pairing 状态为准。多轮共用连接，退出时 DELETE 同一地址并丢弃会话标识。断开后请索取新邀请。勿转发邀请。";
    }
}
