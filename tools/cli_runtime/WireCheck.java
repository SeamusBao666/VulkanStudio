package dev.vklab.lab;

import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Host-only, no Android process or external services. Excluded from the APK by pack.py. */
final class WireCheck {
    interface Writer {void write(DataOutputStream out)throws IOException;}
    static byte[] encode(Writer writer)throws IOException{
        var buffer=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(buffer)){writer.write(out);}
        return buffer.toByteArray();
    }
    static void put(DataOutputStream out,String name,byte[] body)throws IOException{
        out.writeUTF(name);
        out.writeInt(body.length);
        out.write(body);
    }
    static Map<String,String> decode(byte[] wire)throws IOException{
        var files=new LinkedHashMap<String,String>();
        try(var in=new DataInputStream(new ByteArrayInputStream(wire))){
            RuntimeWire.read(in,files);
            RuntimeWire.end(in);
        }
        return files;
    }
    static void reject(Writer writer)throws IOException{
        byte[] bytes=encode(writer);
        try{decode(bytes);throw new AssertionError("accepted invalid workspace");}
        catch(IOException expected){}
    }
    private static void catalogs()throws IOException{
        int tail=RuntimeWire.FLASH_TRAILER;
        if(RuntimeWire.VERSION!=3||RuntimeWire.FLASH_VERSION!=12||
           RuntimeWire.Catalog.decode(0,null)!=RuntimeWire.Catalog.DEFAULT||
           RuntimeWire.Catalog.decode(1,null)!=RuntimeWire.Catalog.PRO||
           RuntimeWire.Catalog.decode(2,tail)!=RuntimeWire.Catalog.FLASH||
           RuntimeWire.Catalog.select("CHATGPT","gpt-test").code!=0||
           RuntimeWire.Catalog.select("OPENAI","gpt-test").code!=0||
           RuntimeWire.Catalog.select("DEEPSEEK","deepseek-next").code!=0||
           RuntimeWire.Catalog.select("GLM","glm-5.3").code!=0||
           RuntimeWire.Catalog.select("GLM","future-model").code!=0||
           RuntimeWire.Catalog.select("OPENAI","ft:gpt-qa:example").code!=0||
           RuntimeWire.Catalog.select("OPENAI","deepseek-flash").code!=0||
           RuntimeWire.Catalog.select("DEEPSEEK","deepseek-v4-pro").code!=1||
           RuntimeWire.Catalog.select("DEEPSEEK","deepseek-flash").code!=2)
            throw new AssertionError("runtime catalog");
        for(int code:new int[]{-1,0,1,2,3,Integer.MAX_VALUE}){
            for(Integer marker:new Integer[]{null,0,tail}){
                if((code==0||code==1)&&marker==null||code==2&&marker!=null&&marker==tail)continue;
                try{RuntimeWire.Catalog.decode(code,marker);throw new AssertionError("accepted invalid catalog");}
                catch(IOException expected){}
            }
        }
        for(String[] pair:new String[][]{{"DEEPSEEK","deepseek-../other"},{"DEEPSEEK",""},
                                        {"GLM","../model"},{"GLM","https://other.invalid"},{"CLAUDE","claude-qa"}}){
            try{RuntimeWire.Catalog.select(pair[0],pair[1]);throw new AssertionError("accepted wrong model");}
            catch(IOException expected){}
        }
    }
    public static void main(String[] args)throws Exception{
        catalogs();
        String large="工程\n".repeat(160000);
        var batch=encode(out->{
            out.writeInt(3);
            put(out,"main.cpp","int main(){}".getBytes(UTF_8));
            put(out,"include/文件夹/name.hpp",large.getBytes(UTF_8));
            put(out,"src/empty.cc",new byte[0]);
        });
        if(batch.length<=1024*1024||!decode(batch).equals(Map.of("main.cpp","int main(){}",
           "include/文件夹/name.hpp",large,"src/empty.cc","")))throw new AssertionError("bad framing");
        for(String bad:List.of("","/abs.h","..","../e.h","f/../e.h","a//b.h","src\\etc.h",
            ".codex/config.toml",".agents/skills/user/SKILL.md","Private.MD","a/.hidden","a/./x.h",
            "bad \npath","x".repeat(65),"dir/".repeat(34)+"f.h")){
            reject(out->{out.writeInt(1);put(out,bad,new byte[0]);});
        }
        reject(out->{out.writeInt(2);put(out,"x.h",new byte[0]);put(out,"x.h",new byte[0]);});
        reject(out->{out.writeInt(1);put(out,"x.h",new byte[]{0});});
        reject(out->{out.writeInt(1);put(out,"x.h",new byte[]{(byte)0xc3,0x28});});
        reject(out->{out.writeInt(1);out.writeUTF("x.h");out.writeInt(-1);});
        reject(out->{out.writeInt(1);out.writeUTF("x.h");out.writeInt(RuntimeWire.LIMIT+1);});
        reject(out->{out.writeInt(1);out.writeUTF("x.h");out.writeInt(1);});
        reject(out->out.writeInt(RuntimeWire.COUNT+1));
        reject(out->{out.writeInt(0);out.write(1);});
        System.out.println("OK wire: "+batch.length+" bytes, 3 sources, 23 invalid frames rejected");
    }
}
