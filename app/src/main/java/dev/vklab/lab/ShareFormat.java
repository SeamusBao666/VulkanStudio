package dev.vklab.lab;

import java.io.IOException;
import java.io.OutputStream;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One set of extensions, MIME types and project writers for both sharing entry points. */
enum ShareFormat {
    STUDIO(".vkstudio","application/octet-stream"), JSON(".json","application/json"),
    ZIP(".zip","application/zip"), TEXT("纯文本","text/plain"), PHOTO("图文","image/png"), LOG("-log.txt","text/plain");
    final String title,mime;
    ShareFormat(String title,String mime){this.title=title;this.mime=mime;}
    boolean document(){return this==STUDIO||this==JSON;}
    boolean file(){return document()||this==ZIP;}
    String caption(){return document()?AiPackage.JSON_CAPTION:AiPackage.CAPTION;}

    void writeProject(Project p,String log,OutputStream out)throws IOException{
        switch(this){
            case STUDIO,JSON -> p.writeDocument(out);
            case ZIP -> p.writeZip(out);
            case LOG -> out.write(log.getBytes(UTF_8));
            default -> throw new IOException("请选择工程文件格式");
        }
    }
    void writePackage(AiPackage selection,OutputStream out)throws IOException{
        switch(this){
            case STUDIO,JSON -> selection.writeJson(out);
            case ZIP -> selection.write(out);
            default -> throw new IOException("请选择创作包格式");
        }
    }
}
