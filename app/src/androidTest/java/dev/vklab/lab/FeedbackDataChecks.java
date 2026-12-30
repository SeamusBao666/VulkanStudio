package dev.vklab.lab;

/** Offline fixtures only. The same assertions run on a host JVM and in the test APK. */
final class FeedbackDataChecks {
    private static void check(boolean ok,String label){
        if(!ok)throw new AssertionError("Feedback data: "+label);
    }
    static void run(){
        String plain="编译失败，点运行后只看到黑色。\nC++17 · std::cout << 42;\n重启后仍能复现 🔄";
        check(plain.equals(FeedbackData.clean(plain)),"plain text");
        check("甲乙\n丙丁".equals(FeedbackData.clean("甲\u0000\u202e乙\r\n丙\u007f丁")),"controls");
        int index=0;
        for(String sample:new String[]{
            "Authorization: Bearer fixture","Basic Zml4dHVyZQ==","password = \"fixture with spaces\"",
            "token: fixture","api_key = fixture","密码：fixture","密钥 fixture","set-cookie: sid=fixture",
            "sk-proj-fixture","github_pat_fixture","AIzaFixtureValue","eyJabcd.efgh.ijkl",
            "ＡＰＩ＿ＫＥＹ＝fixture","api\u200b_key: fixture",
            "/data/user/0/fixture","C:\\Users\\Test Person\\private.txt","\\\\server\\users\\fixture",
            "../fixture/config.json","src/fixture.hpp","https://example.invalid/?value=fixture",
            "content://fake/fixture","file:///tmp/fixture","mailto:fixture@example.invalid",
            "fixture@example.invalid","192.0.2.45:8044","[2001:db8::1]","::1","fe80::ff:fe00:1"
        }){
            String safe=FeedbackData.clean("首行\n"+sample+"\n尾行");
            check(safe.equals("首行\n[redacted]\n尾行"),"sensitive line "+(++index));
            check(safe.equals(FeedbackData.clean(safe)),"stable redaction");
        }
        for(String label:new String[]{"验证码：","令牌","账号：","帳號","口令","密码","密钥","授權碼",
            "Bearer","Basic","ＢＥＡＲＥＲ","ｐａｓｓｗｏｒｄ","api key","token","ＰＩＮ：","账号"+" ".repeat(20000)}){
            String safe=FeedbackData.clean(label+"\n临时值１２３\n保留");
            check(safe.equals("[redacted]\n[redacted]\n保留")&&safe.equals(FeedbackData.clean(safe)),"bare label");
        }
        check(FeedbackData.clean("验证码：\n123456\n令牌\nxxx\n账号：\nxxx\nBearer\nBasic\nxyz\n保留")
            .equals("[redacted]\n".repeat(9)+"保留"),"consecutive labels");
        check(FeedbackData.clean("密码\n　：　\n\n無分隔\nBasic短值\nBearer短值\n保留")
            .equals("[redacted]\n".repeat(6)+"保留"),"separators and Unicode values");
        String split=FeedbackData.clean("Authorization: Bearer\nfixture\n-----BEGIN PRIVATE KEY-----\nfixture\n-----END PRIVATE KEY-----\n保留");
        check(!split.contains("fixture")&&split.endsWith("\n保留")&&split.equals(FeedbackData.clean(split)),"multiline credentials");
        check(FeedbackData.clean("-----BEGIN PRIVATE KEY-----\nfixture").equals("[redacted]\n[redacted]"),"partial key");
        check("CX-BODY-105".equals(FeedbackData.diagnostic("失败 [CX-REQ-101] [CX-BODY-105]")),"latest code");
        check("CX-SSE-112".equals(FeedbackData.diagnostic("CX-SSE-112")),"stable code");
        for(String invalid:new String[]{null,"","[CX-REQ-MENU]","[CX-RPC-X_Y]","[CX-SSE-1212]","CX-AA-111-secret","[CX-test-123]"})
            check(FeedbackData.diagnostic(invalid).isEmpty(),"invalid code");
    }
}
