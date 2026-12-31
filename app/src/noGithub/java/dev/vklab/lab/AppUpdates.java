package dev.vklab.lab;

// Store builds reserve updates for Google Play. No direct client or fallback is linked.
final class AppUpdates {
    AppUpdates(StudioActivity owner){}
    void resume(){}
    void pause(){}
    void startCheck(boolean manual){}
    boolean installing(){return false;}
    String stage(){return "disabled";}
    String result(){return "none";}
}
