package dev.vklab.lab;

import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.zip.*;
import org.json.JSONArray;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.zip.ZipInputStream.*;
import static dev.vklab.lab.Protocol.obj;

/** Bounded source, license and Android ELF input. Never unpack paths to disk, follow links or open a manifest URL. */
record LibraryArchive(Map<String,byte[]> entries,SourceLibrary declared) {
    static final int PACKED_LIMIT=3*1024*1024+SharedLibraries.TOTAL;
    private static final int DIRECTORY_LIMIT=64,ENTRY_LIMIT=SourceLibrary.FILES+1+DIRECTORY_LIMIT;
    private static final String RECEIPT="library.json";

    static LibraryArchive read(InputStream input)throws IOException{
        byte[] packed=input.readNBytes(PACKED_LIMIT+1);
        if(packed.length>PACKED_LIMIT)throw new IOException("library_too_large");
        if(packed.length>=4&&ByteBuffer.wrap(packed).getInt()==0x7f454c46){
            var elf=SharedLibraries.inspect(packed);
            return new LibraryArchive(Map.of(elf.destination(),packed),null);
        }
        var raw=files(packed);
        String first=raw.keySet().iterator().next();
        String prefix=first.substring(0,first.indexOf('/')+1);
        boolean strip=!prefix.isEmpty()&&!prefix.equals("src/")&&!prefix.equals("include/")&&
            raw.keySet().stream().allMatch(path->path.startsWith(prefix));
        var entries=new LinkedHashMap<String,byte[]>();
        raw.forEach((path,bytes)->entries.put(strip?path.substring(prefix.length()):path,bytes));
        byte[] metadata=entries.remove(RECEIPT);
        if(entries.size()>SourceLibrary.FILES)throw new IOException("too_many_files");
        SourceLibrary spec=null;
        if(metadata!=null){
            if(metadata.length>SourceLibrary.MANIFEST_LIMIT)throw new IOException("manifest_too_large");
            spec=SourceLibrary.receipt(Project.text(metadata));
            var names=new HashSet<String>();
            for(var item:spec.files())if(!names.add(item.from()))throw new IOException("path_collision");
            if(!names.equals(entries.keySet()))throw new IOException("zip_manifest_mismatch");
        }
        return new LibraryArchive(Collections.unmodifiableMap(entries),spec);
    }

    boolean singleBinary(){
        return declared==null&&entries.size()==1&&entries.keySet().iterator().next().endsWith(".so");
    }
    LibraryArchive withNotice(String notice)throws IOException{
        if(!singleBinary())return this;
        if(notice.isBlank())throw new IOException("need_source_and_license");
        var copy=new LinkedHashMap<>(entries);
        copy.put("LICENSE.txt",notice.getBytes(UTF_8));
        return new LibraryArchive(copy,null);
    }
    // Ordinary local ZIPs need only source files and the license. Record the user's
    // attribution and the computed hashes. No remote base URL or invented provenance.
    SourceLibrary describe(String name,String version,String license)throws IOException{
        if(declared!=null)return declared;
        var list=new JSONArray();
        for(var entry:entries.entrySet()){
            String path=entry.getKey(),to=path;
            if(SourceLibrary.notice(path))to="LICENSE.txt";
            else if(path.endsWith(".so")){
                to=SharedLibraries.inspect(entry.getValue()).destination();
                if(path.startsWith("lib/")&&!to.equals(path))throw new IOException("elf_target · "+to);
            }else if(!path.startsWith("include/")&&!path.startsWith("src/"))
                to=(Project.translationUnit(path)?"src/":"include/")+path;
            String digest=SharedLibraries.hash(entry.getValue());
            list.put(obj("from",path,"to",to,"sha256",digest));
        }
        return SourceLibrary.receipt(obj("name",name,"version",version,"license",license,
            "requires",obj(),"files",list).toString());
    }

    private static Map<String,byte[]> files(byte[] packed)throws IOException{
        var data=ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN);
        int end=Project.zipEnd(data),count=u16(data,end+ENDTOT);
        int central=data.getInt(end+ENDOFF);
        if(central<0||central>end||data.getInt(end+ENDSIZ)!=end-central||
                count<1||count>ENTRY_LIMIT||data.getInt(end+4)!=0||u16(data,end+ENDSUB)!=count)
            throw new IOException("invalid_zip");
        int left=SourceLibrary.TOTAL_LIMIT+SourceLibrary.MANIFEST_LIMIT,nativeLeft=SharedLibraries.TOTAL,directories=0;
        var files=new LinkedHashMap<String,byte[]>();
        var seen=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        try(var zip=new ZipInputStream(new ByteArrayInputStream(packed))){
            for(int i=0;i<count;i++){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                var entry=zip.getNextEntry();
                if(entry==null)throw new IOException("invalid_zip");
                String path=entry.getName(),name=entry.isDirectory()?path.substring(0,path.length()-1):path;
                if(name.length()>360||name.contains("..")||!name.matches("("+SourceLibrary.PART+"/){0,32}"+SourceLibrary.PART))
                    throw new IOException("unsafe_path");
                if(!seen.add(name))throw new IOException("path_collision");
                if(entry.isDirectory()&&++directories>DIRECTORY_LIMIT)throw new IOException("too_many_files");
                boolean binary=path.endsWith(".so");
                int cap=entry.isDirectory()?0:binary?Math.min(nativeLeft,SharedLibraries.LIMIT):Math.min(left,SourceLibrary.FILE_LIMIT);
                byte[] bytes=zip.readNBytes(cap+1);
                if(bytes.length>cap)throw new IOException("library_too_large");
                if(binary)nativeLeft-=bytes.length;else left-=bytes.length;
                central=verifyDirectoryEntry(data,central,end,entry);
                if(!entry.isDirectory()){
                    if(files.size()>SourceLibrary.FILES)throw new IOException("too_many_files");
                    files.put(path,bytes);
                }
            }
            if(zip.getNextEntry()!=null||central!=end||files.isEmpty())throw new IOException("invalid_zip");
        }catch(ZipException|IllegalArgumentException|EOFException invalid){throw new IOException("invalid_zip");}
        return files;
    }

    // ZipInputStream validates DEFLATE, CRC and sizes but doesn't expose Unix file types.
    // Require a matching central directory, in stream order. Reject links, reparse
    // points, devices, encrypted entries, ZIP64 and split archives before accepting data.
    private static int verifyDirectoryEntry(ByteBuffer b,int pos,int end,ZipEntry file)throws IOException{
        if(pos>end-CENHDR||b.getInt(pos)!=CENSIG)throw new IOException("invalid_zip");
        int size=u16(b,pos+CENNAM),next=pos+CENHDR+size+u16(b,pos+CENEXT)+u16(b,pos+CENCOM);
        int attrs=b.getInt(pos+CENATX),type=attrs>>>28;
        if((type!=0&&type!=(file.isDirectory()?4:8))||(attrs&0x400)!=0)throw new IOException("zip_link");
        if(next>end||u16(b,pos+CENDSK)!=0||(u16(b,pos+CENFLG)&1)!=0||
                file.getMethod()!=u16(b,pos+CENHOW)||file.getCrc()!=Integer.toUnsignedLong(b.getInt(pos+CENCRC))||
                file.getCompressedSize()!=b.getInt(pos+CENSIZ)||file.getSize()!=b.getInt(pos+CENLEN)||
                !file.getName().equals(new String(b.array(),pos+CENHDR,size,UTF_8)))
            throw new IOException("invalid_zip");
        return next;
    }
    private static int u16(ByteBuffer data,int offset){return Short.toUnsignedInt(data.getShort(offset));}
}
