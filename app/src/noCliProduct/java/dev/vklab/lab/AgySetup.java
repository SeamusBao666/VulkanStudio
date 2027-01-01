package dev.vklab.lab;

/** No installation recipe or external terminal command in non-CLI channels. */
final class AgySetup {
    private AgySetup(){}
    static final String VERSION="", SHA="", CWD="", ARCHIVE="", URL="";
    static String command(int port,String proof,boolean login,String lib){
        throw new UnsupportedOperationException("CLI unavailable");
    }
}
