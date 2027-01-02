package dev.vklab.lab;

import android.content.*;
import android.database.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.JSONObject;
import static android.system.OsConstants.*;
import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

/** In-process documents only. Real DocumentsUI is opened for navigation and dismissed with Back. */
final class DocumentChecks {
    private static final class FilesProvider extends ContentProvider {
        final Path folder;
        FilesProvider(Path folder){this.folder=folder;}
        public boolean onCreate(){return true;}
        public String getType(Uri uri){return "application/octet-stream";}
        public int delete(Uri uri,String s,String[] a){throw new UnsupportedOperationException();}
        public Uri insert(Uri uri,ContentValues v){throw new UnsupportedOperationException();}
        public int update(Uri uri,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
        File target(Uri uri){
            if(!"fixture".equals(uri.getAuthority()))throw new AssertionError();
            String name=uri.getLastPathSegment();
            if(!List.of("A.bin","B.bin","copy.bin").contains(name))throw new AssertionError();
            return folder.resolve(name).toFile();
        }
        public Cursor query(Uri uri,String[] cols,String s,String[] a,String sort){
            var file=target(uri);
            var c=new MatrixCursor(cols);
            c.newRow().add(Document.COLUMN_DISPLAY_NAME,file.getName()).add(Document.COLUMN_SIZE,file.length());
            return c;
        }
        public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
            return ParcelFileDescriptor.open(target(uri),ParcelFileDescriptor.parseMode(mode));
        }
    }
    private static long request(RunFiles files,int op,String arg,int id,byte[] buffer){
        return RunFiles.request(files,op,arg.getBytes(UTF_8),id,buffer);
    }
    private static String await(RunFiles files,int id,int expected)throws Exception{
        var bytes=new byte[512];
        for(int i=0;i<500;i++){
            long value=request(files,RunPicker.POLL,"",id,bytes);
            if(value==-EAGAIN){Thread.sleep(10);continue;}
            check(expected==0?value>=0:value==-expected,"picker result "+value+" expected "+expected);
            return value>0?new String(bytes,0,(int)value,UTF_8):"";
        }
        throw new AssertionError("picker timeout");
    }
    private static final class Probe implements LocalBridge.Reply {
        Consumer<Boolean> done;
        Consumer<ToolSummary> display;
        public void onSummary(Consumer<ToolSummary> observer){display=observer;}
        public void summary(ToolSummary summary){display.accept(summary);}
        public void observe(Consumer<Boolean> changed){done=changed;}
        public boolean active(){return true;}
        public void json(JSONObject result){}
        public void png(Bitmap frame){}
        public void error(String message){}
    }
    private static void traffic(){
        var log=new McpTraffic();
        var write=new Probe();
        log.track("operate",write,()->{});
        // The traffic monitor has no access to a raw request or its path before dispatch.
        check(!log.summary().contains("data.txt")&&log.summary().contains("执行中"),"unreviewed tool");
        var command=obj("action","write","path","main.cpp","text","private-input");
        write.summary(new ToolSummary(ToolSummary.label(command),""));
        check(log.active().contains("写入")&&log.summary().contains("main.cpp"),"authorized file label");
        for(int i=0;i<32;i++){
            var status=new Probe();
            log.track("status",status,()->{});
            status.done.accept(true);
        }
        check(log.active().contains("写入")&&!log.summary().contains("private")&&!log.summary().contains("data.txt")
            &&log.summary().split("\n").length==4,"bounded, redacted MCP status");
        write.done.accept(true);
        var bad=new Probe();
        log.track("operate",bad,()->{});
        bad.summary(new ToolSummary(ToolSummary.label(obj("action","private-input")),""));
        bad.done.accept(false);
        check(!log.summary().contains("private")&&log.summary().contains("未完成"),"failed command");
        log.clear();
        check(log.active().isEmpty(),"clear");
    }
    static void run(RuntimeChecks r)throws Exception{
        traffic();
        for(String method:List.of("pick_file(","pick_files(","pick_folder(","save_file(","save_folder(","request_save(")){
            var response=SdkHeaders.query(r.context.getAssets(),obj("action","sdk_search","path","studio_files.hpp","text",method));
            check(response.getJSONArray("matches").length()>0,"not discoverable: "+method);
        }
        var a=r.a;
        var test=r.test;
        var fixture=Files.createTempDirectory(a.getCacheDir().getCanonicalFile().toPath(),"document-check");
        var copy=Files.createTempDirectory(fixture.getParent(),"picked-check");
        var resolver=ContentResolver.wrap(new FilesProvider(fixture));
        var ctx=new ContextWrapper(a){
            @Override public ContentResolver getContentResolver(){return resolver;}
        };
        var intents=new ArrayBlockingQueue<Intent>(2);
        var project=new Project("picker-"+System.currentTimeMillis(),"cpp",Map.of());
        var files=new RunFiles(ctx,project,false,intents::offer);
        var picker=files.picker;
        try{
            byte[] bytes={0,7,-1,42};
            Files.write(fixture.resolve("A.bin"),bytes);
            Files.write(fixture.resolve("B.bin"),new byte[0]);
            Files.write(fixture.resolve("copy.bin"),new byte[0]);
            var uri=Uri.parse("content://fixture/A.bin");
            int id=(int)request(files,RunPicker.FILE,"image/*",0,null);
            Intent open=intents.poll(2,TimeUnit.SECONDS);
            check(id>0&&open!=null&&"image/*".equals(open.getType())&&Intent.ACTION_OPEN_DOCUMENT.equals(open.getAction()),"open");
            check(request(files,RunPicker.FOLDER,"",0,null)==-EBUSY,"concurrent dialog");
            picker.receive(new Intent().setData(uri));
            String path=await(files,id,0);
            check(path.endsWith("/A.bin")&&request(files,2,path,0,null)==4,"readback "+path);
            check(request(files,1,path,O_WRONLY,null)==-EROFS,"picked read only");
            check(request(files,RunPicker.SAVE,path,0,null)==-EACCES,"export scope");
            check(request(files,RunPicker.SAVE,"output/../A.bin",0,null)<0,"traversal");
            id=(int)request(files,RunPicker.FILES,"*/*",0,null);
            check(intents.poll(3,TimeUnit.SECONDS).getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,false),"multiple");
            ClipData clip=ClipData.newRawUri("a",uri);
            clip.addItem(new ClipData.Item(Uri.parse("content://fixture/B.bin")));
            Intent data=new Intent();data.setClipData(clip);picker.receive(data);
            String group=await(files,id,0);
            check(request(files,2,group+"/A.bin",0,null)==4&&request(files,2,group+"/B.bin",0,null)==0,"batch");
            id=(int)request(files,RunPicker.FOLDER,"",0,null);
            check(Intent.ACTION_OPEN_DOCUMENT_TREE.equals(intents.poll(3,TimeUnit.SECONDS).getAction()),"directory");
            picker.receive(null);
            await(files,id,ECANCELED);
            var src=Files.createDirectories(files.run.resolve("output")).resolve("example.glb");
            Files.write(src,bytes);
            for(int pass=0;pass<2;pass++){
                id=(int)request(files,RunPicker.SAVE,"output/example.glb",0,null);
                var intent=intents.poll(3,TimeUnit.SECONDS);
                check(Intent.ACTION_CREATE_DOCUMENT.equals(intent.getAction())&&"model/gltf-binary".equals(intent.getType()),"save");
                picker.receive(new Intent().setData(Uri.parse("content://fixture/copy.bin")));
                await(files,id,pass==0?0:EIO);
                check(Arrays.equals(bytes,Files.readAllBytes(fixture.resolve("copy.bin"))),"saved bytes");
            }
            r.report("picker single/multiple + save readback, read-only, busy, traversal, conflict, cancellation, MCP traffic OK");
            var dir=RunDirectory.show(a,fixture,"Studio IO");
            var document=DocumentsContract.buildDocumentUri(dir.getAuthority(),DocumentsContract.getDocumentId(dir)+"/A.bin");
            try(var in=a.getContentResolver().openInputStream(document)){check(Arrays.equals(bytes,in.readAllBytes()),"system read");}
            try{a.getContentResolver().openOutputStream(document);throw new AssertionError("writable directory");}
            catch(FileNotFoundException expected){}
            Uri tree=DocumentsContract.buildTreeDocumentUri(dir.getAuthority(),DocumentsContract.getDocumentId(dir));
            var picked=new RunDocuments(a.getContentResolver()).pick(copy.resolve("picked/1"),
                List.of(tree),true,false);
            check(Arrays.equals(bytes,Files.readAllBytes(picked.resolve("A.bin"))),"directory read");
            test.runOnMainSync(()->a.runFiles.locate(dir,true));
            test.awaitUi(()->!a.foreground(),"system file manager");
            var auto=test.getUiAutomation();
            boolean found=false;
            for(int i=0;i<60&&!found;i++){
                Thread.sleep(100);
                var root=auto.getRootInActiveWindow();
                found=root!=null&&!root.findAccessibilityNodeInfosByText("A.bin").isEmpty();
            }
            if(found)test.uiScreen("file-manager");
            for(int i=0;i<4&&!a.foreground();i++){
                auto.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
                Thread.sleep(500);
            }
            test.awaitUi(a::foreground,"file manager back");
            check(found,"system manager did not display selected folder");
            RunDirectory.clear(a);
            try{a.getContentResolver().openInputStream(document);throw new AssertionError("old scope");}
            catch(FileNotFoundException expected){}
            r.report("DocumentsProvider read, write denied, folder import, manager jump and revocation OK");
            test.runOnMainSync(a.runFiles::show);
            test.uiScreen("file-io");
            auto.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
            test.waitForIdleSync();
        }finally{
            RunDirectory.clear(a);
            files.finish(false);
            RunFiles.erase(fixture);
            RunFiles.erase(copy);
        }
    }
}
