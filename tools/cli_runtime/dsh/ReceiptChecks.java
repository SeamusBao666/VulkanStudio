package dev.vklab.lab;

import java.lang.reflect.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.SECONDS;
import static dev.vklab.lab.DriverChecks.require;

/** Exercise the real endpoint with a peer that never drains the reply. Advance the
 * private monotonic timestamps in this fixture only. No sleep or production test API. */
final class ReceiptChecks {
    private static Field field(Object owner,String name)throws ReflectiveOperationException{
        var f=owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
    private static Object value(Object owner,String name)throws ReflectiveOperationException{
        return field(owner,name).get(owner);
    }
    private static Method method(String name,Class<?> param)throws ReflectiveOperationException{
        var m=DshDriver.class.getDeclaredMethod(name,param);
        m.setAccessible(true);
        return m;
    }
    static void inTool(DshDriver driver){
        try{
            synchronized(driver){
                require(value(driver,"receiptWatch")==null&&driver.stage(null)==null);
            }
        }catch(ReflectiveOperationException bad){throw new AssertionError(bad);}
    }
    static void counts(DshDriver driver,int tools,int models)throws ReflectiveOperationException{
        require(value(driver,"receiptWatch")==null);
        for(String name:List.of("local","written","confirmed"))require(value(driver,name).equals(tools));
        require(value(driver,"modelPosts").equals(models));
    }
    private static void age(DshDriver driver,int seconds)throws ReflectiveOperationException{
        long since=System.nanoTime()-SECONDS.toNanos(seconds);
        var step=value(driver,"step");
        var ctor=step.getClass().getDeclaredConstructor(String.class,long.class);
        ctor.setAccessible(true);
        field(driver,"step").set(driver,ctor.newInstance(value(step,"name"),since));
        for(String name:List.of("progressAt","lastFrame"))field(driver,name).setLong(driver,since);
    }
    @SuppressWarnings("unchecked")
    private static void stalled(boolean timeout)throws Exception{
        var driver=new DshDriver(new DshDriver.Link(){
            public Socket pair(){throw new AssertionError();}
            public void close(){}
        });
        // Only the number of outstanding calls is material at this boundary. Keep
        // the actual client waiting for the first tool/result on its paired socket.
        var ctor=Class.forName(DshDriver.class.getName()+"$Candidate").getDeclaredConstructor(DshWire.Call.class);
        ctor.setAccessible(true);
        var pending=(Map<String,Object>)value(driver,"pending");
        for(String id:timeout?List.of("one"):List.of("one","queued"))
            pending.put(id,ctor.newInstance(new DshWire.Call(id,"proof",Protocol.obj())));
        var probe=method("checkReceipt",Object.class);
        var returned=method("returned",CliEndpoint.Write.class);
        try(var client=new ClientChecks();var peer=new Socket();
            var endpoint=CliEndpoint.tools((request,write)->{
                var sockets=(Set<Socket>)value(value(driver,"tools"),"active");
                sockets.iterator().next().setSendBufferSize(2048);
                returned.invoke(driver,write);
                return "x".repeat(1024*1024);
            })){
            field(driver,"tools").set(driver,endpoint);
            field(driver,"client").set(driver,client.client);
            client.declare();client.invocation(ClientChecks.ARGS);
            require(client.announced.await(3,SECONDS));
            peer.setReceiveBufferSize(2048);
            peer.connect(new InetSocketAddress("127.0.0.1",endpoint.port()),3000);
            peer.setSoTimeout(3000);
            peer.getOutputStream().write(("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:"+endpoint.port()+
                "\r\nAuthorization: Bearer "+endpoint.token+"\r\nContent-Length: 2\r\n\r\n{}").getBytes(US_ASCII));
            require(peer.getInputStream().read()=='H'); // Headers arrived. Do not drain the body.
            var io=(ExecutorService)value(endpoint,"io");
            var watch=value(driver,"receiptWatch");
            require((watch!=null)==timeout&&value(driver,"local").equals(1)&&value(driver,"written").equals(0));
            if(timeout){
                age(driver,23);
                require(driver.waitingLocally());
                driver.foreground(false);driver.foreground(true);driver.activity();
                require(driver.delayReceipt().contains("返回编辑器")&&!driver.waitingLocally());
                probe.invoke(driver,watch);
                require(!driver.revoked());
                age(driver,91);
                probe.invoke(driver,watch);
            }else driver.close(); // A queued sibling precludes timing out human approval.
            // Assert termination while the uncooperative peer is still open.
            require(io.awaitTermination(3,SECONDS)&&driver.revoked()&&client.local.isClosed());
            try{client.run.get(3,SECONDS);throw new AssertionError("missing tool receipt");}
            catch(ExecutionException expected){require(expected.getCause() instanceof java.io.IOException);}
            require(driver.interruption().contains("90 秒")==timeout&&value(driver,"receiptWatch")==null);
            require(client.results==0&&value(driver,"written").equals(0)&&value(driver,"confirmed").equals(0));
        }finally{driver.close();}
    }
    static void run()throws Exception{
        stalled(false);
        stalled(true);
        System.out.println("PASS DSH blocked socket: queued cancellation, foreground recovery, idle timeout");
    }
}
