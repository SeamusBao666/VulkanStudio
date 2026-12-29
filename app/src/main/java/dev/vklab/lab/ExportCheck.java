package dev.vklab.lab;

import android.content.Context;
import java.io.*;
import java.nio.file.*;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;

/** A temporary, local round trip through the normal writers and import validation. */
final class ExportCheck {
    static JSONObject verify(Context a,Project code,String format)throws IOException{
        ShareFormat type=switch(format){
            case "vkstudio" -> ShareFormat.STUDIO;
            case "json" -> ShareFormat.JSON;
            case "zip" -> ShareFormat.ZIP;
            default -> throw new IOException("invalid_format");
        };
        if(type.document()&&code.needsZip())throw new IOException("zip_required");
        Path path=Files.createTempFile(a.getCacheDir().toPath(),"export-check-",type.title);
        try{
            try(var out=new BufferedOutputStream(Files.newOutputStream(path))){
                type.writeProject(code,"",out);
            }
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            Project copy;
            try(var in=Files.newInputStream(path)){copy=Project.incoming(in,null).project();}
            if(!code.name.equals(copy.name)||!code.mode.equals(copy.mode)||!code.window.equals(copy.window)||
                !code.folders.equals(copy.folders)||!code.files.keySet().equals(copy.files.keySet()))throw new IOException("structure");
            for(var entry:code.files.entrySet()){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                String name=entry.getKey();
                boolean binary=Project.binaryFile(name);
                if(!ProjectStorage.objectId(entry.getValue(),binary).equals(ProjectStorage.objectId(copy.files.get(name),binary)))
                    throw new IOException("contents");
            }
            return obj("verified",true,"format",format,"files",copy.files.size(),"folders",copy.folders.size(),
                "bytes",Files.size(path),"scope","code_and_assets","shared",false,"retained",false);
        }finally{Files.deleteIfExists(path);}
    }
}
