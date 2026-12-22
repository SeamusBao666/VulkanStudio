package dev.vklab.lab;

import java.util.regex.Pattern;

/** Display only a leading message, never JSON arguments such as edited source.
 * Noncanonical field order falls back to the complete, validated command. */
final class StreamMessage {
    private static final Pattern START=Pattern.compile(
        "\\s*\\{\\s*(?:\"action\"\\s*:\\s*\"[a-z_]+\"\\s*,\\s*)?\"message\"\\s*:\\s*\"");
    private final StringBuilder prefix=new StringBuilder(),text=new StringBuilder();
    private boolean reading,escape,ended;
    private int digits,code;

    boolean append(String delta){
        int start=text.length();
        for(int i=0;i<delta.length()&&!ended;i++){
            char c=delta.charAt(i);
            if(!reading){
                prefix.append(c);
                if(c=='"'&&START.matcher(prefix).matches())reading=true;
                else if(prefix.length()>=256)ended=true;
            }else if(digits>0){
                int value=Character.digit(c,16);
                if(value<0){ended=true;break;}
                code=code*16+value;
                if(--digits==0)text.append((char)code);
            }else if(escape){
                escape=false;
                if(c=='u'){digits=4;code=0;}
                else{
                    int index="\"\\/bfnrt".indexOf(c);
                    if(index<0)ended=true;
                    else text.append("\"\\/\b\f\n\r\t".charAt(index));
                }
            }else if(c=='\\')escape=true;
            else if(c=='"'||c<32)ended=true;
            else text.append(c);
            if(text.length()>=12000)ended=true;
        }
        return text.length()!=start&&!Character.isHighSurrogate(text.charAt(text.length()-1));
    }
    String value(){return text.toString();}
}
