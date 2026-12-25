package dev.vklab.lab;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;

/** Inspect the linked ELF64 dynamic symbols without loading user code into the editor.
 * The source hint is for layout only. An unused header or disabled code must never
 * promote an ordinary main() to the app-UID graphics service.
 */
final class ElfEntry {
    enum Entry { WINDOW, SPATIAL, SPATIAL_CONTEXT, VR, VR_CONTEXT, LEGACY_XR, CONSOLE }
    // Entry selection is identical in Studio and in standalone APKs. A context
    // request is independent of the entry point. An unused header grants nothing.
    record Launch(boolean window,boolean spatialOnly,boolean spatial,boolean eventsOnly,boolean events){}
    static Launch launch(java.util.Set<Entry> entries,boolean spatialAvailable){
        boolean window=entries.contains(Entry.WINDOW);
        boolean standalone=!window&&!entries.contains(Entry.CONSOLE);
        boolean spatialOnly=standalone&&entries.contains(Entry.SPATIAL);
        boolean spatial=spatialAvailable&&(spatialOnly||entries.contains(Entry.SPATIAL_CONTEXT));
        boolean callbacks=entries.contains(Entry.VR)||entries.contains(Entry.LEGACY_XR);
        boolean eventsOnly=standalone&&callbacks&&!spatialOnly;
        boolean events=eventsOnly||(window||spatial)&&(callbacks||entries.contains(Entry.VR_CONTEXT));
        return new Launch(window,spatialOnly,spatial,eventsOnly,events);
    }
    static java.util.EnumSet<Entry> read(File file)throws IOException{
        return read(file,null);
    }
    static java.util.EnumSet<Entry> read(File file,java.util.Set<String> needed)throws IOException{
        var result=java.util.EnumSet.noneOf(Entry.class);
        try(FileInputStream stream=new FileInputStream(file)){
            FileChannel channel=stream.getChannel();
            long length=channel.size();
            if(length<64||length>128L*1024*1024)throw new IOException("链接输出大小异常");
            ByteBuffer b=channel.map(FileChannel.MapMode.READ_ONLY,0,length).order(ByteOrder.LITTLE_ENDIAN);
            if(b.getInt(0)!=0x464c457f||b.get(4)!=2||b.get(5)!=1||b.getShort(58)!=64)
                throw new IOException("需要 ELF64 程序");
            int count=Short.toUnsignedInt(b.getShort(60));
            int sections=offset(b.getLong(40),count*64L,length);
            for(int i=0;i<count;i++){
                int sh=sections+i*64;
                int sectionType=b.getInt(sh+4);
                boolean dynamic=sectionType==6 && needed!=null; // SHT_DYNAMIC
                if(sectionType!=11&&!dynamic)continue; // SHT_DYNSYM
                long size=b.getLong(sh+32);
                int start=offset(b.getLong(sh+24),size,length);
                int link=b.getInt(sh+40);
                int stride=dynamic?16:24;
                if(link<0||link>=count||size%stride!=0||b.getLong(sh+56)!=stride)throw new IOException("符号表无效");
                int str=sections+link*64;
                long bytes=b.getLong(str+32);
                int strings=offset(b.getLong(str+24),bytes,length);
                if(dynamic){
                    for(int at=start;at<start+size;at+=16){
                        if(b.getLong(at)!=1)continue; // DT_NEEDED, never accept a path from this list
                        int name=offset(b.getLong(at+8),1,bytes);
                        int end=name;
                        while(end<bytes&&end-name<256&&b.get(strings+end)!=0)end++;
                        if(end>=bytes||end-name==256)throw new IOException("ELF dependency");
                        byte[] library=new byte[end-name];
                        b.position(strings+name);
                        b.get(library);
                        needed.add(new String(library,StandardCharsets.US_ASCII));
                    }
                    continue;
                }
                for(int at=start;at<start+size;at+=24){
                    int name=b.getInt(at);
                    int binding=(b.get(at+4)&255)>>>4;
                    if(name<0||name>=bytes||(binding!=1&&binding!=2))continue;
                    int type=b.get(at+4)&15;
                    if(b.getShort(at+6)==0||(type!=2&&type!=1))continue; // defined function or object
                    if(b.get(strings+name)!='s' && b.get(strings+name)!='m')continue;
                    int lengthName=0;
                    while(lengthName<=32 && (long)name+lengthName<bytes && b.get(strings+name+lengthName)!=0)lengthName++;
                    if(lengthName>32||(long)name+lengthName>=bytes)continue;
                    byte[] data=new byte[lengthName];
                    b.position(strings+name);
                    b.get(data);
                    String symbol=new String(data,StandardCharsets.US_ASCII);
                    if(type==1){
                        if(symbol.equals("studio_spatial_reader")&&b.getLong(at+16)==8)result.add(Entry.SPATIAL_CONTEXT);
                        continue;
                    }
                    switch(symbol){
                        case "studio_main" -> result.add(Entry.WINDOW);
                        case "studio_spatial_main" -> result.add(Entry.SPATIAL);
                        case "studio_vr_enter","studio_vr_exit" -> result.add(Entry.VR);
                        case "studio_bind_vr" -> result.add(Entry.VR_CONTEXT);
                        case "studio_xr_main" -> result.add(Entry.LEGACY_XR);
                        case "main" -> result.add(Entry.CONSOLE);
                    }
                }
                if(needed==null)return result;
            }
            if(!result.isEmpty())return result;
            throw new IOException("链接输出缺少动态符号表");
        }
    }
    private static int offset(long at,long size,long limit)throws IOException{
        if(at<0||size<0||at>limit||size>limit-at)throw new IOException("ELF 表超出文件范围");
        return (int)at;
    }
}
