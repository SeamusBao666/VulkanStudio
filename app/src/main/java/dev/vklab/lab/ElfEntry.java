package dev.vklab.lab;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;

/** Read the just-linked ELF64 dynamic symbols without loading the program into the editor.
 * The source hint is for layout only. An unused header or disabled code must never
 * promote an ordinary main() to the app-UID graphics service.
 */
final class ElfEntry {
    private static final byte[] WINDOW="studio_main\0".getBytes(StandardCharsets.US_ASCII);
    static boolean hasWindow(File file)throws IOException{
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
                if(b.getInt(sh+4)!=11)continue; // SHT_DYNSYM
                long size=b.getLong(sh+32);
                int start=offset(b.getLong(sh+24),size,length);
                int link=b.getInt(sh+40);
                if(link<0||link>=count||size%24!=0||b.getLong(sh+56)!=24)throw new IOException("符号表无效");
                int str=sections+link*64;
                long bytes=b.getLong(str+32);
                int strings=offset(b.getLong(str+24),bytes,length);
                entries: for(int at=start;at<start+size;at+=24){
                    int name=b.getInt(at);
                    int binding=(b.get(at+4)&255)>>>4;
                    if(name<0||(long)name+WINDOW.length>bytes||(binding!=1&&binding!=2)||b.getShort(at+6)==0)continue;
                    for(int k=0;k<WINDOW.length;k++)if(b.get(strings+name+k)!=WINDOW[k])continue entries;
                    return true;
                }
                return false;
            }
            throw new IOException("链接输出缺少动态符号表");
        }
    }
    private static int offset(long at,long size,long limit)throws IOException{
        if(at<0||size<0||at>limit||size>limit-at)throw new IOException("ELF 表超出文件范围");
        return (int)at;
    }
}
