package dev.vklab.lab;

import java.util.regex.Pattern;

/** URL disclosure checks and key mappings shared by the in-app WebView surfaces. */
final class BrowserPolicy {
    private BrowserPolicy(){}
    static final int READY_MS=180000,TASK_MS=900000;
    static final Pattern URL=Pattern.compile("(?i)https?://[^\\s\\u3400-\\u9fff，。；！？、）)\\]】”》\"'<>]+");
    static boolean sensitive(String name){
        return name.matches("(?i).*(?:permissioncontroller|credential|packageinstaller|password|passkey|keyguard|lockscreen|systemui|authenticator|authenticat|accounts?|payment|wallet|biometric|securitycenter|sign.?in|login|firstrun|incognito|autofill|consent|verification|banking|setupwizard|checkout|grantpermissions|android[.]settings).*");
    }
    static int keyCode(String value){
        return switch(value){
            case "back"->4;case "enter"->66;case "tab"->61;case "delete"->67;
            case "page_up"->92;case "page_down"->93;
            case "up"->19;case "down"->20;case "left"->21;case "right"->22;
            case "line_start"->122;case "line_end"->123;case "forward"->125;
            case "select"->23;case "escape"->111;case "delete_forward"->112;
            case "space"->62;case "zoom_in"->168;case "zoom_out"->169;
            default -> throw new IllegalArgumentException();
        };
    }
}
