package dev.vklab.lab;

import java.util.Set;

/** One account-bound protocol per launch. Only the local request path enters the SDK.
 * Remote URLs, signed-in profiles and secrets belong to the existing provider. */
enum DshRoute {
    DEEPSEEK("","/v1/messages","x-api-key"),
    OPENAI("openai-responses","/v1/responses","authorization"),
    CLAUDE("anthropic-messages","/v1/messages?beta=true","x-api-key"),
    GEMINI("google-generative-ai","/v1beta/models/","x-goog-api-key"),
    GLM("openai-completions","/api/paas/v4/chat/completions","authorization");

    final String protocol,local,auth;
    DshRoute(String protocol,String local,String auth){
        this.protocol=protocol;this.local=local;this.auth=auth;
    }
    String localPath(String model){
        if(!ApiCatalog.validId(ApiVendor.valueOf(name()),model))throw new IllegalArgumentException();
        return this==GEMINI?local+model+":streamGenerateContent?alt=sse":local;
    }
    String effort(String level){
        if(this==DEEPSEEK)return switch(level){
            case "none","off" -> "off";
            case "" -> "high";
            case "low","high","max" -> level;
            default -> null;
        };
        if(level.isEmpty())return "";
        if(level.equals("none")||level.equals("off"))return "off";
        if(this==GEMINI&&level.equals("max"))return null;
        return Set.of("minimal","low","medium","high","xhigh","max").contains(level)?level:null;
    }

    // The editor's model directory describes the provider, not the SDK modules
    // installed on this device. Only a verified, supported bundle can run them.
    static boolean bundled(long version,ApiVendor vendor){
        if(vendor==null)return false;
        if(version==1)return vendor==ApiVendor.DEEPSEEK;
        return version==2&&AgentDriver.Engine.DSH.supports(vendor.name());
    }

    static boolean allows(ApiVendor vendor,ModelProvider.Selection choice,boolean custom){
        if(vendor==null||!vendor.ready())return false;
        String id=choice.slug();
        if(!ApiCatalog.validId(vendor,id))return false;
        // The domestic GLM account has no live catalog in the editor. Use its existing
        // preset or explicit custom selection. Do not infer Coding Plan entitlement.
        if(custom&&vendor!=ApiVendor.GLM)return false;
        if(!custom&&!vendor.listed(id)&&!(vendor==ApiVendor.GLM&&vendor.manualOnly(id)))return false;
        var entry=custom?vendor.custom(id):vendor.entry(id);
        if(entry==null||!entry.usable(false,true))return false;
        var level=choice.effort();
        if(valueOf(vendor.name()).effort(level)==null||
            !level.isEmpty()&&!entry.model().efforts().contains(level))return false;
        var list=vendor.directorySnapshot();
        if(vendor==ApiVendor.GLM)return true;
        if(list==null||list.get(id)==null||!list.allowsDsh(id))return false;
        return switch(vendor){
            case DEEPSEEK,CLAUDE -> true;
            case OPENAI -> !list.rejectsResponses(id)&&!list.requiresCodeMode(id);
            case GEMINI -> !list.rejectsChatTools(id);
            default -> false;
        };
    }
}
